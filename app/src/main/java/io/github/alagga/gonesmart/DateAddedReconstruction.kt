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

    // Earliest contiguous import candidate only. Never search for later batches.
    // A sparse or tiny earliest cohort is not sufficient evidence.
    fun initialBatch(tracks: List<TagAuditTrack>, now: Long): Batch? {
        val ordered = tracks.filter { valid(it.dateAdded, now) }.sortedBy { it.dateAdded }
        val first = ordered.firstOrNull()?.dateAdded ?: return null
        var end = first
        val group = mutableListOf<TagAuditTrack>()
        for (track in ordered) {
            val date = track.dateAdded ?: continue
            if (date - first >= DAY || date - end > GAP) break
            group += track
            end = date
        }
        return if (group.size >= MIN_BATCH) Batch(first, end, group) else null
    }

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

    fun propose(batch: Batch, mode: Mode, fallback: Boolean, zone: ZoneId): List<Proposal> {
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
