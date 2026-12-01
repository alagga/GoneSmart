package io.github.alagga.gonesmart

/** Local-only import artefact detection. Never treats a filename as verified recording identity. */
internal object TagAuditImportPolicy {
    private val possibleJoin = Regex("""\s+[&+]\s+""")
    private val separator = Regex("""\s+[-–—]\s+""")

    fun missing(s: String) = MetadataTextRules.missing(s)
    fun cleanTitle(s: String) = MetadataTextRules.cleanTitle(s)
    private fun key(s: String) = MetadataTextRules.key(s)
    private fun same(a: String, b: String) = MetadataTextRules.same(a, b)

    private data class PairCandidate(val artist: String, val title: String)

    /** A single top-level spaced dash only; preserve punctuation inside version brackets. */
    private fun split(value: String): PairCandidate? {
        val matches = separator.findAll(value).toList()
        var depth = 0
        var i = 0
        val top = mutableListOf<IntRange>()
        for (match in matches) {
            while (i < match.range.first) {
                when (value[i++]) {
                    '(', '[' -> depth++
                    ')', ']' -> depth--
                }
                if (depth < 0) return null
            }
            if (depth == 0) top.add(match.range)
        }
        while (i < value.length) {
            when (value[i++]) {
                '(', '[' -> depth++
                ')', ']' -> depth--
            }
            if (depth < 0) return null
        }
        if (depth != 0 || top.size != 1) return null
        val range = top.single()
        val artist = value.substring(0, range.first).trim()
        val title = value.substring(range.last + 1).trim()
        if (missing(artist) || missing(title) || artist.all { it.isDigit() }) return null
        return PairCandidate(artist, title)
    }

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()): List<TagAuditFinding> = buildList {
        fun finding(field: String, before: String, proposed: String?, reason: String,
                    confidence: TagAuditConfidence = TagAuditConfidence.REVIEW) {
            add(TagAuditFinding(field, before, proposed, reason, confidence))
        }
        val clean = cleanTitle(track.title)
        val file = cleanTitle(track.filename)
        val fromTitle = split(clean)
        val fromFile = split(file)
        val indexedMissingTitle = missing(track.title) || same(track.title, track.filename) ||
            (fromFile != null && same(clean, file))
        val indexedMissingArtist = missing(track.artist)
        val channelLike = MetadataTextRules.channel.containsMatchIn(track.artist.trim())
        val corroborated = fromTitle != null && fromFile != null &&
            same(fromTitle.artist, fromFile.artist) && same(fromTitle.title, fromFile.title)
        val artistMatches = fromTitle != null && same(track.artist, fromTitle.artist)
        val paired = when {
            fromTitle != null && (artistMatches || corroborated || channelLike || indexedMissingArtist) -> fromTitle
            indexedMissingTitle -> fromFile
            else -> null
        }
        if (paired != null) {
            finding("Title", track.title, paired.title,
                "Possible embedded artist/title or filename fallback; verify complete recording version")
            if (indexedMissingArtist || !artistMatches && (corroborated || channelLike || indexedMissingTitle)) {
                // Never propose replacing multiple existing credits or a compound inferred name.
                val candidate = paired.artist.takeIf { !track.artist.contains(';') && !it.contains(';') &&
                    (!MetadataTextRules.explicitJoin.containsMatchIn(it) || evidence.knownElsewhere(it, track)) && !MetadataTextRules.channel.containsMatchIn(it) }
                finding("Artist", track.artist, candidate,
                    "Possible uploader or missing artist; title/filename are not independent recording evidence")
            }
        } else {
            if (indexedMissingTitle) finding("Title", track.title, null,
                "Missing or filename-like indexed title; no unambiguous artist/title split")
            else if (clean.isNotBlank() && clean != track.title) {
                val onlyExplicit = clean == MetadataTextRules.cleanMatchingSuffixes(track.title) &&
                    !MetadataTextRules.looseMarker.containsMatchIn(clean)
                finding("Title", track.title, clean, "Possible download or formatting suffix",
                    if (onlyExplicit) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW)
            } else if (MetadataTextRules.looseMarker.containsMatchIn(track.title) || MetadataTextRules.linkMarker.containsMatchIn(track.title) || track.title.contains('_') ||
                MetadataTextRules.emptyBracket.containsMatchIn(track.title) || MetadataTextRules.white.replace(track.title, " ") != track.title) {
                finding("Title", track.title, null, "Possible import or formatting artefact; verify intended title")
            } else if (fromTitle == null && separator.containsMatchIn(clean) &&
                (channelLike || indexedMissingArtist || same(clean, file))) {
                finding("Title", track.title, null, "Ambiguous artist/title separators; manual review")
            }
            if (indexedMissingArtist) {
                val candidate = fromFile?.takeIf { same(it.title, clean) }?.artist
                finding("Artist", track.artist, candidate, "Missing artist; filename candidate requires verification")
            } else if (channelLike) {
                finding("Artist", track.artist, null, "Possible YouTube channel or Topic credit; verify actual performers")
            } else if (fromFile != null && same(fromFile.title, clean) &&
                !same(track.artist, fromFile.artist) &&
                track.artist.split(';').size == 1 && !evidence.knownElsewhere(track.artist, track) &&
                !MetadataTextRules.hasRemixMarker(track.title) &&
                !MetadataTextRules.bracketedFeature.containsMatchIn(track.title)) {
                finding("Artist", track.artist, null, "Artist differs from filename credit; may be uploader or alternate credit")
            }
        }
        if (!indexedMissingArtist && none { it.field == "Artist" }) {
            val credits = track.artist.split(';').map(String::trim)
            val commaCredits = credits.filter { ',' in it }
            if (commaCredits.isNotEmpty()) {
                val featured = MetadataTextRules.bracketedFeature.findAll(track.title)
                    .map { key(it.groupValues[1]) }.toSet()
                val parts = commaCredits.associateWith { it.split(',').map(String::trim) }
                fun corroborated(pieces: List<String>) = pieces.all { evidence.knownElsewhere(it, track) } ||
                    pieces.drop(1).all { key(it) in featured }
                // Do not automatically split genuine compound names. Where the
                // parts are not corroborated, expose the comma conversion for review.
                val eligible = parts.filterValues { pieces ->
                    pieces.size > 1 && pieces.none(::missing) &&
                        (corroborated(pieces) || pieces.none { '&' in it || MetadataTextRules.explicitJoin.containsMatchIn(it) })
                }
                if (eligible.isNotEmpty()) {
                    val proposed = credits.flatMap { eligible[it] ?: listOf(it) }
                        .distinctBy(::key).joinToString("; ")
                    val safe = eligible.values.all(::corroborated) && eligible.size == parts.size
                    finding("Artist", track.artist, proposed,
                        "Normalize comma-separated artist credits to semicolons; preserve compound names",
                        if (safe) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW)
                }
            }
            val suspect = credits.filter { credit ->
                !evidence.knownElsewhere(credit, track) &&
                    (MetadataTextRules.explicitJoin.containsMatchIn(credit) || possibleJoin.containsMatchIn(credit))
            }
            val splits = suspect.associateWith { credit ->
                val pieces = credit.split(Regex("""(?i)\s+(?:[&+]|feat(?:uring)?\.?|ft\.?|vs\.?|versus\.?|pres(?:ents)?\.?|with|x)\s+"""))
                    .map(String::trim)
                pieces.takeIf { it.size == 2 && it.all { name -> evidence.knownElsewhere(name, track) } }
            }
            val proposed = if (suspect.isNotEmpty() && splits.values.all { it != null }) {
                credits.flatMap { splits[it] ?: listOf(it) }.distinctBy(::key).joinToString("; ")
            } else null
            if (any { it.field == "Artist" }) {
                // Already proposed a comma normalization; never emit a competing Artist change.
            } else if (proposed != null) {
                finding("Artist", track.artist, proposed, "Separate credits occur elsewhere in GMMP; verify collaboration")
            } else if (suspect.any { MetadataTextRules.explicitJoin.containsMatchIn(it) } ||
                track.artist.contains('_') || track.artist.contains('\n') ||
                MetadataTextRules.white.replace(track.artist, " ") != track.artist.trim() ||
                MetadataTextRules.linkMarker.containsMatchIn(track.artist) || MetadataTextRules.looseMarker.containsMatchIn(track.artist)) {
                finding("Artist", track.artist, null, "Possible artist separator or formatting issue; preserve actual performer names")
            }
        }
    }

    // Genre lookups must not silently send suspected wrong artist/title or use
    // speculative replacements. User can correct metadata and rescan first.
    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence(),
                  findings: List<TagAuditFinding> = inspect(track, evidence)): Boolean =
        !missing(track.artist) && !missing(track.title) && findings.none {
            it.field == "Title" || it.field == "Artist"
        }
}
