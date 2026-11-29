package io.github.alagga.gonesmart

import java.util.Locale

/** Preview-only policy. A clean-up suggestion is not recording identity or write authority. */
internal data class TagAuditTrack(
    val key: String,
    val filename: String,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val albumArtist: String = "",
    val composer: String = ""
)

internal enum class TagAuditConfidence { CLEAR_TEXT, REVIEW }

internal data class TagAuditFinding(
    val field: String,
    val before: String,
    val proposed: String?,
    val reason: String,
    val confidence: TagAuditConfidence
)

internal object TagAuditPolicy {
    private fun absent(value: String) = TagAuditImportPolicy.missing(value)
    private val suspicious = Regex("""(?i)\b(?:speedy\s*edm|free\s+download|official\s+(?:music\s+video|audio)|(?:https?://|www\.))""")
    private val versionWord = Regex("""(?i)\b(?:remix|bootleg|mashup|rework)\b""")
    private val namedRemix = Regex("""(?i)^(.+?)\s+(?:remix|bootleg|rework)$""")
    private val trailingVersion = Regex("""(?:\(([^()]+)\)|\[([^\[\]]+)\])\s*$""")
    private val genericRemixer = Regex("""(?i)^(?:original|extended|radio|club|vip|official|unofficial|instrumental|vocal|dub|free|unknown|my|new|old|live|acoustic|remastered|(?:19|20)\d{2})(?:\s+.*)?$""")
    private val ambiguousCredit = Regex("""(?i)[&,/+]|\s+(?:and|vs\.?|x|feat\.?|ft\.?)\s+""")

    // Indexed artist entries are semicolon-separated; never split a comma,
    // ampersand or slash inside a real performer name. Raw TPE4 is not read yet.
    private fun artistKey(value: String) = value.trim().lowercase(Locale.ROOT)

    private fun namedRemixer(title: String): String? {
        val clean = TagAuditImportPolicy.cleanTitle(title)
        val bracket = trailingVersion.find(clean) ?: return null
        val label = bracket.groupValues[1].ifBlank { bracket.groupValues[2] }
        val name = namedRemix.matchEntire(label.trim())?.groupValues?.get(1)?.trim() ?: return null
        return name.takeIf { it.isNotBlank() && !absent(it) && !genericRemixer.matches(it) &&
            !suspicious.containsMatchIn(it) && !versionWord.containsMatchIn(it) }
    }

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()): List<TagAuditFinding> = buildList {
        val local = TagAuditImportPolicy.inspect(track, evidence)
        addAll(local)
        listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album,
            "Album artist" to track.albumArtist, "Composer" to track.composer).forEach { (field, value) ->
            if (suspicious.containsMatchIn(value) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, null, "Possible promotional or website text",
                    TagAuditConfidence.REVIEW))
            }
        }
        if (versionWord.containsMatchIn(track.title) || versionWord.containsMatchIn(track.filename)) {
            val remixer = namedRemixer(track.title)
            val credits = track.artist.split(';').map(String::trim).filter(String::isNotBlank)
            val known = remixer != null && credits.any { artistKey(it) == artistKey(remixer) }
            // TPE4 may already exist. Do not claim it is missing based on the index.
            add(TagAuditFinding("Remixer", "", remixer,
                if (remixer == null) "Remixer identity unresolved; raw remixer tag not read"
                else "Title-derived remixer candidate; raw TPE4 not read",
                TagAuditConfidence.REVIEW))
            if (remixer != null && !known && !absent(track.artist) && local.none { it.field == "Artist" }) {
                val unambiguousCredit = !remixer.contains(';') &&
                    (!ambiguousCredit.containsMatchIn(remixer) || evidence.knownElsewhere(remixer, track))
                val proposed = if (unambiguousCredit)
                    (credits + remixer).joinToString("; ") else null
                add(TagAuditFinding("Artist", track.artist, proposed,
                    if (proposed == null) "Possible missing remixer; review compound artist credit"
                    else "Possible missing remixer in Artist; preserve existing credits and verify recording",
                    TagAuditConfidence.REVIEW))
            }
        }
        if (absent(track.genre)) {
            add(TagAuditFinding("Genre", track.genre, null, "Missing genre", TagAuditConfidence.REVIEW))
        } else if (ExternalGenrePolicy.normalizedGenre(track.genre) == null &&
            track.genre.split(';').any { ExternalGenrePolicy.normalizedGenre(it) == null }) {
            add(TagAuditFinding("Genre", track.genre, null, "Genre outside current recognized list; may still be valid",
                TagAuditConfidence.REVIEW))
        }
    }

    fun genreSuggestion(track: TagAuditTrack, tags: List<LastFmGenreTag>): TagAuditFinding? {
        val genres = ExternalGenrePolicy.select(tags.filter { it.count > 0 }, 3)
        if (genres.isEmpty()) return null
        val old = track.genre.split(';').mapNotNull(ExternalGenrePolicy::normalizedGenre).toSet()
        if (old == genres.toSet()) return null
        return TagAuditFinding("Genre", track.genre, genres.joinToString("; "),
            "Last.fm track community tags; review genre and recording version", TagAuditConfidence.REVIEW)
    }

    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()) = TagAuditImportPolicy.canLookup(track, evidence) &&
        !suspicious.containsMatchIn(track.artist) && !suspicious.containsMatchIn(track.title)
}
