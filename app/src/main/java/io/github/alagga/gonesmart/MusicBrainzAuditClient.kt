package io.github.alagga.gonesmart

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/** Only complete exact artist/title candidates, no fuzzy or base-title fallback. */
internal class MusicBrainzAuditClient(private val active:()->Boolean = { true }) {
    private var gap=2200L
    private fun ensureActive() {
        if(Thread.currentThread().isInterrupted || !active()) throw InterruptedException()
    }
    companion object {
        private val rateLock = Any()
        private var lastRequest = 0L
        private val uuid = Regex("^[0-9a-fA-F-]{36}$")
        private fun key(s: String) = MetadataTextRules.key(Normalizer.normalize(s,Normalizer.Form.NFC))
        private fun objects(a: JSONArray?) = if (a == null) emptyList() else
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        private fun names(obj: JSONObject): List<String> = objects(obj.optJSONArray("artist-credit"))
            .map { it.optString("name").ifBlank { it.optJSONObject("artist")?.optString("name").orEmpty() } }
            .filter(String::isNotBlank)
        private fun display(obj: JSONObject) = objects(obj.optJSONArray("artist-credit")).joinToString("") {
            it.optString("name").ifBlank { it.optJSONObject("artist")?.optString("name").orEmpty() } + it.optString("joinphrase")
        }
        private fun matches(obj: JSONObject,artist: String,title: String): Boolean {
            if (key(obj.optString("title")) != key(title)) return false
            val wanted = artist.split(';').map(::key).filter(String::isNotBlank).toSet()
            return key(display(obj)) == key(artist) || names(obj).map(::key).toSet() == wanted
        }
        private fun encode(s: String) = URLEncoder.encode(s,"UTF-8")
        private fun quoted(s: String) = "\"" + s.replace("\\","\\\\").replace("\"","\\\"") + "\""
    }
    private val loggedStages = mutableSetOf<MusicBrainzAuditDiagnostics.Stage>()
    class HttpError(val status: Int, val retryAfterMs: Long = 0L, val zone: String = "not-reported") : Exception("MusicBrainz HTTP "+status)
    fun failure(e: Exception): String = when(e) {
        is HttpError -> "MusicBrainz HTTP "+e.status
        is java.net.SocketTimeoutException -> "MusicBrainz request timed out"
        is java.net.UnknownHostException -> "MusicBrainz host could not be reached"
        is javax.net.ssl.SSLException -> "MusicBrainz secure connection failed"
        is java.net.ProtocolException -> "MusicBrainz returned an invalid response"
        is java.io.IOException -> "MusicBrainz network connection failed"
        is org.json.JSONException -> "MusicBrainz returned an unreadable response"
        else -> "MusicBrainz request failed ("+e.javaClass.simpleName+")"
    }
    private fun request(stage: MusicBrainzAuditDiagnostics.Stage, path: String): JSONObject {
        repeat(3) { attempt ->
            ensureActive()
            try {
                val json=requestOnce(stage,path)
                gap=MusicBrainzAuditDiagnostics.requestGap(gap,true)
                return json
            } catch (e: Exception) {
                val delay=if(e is HttpError)
                    MusicBrainzAuditDiagnostics.shortRetryMs(e.status,e.zone,e.retryAfterMs,attempt)
                    else MusicBrainzAuditDiagnostics.transportRetryMs(e,attempt)
                if(delay==null) throw e
                gap=MusicBrainzAuditDiagnostics.requestGap(gap,false)
                Log.i("GoneSmart","MB RETRY | stage="+stage.label+" | attempt="+(attempt+1)+" | waitMs="+delay+" | gapMs="+gap)
                Thread.sleep(delay)
            }
        }
        error("Unreachable retry state")
    }
    private fun requestOnce(stage: MusicBrainzAuditDiagnostics.Stage, path: String): JSONObject = synchronized(rateLock) {
        val delay = gap - (SystemClock.elapsedRealtime()-lastRequest)
        if (delay > 0) Thread.sleep(delay)
        ensureActive()
        lastRequest = SystemClock.elapsedRealtime()
        val started = SystemClock.elapsedRealtime()
        val conn = URL("https://musicbrainz.org/ws/2/"+path).openConnection() as HttpURLConnection
        var responseStatus = 0
        try {
            // A metadata query is consented for MusicBrainz only. Do not
            // silently follow unexpected redirects to another endpoint.
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent","GoneSmart/"+BuildConfig.VERSION_NAME+" (https://github.com/alagga/GoneSmart)")
            conn.setRequestProperty("Accept","application/json")
            val status = conn.responseCode
            responseStatus = status
            if (status !in 200..299) {
                conn.errorStream?.use { /* release any rejected response */ }
                val header = conn.getHeaderField("Retry-After")?.trim().orEmpty()
                val seconds = header.toLongOrNull()?.coerceIn(0L,86400L)
                val date = if (seconds == null) runCatching {
                    java.time.ZonedDateTime.parse(header,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli()
                }.getOrNull() else null
                val delayMs = seconds?.times(1000L) ?: date?.minus(System.currentTimeMillis())?.coerceIn(0L,86400000L) ?: 0L
                val zone = MusicBrainzAuditDiagnostics.rateLimitZone(conn.getHeaderField("X-RateLimit-Zone"))
                Log.w("GoneSmart",MusicBrainzAuditDiagnostics.httpLine(stage,status,
                    SystemClock.elapsedRealtime()-started,conn.contentType,delayMs,conn.getHeaderField("X-RateLimit-Zone")))
                throw HttpError(status,delayMs,zone)
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val out = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    if (out.length+n > 2_000_000) throw java.net.ProtocolException("response too large")
                    out.append(buf,0,n)
                }
                out.toString()
            }
            val json = JSONObject(text)
            if (loggedStages.add(stage)) Log.i("GoneSmart",MusicBrainzAuditDiagnostics.httpLine(stage,status,
                SystemClock.elapsedRealtime()-started,conn.contentType,0L))
            json
        } catch (e: Exception) {
            if (e !is HttpError) Log.w("GoneSmart","MB FAILURE | stage="+stage.label+
                " | type="+e.javaClass.simpleName+" | status="+responseStatus+" | category="+MusicBrainzAuditDiagnostics.failureCategory(e)+
                " | elapsedMs="+(SystemClock.elapsedRealtime()-started))
            throw e
        } finally { conn.disconnect() }
    }
    fun lookup(artist: String,title: String): MetadataOnlinePolicy.Result {
        val query = "recording:"+quoted(title)+" AND artist:"+quoted(artist.substringBefore(';').trim())
        val search = request(MusicBrainzAuditDiagnostics.Stage.SEARCH,"recording/?query="+encode(query)+"&limit=25&fmt=json")
        val rows = objects(search.optJSONArray("recordings"))
        val exact = rows.filter { matches(it,artist,title) }.distinctBy { it.optString("id") }
        if (search.optInt("count",rows.size) > rows.size)
            return MetadataOnlinePolicy.Result(null,"search truncated; identity not unique")
        val id = exact.singleOrNull()?.optString("id")?.takeIf { uuid.matches(it) }
            ?: return MetadataOnlinePolicy.Result(null,if (exact.size > 1) "ambiguous exact recordings" else "no exact recording")
        val detail = request(MusicBrainzAuditDiagnostics.Stage.DETAIL,"recording/"+id+"?inc=artist-credits+releases+artist-rels+work-rels+work-level-rels&fmt=json")
        if (detail.optString("id")!=id || !matches(detail,artist,title))
            return MetadataOnlinePolicy.Result(null,"provider identity mismatch")
        val relations = objects(detail.optJSONArray("relations"))
        fun artistsOf(rels: List<JSONObject>,type: String) = rels.filter { it.optString("type")==type }
            .mapNotNull { it.optJSONObject("artist")?.optString("name")?.takeIf(String::isNotBlank) }.distinctBy(::key)
        val works = relations.mapNotNull { it.optJSONObject("work") }.distinctBy { it.optString("id") }
        val composers = works.singleOrNull()?.let { artistsOf(objects(it.optJSONArray("relations")),"composer") }.orEmpty()
        val releases = objects(detail.optJSONArray("releases")).mapNotNull {
            val name = it.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val year = it.optString("date").take(4).toIntOrNull()?.takeIf { y -> y in 1901..java.time.Year.now().value }
            MetadataOnlinePolicy.Release(name,names(it).joinToString("; "),year)
        }
        val evidence = MetadataOnlinePolicy.Evidence(detail.optString("title"),names(detail),artistsOf(relations,"remixer"),
            composers,releases,releases.size < 25)
        return MetadataOnlinePolicy.Result(evidence,"matched")
    }
}
