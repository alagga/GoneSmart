package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationScoringTest {
    @Test
    fun corroborationRewardsIndependentProviders() {
        assertEquals(1.0, RecommendationScoring.corroborationMultiplier(1), 0.0001)
        assertTrue(
            RecommendationScoring.corroborationMultiplier(2) >
                RecommendationScoring.corroborationMultiplier(1)
        )
        assertTrue(
            RecommendationScoring.corroborationMultiplier(3) >
                RecommendationScoring.corroborationMultiplier(2)
        )
    }

    @Test
    fun balancedPreservesCuratedListsAndTapersGently() {
        for (size in 2..100) assertEquals(1.0, PlaylistAffinityScoring.playlistWeight(size), 0.0)
        assertEquals(0.845, PlaylistAffinityScoring.playlistWeight(308), 0.001)
        assertEquals(0.65, PlaylistAffinityScoring.playlistWeight(10000), 0.0001)
        assertEquals(0.125, PlaylistAffinityScoring.playlistWeight(400, PlaylistSizeWeighting.STRONG), 0.0001)
    }

    @Test
    fun focusedPlaylistWeighsMoreThanHugePlaylist() {
        assertTrue(
            PlaylistAffinityScoring.playlistWeight(25) >
                PlaylistAffinityScoring.playlistWeight(2500)
        )
    }

    @Test
    fun playlistSizeWeightingCanBeDisabledOrStrengthened() {
        assertEquals(
            1.0,
            PlaylistAffinityScoring.playlistWeight(2500, PlaylistSizeWeighting.OFF),
            0.0001
        )
        val balanced = PlaylistAffinityScoring.playlistWeight(
            2500,
            PlaylistSizeWeighting.BALANCED
        )
        val strong = PlaylistAffinityScoring.playlistWeight(
            2500,
            PlaylistSizeWeighting.STRONG
        )
        assertTrue(balanced < 1.0)
        assertTrue(strong < balanced)
    }

    @Test
    fun repeatedCoOccurrenceStrengthensAffinity() {
        val one = PlaylistAffinityScoring.score(listOf(25))
        val two = PlaylistAffinityScoring.score(listOf(25, 30))
        val huge = PlaylistAffinityScoring.score(listOf(2500))
        assertTrue(two > one)
        assertTrue(one > huge)
        assertTrue(two <= 0.95)
    }
}
