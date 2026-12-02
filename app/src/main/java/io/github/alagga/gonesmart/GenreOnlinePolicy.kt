package io.github.alagga.gonesmart

import java.util.Locale

/** Review-only comparison. Provider popularity is not verified metadata. */
internal object GenreOnlinePolicy {
    enum class Mode(val label: String) {
        MISSING("Missing genres"), INVALID("Invalid genres"), ALL("All genres")
    }
    fun eligible(mode: Mode, track: TagAuditTrack): Boolean = when (mode) {
        Mode.MISSING -> TagAuditGenrePolicy.isMissing(track.genre)
        Mode.INVALID -> !TagAuditGenrePolicy.isMissing(track.genre) &&
            TagAuditGenrePolicy.inspect(track) != null
        Mode.ALL -> true
    }
    fun queryKey(artist: String, title: String): String =
        artist.trim().lowercase(Locale.ROOT).let { it.length.toString() + ":" + it } +
            title.trim().lowercase(Locale.ROOT)

    fun suggestion(track: TagAuditTrack, tags: List<LastFmGenreTag>): TagAuditFinding? {
        val local = TagAuditGenrePolicy.inspect(track)
        val old = TagAuditGenrePolicy.tokens(local?.proposed?.takeIf { it.isNotBlank() } ?: track.genre)
        val positive = tags.filter { it.count > 0 }
        // Exclude weak community tags when comparing an already recognized genre.
        // For missing/invalid values keep the existing positive-tag evidence rule.
        val known = positive.filter { TagAuditGenrePolicy.providerGenres(listOf(it)).isNotEmpty() }
        val peak = known.maxOfOrNull { it.count } ?: return null
        val evidence = if (old.isNullOrEmpty()) known else known.filter { it.count >= 30 && it.count * 2L >= peak }
        fun key(s: String) = MetadataTextRules.key(s).replace('-', ' ')
        val oldKeys = old.orEmpty().map(::key).toSet()
        // An umbrella label does not contradict a more specific local style.
        // Deliberately limited to explicit suffix relationships, not fuzzy matches.
        val umbrellas = setOf("house","trance","techno","rock","metal","pop","hip hop","drum and bass","dubstep","jazz")
        fun narrower(specific: String, broad: String) =
            broad in umbrellas && specific.endsWith(" " + broad)
        val remote = TagAuditGenrePolicy.providerGenres(evidence).filterNot { tag ->
            oldKeys.any { narrower(it,key(tag)) }
        }
        if (remote.isEmpty()) return null
        val remoteKeys = remote.map(::key).toSet()
        if (oldKeys.containsAll(remoteKeys)) return null // retain more specific local labels
        val overlap = oldKeys.intersect(remoteKeys).isNotEmpty() ||
            remoteKeys.any { r -> oldKeys.any { l -> narrower(r,l) } }
        val proposed = if (overlap) (old.orEmpty() + remote).distinctBy(::key) else remote
        val reason = when {
            old.isNullOrEmpty() -> "Last.fm exact-query genre suggestion; verify recording and genre"
            overlap -> "Last.fm genre additions; retain existing recognized genres"
            else -> "Last.fm genre differs from local genre; review possible replacement"
        }
        return TagAuditFinding("Genre", track.genre, proposed.joinToString("; "), reason, TagAuditConfidence.REVIEW)
    }
}
