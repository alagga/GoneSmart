package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedVisualStyleTest {
    @Test
    fun standardAndParodyGroupsHaveExpectedMembership() {
        val standard = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.STANDARD)
        val parody = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.PARODY)
        assertEquals(4, standard.size)
        assertEquals(3, parody.size)
        assertTrue(standard.all { it.category == WrappedVisualStyle.Category.STANDARD })
        assertEquals(
            listOf("Not Spotify", "Not Deezer", "Not Apple Music"),
            parody.map { it.label }
        )
    }

    @Test
    fun parodySlogansFormOneSharedPoolIndependentOfDesign() {
        assertEquals(
            listOf(
                "No subscription needed",
                "No streaming, still winning",
                "Owned not rented"
            ),
            WrappedVisualStyle.parodyTaglines
        )
        WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.PARODY).forEach {
            assertEquals(WrappedVisualStyle.Category.PARODY, it.category)
        }
        assertEquals("No subscription needed", WrappedVisualStyle.chooseTagline(0))
        assertEquals("No streaming, still winning", WrappedVisualStyle.chooseTagline(1))
        assertEquals("Owned not rented", WrappedVisualStyle.chooseTagline(2))
    }

    @Test
    fun oldPersistedDesignNamesRemainStable() {
        for (name in listOf("VIBRANT", "NEON", "SUNSET", "MIDNIGHT")) {
            assertEquals(name, WrappedVisualStyle.valueOf(name).name)
        }
    }
}
