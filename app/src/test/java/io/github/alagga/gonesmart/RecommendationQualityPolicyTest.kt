package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class RecommendationQualityPolicyTest {
    private fun match(provider: RecommendationProvider, intrinsic: Double, weight: Double, verified: Boolean, confidence: Double = 1.0): LocalRecommendationMatch {
        val track = TrackInfo(1L, "Track", "Artist", null, "/music/track.mp3")
        val seed = RecommendationSeed(track.copy(id = 2L), SeedType.CURRENT, 0)
        val score = intrinsic * weight * confidence
        val recommendation = RecommendationCandidate("Artist", "Track", emptySet(),
            listOf(RecommendationContribution(provider, seed, intrinsic, 1.0, 1.0, score)), score)
        val libraryTrack = GmmpLibraryTrack(track, 0, 0, 0, 0, null, null, null)
        return LocalRecommendationMatch(recommendation, libraryTrack, confidence, confidence, confidence, confidence, score, verifiedLocalId = verified)
    }

    @Test
    fun verifiedLocalSeriesSurvivesLowProviderWeightWithoutChangingRank() {
        val m = match(RecommendationProvider.LOCAL_LIBRARY, 0.60, 0.55, true)
        assertEquals(0.33, m.finalScore, 0.0001)
        assertTrue(RecommendationQualityPolicy.accepts(m, 0.35, 0.90))
    }

    @Test
    fun weakLocalAndExternalEvidenceStillFail() {
        assertFalse(RecommendationQualityPolicy.accepts(match(RecommendationProvider.LOCAL_LIBRARY, 0.16, 0.55, true), 0.35, 0.90))
        assertFalse(RecommendationQualityPolicy.accepts(match(RecommendationProvider.LISTENBRAINZ, 0.60, 0.55, false), 0.35, 0.90))
        assertFalse(RecommendationQualityPolicy.accepts(match(RecommendationProvider.LOCAL_LIBRARY, 0.60, 0.55, false), 0.35, 0.90))
        assertFalse(RecommendationQualityPolicy.accepts(match(RecommendationProvider.LOCAL_LIBRARY, 0.60, 0.55, true, 0.8), 0.35, 0.90))
    }
}
