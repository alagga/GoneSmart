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
    private val missing = setOf("", "unknown", "unknown artist", "unknown title", "<unknown>", "unbekannt", "?")
    private val promoSuffix = Regex("""(?i)\s*(?:\((?:official (?:music video|video|audio)|free (?:download|dl)|out now!?)\)|\[(?:official (?:music video|video|audio)|free (?:download|dl)|out now!?)\])\s*$""")
    private val suspicious = Regex("""(?i)\b(?:speedy\s*edm|free\s+download|official\s+(?:music\s+video|audio)|(?:https?://|www\.))""")
    private val versionWord = Regex("""(?i)\b(?:remix|bootleg|mashup|rework)\b""")
    private val normalizer = TrackMetadataNormalizer()
    private val namedRemix = Regex("""(?i)^(.+?)\s+(?:remix|bootleg|rework)$""")
    private val trailingVersion = Regex("""(?:\(([^()]+)\)|\[([^\[\]]+)\])\s*$""")
    private val genericRemixer = Regex("""(?i)^(?:original|extended|radio|club|vip|official|unofficial|instrumental|vocal|dub|free|unknown|my|new|old|live|acoustic|remastered|(?:19|20)\d{2})(?:\s+.*)?$""")
    private val ambiguousCredit = Regex("""(?i)[&,/+]|\s+(?:and|vs\.?|x|feat\.?|ft\.?)\s+""")

    // Indexed artist entries are semicolon-separated; never split a comma,
    // ampersand or slash inside a real performer name. Raw TPE4 is not read yet.
    private fun artistKey(value: String) = value.trim().lowercase(Locale.ROOT)

    private fun namedRemixer(title: String): String? {
        val clean = promoSuffix.replace(title, "").trim()
        val bracket = trailingVersion.find(clean) ?: return null
        val label = bracket.groupValues[1].ifBlank { bracket.groupValues[2] }
        val name = namedRemix.matchEntire(label.trim())?.groupValues?.get(1)?.trim() ?: return null
        return name.takeIf { it.isNotBlank() && !absent(it) && !genericRemixer.matches(it) &&
            !suspicious.containsMatchIn(it) && !versionWord.containsMatchIn(it) }
    }

    private fun absent(value: String) = value.trim().lowercase(Locale.ROOT) in missing

    fun inspect(track: TagAuditTrack): List<TagAuditFinding> = buildList {
        val normalized = normalizer.normalize(track.artist, track.title, track.filename)
        if (absent(track.title) || track.title.equals(track.filename, ignoreCase = true)) {
            add(TagAuditFinding("Title", track.title, normalized.searchTitle.takeIf { it.isNotBlank() && !absent(it) },
                "Missing or filename-like indexed title; raw tag needs verification", TagAuditConfidence.REVIEW))
        }
        if (absent(track.artist)) {
            add(TagAuditFinding("Artist", track.artist, normalized.searchArtist.takeIf { it.isNotBlank() && !absent(it) },
                "Missing artist; inferred identity needs verification", TagAuditConfidence.REVIEW))
        }
        listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album,
            "Album artist" to track.albumArtist, "Composer" to track.composer).forEach { (field, value) ->
            if (field == "Title" && !absent(value)) {
                val clean = promoSuffix.replace(value, "").trim()
                if (clean.isNotBlank() && clean != value && !promoSuffix.containsMatchIn(clean)) {
                    add(TagAuditFinding(field, value, clean, "Explicit trailing promotional marker",
                        TagAuditConfidence.CLEAR_TEXT))
                    return@forEach
                }
            }
            if (suspicious.containsMatchIn(value)) {
                add(TagAuditFinding(field, value, null, "Possible promotional or website text",
                    TagAuditConfidence.REVIEW))
            }
        }
        if (!absent(track.title) && !absent(track.artist) &&
            track.title.startsWith(track.artist + " - ", ignoreCase = true)) {
            add(TagAuditFinding("Title", track.title, track.title.substring(track.artist.length + 3).takeIf { it.isNotBlank() },
                "Artist may be duplicated in title", TagAuditConfidence.REVIEW))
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
            if (remixer != null && !known && !absent(track.artist)) {
                val unambiguousCredit = !ambiguousCredit.containsMatchIn(remixer) && !remixer.contains(';')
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

    fun canLookup(track: TagAuditTrack) = !absent(track.artist) && !absent(track.title)
}
