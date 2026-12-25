package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class WrappedSnapshotPolicyTest {
    private val zone = ZoneOffset.UTC

    private fun at(value: String): Long = Instant.parse(value).toEpochMilli()
    private fun song(path: String, count: Int, title: String = "Track") =
        WrappedTrack(1, path, title, "Artist", "Album", "Dance", 180_000L, count)

    @Test
    fun allTimeUsesAbsoluteCounterNotFakeHistory() {
        val latest = WrappedSnapshot(at("2026-11-29T18:00:00Z"), listOf(song("/a.mp3", 80)))
        val all = WrappedSnapshotPolicy.periods(emptyList(), latest, zone).single()
        val result = WrappedSnapshotPolicy.summarize(all)
        assertEquals(80L, result.plays)
        assertEquals(240L, result.estimatedMinutes)
        assertEquals(80L, result.songs.single().count)
    }

    @Test
    fun singleAllTimePeriodIsSelectedWithoutSpinnerEvents() {
        val latest = WrappedSnapshot(at("2026-11-29T19:31:11Z"),
            listOf(song("/a.mp3", 5)))
        val available = WrappedSnapshotPolicy.periods(emptyList(), latest, zone)
        val selected = WrappedSnapshotPolicy.initialPeriod(available)
        assertEquals("all", selected?.key)
        assertEquals(5L, WrappedSnapshotPolicy.summarize(selected!!).plays)
    }

    @Test
    fun defaultPeriodPrefersAllTimeEvenWhenOrderChanges() {
        val latest = WrappedSnapshot(at("2026-12-01T00:30:00Z"),
            listOf(song("/a.mp3", 5)))
        val earlier = WrappedSnapshot(at("2026-11-01T00:30:00Z"),
            listOf(song("/a.mp3", 1)))
        val periods = WrappedSnapshotPolicy.periods(listOf(earlier, latest), latest, zone)
        assertEquals("all", WrappedSnapshotPolicy.initialPeriod(periods.reversed())?.key)
    }

    @Test
    fun onlyBoundaryPairsEnableAnExactMonth() {
        val first = WrappedSnapshot(at("2026-11-01T00:15:00Z"), listOf(song("/a.mp3", 25)))
        val second = WrappedSnapshot(at("2026-12-01T00:30:00Z"), listOf(song("/a.mp3", 32)))
        val periods = WrappedSnapshotPolicy.periods(listOf(first, second), second, zone)
        val month = periods.single { it.key == "month:2026-11" }
        assertTrue(month.calendarExact)
        assertEquals(7L, WrappedSnapshotPolicy.summarize(month).plays)
        assertTrue(periods.any { it.key.startsWith("span:") })
    }

    @Test
    fun firstWeekObservationsUnlockApproximateCalendarMonth() {
        val first = WrappedSnapshot(at("2026-11-03T09:00:00Z"), listOf(song("/a.mp3", 25)))
        val second = WrappedSnapshot(at("2026-12-05T18:00:00Z"), listOf(song("/a.mp3", 32)))
        val periods = WrappedSnapshotPolicy.periods(listOf(first, second), second, zone)
        val month = periods.single { it.key == "month:2026-11" }
        assertFalse(month.calendarExact)
        assertFalse(month.incomplete)
        assertEquals("November 2026", WrappedStoryRenderer.displayPeriod(month))
        assertEquals(7L, WrappedSnapshotPolicy.summarize(month).plays)
    }

    @Test
    fun lateMonthStartAllowsClearlyMarkedPartialRecap() {
        val first = WrappedSnapshot(at("2026-11-29T18:00:00Z"), listOf(song("/a.mp3", 25)))
        val second = WrappedSnapshot(at("2026-12-03T00:00:00Z"), listOf(song("/a.mp3", 32)))
        val periods = WrappedSnapshotPolicy.periods(listOf(first, second), second, zone)
        val month = periods.single { it.key == "month:2026-11" }
        assertTrue(month.label.contains("partial"))
        assertFalse(month.calendarExact)
        assertEquals(7L, WrappedSnapshotPolicy.summarize(month).plays)
        assertTrue(month.incomplete)
        assertEquals("November 2026 (incomplete)", WrappedStoryRenderer.displayPeriod(month))
        assertEquals(3, periods.size) // all-time, dated interval and partial month
        val visible = WrappedSnapshotPolicy.selectablePeriods(periods)
        assertEquals(listOf("all", "month:2026-11"), visible.map { it.key })
        assertFalse(visible.any { it.key.startsWith("span:") })
    }

    @Test
    fun incompleteWarningUsesActualLocalSnapshotDates() {
        val first = WrappedSnapshot(at("2026-11-29T18:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val second = WrappedSnapshot(at("2026-11-30T23:30:00Z"),
            listOf(song("/a.mp3", 8)))
        val berlin = ZoneId.of("Europe/Berlin")
        val november = WrappedSnapshotPolicy.periods(
            listOf(first, second), second, berlin
        ).single { it.key == "month:2026-11" }
        assertTrue(november.incomplete)
        val window = WrappedSnapshotPolicy.incompleteSnapshotWindow(november, berlin)
        assertEquals("2026-11-29", window?.first.toString())
        assertEquals("2026-12-01", window?.second.toString())
    }

    @Test
    fun completeAndApproximatePeriodsNeverTriggerIncompleteWarning() {
        val exactStart = WrappedSnapshot(at("2026-11-01T00:15:00Z"),
            listOf(song("/a.mp3", 5)))
        val exactEnd = WrappedSnapshot(at("2026-12-01T00:30:00Z"),
            listOf(song("/a.mp3", 8)))
        val all = WrappedSnapshotPolicy.periods(
            listOf(exactStart, exactEnd), exactEnd, zone
        )
        assertEquals(null, WrappedSnapshotPolicy.incompleteSnapshotWindow(
            all.single { it.key == "all" }, zone
        ))
        assertEquals(null, WrappedSnapshotPolicy.incompleteSnapshotWindow(
            all.single { it.key == "month:2026-11" }, zone
        ))
        val nearStart = WrappedSnapshot(at("2026-11-03T09:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val nearEnd = WrappedSnapshot(at("2026-12-05T18:00:00Z"),
            listOf(song("/a.mp3", 8)))
        val approximate = WrappedSnapshotPolicy.periods(
            listOf(nearStart, nearEnd), nearEnd, zone
        ).single { it.key == "month:2026-11" }
        assertFalse(approximate.incomplete)
        assertEquals(null, WrappedSnapshotPolicy.incompleteSnapshotWindow(approximate, zone))
    }

    @Test
    fun incompleteDialogHasRealParagraphsAndStartOnlyExplanation() {
        val from = WrappedSnapshot(at("2026-11-29T18:00:00Z"),
            listOf(song("/a.mp3", 3)))
        val to = WrappedSnapshot(at("2026-12-01T10:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val period = WrappedSnapshotPolicy.periods(
            listOf(from, to), to, zone
        ).single { it.key == "month:2026-11" }
        val message = WrappedSnapshotPolicy.incompleteWarningMessage(
            period, "November 2026", zone
        )!!
        assertTrue(message.startsWith("November 2026 is incomplete.\n\n"))
        assertTrue(message.contains("Snapshot dates: 29 Nov 2026 – 1 Dec 2026."))
        assertTrue(message.contains("The first snapshot was taken late"))
        assertFalse(message.contains("The ending snapshot was taken late"))
        assertFalse(message.contains("\\n")) // No literal backslash-n in the UI.
    }

    @Test
    fun lateEndingOnlyWarningDoesNotClaimTheBeginningWasMissing() {
        val from = WrappedSnapshot(at("2026-11-01T00:15:00Z"),
            listOf(song("/a.mp3", 3)))
        val to = WrappedSnapshot(at("2026-12-12T10:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val period = WrappedSnapshotPolicy.periods(
            listOf(from, to), to, zone
        ).single { it.key == "month:2026-11" }
        val message = WrappedSnapshotPolicy.incompleteWarningMessage(
            period, "November 2026", zone
        )!!
        assertFalse(message.contains("The first snapshot was taken late"))
        assertTrue(message.contains("The ending snapshot was taken late"))
        assertTrue(message.contains("may also be included"))
    }

    @Test
    fun bothLateBoundariesAreExplainedSeparately() {
        val from = WrappedSnapshot(at("2026-11-29T18:00:00Z"),
            listOf(song("/a.mp3", 3)))
        val to = WrappedSnapshot(at("2026-12-12T10:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val period = WrappedSnapshotPolicy.periods(
            listOf(from, to), to, zone
        ).single { it.key == "month:2026-11" }
        val message = WrappedSnapshotPolicy.incompleteWarningMessage(
            period, "November 2026", zone
        )!!
        assertTrue(message.contains("The first snapshot was taken late"))
        assertTrue(message.contains("The ending snapshot was taken late"))
    }

    @Test
    fun completeAndApproximatePeriodsNeverGetWarningText() {
        val from = WrappedSnapshot(at("2026-11-03T09:00:00Z"),
            listOf(song("/a.mp3", 3)))
        val to = WrappedSnapshot(at("2026-12-05T18:00:00Z"),
            listOf(song("/a.mp3", 5)))
        val periods = WrappedSnapshotPolicy.periods(listOf(from, to), to, zone)
        assertEquals(null, WrappedSnapshotPolicy.incompleteWarningMessage(
            periods.single { it.key == "month:2026-11" }, "November 2026", zone
        ))
        assertEquals(null, WrappedSnapshotPolicy.incompleteWarningMessage(
            periods.single { it.key == "all" }, "All time", zone
        ))
    }

    @Test
    fun incompleteYearAndAllTimeUseDistinctLabels() {
        val first = WrappedSnapshot(at("2026-01-29T10:00:00Z"),
            listOf(song("/a.mp3", 3)))
        val second = WrappedSnapshot(at("2027-01-02T10:00:00Z"),
            listOf(song("/a.mp3", 13)))
        val periods = WrappedSnapshotPolicy.periods(listOf(first, second), second, zone)
        val incomplete = periods.single { it.key == "year:2026" }
        assertTrue(incomplete.incomplete)
        assertEquals("2026 (incomplete)", WrappedStoryRenderer.displayPeriod(incomplete))
        val displayed = WrappedSnapshotPolicy.selectablePeriods(periods)
        assertTrue(displayed.all { it.key == "all" ||
            it.key.startsWith("month:") || it.key.startsWith("year:") })
        assertEquals("All time", WrappedStoryRenderer.displayPeriod(
            displayed.single { it.key == "all" }
        ))
    }

    @Test
    fun newlyAddedResetAndAmbiguousPathsAreExcludedFromPeriod() {
        val start = WrappedSnapshot(at("2026-11-01T00:00:00Z"), listOf(
            song("/good.mp3", 10), song("/reset.mp3", 20), song("/amb.mp3", 1),
            song("/amb.mp3", 9)
        ))
        val end = WrappedSnapshot(at("2026-12-01T00:00:00Z"), listOf(
            song("/good.mp3", 13), song("/reset.mp3", 2), song("/new.mp3", 70),
            song("/amb.mp3", 10)
        ))
        val period = WrappedPeriod("sample", "Sample", start, end, false)
        val result = WrappedSnapshotPolicy.summarize(period)
        assertEquals(3L, result.plays)
        assertEquals(3, result.excludedUnmatchedTracks)
    }

    @Test
    fun yearRequiresBothTrueNewYearBoundaries() {
        val start = WrappedSnapshot(at("2026-01-01T00:10:00Z"), listOf(song("/a", 1)))
        val end = WrappedSnapshot(at("2027-01-01T00:20:00Z"), listOf(song("/a", 120)))
        val periods = WrappedSnapshotPolicy.periods(listOf(start, end), end, zone)
        assertEquals(119L, WrappedSnapshotPolicy.summarize(
            periods.single { it.key == "year:2026" }
        ).plays)
    }
}
