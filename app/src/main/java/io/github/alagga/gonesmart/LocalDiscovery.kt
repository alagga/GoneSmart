package io.github.alagga.gonesmart

import android.content.Context
import org.json.JSONObject
import kotlin.math.abs

/** Bounded co-occurrences, keyed by GMMP identity and path fingerprint to avoid ID reuse. */
internal class ListeningGraph(saved: String? = null) {
    private val edges = linkedMapOf<String, Int>()
    private val observed = linkedSetOf<Pair<Long, Long>>()

    init {
        runCatching {
            val root = JSONObject(saved ?: "{}")
            root.keys().asSequence().take(4096).forEach { edges[it] = root.optInt(it).coerceIn(1, 15) }
        }
    }

    fun save() = JSONObject(edges as Map<*, *>).toString()
    fun key(t: TrackInfo) = "${t.id}:${(t.path ?: t.title).hashCode()}"

    fun learn(session: QueueSessionSnapshot): Boolean {
        val current = session.currentItem ?: return false
        // Fills can be several plays apart. Only use adjacent, observed user rows,
        // never bridge a generated row or learn from upcoming queue predictions.
        var changed = false
        val window = session.pastItems.takeLast(12) + current
        for (i in 1 until window.size) {
            val previous = window[i - 1]
            val next = window[i]
            if (session.originOf(previous) != QueueEntryOrigin.USER_QUEUE ||
                session.originOf(next) != QueueEntryOrigin.USER_QUEUE ||
                previous.track.id == next.track.id ||
                !observed.add(session.sessionId to next.queueEntryId)) continue
            if (observed.size > 256) observed.remove(observed.first())
            val edge = key(previous.track) + "/" + key(next.track)
            edges[edge] = ((edges.remove(edge) ?: 0) + 1).coerceAtMost(15)
            if (edges.size > 4096) edges.remove(edges.keys.first())
            changed = true
        }
        return changed
    }

    fun related(track: TrackInfo): Map<String, Double> {
        val id = key(track)
        val scores = mutableMapOf<String, Double>()
        for ((edge, count) in edges) {
            if (!edge.startsWith("$id/") && !edge.endsWith("/$id")) continue
            val forward = edge.startsWith("$id/")
            val other = if (forward) edge.substringAfter('/') else edge.substringBefore('/')
            val score = minOf(0.94, 0.36 + count * 0.12) * if (forward) 1.0 else 0.8
            scores[other] = maxOf(scores[other] ?: 0.0, score)
        }
        return scores
    }
}

internal class DiscoveryTags {
    val artists = mutableSetOf<String>()
    val genres = mutableSetOf<String>()
    fun addArtist(value: String) {
        val key = value.trim().lowercase()
        if (artists.size < 6 && key.length >= 2 && key !in setOf("unknown", "unknown artist", "various artists")) artists.add(key)
    }
    fun addGenre(value: String) {
        val key = value.trim().lowercase()
        if (genres.size < 5 && key.length >= 3 && key !in setOf("unknown", "other", "electronic", "music")) genres.add(key)
    }
}

/** Build only on a new immutable library snapshot. No audio or tag I/O. */
internal class LocalDiscovery {
    private var snapshot: List<GmmpLibraryTrack>? = null
    private var graph: ListeningGraph? = null
    private var entities = emptyMap<Long, DiscoveryTags>()
    private val tracks = hashMapOf<String, GmmpLibraryTrack>()
    private val artists = hashMapOf<String, MutableList<GmmpLibraryTrack>>()
    private val remix = Regex("""(?i)[(\[]([^()\[\]]{1,90}?)\s+(?:remix|bootleg|rework|edit)[)\]]""")
    private fun remixer(t: TrackInfo) = remix.find(t.title.orEmpty())?.groupValues?.get(1)
        ?.trim()?.lowercase()?.takeUnless { it in setOf("radio", "club", "extended", "original", "single", "short") }
    private fun names(t: TrackInfo) = entities[t.id]?.artists?.takeIf { it.isNotEmpty() } ?: t.artist.orEmpty().split(';').map { it.trim().lowercase() }
        .filter { it.length >= 2 && it !in setOf("various artists", "unknown", "unknown artist") }
        .take(6).toSet()

    @Synchronized fun collect(context: Context?, library: List<GmmpLibraryTrack>, seeds: List<RecommendationSeed>,
        session: QueueSessionSnapshot, policy: RecommendationProviderPolicy,
        loadTags: () -> Map<Long, DiscoveryTags> = { emptyMap() }
    ): Map<RecommendationProvider, List<LibraryAffinitySignal>> {
        val metadata = RecommendationProvider.LOCAL_METADATA
        val listening = RecommendationProvider.LOCAL_LISTENING
        val learn = policy.isEnabled(listening)
        val tags = policy.isEnabled(metadata)
        if ((!learn && !tags) || library.size > 100000) {
            snapshot = null
            entities = emptyMap()
            tracks.clear()
            artists.clear()
            return emptyMap()
        }
        val prefs = if (learn) context?.getSharedPreferences("gs_listening_v1", Context.MODE_PRIVATE) else null
        val model = graph ?: ListeningGraph(prefs?.getString("graph", null)).also { if (learn) graph = it }
        if (learn && model.learn(session)) prefs?.edit()?.putString("graph", model.save())?.apply()
        if (snapshot !== library || (tags && artists.isEmpty()) || (!tags && artists.isNotEmpty())) {
            artists.clear()
            tracks.clear()
            entities = if (tags) loadTags() else emptyMap()
            for (row in library) {
                tracks[model.key(row.track)] = row
                if (tags) for (name in names(row.track) + listOfNotNull(remixer(row.track))) {
                    val group = artists.getOrPut(name) { mutableListOf() }
                    if (group.size < 256) group.add(row)
                }
            }
            snapshot = library
        }
        return buildMap {
            if (learn) put(listening, seeds.flatMap { seed ->
                model.related(seed.track).mapNotNull { (key, score) ->
                    tracks[key]?.let { LibraryAffinitySignal(seed, it, score) }
                }.sortedByDescending { it.score }.take(40)
            })
            if (tags) put(metadata, seeds.flatMap { seed ->
                val t = seed.track
                val year = tracks[model.key(t)]?.year ?: 0
                val producer = remixer(t)
                val keys = if (producer != null) setOf(producer) else names(t)
                keys.flatMap { artists[it].orEmpty() }.distinctBy { it.track.id }.mapNotNull { row ->
                    if (row.track.id == t.id) return@mapNotNull null
                    val other = remixer(row.track)
                    val score = when {
                        producer != null && producer == other -> 0.89
                        producer != null || other in keys -> 0.72
                        other != null -> 0.37
                        keys.size > 1 && names(row.track).containsAll(keys) -> 0.75
                        else -> 0.52
                    }
                    val bonus = if (year > 0 && row.year > 0 && abs(year - row.year) <= 3) 0.06 else 0.0
                    // Local genre may corroborate an artist relationship, never seed one.
                    val genres = entities[t.id]?.genres.orEmpty()
                    val shared = entities[row.track.id]?.genres?.any { it in genres } == true
                    LibraryAffinitySignal(seed, row, minOf(0.98, score + bonus + if (shared) 0.05 else 0.0))
                }.sortedByDescending { it.score }.take(40)
            })
        }
    }
}
