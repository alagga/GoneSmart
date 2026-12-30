package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditLookupPolicyTest {
    private val t = TagAuditTrack("a", "Song.mp3", "Song (DubVision Remix) [Official Video]",
        "Artist; DubVision", "Album", "Unknown")

    @Test fun safeCleanupAndExplicitRemixerKeepTheExactVersion() {
        val evidence = TagAuditArtistEvidence(listOf(t))
        val query = TagAuditLookupPolicy.query(t, TagAuditImportPolicy.inspect(t, evidence), evidence)!!
        assertEquals("Artist", query.artist)
        assertEquals("Song (DubVision Remix)", query.title)
    }

    @Test fun uncertainIdentityDoesNotBecomeAQuery() {
        val evidence = TagAuditArtistEvidence(listOf(t))
        val finding = TagAuditFinding("Artist", t.artist, "Other", "uncertain", TagAuditConfidence.REVIEW)
        assertNull(TagAuditLookupPolicy.query(t, listOf(finding), evidence))
    }

    @Test fun noGuessedPrimaryArtist() {
        val x = t.copy(title = "Song", artist = "Second; First")
        val query = TagAuditLookupPolicy.query(x, emptyList(), TagAuditArtistEvidence(listOf(x)))!!
        assertEquals("Second; First", query.artist)
    }
}
