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
    private val yearToken = Regex("""(?<!\d)(?:19\d{2}|20\d{2})(?!\d)""")

    data class Detection(val batch: Batch, val earlierTracks: Int, val totalTracks: Int,
                         val dominantCandidate: Boolean, val candidates: List<Batch> = listOf(batch))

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

    // Preserved historic dates may predate the first GMMP scan. A uniquely
    // dominant cohort is a candidate only; explicit confirmation required.
    fun detect(tracks: List<TagAuditTrack>, now: Long): Detection? {
        val all = batches(tracks, now)
        val first = all.firstOrNull() ?: return null
        val ranked = all.sortedByDescending { it.tracks.size }
        val largest = ranked.first()
        val runnerUp = ranked.getOrNull(1)?.tracks?.size ?: 0
        val dominant = largest.tracks.size >= 1000 &&
            largest.tracks.size * 5L >= tracks.size &&
            largest.tracks.size >= runnerUp * 5L
        val chosen = if (dominant) largest else first.takeIf { it.tracks.size >= MIN_BATCH } ?: return null
        // A first scan can pause and resume. Offer adjacent dense cohorts
        // only within a bounded initial import window, never later independent
        // imports. The user must confirm each group explicitly.
        val nearby = all.filter { candidate ->
            candidate.tracks.size >= MIN_BATCH &&
                maxOf(candidate.end, chosen.end) - minOf(candidate.start, chosen.start) < DAY
        }
        return Detection(chosen, all.filter { it.end < chosen.start && it !in nearby }.sumOf { it.tracks.size },
            tracks.size, chosen != first, nearby)
    }

    fun combine(detection: Detection, selectedStarts: Set<Long>): Batch? {
        val selected = detection.candidates.filter { it.start in selectedStarts }
        if (selected.isEmpty() || selected.size != selectedStarts.size) return null
        val start = selected.minOf { it.start }
        val end = selected.maxOf { it.end }
        if (end - start >= DAY) return null
        val tracks = selected.flatMap { it.tracks }.sortedBy { it.dateAdded }
        if (tracks.distinctBy { it.key }.size != tracks.size) return null
        return Batch(start, end, tracks)
    }

    fun initialBatch(tracks: List<TagAuditTrack>, now: Long): Batch? =
        detect(tracks, now)?.batch

    private fun valid(value: Long?, now: Long): Boolean =
        value != null && value >= 315532800000L && value <= now

    private fun yearStart(year: Int, zone: ZoneId): Long? =
        if (year in 1900..2100) LocalDate.of(year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli() else null

    private fun yearOf(date: Long, zone: ZoneId) = Instant.ofEpochMilli(date).atZone(zone).year
    private fun groupKey(track: TagAuditTrack): Pair<String, String>? {
        val album = track.album.trim().lowercase(Locale.ROOT)
        return if (MetadataTextRules.missing(album) || track.folder.isBlank()) null
            else album to track.folder.trim()
    }

    fun propose(batch: Batch, mode: Mode, fallback: Boolean, zone: ZoneId,
                library: List<TagAuditTrack> = batch.tracks): List<Proposal> {
        val upper = batch.start
        fun plausible(track: TagAuditTrack, date: Long?): Boolean =
            valid(date, upper - 1) && (track.year !in 1900..2100 || yearOf(date!!, zone) >= track.year)
        fun release(track: TagAuditTrack): Long? =
            yearStart(track.year, zone)?.takeIf { it < upper }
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
        return batch.tracks.map { track ->
            val candidate = when {
                mode == Mode.RELEASE -> release(track)?.let { it to "Release year (Jan 1 estimate; indexed, not verified)" }
                plausible(track, track.fileModified) -> track.fileModified!! to "File modification time (not proof of download)"
                else -> {
                    val cohort = groupKey(track)?.let { groupDates[it] }
                    val albumYear = yearToken.findAll(track.album).map { it.value.toInt() }.distinct().toList().singleOrNull()
                    val folderYear = yearToken.findAll(track.folder.substringAfterLast('/')).map { it.value.toInt() }.distinct().toList().singleOrNull()
                    val hintedYear = if (albumYear != null && folderYear != null && albumYear != folderYear) null
                        else albumYear ?: folderYear
                    val hint = hintedYear?.let { yearStart(it, zone) }
                    when {
                        plausible(track, cohort) -> cohort!! to "Album/folder cohort modification estimate"
                        plausible(track, preservedFolderDates[track.folder.trim()]) -> preservedFolderDates[track.folder.trim()]!! to "Preserved earlier dates in same folder (estimate)"
                        plausible(track, hint) -> hint!! to "Album/folder year (Jan 1 estimate; verify personal collection)"
                        fallback -> release(track)?.let { it to "Fallback release year (Jan 1 estimate; indexed, not verified)" }
                        else -> null
                    }
                }
            }
            Proposal(track, candidate?.first, candidate?.second ?: "Unresolved; keep original date")
        }.sortedWith(compareBy<Proposal> { it.date ?: Long.MAX_VALUE }.thenBy { it.track.key })
    }
}
