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
    val yearIndexed: Boolean = false,
    val rawRemixer: String? = null,
    val testWriteProof: String? = null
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
    private val webLinkPattern = Regex("""(?i)(?:https?://|www\.)[^\s]+""")
    private val remixerPattern = Regex("""(?i)\b(?:remix|bootleg|rework)\b""")
    private val ambiguousEditionPattern = Regex("""(?i)['’]s\s+|(?:\b(?:vip|remix|bootleg|mix|edit|official|festival|hardstyle|dnb)\b)""")
    private val editionWordPattern = Regex("""(?i)\b(?:mix|edit|version|live|acoustic|vip)\b""")
    private val endLabelPattern = Regex("""\s*[\[(]([^()\[\]]+)[\])]\s*$""")
    private val mashupPattern = Regex("""(?i)\bmashup\b""")
    private val uploaderFeaturePattern = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+([^()\[\]]+?)\s*[\[(][^()\[\]]+[\])]\s+(?:by\s+\S.*|b)$""")
    private val uploaderTailPattern = Regex("""(?i)\s{2,}(?:by\s+\S.*|b)$""")

    private fun absent(value: String) = TagAuditImportPolicy.missing(value)
    private val suspicious = Regex("""(?i)\b(?:speedy\s*edm|free\s+download|official\s+(?:music\s+video|audio)|(?:https?://|www\.))""")
    private val ambiguousCredit = Regex("""(?i)[&,/+]|\s+(?:and|vs\.?|versus|x|meets|with|pres(?:ents)?\.?|feat\.?|ft\.?)\s+""")

    // Only whole-field, explicit import junk in optional album fields is
    // removable. Substrings and generic labels are not deletion evidence.
    private val removableAlbum = Regex("""(?i)(?:speedy\s*edm(?:\s+(?:19|20)\d{2})?|free\s*(?:download|dl)|official\s+(?:music\s+video|video|audio|lyrics?\s+video))""")
    fun isRemovableAlbum(value: String): Boolean =
        removableAlbum.matches(MetadataTextRules.cleanDisplayWhitespace(value)) ||
            value.trim().matches(webLinkPattern)

    // Indexed artist entries are semicolon-separated. Normalize evidenced
    // comma delimiters, preserving genuine compound names. Raw TPE4 is not read yet.
    private fun artistKey(value: String) = value.trim().lowercase(Locale.ROOT)

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)): List<TagAuditFinding> = buildList {
        addAll(local.map { finding ->
            if (finding.proposed?.let(TagAuditTextCleanup::hasLink) == true)
                finding.copy(confidence=TagAuditConfidence.REVIEW)
            else finding
        })
        listOf("Title" to track.title, "Artist" to track.artist, "Album" to track.album,
            "Album artist" to track.albumArtist, "Composer" to track.composer).forEach { (field, value) ->
            if (field == "Album" && isRemovableAlbum(value) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, "", "Promotional album value; no verified replacement. Remove only if selected.",
                    TagAuditConfidence.REVIEW, remove = true))
            } else if ((suspicious.containsMatchIn(value) || TagAuditTextCleanup.hasLink(value)) && local.none { it.field == field }) {
                add(TagAuditFinding(field, value, null, "Possible promotional or website text",
                    TagAuditConfidence.REVIEW))
            }
        }
        val originalCredits = track.artist.split(';').map(String::trim).filter(String::isNotBlank)
        fun canonical(name: String) = evidence.canonicalName(name,track) ?: evidence.currentDiacriticName(name,track)
        fun known(name: String) = originalCredits.any { MetadataTextRules.same(it, name) } ||
            canonical(name) != null || evidence.repeatedLiteralName(name) || evidence.recurringRoleParticipant(name)
        // Inferred literal spelling can corroborate an explicit collaborator,
        // not override the version parser or make a genre/edition an artist.
        fun roleKnown(name: String) = known(name) || evidence.independentRoleName(name,track)
        fun resolveNames(value: String): List<String>? =
            (TagAuditCreditRules.names(value, ::known) ?: TagAuditCreditRules.names(value, ::roleKnown) ?: evidence.repeatedExplicitCollaboration(value))
                ?.map { canonical(it) ?: it }
        val remixerMarker = remixerPattern
        val hasRemix = remixerMarker.containsMatchIn(track.title) || remixerMarker.containsMatchIn(track.filename)
        val cleanTitle = TagAuditTextCleanup.title(track.title)
        val cleanFile = TagAuditTextCleanup.title(track.filename)
        val remix = TagAuditRemixRules.fromTitle(cleanTitle, ::known)
            ?.takeUnless { suspicious.containsMatchIn(it.name) || TagAuditTextCleanup.hasLink(it.name) }
            ?.let { credit ->
                val canonical = canonical(credit.name)
                if (canonical != null) credit.copy(name=canonical,clear=true)
                // A complete, repeatedly explicit single-name credit on
                // distinct recordings corroborates the full literal spelling,
                // but never proves ambiguous join or edition boundaries.
                else if (evidence.recurringRemixCredit(credit.name) &&
                    !ambiguousCredit.containsMatchIn(credit.name) &&
                    !ambiguousEditionPattern.containsMatchIn(credit.name))
                    credit.copy(clear=true)
                else credit
            }
        // A filename can identify a missing version only if its complete
        // artist/title prefix agrees with the indexed identity. Review only.
        // Never substitute a different version or append this to Artist.
        val filenameRemix = if (remix == null && !MetadataTextRules.hasRemixMarker(track.title) &&
            !track.title.contains(editionWordPattern)) {
            val file = TagAuditTextCleanup.title(track.filename)
            val label = endLabelPattern.find(file)
            val prefix = label?.let { file.substring(0, it.range.first).trim() }
            val matches = prefix != null && originalCredits.any { name ->
                MetadataTextRules.same(prefix, name + " - " + track.title) ||
                    MetadataTextRules.same(prefix, name + " – " + track.title)
            }
            if (matches) TagAuditRemixRules.fromTitle(file, ::known)
                ?.takeUnless { suspicious.containsMatchIn(it.name) } else null
        } else null
        // Compare the exact written version credit in the filename and
        // title, never just a shared substring or a fuzzy artist name.
        val fileCredit = if (remix != null) TagAuditRemixRules.fromTitle(cleanFile,::known) else null
        val explicitParts = remix?.let { TagAuditCreditRules.explicitCollaborationParts(it.name,::roleKnown) }
        val literalCollaboration = explicitParts?.takeIf {
            fileCredit != null && MetadataTextRules.same(fileCredit.name,remix.name) &&
                it.any(::roleKnown) && it.none { name -> MetadataTextRules.isEditionSuffix(name) }
        }
        val remixNames = remix?.let { resolveNames(it.name) ?: literalCollaboration?.map { name -> canonical(name) ?: name } }
        val clearRemix = remix != null && remixNames != null &&
            (remix.clear || (remixNames.size==1 && remixNames.single()==remix.name &&
                TagAuditRemixRules.literalRemix(remix.name,track.title,track.filename) &&
                !remix.name.split(' ').all(::roleKnown)) || (remixNames.size > 1 && remixNames.all(::roleKnown)) || remixNames.all(::known) || evidence.repeatedExplicitCollaboration(remix.name) != null || literalCollaboration != null)
        // Safe denotes the extracted identity, not permission to overwrite an
        // unknown raw TPE4. The eventual writer must read/compare raw frames.
        if ((hasRemix || remix != null) && !track.title.contains(mashupPattern)) {
            val proposal = remixNames?.joinToString("; ") ?: remix?.name ?: filenameRemix?.name
            if (track.rawRemixer == null || proposal != track.rawRemixer) add(TagAuditFinding("Remixer", track.rawRemixer.orEmpty(), proposal,
                if (filenameRemix != null) "Filename suggests a different recording version; verify title and raw remixer tag"
                else if (remix == null) "Remixer identity unresolved; raw remixer tag not read"
                else "Explicit version credit; raw TPE4 must be checked before writing",
                if (clearRemix) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW))
        }
        // Combine explicit feature/remix additions with an existing safe
        // delimiter correction. Never replace or merge an uncertain identity.
        val existing = firstOrNull { it.field == "Artist" }
        // Compose with a prior draft even when it needs review. A clear remixer
        // does not validate a speculative primary artist; retain that confidence.
        val base = existing?.proposed?.takeIf { it.isNotBlank() } ?: track.artist
        if (!absent(base) && MetadataTextRules.key(base) !in setOf("various artists","various","va") && !suspicious.containsMatchIn(base) && !TagAuditTextCleanup.hasLink(base) &&
            !MetadataTextRules.channel.containsMatchIn(base)) {
            val credits = base.split(';').map(String::trim).filter(String::isNotBlank)
            val additions = mutableListOf<String>()
            var clear = existing == null || existing.confidence == TagAuditConfidence.CLEAR_TEXT
            if (remix != null && remixNames != null) {
                additions.addAll(remixNames)
                clear = clear && clearRemix
            } else if (remix != null) clear = false
            val featureBeforeUploader = uploaderFeaturePattern
                .find(cleanTitle)?.groupValues?.get(1)?.trim()
            val features = MetadataTextRules.featuredCredits(cleanTitle).mapNotNull { feature ->
                // Blanked version brackets may leave an uploader fragment
                // attached to the singer. Recover only the explicit prefix
                // actually written before that bracket.
                val tail = uploaderTailPattern.find(feature)
                if (tail == null || known(feature)) feature
                else featureBeforeUploader?.takeIf {
                    MetadataTextRules.same(it,feature.substring(0,tail.range.first).trim()) &&
                        TagAuditCreditRules.cleanLiteralNames(it,::known) != null
                }
            }
            for (feature in features) {
                if (absent(feature) || suspicious.containsMatchIn(feature) || TagAuditTextCleanup.hasLink(feature) ||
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
                val alreadyCovered = TagAuditCreditRules.names(candidate) { name ->
                    credits.any { MetadataTextRules.same(it,name) }
                }?.let { parts -> parts.size > 1 && parts.all { part ->
                    credits.any { MetadataTextRules.same(it,part) }
                } } == true
                if (alreadyCovered) return@filter false
                val overlapping = credits.any { TagAuditCreditRules.overlapsCompound(it, candidate) } ||
                    distinct.any { other -> TagAuditCreditRules.overlapsCompound(other, candidate) }
                if (overlapping) clear = false
                !overlapping
            }
            val merged = (credits + nonOverlapping).distinctBy(::artistKey)
            if (merged.any { candidate -> credits.none { artistKey(it) == artistKey(candidate) } } ||
                merged.size < credits.size) {
                if (existing != null) remove(existing)
                add(TagAuditFinding("Artist", track.artist, merged.joinToString("; "),
                    (existing?.reason?.plus("; ") ?: "") + "Explicit feature/remix credits; preserve existing artists and title",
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

    fun genreSuggestion(track: TagAuditTrack, tags: List<LastFmGenreTag>): TagAuditFinding? =
        GenreOnlinePolicy.suggestion(track, tags)

    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                  local: List<TagAuditFinding> = TagAuditImportPolicy.inspect(track, evidence)) = TagAuditImportPolicy.canLookup(track, evidence, local) &&
        !suspicious.containsMatchIn(track.artist) && !suspicious.containsMatchIn(track.title)
}
