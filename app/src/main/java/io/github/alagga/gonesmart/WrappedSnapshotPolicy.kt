package io.github.alagga.gonesmart

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Snapshot-based listening recap. These are GMMP library play counters, NOT
 * individual scrobbles. No calendar period is inferred from a missing boundary.
 */
internal data class WrappedTrack(
    val id: Long,
    val path: String,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val durationMs: Long,
    val playCount: Int,
    val releaseYear: Int = 0
)

internal data class WrappedSnapshot(
    val capturedAt: Long,
    val tracks: List<WrappedTrack>,
    val releaseYearsCaptured: Boolean = false,
    val releaseYearCaptureVersion: Int = 0
)

internal data class WrappedPeriod(
    val key: String,
    val label: String,
    val start: WrappedSnapshot?,
    val end: WrappedSnapshot,
    val calendarExact: Boolean,
    /** Late baseline(s) omit more than the accepted early-month approximation. */
    val incomplete: Boolean = false
)

internal data class WrappedSong(val title: String, val artist: String, val count: Long)
internal data class WrappedRank(val name: String, val count: Long)
internal data class WrappedSummary(
    val plays: Long,
    val estimatedMinutes: Long,
    val songs: List<WrappedSong>,
    val artists: List<WrappedRank>,
    val albums: List<WrappedRank>,
    val genres: List<WrappedRank>,
    val excludedUnmatchedTracks: Int,
    val musicAge: WrappedMusicAge? = null,
    val musicAgeStatus: String = "Not enough release-year data."
)

internal object WrappedSnapshotPolicy {
    /**
     * Calendar choices only. Snapshot-to-snapshot comparisons remain available
     * internally for statistics and tests, but are not user-facing periods.
     */
    fun selectablePeriods(periods: List<WrappedPeriod>): List<WrappedPeriod> =
        periods.filter { it.key == "all" ||
            it.key.startsWith("month:") || it.key.startsWith("year:") }

    /** Recap must have a selected period before any spinner callback arrives. */
    fun initialPeriod(available: List<WrappedPeriod>): WrappedPeriod? =
        available.firstOrNull { it.key == "all" } ?: available.firstOrNull()

    /**
     * Actual observation window of a severely incomplete calendar recap.
     * Snapshot counters are not individual dated play events. This range
     * only describes when the two cumulative counter reads occurred.
     */
    fun incompleteSnapshotWindow(
        period: WrappedPeriod,
        zone: ZoneId = ZoneId.systemDefault()
    ): Pair<LocalDate, LocalDate>? {
        if (!period.incomplete || period.start == null) return null
        val first = Instant.ofEpochMilli(period.start.capturedAt).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(period.end.capturedAt).atZone(zone).toLocalDate()
        return first to last
    }

    /** Separate late boundaries; a delayed ending is not implied by a late start. */
    fun incompleteWarningMessage(
        period: WrappedPeriod,
        periodName: String,
        zone: ZoneId = ZoneId.systemDefault()
    ): String? {
        val (from, to) = incompleteSnapshotWindow(period, zone) ?: return null
        val start = period.start ?: return null
        val lateStart = !nearMonthBoundary(start.capturedAt, zone)
        val lateEnd = !nearMonthBoundary(period.end.capturedAt, zone)
        val dateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

        return buildString {
            append("$periodName is incomplete.")
            append("\n\n")
            append("Snapshot dates: ${from.format(dateFormat)} – ${to.format(dateFormat)}.")
            if (lateStart) {
                append("\n\n")
                append("The first snapshot was taken late, so plays from the beginning " +
                    "of this period are missing.")
            }
            if (lateEnd) {
                append("\n\n")
                append("The ending snapshot was taken late, so plays after this period " +
                    "may also be included.")
            }
        }
    }

    fun monthKey(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        YearMonth.from(Instant.ofEpochMilli(epochMs).atZone(zone)).toString()

    // Users rarely open GMMP at midnight. A first-week snapshot is a
    // reasonable, explicitly approximate monthly boundary. A late snapshot
    // near the end of the month is never treated as its beginning.
    private const val APPROXIMATE_START_WINDOW_DAYS = 7L

    fun nearMonthBoundary(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val observed = Instant.ofEpochMilli(epochMs).atZone(zone)
        val boundary = observed.toLocalDate().withDayOfMonth(1).atStartOfDay(zone)
        return !observed.isBefore(boundary) &&
            ChronoUnit.MINUTES.between(boundary, observed) <
                APPROXIMATE_START_WINDOW_DAYS * 24L * 60L
    }

    private fun exactMonthBoundary(epochMs: Long, zone: ZoneId): Boolean {
        val observed = Instant.ofEpochMilli(epochMs).atZone(zone)
        val boundary = observed.toLocalDate().withDayOfMonth(1).atStartOfDay(zone)
        return !observed.isBefore(boundary) &&
            ChronoUnit.MINUTES.between(boundary, observed) <= 60L
    }

    fun periods(
        monthStarts: List<WrappedSnapshot>,
        latest: WrappedSnapshot,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<WrappedPeriod> {
        val sorted = monthStarts
            .filter { it.tracks.isNotEmpty() && it.capturedAt <= latest.capturedAt }
            .distinctBy { monthKey(it.capturedAt, zone) }
            .sortedBy { it.capturedAt }
        val result = mutableListOf(
            WrappedPeriod("all", "All time", null, latest, false)
        )
        sorted.zipWithNext().forEach { (start, end) ->
            val from = Instant.ofEpochMilli(start.capturedAt).atZone(zone).toLocalDate()
            val until = Instant.ofEpochMilli(end.capturedAt).atZone(zone).toLocalDate()
            result += WrappedPeriod(
                "span:${start.capturedAt}:${end.capturedAt}",
                "${from} – ${until} (snapshot interval)",
                start, end, false
            )
        }
        val mapped = sorted.associateBy { YearMonth.from(Instant.ofEpochMilli(it.capturedAt).atZone(zone)) }
        mapped.forEach { (month, start) ->
            val end = mapped[month.plusMonths(1)]
            if (end != null) {
                val approximate = nearMonthBoundary(start.capturedAt, zone) &&
                    nearMonthBoundary(end.capturedAt, zone)
                val exact = exactMonthBoundary(start.capturedAt, zone) &&
                    exactMonthBoundary(end.capturedAt, zone)
                result += WrappedPeriod(
                    "month:$month",
                    if (approximate) month.toString() else "$month · partial",
                    start, end, exact, incomplete = !approximate
                )
            }
            if (month.monthValue == 1) {
                val nextYear = mapped[month.plusYears(1)]
                if (nextYear != null) {
                    val approximate = nearMonthBoundary(start.capturedAt, zone) &&
                        nearMonthBoundary(nextYear.capturedAt, zone)
                    val exact = exactMonthBoundary(start.capturedAt, zone) &&
                        exactMonthBoundary(nextYear.capturedAt, zone)
                    result += WrappedPeriod(
                        "year:${month.year}",
                        if (approximate) "${month.year}" else "${month.year} · partial",
                        start, nextYear, exact, incomplete = !approximate
                    )
                }
            }
        }
        return result
    }

    fun summarize(period: WrappedPeriod, metadata: WrappedSnapshot? = null): WrappedSummary {
        val initial = period.start?.tracks.orEmpty()
        val startByPath = initial.filter { it.path.isNotBlank() }
            .groupBy { it.path }
            .filterValues { it.size == 1 }
            .mapValues { it.value.single().playCount }
        val endPaths = period.end.tracks.filter { it.path.isNotBlank() }
            .groupingBy { it.path }.eachCount()
        var excluded = 0
        val counted = period.end.tracks.mapNotNull { track ->
            val delta = if (period.start == null) {
                track.playCount.toLong().coerceAtLeast(0L)
            } else {
                val previous = startByPath[track.path]
                if (track.path.isBlank() || endPaths[track.path] != 1 ||
                    previous == null || track.playCount < previous
                ) {
                    excluded++
                    return@mapNotNull null
                }
                (track.playCount - previous).toLong()
            }
            if (delta == 0L) null else track to delta
        }

        fun rankings(names: (WrappedTrack) -> List<String>): List<WrappedRank> =
            counted.flatMap { (track, count) ->
                names(track).map { name -> name.trim() to count }
                    .filter { it.first.isNotEmpty() }
            }.groupBy { it.first }
                .map { (name, counts) -> WrappedRank(name, counts.sumOf { it.second }) }
                .sortedWith(compareByDescending<WrappedRank> { it.count }.thenBy { it.name })
                .take(10)

        val songs = counted
            .groupBy { (track, _) -> (track.artist.ifBlank { "Unknown artist" } to track.title.ifBlank { "Untitled" }) }
            .map { (key, entries) ->
                WrappedSong(key.second, key.first, entries.sumOf { it.second })
            }
            .sortedWith(compareByDescending<WrappedSong> { it.count }.thenBy { it.title })
            .take(10)

        val age = WrappedMusicAge.assess(counted, period, metadata)
        return WrappedSummary(
            plays = counted.sumOf { it.second },
            estimatedMinutes = counted.sumOf { (track, count) ->
                if (track.durationMs in 1_000L..10_800_000L) {
                    // This is total track-length exposure, NOT measured listening time.
                    track.durationMs * count
                } else 0L
            } / 60_000L,
            songs = songs,
            artists = rankings { listOf(it.artist.ifBlank { "Unknown artist" }) },
            albums = rankings { listOf(it.album) },
            genres = rankings { it.genre.split(",") },
            excludedUnmatchedTracks = excluded,
            musicAge = age.age,
            musicAgeStatus = age.status
        )
    }
}
