package io.github.alagga.gonesmart

/** Fixed categories only: no raw response headers, paths, query strings or identities. */
internal object MusicBrainzAuditDiagnostics {
    enum class Stage(val label: String) { SEARCH("recording-search"), DETAIL("recording-detail") }

    fun httpCategory(status: Int) = when {
        status in 200..299 -> "success"
        status in 300..399 -> "redirect"
        status == 401 || status == 403 -> "access-denied"
        status == 429 -> "rate-limited"
        status == 503 -> "service-unavailable-or-throttled"
        status == 408 -> "request-timeout"
        status in 500..599 -> "server-error"
        status in 400..499 -> "client-error"
        else -> "unexpected-status"
    }

    fun contentCategory(value: String?) = when (value?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)) {
        null, "" -> "absent"
        "application/json", "application/problem+json" -> "json"
        "text/html", "application/xhtml+xml" -> "html"
        "application/xml", "text/xml" -> "xml"
        "text/plain" -> "plain-text"
        else -> "other"
    }

    fun failureCategory(e: Exception) = when(e) {
        is java.net.SocketTimeoutException -> "timeout"
        is java.net.UnknownHostException -> "dns"
        is javax.net.ssl.SSLException -> "tls"
        is java.io.IOException -> "io"
        else -> "parse-or-client"
    }

    fun rateLimitZone(value: String?) = when(value?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "search" -> "search"
        "global" -> "global"
        "ip", "source-ip" -> "ip"
        "user-agent", "useragent" -> "user-agent"
        null, "" -> "not-reported"
        else -> "other"
    }

    fun shortRetryMs(status: Int, zone: String, retryAfterMs: Long, attempt: Int): Long? {
        if (status != 503 || zone !in setOf("search","global","not-reported") ||
            retryAfterMs !in 0L..10_000L || attempt !in 0..1) return null
        return maxOf(retryAfterMs,if (attempt == 0) 3_000L else 8_000L)
    }

    // Transport failures can follow a 503 on the same connection. Bound the
    // combined retry budget and never retry certificate or invalid-body errors.
    fun transportRetryMs(e:Exception,attempt:Int):Long? {
        if(e !is java.io.IOException || e is javax.net.ssl.SSLException ||
            e is java.net.ProtocolException || e is java.net.UnknownHostException ||
            e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException) return null
        return when(attempt) { 0 -> 3000L; 1 -> 8000L; else -> null }
    }

    fun requestGap(previous:Long,success:Boolean):Long =
        if(success) (previous-250L).coerceAtLeast(2200L) else (previous+1500L).coerceAtMost(9000L)

    fun httpLine(stage: Stage, status: Int, elapsedMs: Long, contentType: String?, retryAfterMs: Long, zone: String? = null) =
        "MB HTTP | stage="+stage.label+" | status="+status+" | category="+httpCategory(status)+
            " | elapsedMs="+elapsedMs.coerceAtLeast(0)+" | content="+contentCategory(contentType)+
            " | retryAfterMs="+retryAfterMs.coerceAtLeast(0)+" | zone="+rateLimitZone(zone)
}
