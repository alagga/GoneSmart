package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagGenreIndexTest {
    @Test fun preserveExistingSpellingAndRequestedOrder() {
        val requested="Hip Hop; Rap"
        val actual=TagGenreIndex.resolve(requested) { sql ->
            assertTrue(sql.contains("COLLATE NOCASE IN ('Hip Hop','Rap')"))
            listOf("RAP","Hip hop")
        }
        assertEquals("Hip hop; RAP",actual)
        assertEquals("Hip hop; New Style",TagGenreIndex.resolve("Hip Hop; New Style") { listOf("Hip hop") })
        assertEquals("Hip Hop / Rap",TagGenreIndex.resolve("Hip Hop / Rap") { emptyList() })
        assertEquals("Rock 'n' Roll",TagGenreIndex.resolve("Rock 'n' Roll") {
            assertTrue(it.contains("'Rock ''n'' Roll'"))
            emptyList()
        })
        assertEquals("",TagGenreIndex.resolve("") { error("No lookup for removal") })
    }

    @Test fun ambiguityStopsBeforeStaging() {
        assertTrue(runCatching { TagGenreIndex.resolve("Rap") { listOf("Rap","RAP") } }.isFailure)
        assertTrue(runCatching { TagGenreIndex.resolve("Rap; RAP") { emptyList() } }.isFailure)
        assertTrue(runCatching { TagGenreIndex.resolve("Rap; ") { emptyList() } }.isFailure)
    }

    @Test fun originalFileAndPeersAreBothRequiredAfterNativeUndo() {
        assertNull(TagGenreIndex.recoveryProblem(true,true))
        assertTrue(TagGenreIndex.recoveryProblem(true,false)!!.contains("album"))
        assertTrue(TagGenreIndex.recoveryProblem(false,true)!!.contains("MP3 verification failed"))
        assertNotNull(TagGenreIndex.recoveryProblem(false,false))
    }
}
