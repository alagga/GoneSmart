package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class MusicBrainzAuditDiagnosticsTest {
    @Test fun distinguishesServiceUnavailableFromRateLimitAndRedirect() {
        assertEquals("service-unavailable-or-throttled",MusicBrainzAuditDiagnostics.httpCategory(503))
        assertEquals("rate-limited",MusicBrainzAuditDiagnostics.httpCategory(429))
        assertEquals("redirect",MusicBrainzAuditDiagnostics.httpCategory(302))
        assertEquals("access-denied",MusicBrainzAuditDiagnostics.httpCategory(403))
        assertEquals("dns",MusicBrainzAuditDiagnostics.failureCategory(java.net.UnknownHostException("private.example")))
    }
    @Test fun boundedShortServerRetryHonorsLimits() {
        assertEquals(3000L,MusicBrainzAuditDiagnostics.shortRetryMs(503,"search",1000,0))
        assertEquals(8000L,MusicBrainzAuditDiagnostics.shortRetryMs(503,"global",1000,1))
        assertNull(MusicBrainzAuditDiagnostics.shortRetryMs(503,"global",1000,2))
        assertNull(MusicBrainzAuditDiagnostics.shortRetryMs(503,"ip",1000,0))
        assertNull(MusicBrainzAuditDiagnostics.shortRetryMs(503,"search",60000,0))
        assertEquals("other",MusicBrainzAuditDiagnostics.rateLimitZone("private header"))
    }
    @Test fun sanitizesHeaderValuesAndDistinguishesRequestStages() {
        val line=MusicBrainzAuditDiagnostics.httpLine(MusicBrainzAuditDiagnostics.Stage.SEARCH,503,412,
            "text/html; private-token=secret",60000)
        assertTrue(line.contains("stage=recording-search"))
        assertTrue(line.contains("status=503"))
        assertTrue(line.contains("content=html"))
        assertTrue(line.contains("retryAfterMs=60000"))
        assertFalse(line.contains("secret"))
        val detail=MusicBrainzAuditDiagnostics.httpLine(MusicBrainzAuditDiagnostics.Stage.DETAIL,200,125,
            "https://private.example/query",0)
        assertTrue(detail.contains("stage=recording-detail"))
        assertTrue(detail.contains("content=other"))
        assertFalse(detail.contains("private.example"))
    }
    @Test fun connectionDropAfter503UsesOnlyRemainingRetry() {
        val io=java.io.IOException()
        assertEquals(3000L,MusicBrainzAuditDiagnostics.shortRetryMs(503,"search",1000,0))
        assertEquals(8000L,MusicBrainzAuditDiagnostics.transportRetryMs(io,1))
        assertNull(MusicBrainzAuditDiagnostics.transportRetryMs(io,2))
        assertNull(MusicBrainzAuditDiagnostics.transportRetryMs(javax.net.ssl.SSLException("tls"),0))
        assertNull(MusicBrainzAuditDiagnostics.transportRetryMs(java.net.ProtocolException(),0))
        assertNull(MusicBrainzAuditDiagnostics.transportRetryMs(InterruptedException(),0))
        var gap=2200L
        repeat(10) { gap=MusicBrainzAuditDiagnostics.requestGap(gap,false) }
        assertEquals(9000L,gap)
        repeat(30) { gap=MusicBrainzAuditDiagnostics.requestGap(gap,true) }
        assertEquals(2200L,gap)
    }
}
