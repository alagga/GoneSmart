package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class MetadataOnlinePolicyTest {
    private val track = TagAuditTrack("id","Song.mp3","Song (Mix)","Artist","Album","House",yearIndexed=true)
    private val evidence = MetadataOnlinePolicy.Evidence("Song (Mix)",listOf("Artist"),listOf("Remixer"),
        listOf("Composer"),listOf(MetadataOnlinePolicy.Release("Album","Album Artist",2017)),true)
    @Test fun exactEvidenceIsReviewOnlyAndIncludesRemixerInArtist() {
        val findings = MetadataOnlinePolicy.suggestions(track,emptyList(),evidence).associateBy { it.field }
        assertEquals("Artist; Remixer",findings["Artist"]?.proposed)
        assertEquals("Remixer",findings["Remixer"]?.proposed)
        assertEquals("Composer",findings["Composer"]?.proposed)
        assertEquals("2017",findings["Year"]?.proposed)
        assertEquals("Album Artist",findings["Album artist"]?.proposed)
        assertTrue(findings.values.all { it.confidence==TagAuditConfidence.REVIEW })
        assertNull(findings["Title"])
        assertNull(findings["Album"])
    }
    @Test fun competingReleasesDoNotInventAlbumOrYear() {
        val e = evidence.copy(releases=evidence.releases+MetadataOnlinePolicy.Release("Other album","Another artist",2020))
        val f = MetadataOnlinePolicy.suggestions(track.copy(album=""),emptyList(),e)
        assertFalse(f.any { it.field in setOf("Album","Album artist","Year") })
        val conflicting = evidence.copy(releases=evidence.releases+MetadataOnlinePolicy.Release("Album","Album Artist",2019))
        assertFalse(MetadataOnlinePolicy.suggestions(track,emptyList(),conflicting).any { it.field=="Year" })
    }
    @Test fun safeLocalCleanupIsComparisonBaselineAndExistingCreditsArePreserved() {
        val local = listOf(TagAuditFinding("Artist","Artist, Guest","Artist; Guest","local",TagAuditConfidence.CLEAR_TEXT))
        val f = MetadataOnlinePolicy.suggestions(track.copy(artist="Artist, Guest"),local,evidence)
        assertEquals("Artist; Guest; Remixer",f.single { it.field=="Artist" }.proposed)
        assertFalse(MetadataOnlinePolicy.suggestions(track,emptyList(),evidence.copy(releases=emptyList())).any { it.field=="Year" })
    }
}
