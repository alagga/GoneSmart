package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DetailedMatchHistoryTest {
    @Test
    fun segmentsRotateAndSurviveNewStoreInstance() {
        val dir = Files.createTempDirectory("gs-history").toFile()
        try {
            val store = BoundedMatchHistory(dir, 20, 2, 20)
            assertTrue(store.append("first-123456789"))
            assertTrue(store.append("second-12345678"))
            val reopened = BoundedMatchHistory(dir, 20, 2, 20)
            assertEquals(2, reopened.segments().size)
            assertTrue(reopened.append("third-123456789"))
            val files = reopened.segments()
            assertEquals(2, files.size)
            assertFalse(files.any { it.readText().contains("first") })
            assertTrue(files.last().readText().contains("third"))
            assertTrue(files.sumOf { it.length() } <= 40)
            assertFalse(reopened.append("x".repeat(21)))
            assertTrue(reopened.clear())
            assertTrue(reopened.segments().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun traceEscapesDelimitersAndMarksTruncation() {
        val trace = MatchHistoryTrace("batch-1", 256)
        trace.row("BATCH", "a\tb\nc\\d")
        repeat(40) { trace.row("CANDIDATE", "x".repeat(100)) }
        val payload = trace.finish()
        assertTrue(payload.contains("a\\tb\\nc\\\\d"))
        assertTrue(payload.contains("TRUNCATED\tbatch-1"))
        assertTrue(payload.toByteArray(Charsets.UTF_8).size <= 256)
    }

    @Test
    fun onlyAnEnabledReceiverWithMatchingCapabilityAcceptsHistory() {
        val token = java.util.UUID.randomUUID().toString()
        assertTrue(MatchHistoryTransportPolicy.accepts(true, token, token))
        assertFalse(MatchHistoryTransportPolicy.accepts(false, token, token))
        assertFalse(MatchHistoryTransportPolicy.accepts(true, null, token))
        assertFalse(MatchHistoryTransportPolicy.accepts(true, token, null))
        assertFalse(MatchHistoryTransportPolicy.accepts(true, token, "x".repeat(36)))
    }

    @Test
    fun disabledByDefault() {
        assertFalse(GoneSmartOptions().detailedMatchHistory)
    }
}
