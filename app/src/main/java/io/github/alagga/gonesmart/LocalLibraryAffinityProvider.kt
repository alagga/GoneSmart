package io.github.alagga.gonesmart

import android.util.Log
import java.net.URI
import java.util.Locale
import kotlin.math.sqrt

internal data class LibraryAffinitySignal(
    val seed: RecommendationSeed,
    val libraryTrack: GmmpLibraryTrack,
    val score: Double
)

/**
 * One snapshot, no filesystem access, no smart-playlist evaluation. Album
 * titles are read only when the source is used, through the same verified
 * database bridge/schema as GmmpLibraryReader. The native library projection
 * currently discards album titles; this narrow projection avoids remapping
 * obfuscated row fields. Failure degrades to folder-only for that snapshot.
 */
internal class LocalLibraryAffinityProvider : RecommendationProviderSource {
    override val descriptor =
        RecommendationProviderRegistry.require(RecommendationProvider.LOCAL_LIBRARY)

    private var cached: LocalLibraryAffinityIndex? = null

    @Synchronized
    fun clear() { cached = null }

    @Synchronized
    fun collect(
        autoDjInstance: Any,
        seeds: List<RecommendationSeed>,
        library: List<GmmpLibraryTrack>,
        maxResultsPerSeed: Int
    ): List<LibraryAffinitySignal> {
        if (seeds.isEmpty() || library.isEmpty()) return emptyList()
        if (library.size > LocalLibraryAffinityIndex.MAX_TRACKS) {
            clear()
            return emptyList()
        }
        val start = System.nanoTime()
        val previous = cached
        val hit = previous?.library === library
        val index = if (hit) previous!! else {
            val albums = runCatching {
                GmmpReadOnlySql.query(
                    autoDjInstance,
                    """
                    SELECT t.song_id AS song_id, a.album AS album
                    FROM tracks t LEFT JOIN albums a ON a.album_id = t.album_id
                    WHERE t.track_placeholder = 0
                    """.trimIndent()
                ) { cursor ->
                    val id = cursor.getColumnIndexOrThrow("song_id")
                    val album = cursor.getColumnIndexOrThrow("album")
                    val result = HashMap<Long, String>()
                    var rows = 0
                    while (cursor.moveToNext()) {
                        check(++rows <= LocalLibraryAffinityIndex.MAX_TRACKS)
                        if (!cursor.isNull(album)) result[cursor.getLong(id)] = cursor.getString(album)
                    }
                    result
                }
            }.getOrElse {
                Log.w("GoneSmart", "LOCAL LIBRARY AFFINITY | album read unavailable; using folders", it)
                emptyMap()
            }
            LocalLibraryAffinityIndex(library, albums).also { cached = it }
        }
        val signals = seeds.flatMap { seed ->
            index.related(seed.track.id, maxResultsPerSeed).map { (track, score) ->
                LibraryAffinitySignal(seed, track, score)
            }
        }
        Log.i("GoneSmart", "LOCAL LIBRARY AFFINITY | index=" + (if (hit) "hit" else "rebuilt") +
            " | tracks=" + library.size + " | groups=" + index.groupCount +
            " | signals=" + signals.size + " | elapsedMs=" + (System.nanoTime() - start) / 1_000_000)
        return signals
    }
}

/** Pure JVM policy: linear-size inverted index; bounded lookups, no all-pairs matrix. */
internal class LocalLibraryAffinityIndex(
    val library: List<GmmpLibraryTrack>,
    albums: Map<Long, String>
) {
    companion object {
        const val MAX_TRACKS = 100_000
        private const val MAX_GROUP_SIZE = 4096
        private const val MAX_GROUP_SAMPLE = 160
        private const val MAX_RESULTS = 80
        // Strip only explicit edition markers, never arbitrary numbers in a name.
        private val edition = Regex("""(?:[\s._-]+)(?:vol(?:ume)?\.?)\s*[-._ ]*\d{1,4}$""", RegexOption.IGNORE_CASE)
        private val placeholderAlbums = setOf("unknown", "unknown album", "unbekannt", "none", "no album", "untitled")
        private val punctuation = Regex("""[^\p{L}\p{N}]+""")
        private fun normalize(s: String): String =
            punctuation.replace(s.lowercase(Locale.ROOT), " ").trim()
        internal fun series(s: String): String? =
            s.trim().takeIf { edition.containsMatchIn(it) }
                ?.let { normalize(edition.replace(it, "")) }
                ?.takeIf { it.length >= 3 }
        private fun folder(raw: String?): String? {
            val path = raw?.takeIf { it.isNotBlank() } ?: return null
            val decoded = if (path.startsWith("file:", ignoreCase = true)) {
                runCatching { URI(path).path }.getOrNull() ?: return null
            } else path
            return PlaylistAffinityPathKey.fromAbsolutePath(decoded)
                ?.substringBeforeLast('/', "")
                ?.takeIf { it.isNotBlank() }
        }
        private fun parent(path: String): String = path.substringBeforeLast('/', "")
        private fun context(path: String): String =
            path.split('/').joinToString("/") { series(it) ?: it }
    }

    private enum class Kind(val strength: Double, val referenceSize: Double) {
        ALBUM_SERIES(0.78, 600.0),
        FOLDER_SERIES(0.75, 600.0),
        ALBUM(0.58, 35.0),
        FOLDER(0.52, 45.0),
        PARENT(0.16, 60.0)
    }
    private data class Key(val kind: Kind, val scope: String, val name: String = "")
    private data class Entry(val track: GmmpLibraryTrack, val keys: List<Key>)
    private val byId = HashMap<Long, Entry>()
    private val groups = HashMap<Key, MutableList<Entry>>()
    private val multiEditionGroups = HashSet<Key>()
    val groupCount: Int get() = groups.size

    init {
        require(library.size <= MAX_TRACKS)
        val interned = HashMap<Key, Key>()
        for (track in library) {
            val keys = keys(track, albums[track.track.id]).map { interned.getOrPut(it) { it } }
            if (keys.isEmpty()) continue
            val entry = Entry(track, keys)
            byId[track.track.id] = entry
            for (key in keys) groups.getOrPut(key) { ArrayList() }.add(entry)
        }
        for ((key, entries) in groups) {
            val exactKind = when (key.kind) {
                Kind.FOLDER_SERIES -> Kind.FOLDER
                Kind.ALBUM_SERIES -> Kind.ALBUM
                else -> continue
            }
            val first = entries.firstOrNull()?.keys?.firstOrNull { it.kind == exactKind }
            if (entries.any { entry -> entry.keys.firstOrNull { it.kind == exactKind } != first }) {
                multiEditionGroups.add(key)
            }
        }
    }

    private fun keys(track: GmmpLibraryTrack, album: String?): List<Key> = buildList {
        val folder = folder(track.track.path)
        if (folder != null) {
            val parent = parent(folder)
            val name = folder.substringAfterLast('/')
            add(Key(Kind.FOLDER, folder))
            // A repeated album/genre series is scoped to its parent hierarchy,
            // with only explicit volume markers removed from that hierarchy.
            series(name)?.let {
                add(Key(Kind.FOLDER_SERIES, context(parent), it))
            }
            if (parent.isNotBlank()) add(Key(Kind.PARENT, parent))
        }
        val albumName = album?.let(::normalize)?.takeIf { it.isNotBlank() && it !in placeholderAlbums }
        val artist = (track.track.albumArtist?.takeIf { it.isNotBlank() }
            ?: track.track.artist)?.let(::normalize)?.takeIf { it.isNotBlank() }
        if (albumName != null && artist != null) {
            add(Key(Kind.ALBUM, artist, albumName))
            album?.let(::series)?.let { add(Key(Kind.ALBUM_SERIES, artist, it)) }
        }
    }

    fun related(seedId: Long, limit: Int): List<Pair<GmmpLibraryTrack, Double>> {
        val seed = byId[seedId] ?: return emptyList()
        val max = limit.coerceIn(0, MAX_RESULTS)
        if (max == 0) return emptyList()
        val candidates = HashMap<Long, Pair<GmmpLibraryTrack, Double>>()
        for (key in seed.keys) {
            val group = groups[key] ?: continue
            if ((key.kind == Kind.FOLDER_SERIES || key.kind == Kind.ALBUM_SERIES) &&
                key !in multiEditionGroups) continue
            val size = group.size
            if (size < 2 || size > MAX_GROUP_SIZE) continue
            // Very broad collections carry little evidence; parent-only
            // relationships must be genuinely selective.
            val fraction = size.toDouble() / library.size
            if (key.kind == Kind.PARENT && (size > 300 || fraction > 0.20)) continue
            if (size > 100 && fraction > 0.35) continue
            val sizeWeight = sqrt((key.kind.referenceSize / size).coerceAtMost(1.0))
            val strength = (key.kind.strength * sizeWeight).let {
                if (key.kind == Kind.FOLDER_SERIES) it.coerceAtLeast(0.60) else it
            }
            val seedSeries = seed.keys.firstOrNull { it.kind == Kind.FOLDER_SERIES }
            val count = minOf(size, MAX_GROUP_SAMPLE)
            // Evenly spaced bounded sampling with a seed-specific rotation.
            // Avoid permanently privileging the first volume/lowest track IDs.
            val offset = Math.floorMod(seedId, size.toLong()).toInt()
            for (i in 0 until count) {
                val candidate = group[(offset + (i.toLong() * size / count).toInt()) % size]
                val id = candidate.track.track.id
                if (id == seedId) continue
                // Album and folder evidence must not be counted twice.
                val candidateSeries = candidate.keys.firstOrNull { it.kind == Kind.FOLDER_SERIES }
                val conflicts = seedSeries != null && candidateSeries != null &&
                    seedSeries.scope == candidateSeries.scope && seedSeries.name != candidateSeries.name
                val albumEvidence = key.kind == Kind.ALBUM || key.kind == Kind.ALBUM_SERIES
                val score = if (albumEvidence && conflicts) minOf(strength, 0.16) else strength
                if (score > (candidates[id]?.second ?: 0.0)) {
                    candidates[id] = candidate.track to score
                }
            }
        }
        return candidates.values.sortedWith(
            compareByDescending<Pair<GmmpLibraryTrack, Double>> { it.second }
                .thenBy { mix(seedId, it.first.track.id) }
        ).take(max)
    }

    private fun mix(seed: Long, id: Long): Long {
        var value = seed xor (id * -7046029254386353131L)
        value = (value xor (value ushr 30)) * -4658895280553007687L
        return value xor (value ushr 27)
    }
}
