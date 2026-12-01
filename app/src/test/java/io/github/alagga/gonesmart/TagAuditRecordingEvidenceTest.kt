package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditRecordingEvidenceTest {
    private val t = TagAuditTrack("a", "Song.mp3", "Song (VIP Mix)", "Artist", "Album", "Unknown", yearIndexed = true)

    @Test fun oneExactTitleArtistAlbumCandidateIsReviewOnly() {
        val missing = t.copy(album = "Speedy EDM")
        val peer = t.copy(key = "peer", album = "Actual album")
        val result = TagAuditRecordingEvidence(listOf(missing, peer)).enrich(missing, TagAuditPolicy.inspect(missing))
        val finding = result.single { it.field == "Album" }
        assertEquals("Actual album", finding.proposed)
        assertFalse(finding.remove)
        assertEquals(TagAuditConfidence.REVIEW, finding.confidence)
        val absent = missing.copy(album = "")
        val found = TagAuditRecordingEvidence(listOf(absent, peer)).enrich(absent, TagAuditPolicy.inspect(absent))
        assertEquals("Actual album", found.single { it.field == "Album" }.proposed)
        val conflict = peer.copy(key = "other", album = "Other edition")
        val unresolved = TagAuditRecordingEvidence(listOf(missing, peer, conflict))
            .enrich(missing, TagAuditPolicy.inspect(missing)).single { it.field == "Album" }
        assertFalse(unresolved.remove)
        assertNull(unresolved.proposed)
    }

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
