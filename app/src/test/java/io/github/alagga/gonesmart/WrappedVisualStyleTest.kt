package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedVisualStyleTest {
    @Test
    fun standardAndParodyGroupsHaveExpectedMembership() {
        val standard = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.STANDARD)
        val parody = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.PARODY)
        assertEquals(4, standard.size)
        assertEquals(3, parody.size)
        assertTrue(standard.all { it.tagline == null })
        assertEquals(
            listOf("Not Spotify", "Not Deezer", "Not Apple Music"),
            parody.map { it.label }
        )
    }

    @Test
    fun parodySlogansAreFixedAndNotRandomized() {
        assertEquals("No subscription needed", WrappedVisualStyle.NOT_SPOTIFY.tagline)
        assertEquals("No streaming, still winning", WrappedVisualStyle.NOT_DEEZER.tagline)
        assertEquals("Owned not rented", WrappedVisualStyle.NOT_APPLE_MUSIC.tagline)
        assertNull(WrappedVisualStyle.VIBRANT.tagline)
    }

    @Test
    fun oldPersistedDesignNamesRemainStable() {
        for (name in listOf("VIBRANT", "NEON", "SUNSET", "MIDNIGHT")) {
            assertEquals(name, WrappedVisualStyle.valueOf(name).name)
        }
    }
}
