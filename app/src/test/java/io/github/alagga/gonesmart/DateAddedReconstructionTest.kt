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

    @Test fun onlyEarliestDenseBatchIsEligible() {
        val early = (1..30).map { t(it, start + it * 1000L) }
        val late = (31..80).map { t(it, epoch("2022-01-01")) }
        val batch = DateAddedReconstruction.initialBatch(early + late, now)!!
        assertEquals(early.map { it.key }, batch.tracks.map { it.key })
        assertNull(DateAddedReconstruction.initialBatch(listOf(t(0, epoch("2020-01-01"))) + early + late, now))
    }

    @Test fun dominantInitialCandidateExcludesEarlierPreservedAndLaterDates() {
        val older = (1..55).map { t(it, epoch("2007-08-23")) }
        val bulk = (100..6299).map { t(it, start + (it - 100) * 2000L) }
        val later = (7000..7399).map { t(it, epoch("2022-01-01")) }
        val found = DateAddedReconstruction.detect(older + bulk + later, now)!!
        assertTrue(found.dominantCandidate)
        assertEquals(55, found.earlierTracks)
        assertEquals(bulk.map { it.key }, found.batch.tracks.map { it.key })
    }

    @Test fun interruptedInitialScanCanSelectMultipleNearbyBatches() {
        val first = (1..2000).map { t(it, start + it * 1000L) }
        val continuation = (2001..2040).map { t(it, start + 4 * 60 * 60_000L + it * 100L) }
        val later = (2041..2140).map { t(it, start + 3 * 86_400_000L) }
        val detection = DateAddedReconstruction.detect(first + continuation + later, now)!!
        assertEquals(listOf(2000, 40), detection.candidates.map { it.tracks.size })
        val all = detection.candidates.map { it.start }.toSet()
        assertEquals(2040, DateAddedReconstruction.combine(detection, all)!!.tracks.size)
        assertEquals(40, DateAddedReconstruction.combine(detection, setOf(detection.candidates.last().start))!!.tracks.size)
        assertNull(DateAddedReconstruction.combine(detection, emptySet()))
        assertNull(DateAddedReconstruction.combine(detection, all + later.first().dateAdded!!))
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

    @Test fun cannotInventDatesAfterImportOrBeforeKnownRelease() {
        val rows = (1..30).map { t(it, year = 2023, modified = epoch("2010-01-01")) }
        val b = DateAddedReconstruction.initialBatch(rows, now)!!
        assertTrue(DateAddedReconstruction.propose(b, DateAddedReconstruction.Mode.PERSONAL, true, zone).all { it.date == null })
    }
}
