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
    val composer: String = "",
    val year: Int = 0,
    val dateAdded: Long? = null,
    val folder: String = "",
    val fileModified: Long? = null,
    val yearIndexed: Boolean = false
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
    private val ambiguousCredit = Regex("""(?i)[&,/+]|\s+(?:and|vs\.?|x|feat\.?|ft\.?)\s+""")

    // Indexed artist entries are semicolon-separated. Normalize evidenced
    // comma delimiters, preserving genuine compound names. Raw TPE4 is not read yet.
    private fun artistKey(value: String) = value.trim().lowercase(Locale.ROOT)

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)): List<TagAuditFinding> = buildList {
        addAll(local)
        listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album,
            "Album artist" to track.albumArtist, "Composer" to track.composer).forEach { (field, value) ->
            if (suspicious.containsMatchIn(value) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, null, "Possible promotional or website text",
                    TagAuditConfidence.REVIEW))
            }
        }
        if (MetadataTextRules.hasRemixMarker(track.title) || MetadataTextRules.hasRemixMarker(track.filename)) {
            val remixer = MetadataTextRules.namedRemixerFromTitle(track.title)?.takeUnless(suspicious::containsMatchIn)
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
        // Do not remove the feature text from the title or guess a compound
        // artist. A single bracketed credit can be reviewed independently.
        if (none { it.field == "Artist" } && !absent(track.artist)) {
            val feature = MetadataTextRules.bracketedFeature.findAll(track.title).toList().singleOrNull()
                ?.groupValues?.get(1)?.trim()
            if (!feature.isNullOrBlank() && !absent(feature) &&
                track.artist.split(';').none { MetadataTextRules.same(it, feature) }) {
                val safe = !feature.contains(';') &&
                    (!ambiguousCredit.containsMatchIn(feature) || evidence.knownElsewhere(feature, track)) &&
                    !MetadataTextRules.hasRemixMarker(feature)
                add(TagAuditFinding("Artist", track.artist,
                    if (safe) track.artist.trimEnd() + "; " + feature else null,
                    "Explicit featured artist in title; preserve title and existing credits",
                    if (safe && !suspicious.containsMatchIn(feature) &&
                        !suspicious.containsMatchIn(track.artist) &&
                        !MetadataTextRules.channel.containsMatchIn(track.artist)) TagAuditConfidence.CLEAR_TEXT
                    else TagAuditConfidence.REVIEW))
            }
        }
        if (track.yearIndexed && (track.year < 1900 || track.year > java.time.Year.now().value)) {
            add(TagAuditFinding("Year", track.year.takeIf { it != 0 }?.toString().orEmpty(), null,
                if (track.year == 0) "Missing indexed release year; verify exact recording"
                else "Implausible indexed release year; verify exact recording", TagAuditConfidence.REVIEW))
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

    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                  local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)) = TagAuditImportPolicy.canLookup(track, evidence, local) &&
        !suspicious.containsMatchIn(track.artist) && !suspicious.containsMatchIn(track.title)
}
