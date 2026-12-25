package io.github.alagga.gonesmart

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.IOException

internal class ProviderFailure(val reason: String, val retrySeconds: Long = 0) : IOException(reason)

internal fun <T> monitored(id: RecommendationProvider, request: () -> T): T {
    if (!ProviderMonitor.available(id)) throw IOException("Provider cooling down")
    try {
        return request().also { ProviderMonitor.success(id) }
    } catch (e: Exception) {
        if (!Thread.currentThread().isInterrupted && e !is java.util.concurrent.CancellationException) {
            ProviderMonitor.fail(id, (e as? ProviderFailure)?.reason ?: e.javaClass.simpleName,
                (e as? ProviderFailure)?.retrySeconds ?: 0)
        }
        throw e
    }
}

internal data class ReccoTrack(val id: String, val title: String, val artists: List<String>)

internal class DiscoveryClient(private val permitted: (RecommendationProvider) -> Boolean = { true },
    private val request: (String) -> JSONObject = ::getDiscoveryJson) {
    private val cache = linkedMapOf<String, Pair<Long, JSONObject>>()

    private fun load(url: String): JSONObject {
        val now = System.currentTimeMillis()
        synchronized(cache) { cache[url]?.let { if (now - it.first in 0..1800000) return it.second } }
        val source = if (url.startsWith("https://api.reccobeats.com/")) RecommendationProvider.RECCOBEATS
            else RecommendationProvider.LISTENBRAINZ
        if (Thread.currentThread().isInterrupted || !permitted(source)) throw java.util.concurrent.CancellationException()
        val value = ProviderMonitor.timed(source) { request(url) }
        synchronized(cache) {
            cache[url] = now to value
            if (cache.size > 64) cache.remove(cache.keys.first())
        }
        return value
    }

    private fun tracks(url: String): List<ReccoTrack> {
        val rows = load(url).getJSONArray("content")
        return (0 until minOf(50, rows.length())).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            val artists = item.optJSONArray("artists") ?: return@mapNotNull null
            val names = (0 until minOf(8, artists.length())).mapNotNull { index ->
                artists.optJSONObject(index)?.optString("name")?.trim()?.takeIf { it.isNotBlank() }
            }
            ReccoTrack(item.optString("id"), item.optString("trackTitle").trim(), names)
                .takeIf { it.id.isNotBlank() && it.title.isNotBlank() && it.artists.isNotEmpty() }
        }
    }

    fun recommendations(metadata: NormalizedTrackMetadata): List<ReccoTrack> {
        val artist = metadata.artists.firstOrNull() ?: return emptyList()
        val title = metadata.rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: metadata.searchTitle
        fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
        fun key(value: String) = value.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        val api = "https://api.reccobeats.com/v1/track"
        // Use the short title for search, but retain the full version for validation.
        val query = metadata.baseTitle.ifBlank { title }
        val found = tracks("$api/search?searchText=${enc(query)}&artist=${enc(artist)}&size=50")
        val exact = found.firstOrNull { row ->
            val sameArtist = row.artists.any { key(it) == key(artist) }
            val sameVersion = key(row.title) == key(title) ||
                (metadata.versionLabel == null && !MetadataTextRules.hasRemixMarker(title) &&
                    metadata.featuredArtists.isNotEmpty() && key(row.title) == key(query) &&
                    metadata.featuredArtists.all { feature -> row.artists.any { key(it) == key(feature) } })
            sameArtist && sameVersion
        } ?: return emptyList()
        return tracks("$api/recommendation?size=30&seeds=${enc(exact.id)}")
            .filterNot { it.id == exact.id }.distinctBy { it.id }
    }

    // Radio returns MBIDs without titles. Expand only the artist evidence locally.
    fun radio(mbid: String, variety: RecommendationVariety): List<ListenBrainzSimilarArtist> {
        if (!Regex("[a-fA-F0-9-]{36}").matches(mbid)) return emptyList()
        val mode = when (variety) {
            RecommendationVariety.OFF -> "easy"
            RecommendationVariety.BALANCED -> "medium"
            RecommendationVariety.HIGH -> "hard"
        }
        val rows = load("https://api.listenbrainz.org/1/lb-radio/artist/$mbid?mode=$mode" +
            "&max_similar_artists=12&max_recordings_per_artist=2&pop_begin=0&pop_end=100")
        return rows.keys().asSequence().take(16).mapNotNull { id ->
            val name = rows.optJSONArray(id)?.optJSONObject(0)?.optString("similar_artist_name")
            if (name.isNullOrBlank() || id == mbid) null else ListenBrainzSimilarArtist(id, name, 0.75, mbid)
        }.toList()
    }
}

private fun getDiscoveryJson(url: String): JSONObject {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 2200
        connection.readTimeout = 3200
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "GoneSmart/0.5.1 (https://github.com/alagga/GoneSmart)")
        connection.setRequestProperty("Accept", "application/json")
        val code = connection.responseCode
        if (code !in 200..299) throw ProviderFailure("HTTP $code",
            connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 0)
        return connection.inputStream.bufferedReader().use { reader ->
            val body = StringBuilder()
            val buffer = CharArray(4096)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (body.length + count > 524288) throw IOException("Response too large")
                body.append(buffer, 0, count)
            }
            JSONObject(body.toString())
        }
    } finally {
        connection.disconnect()
    }
}
