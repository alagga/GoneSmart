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

    val size get() = edges.size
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
            if (next.queueEntryId !in session.individualAdditions ||
                session.originOf(previous) != QueueEntryOrigin.USER_QUEUE ||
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
            val score = minOf(0.94, 0.31 + count * 0.14) * if (forward) 1.0 else 0.8
            scores[other] = maxOf(scores[other] ?: 0.0, score)
        }
        return scores
    }
}

internal class DiscoveryTags {
    val artists = mutableSetOf<String>()
    val genres = mutableSetOf<String>()
    val composers = mutableSetOf<String>()
    fun addComposer(value: String) {
        val key = MetadataTextRules.key(value)
        if (composers.size < 6 && key.length >= 3 && !MetadataTextRules.missing(key) &&
            key !in setOf("various", "various artists", "traditional")) composers.add(key)
    }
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
    private val remixers = hashMapOf<Long, Set<String>>()
    private val credited = hashSetOf<String>()
    private fun producers(t: TrackInfo): Set<String> {
        val raw = MetadataTextRules.remixerCreditFromTitle(t.title.orEmpty()) {
            MetadataTextRules.key(it) in credited
        }?.name ?: return emptySet()
        val key = MetadataTextRules.key(raw)
        if (key in credited) return setOf(key)
        val parts = key.split(" & ", " x ", " and ", ", ").map { it.trim() }
        return if (parts.size in 2..4 && parts.all { it in credited }) parts.toSet() else setOf(key)
    }
    private fun composerKeys(t: TrackInfo) = entities[t.id]?.composers.orEmpty().map { "composer:$it" }
    private fun listeningScore(row: GmmpLibraryTrack, base: Double): Double {
        val plays = row.playCount.coerceAtLeast(0).toDouble()
        val skips = row.skipCount.coerceAtLeast(0).toDouble()
        val reliability = if (plays + skips < 3) 1.0 else 0.60 + 0.50 * (plays + 1) / (plays + skips + 2)
        val rating = row.ratingStars?.let { 1.0 + (it - 3.0) * 0.06 } ?: 1.0
        return (base * reliability * rating).coerceIn(0.0, 0.98)
    }
    private fun names(t: TrackInfo) = entities[t.id]?.artists?.takeIf { it.isNotEmpty() } ?: t.artist.orEmpty().split(';').map { it.trim().lowercase() }
        .filter { it.length >= 2 && it !in setOf("various artists", "unknown", "unknown artist") }
        .take(6).toSet()

    @Synchronized fun observe(context: Context?, session: QueueSessionSnapshot): Boolean {
        val prefs = context?.getSharedPreferences("gs_listening_v2", Context.MODE_PRIVATE)
        val model = graph ?: ListeningGraph(prefs?.getString("graph", null)).also { graph = it }
        val changed = model.learn(session)
        if (changed) prefs?.edit()?.putString("graph", model.save())?.apply()
        ProviderMonitor.relationships(model.size)
        if (context != null) {
            val reason = when {
                changed -> "learned"
                session.individualAdditions.isEmpty() -> "no-single-insertion"
                session.pastItems.isEmpty() -> "no-previous-row"
                else -> "pending-generated-or-already-seen"
            }
            android.util.Log.i("GoneSmart", "LOCAL LISTENING | session=${session.sessionId} | " +
                "individual=${session.individualAdditions.size} | links=${model.size} | result=$reason")
        }
        return changed
    }

    @Synchronized fun collect(context: Context?, library: List<GmmpLibraryTrack>, seeds: List<RecommendationSeed>,
        session: QueueSessionSnapshot?, policy: RecommendationProviderPolicy,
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
            remixers.clear()
            credited.clear()
            artists.clear()
            return emptyMap()
        }
        if (learn && session != null) observe(context, session)
        if (learn && session == null && graph == null) {
            graph = ListeningGraph(context?.getSharedPreferences("gs_listening_v2", Context.MODE_PRIVATE)?.getString("graph", null))
        }
        val model = graph ?: ListeningGraph()
        if (snapshot !== library || (tags && artists.isEmpty()) || (!tags && artists.isNotEmpty())) {
            remixers.clear()
            credited.clear()
            artists.clear()
            tracks.clear()
            entities = if (tags) loadTags() else emptyMap()
            if (tags) library.forEach { credited.addAll(names(it.track)) }
            for (row in library) {
                tracks[model.key(row.track)] = row
                if (!tags) continue
                val remixes = producers(row.track)
                if (remixes.isNotEmpty()) remixers[row.track.id] = remixes
                for (name in names(row.track) + remixes + composerKeys(row.track)) {
                    val group = artists.getOrPut(name) { mutableListOf() }
                    if (group.size < 256) group.add(row)
                }
            }
            snapshot = library
        }
        return buildMap {
            if (learn) put(listening, seeds.flatMap { seed ->
                model.related(seed.track).mapNotNull { (key, score) ->
                    tracks[key]?.let { LibraryAffinitySignal(seed, it, listeningScore(it, score)) }
                }.sortedByDescending { it.score }.take(40)
            })
            if (tags) put(metadata, seeds.flatMap { seed ->
                val t = seed.track
                val year = tracks[model.key(t)]?.year ?: 0
                val producer = remixers[t.id] ?: producers(t)
                val keys = if (producer.isNotEmpty()) producer else names(t) + composerKeys(t)
                if (producer.isEmpty() && MetadataTextRules.hasRemixMarker(t.title.orEmpty()) &&
                    t.title.orEmpty().contains("remix", true)) return@flatMap emptyList<LibraryAffinitySignal>()
                keys.flatMap { artists[it].orEmpty() }.distinctBy { it.track.id }.mapNotNull { row ->
                    if (row.track.id == t.id) return@mapNotNull null
                    val other = remixers[row.track.id].orEmpty()
                    val sharedArtist = names(row.track).any { it in keys }
                    val score = when {
                        producer.isNotEmpty() && other.any { it in producer } -> 0.89
                        other.isNotEmpty() && producer.isNotEmpty() -> return@mapNotNull null
                        producer.isNotEmpty() || other.any { it in keys } -> 0.72
                        other.isNotEmpty() -> 0.37
                        !sharedArtist -> 0.43
                        names(t).size > 1 && names(row.track).containsAll(names(t)) -> 0.75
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
