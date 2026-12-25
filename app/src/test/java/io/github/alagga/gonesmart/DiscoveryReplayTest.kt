package io.github.alagga.gonesmart

import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class DiscoveryReplayTest {
    @Test fun replayLocalMetadata() {
        val path = System.getenv("GS_DISCOVERY_FIXTURE") ?: return
        val entities = hashMapOf<Long, DiscoveryTags>()
        val rows = File(path).useLines { lines -> lines.map { line ->
            val json = JSONArray(line)
            val id = json.getLong(0)
            val tags = DiscoveryTags()
            val artists = json.getJSONArray(4)
            val genres = json.getJSONArray(5)
            repeat(artists.length()) { tags.addArtist(artists.getString(it)) }
            repeat(genres.length()) { tags.addGenre(genres.getString(it)) }
            json.optJSONArray(6)?.let { composers ->
                repeat(composers.length()) { tags.addComposer(composers.getString(it)) }
            }
            entities[id] = tags
            val track = TrackInfo(id, json.getString(1), tags.artists.joinToString(","), null, null)
            GmmpLibraryTrack(track, json.getInt(2), json.getInt(3), 0, 0, null, null, null)
        }.toList() }
        val session = QueueSessionSnapshot(1, false, "replay", null, emptyList(), emptyList(), emptyList(),
            emptyList(), emptyList(), emptyList(), emptyMap())
        val discovery = LocalDiscovery()
        val policy = RecommendationProviderPolicy.from(GoneSmartOptions())
        val candidates = rows.shuffled(kotlin.random.Random(42)).take(500)
        val counts = candidates.map { row ->
            val result = discovery.collect(null, rows, listOf(RecommendationSeed(row.track, SeedType.CURRENT, 0)),
                session, policy) { entities }.getValue(RecommendationProvider.LOCAL_METADATA)
            assertFalse(result.any { it.libraryTrack.track.id == row.track.id })
            assertTrue(result.all { it.score in 0.0..1.0 })
            assertEquals(result.size, result.distinctBy { it.libraryTrack.track.id }.size)
            result.count { !it.libraryTrack.track.artist.isNullOrBlank() && !it.libraryTrack.track.title.isNullOrBlank() }
        }
        check(counts.isNotEmpty())
        println("Local metadata: library=${rows.size}, sampled=${counts.size}, nonempty=${counts.count { it > 0 }}, " +
            "at least five=${counts.count { it >= 5 }}, median=${counts.sorted()[counts.size / 2]}")
    }
}
