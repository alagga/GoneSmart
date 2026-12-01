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
    val confidence: TagAuditConfidence,
    val remove: Boolean = false
)

internal object TagAuditPolicy {
    private fun absent(value: String) = TagAuditImportPolicy.missing(value)
    private val suspicious = Regex("""(?i)\b(?:speedy\s*edm|free\s+download|official\s+(?:music\s+video|audio)|(?:https?://|www\.))""")
    private val ambiguousCredit = Regex("""(?i)[&,/+]|\s+(?:and|vs\.?|x|feat\.?|ft\.?)\s+""")

    // Only whole-field, explicit import junk in optional album fields is
    // removable. Substrings and generic labels are not deletion evidence.
    private val removableAlbum = Regex("""(?i)(?:speedy\s*edm(?:\s+(?:19|20)\d{2})?|free\s*(?:download|dl)|official\s+(?:music\s+video|video|audio|lyrics?\s+video))""")
    fun isRemovableAlbum(value: String): Boolean =
        removableAlbum.matches(MetadataTextRules.cleanDisplayWhitespace(value)) ||
            value.trim().matches(Regex("""(?i)(?:https?://|www\.)[^\s]+"""))

    // Indexed artist entries are semicolon-separated. Normalize evidenced
    // comma delimiters, preserving genuine compound names. Raw TPE4 is not read yet.
    private fun artistKey(value: String) = value.trim().lowercase(Locale.ROOT)

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)): List<TagAuditFinding> = buildList {
        addAll(local)
        listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album,
            "Album artist" to track.albumArtist, "Composer" to track.composer).forEach { (field, value) ->
            if (field == "Album" && isRemovableAlbum(value) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, "", "Promotional album value; no verified replacement. Remove only if selected.",
                    TagAuditConfidence.REVIEW, remove = true))
            } else if (suspicious.containsMatchIn(value) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, null, "Possible promotional or website text",
                    TagAuditConfidence.REVIEW))
            }
        }
        val originalCredits = track.artist.split(';').map(String::trim).filter(String::isNotBlank)
        fun known(name: String) = originalCredits.any { MetadataTextRules.same(it, name) } ||
            evidence.knownElsewhere(name, track)
        fun resolveNames(value: String): List<String>? = TagAuditCreditRules.names(value, ::known)
        val remixerMarker = Regex("""(?i)\b(?:remix|bootleg|rework)\b""")
        val hasRemix = remixerMarker.containsMatchIn(track.title) || remixerMarker.containsMatchIn(track.filename)
        val remix = MetadataTextRules.remixerCreditFromTitle(track.title, ::known)
            ?.takeUnless { suspicious.containsMatchIn(it.name) }
        // A filename can identify a missing version only if its complete
        // artist/title prefix agrees with the indexed identity. Review only.
        // Never substitute a different version or append this to Artist.
        val filenameRemix = if (remix == null && !MetadataTextRules.hasRemixMarker(track.title) &&
            !track.title.contains(Regex("""(?i)\b(?:mix|edit|version|live|acoustic|vip)\b"""))) {
            val file = MetadataTextRules.cleanTitle(track.filename)
            val label = Regex("""\s*[\[(]([^()\[\]]+)[\])]\s*$""").find(file)
            val prefix = label?.let { file.substring(0, it.range.first).trim() }
            val matches = prefix != null && originalCredits.any { name ->
                MetadataTextRules.same(prefix, name + " - " + track.title) ||
                    MetadataTextRules.same(prefix, name + " – " + track.title)
            }
            if (matches) MetadataTextRules.remixerCreditFromTitle(file, ::known)
                ?.takeUnless { suspicious.containsMatchIn(it.name) } else null
        } else null
        val remixNames = remix?.let { resolveNames(it.name) }
        val clearRemix = remix != null && remixNames != null &&
            (remix.clear || remixNames.all(::known))
        // Safe denotes the extracted identity, not permission to overwrite an
        // unknown raw TPE4. The eventual writer must read/compare raw frames.
        if (hasRemix && !track.title.contains(Regex("""(?i)\bmashup\b"""))) {
            add(TagAuditFinding("Remixer", "", remixNames?.joinToString("; ") ?: remix?.name ?: filenameRemix?.name,
                if (filenameRemix != null) "Filename suggests a different recording version; verify title and raw remixer tag"
                else if (remix == null) "Remixer identity unresolved; raw remixer tag not read"
                else "Explicit version credit; raw TPE4 must be checked before writing",
                if (clearRemix) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW))
        }
        // Combine explicit feature/remix additions with an existing safe
        // delimiter correction. Never replace or merge an uncertain identity.
        val existing = firstOrNull { it.field == "Artist" }
        val base = if (existing == null) track.artist else
            existing.proposed?.takeIf { existing.confidence == TagAuditConfidence.CLEAR_TEXT }
        if (base != null && !absent(base) && !suspicious.containsMatchIn(base) &&
            !MetadataTextRules.channel.containsMatchIn(base)) {
            val credits = base.split(';').map(String::trim).filter(String::isNotBlank)
            val additions = mutableListOf<String>()
            var clear = true
            if (remix != null && remixNames != null) {
                additions.addAll(remixNames)
                clear = clear && clearRemix
            } else if (remix != null) clear = false
            val features = MetadataTextRules.featuredCredits(track.title)
            for (feature in features) {
                if (absent(feature) || suspicious.containsMatchIn(feature) ||
                    MetadataTextRules.hasRemixMarker(feature)) continue
                val names = resolveNames(feature)
                if (names != null) additions.addAll(names)
                else clear = false
            }
            // Explicit features already embedded in an unresolved aggregate
            // must not be appended again (e.g. "A & B; B"). Only an independently
            // proven delimiter conversion may replace the aggregate.
            val distinct = additions.distinctBy(::artistKey)
            val nonOverlapping = distinct.filter { candidate ->
                val overlapping = credits.any { TagAuditCreditRules.overlapsCompound(it, candidate) } ||
                    distinct.any { other -> TagAuditCreditRules.overlapsCompound(other, candidate) }
                if (overlapping) clear = false
                !overlapping
            }
            val merged = (credits + nonOverlapping).distinctBy(::artistKey)
            if (merged.size > credits.size) {
                if (existing != null) remove(existing)
                add(TagAuditFinding("Artist", track.artist, merged.joinToString("; "),
                    "Explicit feature/remix credits; preserve existing artists and title",
                    if (clear) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW))
            } else if (existing == null && nonOverlapping.size < distinct.size) {
                add(TagAuditFinding("Artist", track.artist, null,
                    "Explicit credit overlaps an existing compound; resolve separators before appending", TagAuditConfidence.REVIEW))
            } else if (existing == null && features.any { resolveNames(it) == null }) {
                add(TagAuditFinding("Artist", track.artist, null,
                    "Explicit feature credit contains ambiguous performer names", TagAuditConfidence.REVIEW))
            } else if (existing == null && remix != null && remixNames == null &&
                originalCredits.none { MetadataTextRules.same(it, remix.name) }) {
                add(TagAuditFinding("Artist", track.artist, null,
                    "Possible missing remixer; review compound artist credit", TagAuditConfidence.REVIEW))
            }
        }
        if (track.yearIndexed && (track.year <= 1900 || track.year > java.time.Year.now().value)) {
            add(TagAuditFinding("Year", track.year.takeIf { it != 0 }?.toString().orEmpty(), null,
                if (track.year == 0) "Missing indexed release year; verify exact recording"
                else "Implausible indexed release year; verify exact recording", TagAuditConfidence.REVIEW))
        }
        TagAuditGenrePolicy.inspect(track)?.let { add(it) }
    }

    fun genreSuggestion(track: TagAuditTrack, tags: List<LastFmGenreTag>): TagAuditFinding? {
        val genres = TagAuditGenrePolicy.providerGenres(tags)
        if (genres.isEmpty()) return null
        val old = TagAuditGenrePolicy.tokens(track.genre).orEmpty().map(MetadataTextRules::key).toSet()
        if (old == genres.map(MetadataTextRules::key).toSet()) return null
        return TagAuditFinding("Genre", track.genre, genres.joinToString("; "),
            "Last.fm exact-query track community tags; review genre and recording version", TagAuditConfidence.REVIEW)
    }

    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                  local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)) = TagAuditImportPolicy.canLookup(track, evidence, local) &&
        !suspicious.containsMatchIn(track.artist) && !suspicious.containsMatchIn(track.title)
}
