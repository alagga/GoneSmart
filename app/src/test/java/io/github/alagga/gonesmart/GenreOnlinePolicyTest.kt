package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class GenreOnlinePolicyTest {
    private fun t(genre: String) = TagAuditTrack("id","Song.mp3","Song","Artist","Album",genre)
    private fun tag(name: String,count: Int = 100) = LastFmGenreTag(name,count)
    @Test fun modesAreSeparateAndAllIncludesCleanGenres() {
        val m = GenreOnlinePolicy.Mode.MISSING
        val i = GenreOnlinePolicy.Mode.INVALID
        val a = GenreOnlinePolicy.Mode.ALL
        assertTrue(GenreOnlinePolicy.eligible(m,t("")))
        assertFalse(GenreOnlinePolicy.eligible(i,t("")))
        assertTrue(GenreOnlinePolicy.eligible(i,t("Speedy EDM")))
        assertTrue(GenreOnlinePolicy.eligible(i,t("Progessive House")))
        assertFalse(GenreOnlinePolicy.eligible(m,t("House")))
        assertFalse(GenreOnlinePolicy.eligible(i,t("House")))
        assertTrue(GenreOnlinePolicy.eligible(a,t("House")))
    }
    @Test fun largeDisagreementRequiresReviewAndNeverAutomaticReplacement() {
        val result = GenreOnlinePolicy.suggestion(t("Pop"),listOf(tag("Progressive House")))!!
        assertEquals("progressive house",result.proposed)
        assertEquals(TagAuditConfidence.REVIEW,result.confidence)
        assertTrue(result.reason.contains("differs"))
    }
    @Test fun agreementAndWeakTagsDoNotCreateNoiseAndStrongAdditionsPreserveLocal() {
        assertNull(GenreOnlinePolicy.suggestion(t("House; Progressive House"),listOf(tag("House"))))
        assertNull(GenreOnlinePolicy.suggestion(t("Progressive House"),listOf(tag("House"))))
        assertNull(GenreOnlinePolicy.suggestion(t("House"),listOf(tag("House"),tag("Techno",10))))
        val result = GenreOnlinePolicy.suggestion(t("House"),listOf(tag("House"),tag("Progressive House",80)))!!
        assertEquals("House; progressive house",result.proposed)
        assertEquals(TagAuditConfidence.REVIEW,result.confidence)
    }
    @Test fun queryCacheRetainsExactVersionAndSeparatesArtistTitle() {
        assertEquals(GenreOnlinePolicy.queryKey("Artist","Track"),GenreOnlinePolicy.queryKey(" artist ","TRACK"))
        assertNotEquals(GenreOnlinePolicy.queryKey("Artist","Track"),GenreOnlinePolicy.queryKey("Artist","Track (Remix)"))
        assertNotEquals(GenreOnlinePolicy.queryKey("ab","c"),GenreOnlinePolicy.queryKey("a","bc"))
    }
    @Test fun providerReplacementSupersedesPromotionalRemovalOnlyAsReview() {
        val result = GenreOnlinePolicy.suggestion(t("Speedy EDM"),listOf(tag("House")))!!
        assertEquals("house",result.proposed)
        assertFalse(result.remove)
        assertEquals(TagAuditConfidence.REVIEW,result.confidence)
    }
}
