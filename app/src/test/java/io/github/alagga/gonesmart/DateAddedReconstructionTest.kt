package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class DateAddedReconstructionTest {
    private val zone = ZoneId.of("UTC")
    private fun epoch(s: String) = Instant.parse(s + "T00:00:00Z").toEpochMilli()
    private val start = epoch("2021-05-12")
    private val now = epoch("2026-11-29")
    private fun t(i: Int, added: Long = start, year: Int = 2014, album: String = "", modified: Long? = null) =
        TagAuditTrack("$i", "Song.mp3", "Song", "Artist", album, "", year = year,
            dateAdded = added, folder = "/Music/$album", fileModified = modified)

    @Test fun dateNamedFoldersContributeOnlyPlausibleYearEstimate() {
        val tracks = listOf(
            t(1, year = 0).copy(folder = "/Music/Neffex/08.05.17"),
            t(2, year = 2017).copy(folder = "/Music/Neffex/08.05.17"),
            t(3, year = 2018).copy(folder = "/Music/Neffex/08.05.17"),
            t(4, year = 0).copy(folder = "/Music/Neffex/31.02.17"),
            t(5, year = 0).copy(folder = "/Music/Neffex/31.02.17"),
            t(6, year = 0).copy(folder = "/Music/Neffex/2016-01-03"))
        val batch = DateAddedReconstruction.Batch(start, start, tracks)
        val result = DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.PERSONAL, false, zone)
        assertEquals(2, result.count { it.date == epoch("2017-01-01") && it.source.contains("Dated folder") })
        assertTrue(result.filter { it.track.key.toInt() >= 3 }.all { it.date == null })
    }

    @Test fun onlyEarliestDenseBatchIsEligible() {
        val early = (1..30).map { t(it, start + it * 1000L) }
        val late = (31..80).map { t(it, epoch("2022-01-01")) }
        val batch = DateAddedReconstruction.initialBatch(early + late, now)!!
        assertEquals(early.map { it.key }, batch.tracks.map { it.key })
        assertEquals(early.map { it.key }, DateAddedReconstruction.initialBatch(listOf(t(0, epoch("2020-01-01"))) + early + late, now)!!.tracks.map { it.key })
    }

    @Test fun earliestDenseCandidateWinsEvenWhenLaterBatchIsMuchLarger() {
        val older = (1..100).map { t(it, epoch("2007-08-23") + it * 45_000L) }
        val bulk = (101..6300).map { t(it, start + (it - 101) * 2000L) }
        val later = (7000..7399).map { t(it, epoch("2022-01-01")) }
        val found = DateAddedReconstruction.detect(older + bulk + later, now)!!
        assertEquals(older.map { it.key }, found.batch.tracks.map { it.key })
        assertEquals(bulk.map { it.key }, found.largestCandidate.tracks.map { it.key })
        assertEquals(listOf(100, 6200, 400), found.candidates.map { it.tracks.size })
        assertEquals(0, found.earlierTracks)
    }

    @Test fun thresholdScalesWithLibraryAndKeepsEarliestQualifyingBatch() {
        assertEquals(30, DateAddedReconstruction.minimumTracks(500))
        assertEquals(189, DateAddedReconstruction.minimumTracks(18848))
        assertEquals(500, DateAddedReconstruction.minimumTracks(100000))
        val small = (1..50).map { t(it, epoch("2007-08-23")) }
        val early = (51..411).map { t(it, epoch("2011-02-16")) }
        val large = (412..6582).map { t(it, start) }
        val detection = DateAddedReconstruction.detect(small + early + large, now)!!
        assertEquals(early.map { it.key }, detection.batch.tracks.map { it.key })
        assertEquals(large.size, detection.largestCandidate.tracks.size)
    }

    @Test fun isolatedAndSlowEarlierAdditionsDoNotBecomeMassImport() {
        val sparse = (1..30).map { t(it, epoch("2010-01-01") + it * 600_000L) }
        val bulk = (100..149).map { t(it, start + it * 1000L) }
        val found = DateAddedReconstruction.detect(sparse + bulk, now)!!
        assertEquals(30, found.earlierTracks)
        assertEquals(bulk.map { it.key }, found.batch.tracks.map { it.key })
        assertNull(DateAddedReconstruction.detect(sparse, now))
    }

    @Test fun interruptedInitialScanCanSelectMultipleNearbyBatches() {
        val first = (1..2000).map { t(it, start + it * 1000L) }
        val continuation = (2001..2040).map { t(it, start + 4 * 60 * 60_000L + it * 100L) }
        val later = (2041..2140).map { t(it, start + 3 * 86_400_000L) }
        val detection = DateAddedReconstruction.detect(first + continuation + later, now)!!
        assertEquals(listOf(2000, 40, 100), detection.candidates.map { it.tracks.size })
        val firstTwo = detection.candidates.take(2).map { it.start }.toSet()
        assertEquals(2040, DateAddedReconstruction.select(detection, firstTwo).sumOf { it.tracks.size })
        assertEquals(40, DateAddedReconstruction.select(detection, setOf(detection.candidates[1].start)).sumOf { it.tracks.size })
        assertTrue(DateAddedReconstruction.select(detection, emptySet()).isEmpty())
        assertTrue(DateAddedReconstruction.select(detection, firstTwo + (start - 1)).isEmpty())
    }

    @Test fun selectedGroupsKeepSeparateCutoffsAndCannotSupplySuspectAnchors() {
        val early = (1..30).map { t(it, start, album = "Collection") }
        val later = (31..60).map { t(it, epoch("2024-01-01"), year = 2022, album = "Collection") }
        val detection = DateAddedReconstruction.detect(early + later, now)!!
        val selected = DateAddedReconstruction.select(detection, detection.candidates.map { it.start }.toSet())
        val result = DateAddedReconstruction.proposeSelected(selected, DateAddedReconstruction.Mode.RELEASE, true, zone, early + later)
        assertEquals(60, result.size)
        assertTrue(result.filter { it.track.key.toInt() > 30 }.all { it.date == epoch("2022-01-01") })
        val personal = DateAddedReconstruction.proposeSelected(selected, DateAddedReconstruction.Mode.PERSONAL, false, zone, early + later)
        assertTrue(personal.all { it.date == null })
    }

    @Test fun folderEvidenceWorksWithoutSharedAlbumTag() {
        val rows = (1..30).map { t(it, album = "Original album $it").copy(folder = "/Music/Collection") }
        val before = (31..32).map { t(it, epoch("2018-07-23"), album = "Different album").copy(folder = "/Music/Collection") }
        val b = DateAddedReconstruction.initialBatch(rows, now)!!
        val suggestions = DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.PERSONAL, true, zone, rows + before)
        assertTrue(suggestions.all { it.date == epoch("2018-07-23") && it.source.contains("same folder") })
    }

    @Test fun personalEvidenceWinsAndFallbackIsOptional() {
        val rows = (1..30).map { t(it, album = "Tomorrow 2018", modified = if (it <= 2) epoch("2018-07-23") else null) }
        val b = DateAddedReconstruction.initialBatch(rows, now)!!
        val personal = DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.PERSONAL, true, zone)
        assertTrue(personal.all { it.date == epoch("2018-07-23") })
        val release = DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.RELEASE, true, zone)
        assertTrue(release.all { it.date == epoch("2014-01-01") })
        val unknown = b.copy(tracks = listOf(t(1)))
        assertNull(DateAddedReconstruction.propose(unknown, DateAddedReconstruction.Mode.PERSONAL, false, zone).single().date)
        assertEquals(epoch("2014-01-01"), DateAddedReconstruction.propose(unknown, DateAddedReconstruction.Mode.PERSONAL, true, zone).single().date!!)
    }

    @Test fun promotionalAlbumCannotGroupUnrelatedFileDates() {
        val rows = (1..30).map { t(it, album = "Speedy EDM", modified = if (it <= 2) epoch("2018-07-23") else null) }
        val b = DateAddedReconstruction.initialBatch(rows, now)!!
        val result = DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.PERSONAL, false, zone)
        assertEquals(2, result.count { it.date != null })
    }

    @Test fun commercialAlbumYearIsNotPersonalAcquisitionEvidence() {
        val rows = (1..30).map { t(it, album = "Album 2018").copy(folder = "/Music/Artist/Album") }
        val batch = DateAddedReconstruction.initialBatch(rows, now)!!
        assertTrue(DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.PERSONAL, false, zone).all { it.date == null })
    }

    @Test fun personalVolumeUsesRepeatedReleaseYearRatherThanOldSingleTrackYear() {
        val rows = (1..45).map { i ->
            val volume = (i - 1) / 15 + 1
            t(i, year = if (i % 5 == 0) 2001 else 2017, album = "Original album")
                .copy(folder = "/Music/Collection/Collection vol. " + volume + "/Progressive")
        }
        val batch = DateAddedReconstruction.initialBatch(rows, now)!!
        val result = DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.PERSONAL, false, zone)
        assertTrue(result.all { it.date == epoch("2017-01-01") && it.source.contains("Personal volume") })
    }

    @Test fun unsupportedMiddleVolumeUsesOnlyAgreeingNearbyAnchors() {
        val rows = (1..45).map { i ->
            val volume = (i - 1) / 15 + 1
            t(i, year = if (volume == 2) 0 else 2017, album = "Original")
                .copy(folder = "/Music/Collection/Collection vol. " + volume + "/Progressive")
        }
        val batch = DateAddedReconstruction.initialBatch(rows, now)!!
        assertTrue(DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.PERSONAL, false, zone)
            .all { it.date == epoch("2017-01-01") })
    }

    @Test fun placeholderAndPreLibraryReleaseDatesAreNotPersonalDates() {
        val rows = listOf(t(1, year = 1900), t(2, year = 1972), t(3, year = 2014))
        val anchor = t(4, added = epoch("2007-08-23"))
        val batch = DateAddedReconstruction.Batch(start, start, rows)
        val personal = DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.PERSONAL, true, zone, listOf(anchor))
        assertNull(personal.single { it.track.key == "1" }.date)
        assertNull(personal.single { it.track.key == "2" }.date)
        assertEquals(epoch("2014-01-01"), personal.single { it.track.key == "3" }.date)
        val release = DateAddedReconstruction.propose(batch, DateAddedReconstruction.Mode.RELEASE, true, zone)
        assertNull(release.single { it.track.key == "1" }.date)
        assertEquals(epoch("1972-01-01"), release.single { it.track.key == "2" }.date)
    }

    @Test fun cannotInventDatesAfterImportOrBeforeKnownRelease() {
        val rows = (1..30).map { t(it, year = 2023, modified = epoch("2010-01-01")) }
        val b = DateAddedReconstruction.initialBatch(rows, now)!!
        assertTrue(DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.PERSONAL, true, zone).all { it.date == null })
    }
}
