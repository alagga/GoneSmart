package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class LocalLibraryAffinityIndexTest {
    private fun track(id: Long, path: String, artist: String = "Artist", albumArtist: String? = null) =
        GmmpLibraryTrack(TrackInfo(id, "Track $id", artist, albumArtist, path), 0, 0, 0, 0, null, null, null)

    @Test
    fun numberedFolderSeriesOutranksSiblingGenreDespiteDifferentAlbumTags() {
        val library = listOf(
            track(1, "/music/Compilations/Tomorrow vol. 33/Tomorrow Progressive vol. 33/a.mp3", "A"),
            track(2, "/music/Compilations/Tomorrow vol. 32/Tomorrow Progressive vol. 32/b.mp3", "B"),
            track(3, "/music/Compilations/Tomorrow vol. 33/Tomorrow House vol. 33/c.mp3", "C"),
            track(4, "/music/Other/Tomorrow vol. 32/Tomorrow Progressive vol. 32/d.mp3", "D")
        ) + (5L..30L).map { track(it, "/music/Other/$it/x.mp3") }
        val scores = LocalLibraryAffinityIndex(library, mapOf(1L to "Original A", 2L to "Original B"))
            .related(1, 80).associate { it.first.track.id to it.second }
        assertTrue((scores[2L] ?: 0.0) > (scores[3L] ?: 0.0))
        assertFalse(scores.containsKey(4L))
    }

    @Test
    fun albumSignalsWorkWithoutSharedFolderAndAreArtistScoped() {
        val library = listOf(
            track(1, "/a/a.mp3", "Queen"),
            track(2, "/b/b.mp3", "Queen"),
            track(3, "/c/c.mp3", "Bob Marley")
        )
        val scores = LocalLibraryAffinityIndex(library, mapOf(1L to "Greatest Hits", 2L to "Greatest Hits", 3L to "Greatest Hits"))
            .related(1, 80).associate { it.first.track.id to it.second }
        assertTrue(scores.containsKey(2L))
        assertFalse(scores.containsKey(3L))
    }

    @Test
    fun albumAndFolderEvidenceUseMaximumNotSum() {
        val library = listOf(track(1, "/music/album/a.mp3"), track(2, "/music/album/b.mp3"))
        val score = LocalLibraryAffinityIndex(library, mapOf(1L to "Album", 2L to "Album")).related(1, 80).single().second
        assertEquals(0.58, score, 0.0001)
    }

    @Test
    fun largeSeriesRetainsStrengthAndConflictingAlbumCannotOutrankIt() {
        val library = (1L..1600L).map {
            track(it, "/music/Collection vol. ${it % 2 + 1}/Progressive vol. ${it % 2 + 1}/$it.mp3", "Artist")
        } + track(1601, "/music/Collection vol. 2/House vol. 2/other.mp3", "Artist") +
            (1602L..5000L).map { track(it, "/music/other/$it/x.mp3") }
        val scores = LocalLibraryAffinityIndex(library, mapOf(1L to "Incorrect Tag", 1601L to "Incorrect Tag"))
            .related(1, 80)
        assertEquals(80, scores.size)
        assertTrue(scores.all { it.first.track.id != 1601L && it.second >= 0.60 })
    }

    @Test
    fun placeholderAlbumIsNotAGroupAndSingleVolumeDoesNotGetSeriesBoost() {
        val library = listOf(track(1, "/a/a.mp3"), track(2, "/b/b.mp3"))
        assertTrue(LocalLibraryAffinityIndex(library, mapOf(1L to "Unknown Album", 2L to "Unknown Album")).related(1, 80).isEmpty())
        val single = listOf(track(1, "/music/Series vol. 1/a.mp3"), track(2, "/music/Series vol. 1/b.mp3"))
        assertEquals(0.52, LocalLibraryAffinityIndex(single, emptyMap()).related(1, 80).single().second, 0.0001)
    }

    @Test
    fun explicitVolumesOnlyAndBoundedLargeGroups() {
        assertEquals("tomorrow progressive", LocalLibraryAffinityIndex.series("Tomorrow Progressive Vol. 33"))
        assertNull(LocalLibraryAffinityIndex.series("Blink 182"))
        assertNull(LocalLibraryAffinityIndex.series("Summer 2026"))
        val library = (1L..5000L).map { track(it, "/music/Big/$it.mp3") }
        assertTrue(LocalLibraryAffinityIndex(library, emptyMap()).related(1, 80).isEmpty())
        val focused = (1L..200L).map { track(it, "/music/series vol. 1/$it.mp3") } +
            (201L..1000L).map { track(it, "/music/other/$it/x.mp3") }
        val matches = LocalLibraryAffinityIndex(focused, emptyMap()).related(1, 500)
        assertTrue(matches.isNotEmpty())
        assertTrue(matches.size <= 80)
        assertFalse(matches.any { it.first.track.id == 1L })
    }
}
