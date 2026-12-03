package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class WrappedMusicAgeTest {
    private val now = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()
    private fun track(id: Int, year: Int, count: Int) =
        WrappedTrack(id.toLong(), "/$id.mp3", "Song $id", "Artist", "", "", 180000L, count, year)
    private fun snapshot(tracks: List<WrappedTrack>) = WrappedSnapshot(now, tracks, true)
    private fun summary(tracks: List<WrappedTrack>) =
        WrappedSnapshotPolicy.summarize(WrappedPeriod("all", "All time", null, snapshot(tracks), false))

    @Test fun dominantEraUsesPlaysRatherThanLibrarySize() {
        val old = (0..4).map { track(it, 2008 + it, 20) }
        val fresh = (5..14).map { track(it, 2022 + it % 5, 1) }
        val result = summary(old + fresh).musicAge!!
        assertEquals(2008, result.startYear)
        assertEquals(34, result.years)
        assertEquals(100, result.coveragePercent)
    }
    @Test fun missingFutureAndSparseYearsNeverInventAge() {
        assertNull(summary((0..4).map { track(it, 1900, 10) }).musicAge)
        assertNull(summary((0..4).map { track(it, 2099, 10) }).musicAge)
        assertNull(summary((0..3).map { track(it, 2020, 10) }).musicAge)
        assertNull(summary((0..4).map { track(it, 1980 + it * 10, 10) }).musicAge)
        val result = summary((0..4).map { track(it, 2022 + it, 10) } + track(5, 0, 50)).musicAge!!
        assertEquals(20, result.years)
        assertEquals(50, result.coveragePercent)
        assertEquals(1f, result.freshness, 0f)
    }
    @Test fun historicalRecapUsesDeltasAndItsOwnYear() {
        val old = (0..4).map { track(it, 2008 + it, 100) }
        val recent = (5..9).map { track(it, 2018 + it % 5, 0) }
        val result = WrappedSnapshotPolicy.summarize(WrappedPeriod("year:2022", "2022",
            snapshot(old + recent), snapshot(old + recent.map { it.copy(playCount = 10) }), false)).musicAge!!
        assertEquals(2018, result.startYear)
        assertEquals(20, result.years)
    }
    @Test fun missingAgeExplainsWhyItWasOmitted() {
        val missing = summary((0..4).map { track(it, 0, 10) })
        assertNull(missing.musicAge)
        assertTrue(missing.musicAgeStatus.contains("No valid release years"))
        val sparse = summary((0..4).map { track(it, 1980 + it * 10, 10) })
        assertNull(sparse.musicAge)
        assertTrue(sparse.musicAgeStatus.contains("No five-year era"))
        val valid = summary((0..4).map { track(it, 2022 + it, 10) })
        assertNotNull(valid.musicAge)
        assertTrue(valid.musicAgeStatus.contains("100%"))
    }
    @Test fun enrichmentPreservesCountersTimestampAndRejectsChangedTrack() {
        val original = snapshot((0..5).map { track(it, 0, 10) }).copy(releaseYearsCaptured = false)
        val updated = snapshot((0..5).map { track(it, 2010 + it % 5, 999) }
            .map { if (it.id == 5L) it.copy(title = "Different") else it }).copy(capturedAt = now + 100000L)
        val enriched = WrappedMusicAge.enrichSnapshot(original, updated)
        assertEquals(original.capturedAt, enriched.capturedAt)
        assertEquals(original.tracks.map { it.playCount }, enriched.tracks.map { it.playCount })
        assertEquals(0, enriched.tracks.last().releaseYear)
        assertTrue(enriched.releaseYearsCaptured)
        val result = WrappedSnapshotPolicy.summarize(
            WrappedPeriod("all", "All time", null, original, false), updated).musicAge!!
        assertEquals(2010, result.startYear)
        assertEquals(83, result.coveragePercent)
    }
}
