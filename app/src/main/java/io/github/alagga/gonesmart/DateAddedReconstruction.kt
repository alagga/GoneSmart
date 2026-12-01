package io.github.alagga.gonesmart

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal object DateAddedReconstruction {
    enum class Mode { PERSONAL, RELEASE }
    data class Batch(val start: Long, val end: Long, val tracks: List<TagAuditTrack>)
    data class Proposal(val track: TagAuditTrack, val date: Long?, val source: String)

    private const val DAY = 86_400_000L
    private const val GAP = 15 * 60_000L
    private const val MIN_BATCH = 30
    private val volumeName = Regex("""(?i)^(.+?)\s+(?:vol(?:ume)?\.?\s*|#\s*)(\d{1,4})$""")
    private val yearToken = Regex("""(?<!\d)(?:19\d{2}|20\d{2})(?!\d)""")

    data class Detection(val batch: Batch, val earlierTracks: Int, val totalTracks: Int,
                         val largestCandidate: Batch, val candidates: List<Batch>,
                         val minimumTracks: Int)

    private fun batches(tracks: List<TagAuditTrack>, now: Long): List<Batch> {
        val ordered = tracks.filter { valid(it.dateAdded, now) }.sortedBy { it.dateAdded }
        val result = mutableListOf<Batch>()
        var group = mutableListOf<TagAuditTrack>()
        for (track in ordered) {
            val added = track.dateAdded ?: continue
            if (group.isNotEmpty() && (added - group.first().dateAdded!! >= DAY ||
                    added - group.last().dateAdded!! > GAP)) {
                result += Batch(group.first().dateAdded!!, group.last().dateAdded!!, group)
                group = mutableListOf()
            }
            group += track
        }
        if (group.isNotEmpty()) result += Batch(group.first().dateAdded!!, group.last().dateAdded!!, group)
        return result
    }

    // Automatically detect dense cohorts, not arbitrary user date ranges.
    // 30 tracks/hour is a provisional conservative threshold, together
    // with the maximum 15-minute gap and 24-hour cohort span above.
    // 1% of the current library, bounded for small and very large libraries.
    // The density check remains independent of library size.
    fun minimumTracks(librarySize: Int): Int =
        ((librarySize.toLong() + 99L) / 100L).coerceIn(MIN_BATCH.toLong(), 500L).toInt()

    private fun isMassImport(batch: Batch, minimum: Int): Boolean =
        batch.tracks.size >= minimum &&
            batch.tracks.size * 3_600_000L >= MIN_BATCH * (batch.end - batch.start)

    fun detect(tracks: List<TagAuditTrack>, now: Long): Detection? {
        val all = batches(tracks, now)
        val minimum = minimumTracks(tracks.size)
        val candidates = all.filter { isMassImport(it, minimum) }
        val first = candidates.firstOrNull() ?: return null
        val largest = candidates.maxByOrNull { it.tracks.size } ?: first
        return Detection(first, all.filter { it.end < first.start }.sumOf { it.tracks.size },
            tracks.size, largest, candidates, minimum)
    }

    fun select(detection: Detection, selectedStarts: Set<Long>): List<Batch> {
        val selected = detection.candidates.filter { it.start in selectedStarts }
        if (selected.isEmpty() || selected.size != selectedStarts.size) return emptyList()
        val tracks = selected.flatMap { it.tracks }
        if (tracks.distinctBy { it.key }.size != tracks.size) return emptyList()
        return selected
    }

    // Multiple explicitly selected candidate groups may be inspected together,
    // but their cutoffs stay independent; no broad merged date window and
    // no selected suspect dates reused as historical acquisition evidence.
    fun proposeSelected(batches: List<Batch>, mode: Mode, fallback: Boolean, zone: ZoneId,
                        library: List<TagAuditTrack>, progress: (Int, Int) -> Unit = { _, _ -> }): List<Proposal> {
        val total = batches.sumOf { it.tracks.size }
        var completed = 0
        val selectedKeys = batches.flatMap { it.tracks }.map { it.key }.toHashSet()
        // Other detected bulk imports are not trustworthy personal anchors either.
        val massKeys = detect(library, System.currentTimeMillis())?.candidates.orEmpty()
            .flatMap { it.tracks }.map { it.key }.toHashSet()
        val evidence = library.filterNot { it.key in selectedKeys || it.key in massKeys }
        return batches.flatMap { batch ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val offset = completed
            propose(batch, mode, fallback, zone, evidence) { done -> progress(offset + done, total) }
                .also { completed += batch.tracks.size }
        }.sortedWith(compareBy<Proposal> { it.date ?: Long.MAX_VALUE }.thenBy { it.track.key })
    }

    fun initialBatch(tracks: List<TagAuditTrack>, now: Long): Batch? =
        detect(tracks, now)?.batch

    private fun valid(value: Long?, now: Long): Boolean =
        value != null && value >= 315532800000L && value <= now

    private fun yearStart(year: Int, zone: ZoneId): Long? =
        if (year in 1901..2100) LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli() else null

    private fun yearOf(date: Long, zone: ZoneId) = Instant.ofEpochMilli(date).atZone(zone).year
    private fun groupKey(track: TagAuditTrack): Pair<String, String>? {
        val album = track.album.trim().lowercase(Locale.ROOT)
        return if (MetadataTextRules.missing(album) || TagAuditPolicy.isRemovableAlbum(album) || track.folder.isBlank()) null
            else album to track.folder.trim()
    }

    private fun collectionVolume(folder: String): Pair<String, Int>? {
        val parts = folder.split('/').filter(String::isNotBlank)
        // A parent volume can contain genre-specific child folders.
        for (i in 1..parts.lastIndex) {
            val match = volumeName.matchEntire(parts[i].trim()) ?: continue
            val stem = match.groupValues[1].trim()
            if (!parts[i - 1].equals(stem, ignoreCase = true)) continue
            val number = match.groupValues[2].toIntOrNull() ?: continue
            return parts.take(i).joinToString("/") to number
        }
        return null
    }

    // A folder named only as a date is not a commercial album-year label.
    // Use its year only; day/month and actual acquisition are not established.
    private fun datedFolderYear(folder: String): Int? {
        val leaf = folder.substringAfterLast('/').trim()
        val dotted = Regex("""^(\d{1,2})\.(\d{1,2})\.(\d{2}|\d{4})$""").matchEntire(leaf)
        val iso = Regex("""^(\d{4})-(\d{2})-(\d{2})$""").matchEntire(leaf)
        return runCatching {
            when {
                dotted != null -> {
                    val (day, month, rawYear) = dotted.destructured
                    val year = rawYear.toInt() + if (rawYear.length == 2) 2000 else 0
                    LocalDate.of(year, month.toInt(), day.toInt()).year
                }
                iso != null -> LocalDate.parse(leaf).year
                else -> null
            }
        }.getOrNull()
    }

    fun propose(batch: Batch, mode: Mode, fallback: Boolean, zone: ZoneId,
                library: List<TagAuditTrack> = batch.tracks, progress: (Int) -> Unit = {}): List<Proposal> {
        val upper = batch.start
        // Release chronology can include genuine old records. Personal fallback
        // must not invent acquisition before the earliest preserved library year.
        val personalFloor = library.asSequence().mapNotNull { it.dateAdded }
            .filter { valid(it, upper - 1) }.map { yearOf(it, zone) }.minOrNull() ?: 1980
        fun plausible(track: TagAuditTrack, date: Long?): Boolean =
            valid(date, upper - 1) && (track.year !in 1901..2100 || yearOf(date!!, zone) >= track.year)
        fun release(track: TagAuditTrack): Long? =
            yearStart(track.year, zone)?.takeIf { it < upper }
        fun personalFallback(track: TagAuditTrack): Long? =
            release(track)?.takeIf { track.year >= personalFloor }
        val datedFolders = batch.tracks.groupingBy { it.folder.trim() }.eachCount()
            .filterValues { it >= 2 }.mapValues { (folder, _) -> datedFolderYear(folder) }
        val groups = batch.tracks.mapNotNull { t -> groupKey(t)?.let { it to t } }
            .groupBy({ it.first }, { it.second })
        val groupDates = groups.mapValues { (_, tracks) ->
            val dates = tracks.mapNotNull { t -> t.fileModified?.takeIf { plausible(t, it) } }.sorted()
            // Require two agreeing independent files, never a single outlier.
            if (dates.size >= 2 && dates.last() - dates.first() <= 31 * DAY) dates[dates.size / 2] else null
        }
        // Exact folder evidence supports compilations with different album tags.
        // Only preserved pre-import dates are eligible, not later additions.
        val preservedFolderDates = library.filter { it.folder.isNotBlank() && plausible(it, it.dateAdded) }
            .groupBy { it.folder.trim() }.mapValues { (_, tracks) ->
                val dates = tracks.distinctBy { it.key }.mapNotNull { it.dateAdded }.sorted()
                if (dates.size >= 2 && dates.last() - dates.first() <= 31 * DAY) dates[dates.size / 2] else null
            }
        // A numbered personal collection is not a commercial album release.
        // Estimate its likely year only from repeated release-year evidence
        // across the same volume; preserve real individual dates first.
        val volumes = batch.tracks.mapNotNull { t -> collectionVolume(t.folder)?.let { it to t } }
            .groupBy({ it.first }, { it.second })
        val seriesCounts = volumes.keys.groupingBy { it.first }.eachCount()
        val directVolumeYears = volumes.mapValues { (key, tracks) ->
            val known = tracks.map { it.year }.filter { it in 1980..yearOf(upper, zone) }
            val repeated = known.groupingBy { it }.eachCount().filterValues { it >= 3 }
            if ((seriesCounts[key.first] ?: 0) >= 3 && known.size >= 5)
                repeated.keys.maxOrNull() else null
        }
        // A missing numbered volume between two independently estimated
        // volumes from the same year can inherit that coarse estimate. Never
        // extrapolate beyond the observed sequence or invent months/days.
        val volumeYears = directVolumeYears.toMutableMap()
        for ((series, entries) in directVolumeYears.entries.groupBy { it.key.first }) {
            val supported = entries.filter { it.value != null }.sortedBy { it.key.second }
            for (entry in entries.filter { it.value == null }) {
                val n = entry.key.second
                val before = supported.lastOrNull { it.key.second < n }
                val after = supported.firstOrNull { it.key.second > n }
                if (before != null && after != null && before.value == after.value &&
                    after.key.second - before.key.second <= 3) {
                    volumeYears[series to n] = before.value
                }
            }
        }
        return batch.tracks.mapIndexed { index, track ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (index % 250 == 0 || index == batch.tracks.lastIndex) progress(index + 1)
            val candidate = when {
                mode == Mode.RELEASE -> release(track)?.let { it to "Release year (Jan 1 estimate; indexed, not verified)" }
                plausible(track, track.fileModified) -> track.fileModified!! to "File modification time (not proof of download)"
                else -> {
                    val cohort = groupKey(track)?.let { groupDates[it] }
                    val albumYear = yearToken.findAll(track.album).map { it.value.toInt() }.distinct().toList().singleOrNull()
                    val folderYear = yearToken.findAll(track.folder.substringAfterLast('/')).map { it.value.toInt() }.distinct().toList().singleOrNull()
                    val hintedYear = if (albumYear != null && folderYear != null && albumYear != folderYear) null
                        else albumYear ?: folderYear
                    // A commercial album's release/edition year is not
                    // personal acquisition evidence. Require an actual folder
                    // year; conflicting album/folder hints remain unresolved.
                    val volume = collectionVolume(track.folder)
                    val volumeHint = volume?.let { volumeYears[it] }?.takeIf { it >= personalFloor }?.let { yearStart(it, zone) }
                    // Ordinary commercial album folders may encode their release
                    // date, not acquisition. Do not treat those years as personal.
                    val hint = hintedYear?.takeIf { folderYear != null && volume != null && it >= personalFloor }?.let { yearStart(it, zone) }
                    val datedHint = datedFolders[track.folder.trim()]?.takeIf { it >= personalFloor }
                        ?.let { yearStart(it, zone) }
                    when {
                        plausible(track, cohort) -> cohort!! to "Album/folder cohort modification estimate"
                        plausible(track, preservedFolderDates[track.folder.trim()]) -> preservedFolderDates[track.folder.trim()]!! to "Preserved earlier dates in same folder (estimate)"
                        plausible(track, datedHint) -> datedHint!! to "Dated folder year estimate (day/month and download date not verified)"
                        plausible(track, volumeHint) -> volumeHint!! to "Personal volume year estimate (release-year cluster; not download date)"
                        plausible(track, hint) -> hint!! to "Personal folder year estimate (not download date)"
                        fallback -> personalFallback(track)?.let { it to "Fallback release year (Jan 1 estimate; indexed, not verified)" }
                        else -> null
                    }
                }
            }
            val unresolved = when {
                track.year == 1900 -> "Invalid placeholder release year (1900); keep original date"
                mode == Mode.PERSONAL && fallback && track.year in 1901 until personalFloor ->
                    "Release predates observed library chronology; keep original date"
                else -> "Unresolved; keep original date"
            }
            Proposal(track, candidate?.first, candidate?.second ?: unresolved)
        }.sortedWith(compareBy<Proposal> { it.date ?: Long.MAX_VALUE }.thenBy { it.track.key })
    }
}
