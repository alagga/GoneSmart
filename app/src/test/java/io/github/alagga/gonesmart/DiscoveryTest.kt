package io.github.alagga.gonesmart

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    private val source = TrackInfo(1, "Levels", "Avicii", null, "/levels")
    private val target = TrackInfo(2, "Wake Me Up", "Avicii", null, "/wake")

    @Test fun smartRequiresConsentForNewNetworkProvider() {
        val smart = RecommendationProviderPolicy.from(GoneSmartOptions())
        assertFalse(smart.isEnabled(RecommendationProvider.RECCOBEATS))
        assertTrue(smart.isEnabled(RecommendationProvider.LOCAL_LISTENING))
        assertTrue(smart.isEnabled(RecommendationProvider.LOCAL_METADATA))
        val custom = RecommendationProviderPolicy.from(GoneSmartOptions(
            recommendationMode = RecommendationMode.CUSTOM, reccoBeatsProviderEnabled = true,
            reccoBeatsProviderWeight = 1.3))
        assertSame(custom, ProviderMonitor.adapt(custom))
        assertEquals(1.3, custom.weight(RecommendationProvider.RECCOBEATS), 0.001)
        RecommendationProvider.entries.forEach { assertEquals(it, RecommendationProviderRegistry.require(it).id) }
    }

    @Test fun lowYieldIsDistinctFromFailureAndRecovers() {
        val h = ProviderHealth()
        repeat(5) { h.sample(10, 0, 0, 0) }
        assertTrue(h.status(1).contains("No local"))
        assertTrue(h.factor() < 1)
        repeat(20) { h.sample(8, 3, 2, 1) }
        assertTrue(h.factor() > 1)
        h.fail("HTTP 429", 100, 300)
        assertEquals(300100L, h.until)
        h.fail("Last.fm Pro required (33)", 100)
        val restored = ProviderHealth(JSONObject(h.save().toString()))
        assertEquals(86400100L, restored.until)
        assertEquals(25, restored.fills)
        restored.success()
        assertEquals("Active", restored.status(200))
    }

    @Test fun searchRejectsWrongArtistOrVersionAndCachesResults() {
        val urls = mutableListOf<String>()
        val client = DiscoveryClient { url ->
            urls += url
            if (url.contains("/search")) JSONObject("""{"content":[
                {"id":"a","trackTitle":"Levels","artists":[{"name":"Other"}]},
                {"id":"b","trackTitle":"Levels (Remix)","artists":[{"name":"Avicii"}]},
                {"id":"c","trackTitle":"Levels","artists":[{"name":"Avicii"}]}]}""")
            else JSONObject("""{"content":[{"id":"d","trackTitle":"Wake Me Up","artists":[{"name":"Avicii"}]}]}""")
        }
        repeat(2) { assertEquals("d", client.recommendations(TrackMetadataNormalizer().normalize(source)).single().id) }
        assertEquals(2, urls.size)
        assertTrue(urls[0].contains("artist=Avicii"))
        assertTrue(urls[1].endsWith("seeds=c"))
    }

    @Test fun radioIsArtistEvidenceAndSkipsSeed() {
        val id = "cb67438a-7f50-4f2b-a6f1-2bb2729fd538"
        val client = DiscoveryClient { url ->
            assertTrue(url.contains("mode=hard") && url.contains("pop_begin=0"))
            JSONObject("""{"$id":[{"similar_artist_name":"Self"}],"other":[{"similar_artist_name":"Other"}]}""")
        }
        assertEquals("Other", client.radio(id, RecommendationVariety.HIGH).single().artistName)
    }

    private fun session(origin: QueueEntryOrigin): QueueSessionSnapshot {
        val past = QueueItemInfo(0, 0, 0, 1, source, QueueItemState.PAST)
        val now = QueueItemInfo(1, 1, 1, 2, target, QueueItemState.CURRENT)
        return QueueSessionSnapshot(1, false, "test", now, listOf(past), emptyList(), emptyList(),
            listOf(past, now), emptyList(), emptyList(), mapOf(1L to QueueEntryOrigin.USER_QUEUE, 2L to origin), setOf(2L))
    }

    @Test fun learningExcludesGeneratedAndRepeatedObservations() {
        val model = ListeningGraph()
        assertFalse(model.learn(session(QueueEntryOrigin.GONESMART)))
        assertFalse(model.learn(session(QueueEntryOrigin.NATIVE_AUTO_DJ)))
        assertTrue(model.learn(session(QueueEntryOrigin.USER_QUEUE)))
        assertFalse(model.learn(session(QueueEntryOrigin.USER_QUEUE)))
        assertTrue(ListeningGraph(model.save()).related(source).containsKey(model.key(target)))
        assertTrue(model.related(source.copy(path = "/new")).isEmpty())
    }

    @Test fun remixUsesProducerAndNotBaseArtist() {
        val seed = source.copy(title = "Levels (Example Remix)")
        val other = target.copy(id = 3, artist = "Someone", title = "Song (Example Remix)")
        val rows = listOf(seed, target, other).map { GmmpLibraryTrack(it, 2020, 8, 1, 0, null, null, null) }
        val signals = LocalDiscovery().collect(null, rows, listOf(RecommendationSeed(seed, SeedType.CURRENT, 0)),
            session(QueueEntryOrigin.GONESMART), RecommendationProviderPolicy.from(GoneSmartOptions()))
        assertEquals(3L, signals.getValue(RecommendationProvider.LOCAL_METADATA).single().libraryTrack.track.id)
    }

    @Test fun pastWindowLearnsNeitherAcrossGeneratedRowsNorTwice() {
        val s = session(QueueEntryOrigin.USER_QUEUE)
        val earlier = s.pastItems.single().copy(queueEntryId = 3, track = source.copy(id = 3))
        val window = s.copy(individualAdditions = setOf(1L, 2L), pastItems = listOf(earlier) + s.pastItems,
            originsByEntryId = s.originsByEntryId + (3L to QueueEntryOrigin.USER_QUEUE))
        val model = ListeningGraph()
        assertFalse(model.learn(window.copy(originsByEntryId = window.originsByEntryId +
            (1L to QueueEntryOrigin.GONESMART))))
        assertTrue(model.learn(window))
        assertEquals(2, model.related(source).size)
        assertFalse(model.learn(window))
    }

    @Test fun genreAloneCannotCreateCandidateAndCommaStaysInArtist() {
        val rows = listOf(source, target).map { GmmpLibraryTrack(it, 2020, 8, 1, 0, null, null, null) }
        val tags = mapOf(1L to DiscoveryTags().apply { addArtist("One, Two"); addGenre("House") },
            2L to DiscoveryTags().apply { addArtist("Two"); addGenre("House") })
        val result = LocalDiscovery().collect(null, rows, listOf(RecommendationSeed(source, SeedType.CURRENT, 0)),
            session(QueueEntryOrigin.GONESMART), RecommendationProviderPolicy.from(GoneSmartOptions())) { tags }
        assertTrue(result.getValue(RecommendationProvider.LOCAL_METADATA).isEmpty())
    }

    @Test fun noPassiveLearningEvenForIdenticalPlaylistRepeatedInAnotherSession() {
        val model = ListeningGraph()
        val playlist = session(QueueEntryOrigin.USER_QUEUE).copy(individualAdditions = emptySet())
        repeat(5) { assertFalse(model.learn(playlist.copy(sessionId = it.toLong()))) }
        assertTrue(model.related(source).isEmpty())
    }

    @Test fun networkDefaultsAndSelectiveConsentInBothModes() {
        for (mode in RecommendationMode.entries) {
            val options = GoneSmartOptions(recommendationMode = mode)
            val policy = RecommendationProviderPolicy.from(options)
            assertFalse(policy.enabledProviders.any { RecommendationProviderRegistry.require(it).networkRequired })
            val opted = RecommendationProviderPolicy.from(options.copy(listenBrainzProviderEnabled = true))
            assertTrue(opted.isEnabled(RecommendationProvider.LISTENBRAINZ))
            assertFalse(opted.isEnabled(RecommendationProvider.LASTFM))
            assertFalse(opted.isEnabled(RecommendationProvider.RECCOBEATS))
        }
    }

    @Test fun composerCreatesWeakRelationshipAndArtistWins() {
        val rows = listOf(source, target.copy(artist = "Other"), target.copy(id = 3)).map {
            GmmpLibraryTrack(it, 2020, 8, 1, 0, null, null, null)
        }
        val tags = rows.associate { it.track.id to DiscoveryTags().apply { addComposer("A Composer") } }
        val result = LocalDiscovery().collect(null, rows, listOf(RecommendationSeed(source, SeedType.CURRENT, 0)),
            session(QueueEntryOrigin.GONESMART), RecommendationProviderPolicy.from(GoneSmartOptions())) { tags }
        assertEquals(listOf(3L, 2L), result.getValue(RecommendationProvider.LOCAL_METADATA).map { it.libraryTrack.track.id })
    }
}
