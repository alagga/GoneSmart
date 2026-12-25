package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class LocalRecommendationIdentityTest {
    private val seed = RecommendationSeed(TrackInfo(100L, "Seed", "Artist", null, null), SeedType.CURRENT, 0)

    private fun contribution(provider: RecommendationProvider, id: Long?, score: Double) =
        RawRecommendationContribution(provider, seed, "Artist", "Same title", null, score, 1.0, 1.0, localTrackId = id)

    @Test
    fun localEvidenceStaysWithTheVerifiedFileAndExternalEvidenceIsShared() {
        val result = RecommendationAggregator(TrackMetadataNormalizer()).aggregate(listOf(
            contribution(RecommendationProvider.LOCAL_PLAYLIST, 1L, 0.8),
            contribution(RecommendationProvider.LOCAL_PLAYLIST, 1L, 0.4),
            contribution(RecommendationProvider.LOCAL_LIBRARY, 2L, 0.6),
            contribution(RecommendationProvider.LISTENBRAINZ, null, 0.5)
        )).single()
        assertEquals(setOf(1L, 2L), result.localTrackContributions.keys)
        val first = result.localTrackContributions.getValue(1L)
        val second = result.localTrackContributions.getValue(2L)
        assertEquals(setOf(RecommendationProvider.LOCAL_PLAYLIST, RecommendationProvider.LISTENBRAINZ), first.map { it.provider }.toSet())
        assertEquals(setOf(RecommendationProvider.LOCAL_LIBRARY, RecommendationProvider.LISTENBRAINZ), second.map { it.provider }.toSet())
        assertEquals(1.3, first.sumOf { it.weightedScore }, 0.0001)
        assertEquals(1.1, second.sumOf { it.weightedScore }, 0.0001)
    }

    @Test
    fun externalOnlyRecommendationDoesNotAcquireALocalId() {
        val result = RecommendationAggregator(TrackMetadataNormalizer()).aggregate(
            listOf(contribution(RecommendationProvider.LASTFM, null, 0.7))
        ).single()
        assertTrue(result.localTrackContributions.isEmpty())
        assertEquals(0.7, result.totalScore, 0.0001)
    }
}
