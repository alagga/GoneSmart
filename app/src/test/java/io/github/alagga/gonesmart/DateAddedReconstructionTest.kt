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
