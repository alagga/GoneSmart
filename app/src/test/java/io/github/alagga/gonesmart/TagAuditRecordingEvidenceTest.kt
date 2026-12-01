package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditRecordingEvidenceTest {
    private val t = TagAuditTrack("a", "Song.mp3", "Song (VIP Mix)", "Artist", "Album", "Unknown", yearIndexed = true)

    @Test fun exactLocalCopiesSupplyReviewOnlyValues() {
        val peer = t.copy(key = "b", year = 2017, genre = "Future House")
        val f = TagAuditRecordingEvidence(listOf(t, peer)).enrich(t, TagAuditPolicy.inspect(t))
        assertEquals("2017", f.single { it.field == "Year" }.proposed)
        assertEquals("Future House", f.single { it.field == "Genre" }.proposed)
        assertTrue(f.all { it.confidence == TagAuditConfidence.REVIEW })
    }

    @Test fun conflictingCopiesAndOtherVersionsDoNotSupplyValues() {
        val peers = listOf(t.copy(key = "b", year = 2017, genre = "House"),
            t.copy(key = "c", year = 2018, genre = "Trance"),
            t.copy(key = "d", title = "Song (Original Mix)", year = 2015, genre = "House"))
        val f = TagAuditRecordingEvidence(listOf(t) + peers).enrich(t, TagAuditPolicy.inspect(t))
        assertTrue(f.all { it.proposed == null })
    }
}
