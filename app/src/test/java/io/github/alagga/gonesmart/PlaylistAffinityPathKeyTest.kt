package io.github.alagga.gonesmart

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistAffinityPathKeyTest {
    @Test
    fun normalizesAbsolutePathsWithoutFilesystemResolution() {
        assertEquals(
            "/storage/bccf-3397/musik/tomorrow/track.mp3",
            PlaylistAffinityPathKey.fromAbsolutePath(
                "/storage/BCCF-3397/Musik/./Tomorrow/Vol 1/../Track.MP3"
            )
        )
    }

    @Test
    fun normalizesRelativePlaylistReferencesAgainstParentLexically() {
        val parent = File("/storage/emulated/0/gmmp/playlists/Festival")
        val candidate = File(parent, "../../Music/EDM/Track.mp3")

        assertEquals(
            "/storage/emulated/0/gmmp/music/edm/track.mp3",
            PlaylistAffinityPathKey.fromFile(candidate)
        )
    }

    @Test
    fun recoversOnlyUniqueCompleteRelativeSuffix() {
        val index = PlaylistRelativePathIndex(mapOf(
            "/storage/card/music/genre/series/track.mp3" to 1L,
            "/storage/card/music/other/series/track.mp3" to 2L,
            "/storage/card2/music/other/series/track.mp3" to 3L
        ))
        assertEquals(1L, index.resolve("../Genre/Series/Track.mp3"))
        assertNull(index.resolve("../Other/Series/Track.mp3"))
        assertNull(index.resolve("../Series/Track.mp3"))
        assertNull(index.resolve("/old/music/genre/series/track.mp3"))
        assertNull(index.resolve("../wrong/genre/series/track.mp3"))
    }

    @Test
    fun rejectsNonAbsolutePathKeys() {
        assertNull(
            PlaylistAffinityPathKey.fromAbsolutePath("Music/EDM/Track.mp3")
        )
    }
}
