package io.github.alagga.gonesmart

/** Local-only import artefact detection. Never treats a filename as verified recording identity. */
internal object TagAuditImportPolicy {
    private val editionSuffixPattern = Regex("""(?i)\s*[\[(](?:(?:19|20)\d{2}\s+)?(?:extended|radio|club|original|vocal|instrumental)?\s*(?:edit|mix|version)[\])]\s*$""")
    private val genericVersionPattern = Regex("""(?i)(?:original|extended|radio|club|vocal|instrumental|dub)\s+(?:mix|edit|version)""")
    private val trackNumberPattern = Regex("""^(?:\d{1,2}-\d{1,3}\s+|\d{1,3}(?:[.)]\s+|\s+[-–—]\s+))""")
    private val spacedNumberPattern = Regex("""^\d{1,3}\s+""")
    private val looseAmpPattern = Regex("""(?i)\s+amp\s+""")
    private val bracketVersionPattern = Regex("""(?i)[(\[][^()\[\]]*\b(?:mix|remix|bootleg|edit|version)[)\]]$""")
    private val audioExtPattern = Regex("""(?i).+\.(mp3|wav|flac|m4a|aac|ogg|opus|aiff|wma)""")
    private val platformIdPattern = Regex("""(?i)(?:_+\d{7,15}_soundcloud|_+[A-Za-z0-9_-]{11}_youtube)\.(?:mp3|wav|flac|m4a|aac|ogg|opus)$""")
    private val versionWordPattern = Regex("""(?i)\b(?:mix|edit|version|dub|remix|bootleg|rework)\s*$""")
    private val dottedNumberPattern = Regex("""^\d{1,3}[.)]\s+""")
    private val qualityPattern = Regex("""(?i)[(\[]\s*(?:hq|hd|4k|1080p|720p|official)\s*[)\]]\s*$""")
    private val numericNamePattern = Regex("""\d{2,3}""")
    private val punctuationPattern = Regex("""[&+/;()\[\]]""")
    private val commaPattern = Regex("""\s*,\s*""")
    private val spacePattern = Regex("""\s+""")
    private val underscoreNumberPattern = Regex("""^\d{1,3}_+""")

    private val possibleJoin = Regex("""\s+[&+]\s+""")
    private val separator = Regex("""\s+[-–—]\s+""")

    fun missing(s: String) = MetadataTextRules.missing(s)
    fun cleanTitle(s: String) = TagAuditTextCleanup.title(s)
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
        // "Midnight Dream - Kygo Remix" is title + version, not artist + title.
        val bareVersion = title.replace(editionSuffixPattern,"").trim()
        if (!bareVersion.contains('(') && !bareVersion.contains('[') &&
            (MetadataTextRules.versionCredit(bareVersion) != null ||
                bareVersion.matches(genericVersionPattern))) return null
        return PairCandidate(artist, title)
    }

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()): List<TagAuditFinding> = buildList {
        fun finding(field: String, before: String, proposed: String?, reason: String,
                    confidence: TagAuditConfidence = TagAuditConfidence.REVIEW) {
            add(TagAuditFinding(field, before, proposed, reason, confidence))
        }
        val clean = cleanTitle(MetadataTextRules.decodeImportEntities(track.title))
        val file = cleanTitle(MetadataTextRules.decodeImportEntities(track.filename))
        fun numbered(value: String) = value.replace(trackNumberPattern, "")
        val fromTitle = split(numbered(clean))
        val plainFile = split(numbered(file))
        // A bare track-number prefix is ambiguous (e.g. 2 Unlimited).
        // Strip it from the filename only when the complete artist prefix
        // agrees with the indexed title and the unstripped prefix does not.
        val spacedNumber = spacedNumberPattern.find(file)
        val numberedFile = spacedNumber?.let { split(file.substring(it.range.last+1)) }
        fun indexedName(name: String) = track.artist.split(';').any { same(it,name) } ||
            evidence.canonicalName(name,track) != null
        val numberNames = numberedFile?.let {
            TagAuditCreditRules.explicitFeatureCredits(it.artist,::indexedName) ?: TagAuditCreditRules.names(it.artist,::indexedName)
        }.orEmpty()
        val numberPrimaryKnown = numberNames.isNotEmpty() && numberNames.all(::indexedName)
        val currentNumberPrimary = numberNames.any { name -> track.artist.split(';').any { same(it,name) } }
        val numberRole = fromTitle?.let { TagAuditRemixRules.fromTitle(it.title,::indexedName) }
        val currentNumberRole = numberRole != null && track.artist.split(';').all {
            same(it,numberRole.name) || TagAuditCreditRules.overlapsCompound(it,numberRole.name)
        }
        val numberPlaceholder = key(track.artist) in setOf("various artists","various","va")
        val numberCorroborated = (numberPrimaryKnown && (numberPlaceholder || currentNumberPrimary || currentNumberRole)) ||
            (numberPlaceholder && evidence.trustedLiteralImport(track))
        val fromFile = if (fromTitle != null && numberedFile != null && numberCorroborated &&
            same(fromTitle.artist,numberedFile.artist) && !same(fromTitle.artist,plainFile?.artist.orEmpty()))
            numberedFile else plainFile
        val indexedMissingTitle = missing(track.title) || same(track.title, track.filename) ||
            (fromFile != null && same(clean, file))
        val indexedMissingArtist = missing(track.artist)
        val channelLike = MetadataTextRules.channel.containsMatchIn(track.artist.trim())
        val corroborated = fromTitle != null && fromFile != null &&
            same(fromTitle.artist, fromFile.artist) && same(fromTitle.title, fromFile.title)
        val currentCredits = track.artist.split(';').map(String::trim)
        fun known(name: String) = currentCredits.any { same(it, name) } || evidence.canonicalName(name,track) != null || evidence.repeatedLiteralName(name) || evidence.recurringRoleParticipant(name)
        fun creditsOf(value: String): List<String>? {
            val text = TagAuditTextCleanup.artistText(value,::known)
            if (looseAmpPattern.containsMatchIn(text) ||
                TagAuditTextCleanup.hasLink(text) ||
                bracketVersionPattern.containsMatchIn(text)) return null
            return (TagAuditCreditRules.explicitFeatureCredits(text, ::known)
                ?: TagAuditCreditRules.names(text, ::known))?.map { evidence.canonicalName(it,track) ?: it }
        }
        val embeddedCredits = fromTitle?.let { creditsOf(it.artist) }
        // A terminal punctuation difference in the same complete, corroborated
        // filename/title credit is not an additional performer (BUNT / Bunt.).
        fun sameCredit(a: String, b: String) = same(a,b) ||
            (corroborated && same(a.trim().removeSuffix("."),b.trim().removeSuffix(".")))
        val artistMatches = fromTitle != null && (sameCredit(track.artist, fromTitle.artist) ||
            (embeddedCredits != null && embeddedCredits.all { credit -> currentCredits.any { sameCredit(it, credit) } }))
        // A filename-like title may already contain the right performers.
        // Confirm the embedded performer independently against indexed credits
        // or explicit named remix attribution, never just a matching filename.
        val explicitRemix = fromTitle?.let { TagAuditRemixRules.fromTitle(it.title, ::known) }
        val remixMatches = explicitRemix?.let { credit ->
            TagAuditCreditRules.names(credit.name, ::known)?.let { names ->
                names.isNotEmpty() && currentCredits.all { current -> names.any { same(it, current) } }
            }
        } == true
        val embeddedKnown = embeddedCredits != null && embeddedCredits.all(::known)
        val peerConfirmed = corroborated && fromTitle != null && embeddedCredits != null &&
            evidence.matchesIndexedRecording(track,fromTitle.title,embeddedCredits)
        val primaryInPrefix = embeddedCredits != null && currentCredits.any { current ->
            embeddedCredits.any { sameCredit(it,current) }
        }
        // A named feature attached to an already indexed primary performer
        // is not an uploader replacement. Other collaboration joins still
        // require independently supported components.
        val explicitPrefix = fromTitle != null && primaryInPrefix &&
            (embeddedKnown || TagAuditCreditRules.explicitFeatureCredits(fromTitle.artist,::known) != null)
        val fileHasPrefix = fromTitle != null && fromFile != null &&
            sameCredit(fromTitle.artist,fromFile.artist)
        val fileTitlePrefix = fileHasPrefix && fromFile != null && fromTitle != null &&
            key(fromFile.title).length >= 12 && key(fromTitle.title).startsWith(key(fromFile.title)) &&
            key(fromFile.title) != key(fromTitle.title)
        val fileIsTitleOnly = fromTitle != null &&
            same(numbered(file),fromTitle.title)
        val literalFilename = same(track.title,track.filename) &&
            track.title.trim().matches(audioExtPattern)
        val trustedPrefix = (artistMatches || explicitPrefix) && (corroborated || fileHasPrefix || fileIsTitleOnly)
        val roleNames = explicitRemix?.let { TagAuditCreditRules.names(it.name,::known) }.orEmpty()
        val explicitlyNamedCurrentRemixer = explicitRemix != null && currentCredits.isNotEmpty() &&
            currentCredits.all { current -> roleNames.any { same(it,current) } ||
                TagAuditCreditRules.overlapsCompound(explicitRemix.name,current) }
        val truncatedRoleImport = embeddedKnown && fileTitlePrefix && explicitlyNamedCurrentRemixer
        val versionMatchesCurrent = remixMatches && corroborated && explicitRemix?.clear == true
        // Explicit named edits are role evidence, not automatically a TPE4
        // remix. Retain the indexed editor and full title in the proposal.
        val currentEditor = fromTitle != null && corroborated &&
            currentCredits.size == 1 && Regex("""(?i)[(\[]\s*${Regex.escape(currentCredits.single())}\s+edit\s*[)\]]""")
                .containsMatchIn(fromTitle.title)
        val literalRoleImport = literalFilename && corroborated && (versionMatchesCurrent || currentEditor) &&
            fromTitle != null && TagAuditCreditRules.cleanLiteralNames(fromTitle.artist,::known) != null &&
            fromTitle.title.isNotBlank()
        val platformImport = corroborated && embeddedKnown &&
            platformIdPattern.containsMatchIn(track.filename)
        val exactLiteralTitle = (literalFilename || platformImport) && corroborated && embeddedKnown &&
            fromTitle != null && !MetadataTextRules.channel.containsMatchIn(fromTitle.artist) &&
            !TagAuditTextCleanup.hasLink(fromTitle.artist)
        val placeholderCredit = key(track.artist) in setOf("various artists","various","va")
        val cohortImport = evidence.trustedLiteralImport(track) && fromTitle != null &&
            TagAuditCreditRules.cleanLiteralNames(fromTitle.artist,::known) != null &&
            corroborated && !TagAuditTextCleanup.hasLink(fromTitle.title) &&
            !MetadataTextRules.looseMarker.containsMatchIn(fromTitle.title)
        val verifiedPlaceholder = placeholderCredit && (embeddedKnown || cohortImport) && corroborated &&
            fromTitle != null && !MetadataTextRules.channel.containsMatchIn(fromTitle.artist) &&
            !TagAuditTextCleanup.hasLink(fromTitle.artist) &&
            !MetadataTextRules.looseMarker.containsMatchIn(fromTitle.title) &&
            !TagAuditTextCleanup.hasLink(fromTitle.title)
        // A literal filename stored in TIT2 is an import artefact. An exact
        // complete split with a compilation placeholder can establish the title
        // text without declaring the recovered performer independently verified.
        val filenameTitle = placeholderCredit && corroborated && fromTitle != null &&
            same(track.title,track.filename) &&
            track.title.trim().matches(audioExtPattern) &&
            fromTitle.artist.any(Char::isLetter) &&
            !MetadataTextRules.channel.containsMatchIn(fromTitle.artist) &&
            !TagAuditTextCleanup.hasLink(fromTitle.artist) &&
            !MetadataTextRules.looseMarker.containsMatchIn(fromTitle.artist) &&
            !fromTitle.artist.contains('_')
        // A version-labelled left side can be a reversed title/artist pair.
        // Never suggest a recording title as the Artist.
        val reversed = fromTitle != null && corroborated && placeholderCredit &&
            bracketVersionPattern.containsMatchIn(fromTitle.artist) &&
            creditsOf(fromTitle.title)?.all(::known) == true
        // A known artist on the right with an unsupported left credit is
        // a plausible reversed import, not evidence that the song is an artist.
        // Unlike explicit version-labelled reversal, keep this manual.
        val possibleReversal = fromTitle != null && corroborated && !artistMatches &&
            !placeholderCredit && !literalFilename && !indexedMissingArtist &&
            !embeddedKnown && !explicitPrefix && !remixMatches &&
            TagAuditCreditRules.cleanLiteralNames(fromTitle.artist,::known)?.size == 1 &&
            creditsOf(fromTitle.title)?.let { it.size == 1 && it.all(::known) } == true
        val reversedShape = fromTitle != null &&
            bracketVersionPattern.containsMatchIn(fromTitle.artist)
        // A numbered album filename may repeat a genuine title containing
        // a dash. Without independent artist/role evidence its left side
        // is not an embedded performer (e.g. Hey Honey - I'm Packin' You In!).
        val numberedTitleOnly = file != numbered(file) && same(numbered(file),clean) &&
            !literalFilename && !placeholderCredit && !indexedMissingArtist && !channelLike &&
            !artistMatches && !embeddedKnown && !remixMatches && !explicitPrefix
        // A named/generic dash mix is a version label, not a second track.
        val dashMix = fromTitle != null && !artistMatches && !embeddedKnown &&
            !placeholderCredit && !indexedMissingArtist && !channelLike &&
            versionWordPattern.containsMatchIn(fromTitle.title)
        val uploaderAlias = fromTitle != null && corroborated && embeddedKnown &&
            currentCredits.size == 1 && (key(track.artist) == key(fromTitle.artist)+"videos" ||
                key(track.artist) == key(fromTitle.artist)+"vevo" || TagAuditTextCleanup.isStandaloneSite(track.artist)) &&
            !remixMatches
        val paired = when {
            dashMix -> null
            numberedTitleOnly -> null
            reversed || possibleReversal -> PairCandidate(fromTitle!!.title,fromTitle.artist)
            reversedShape -> null
            fromTitle != null && (artistMatches || explicitPrefix || corroborated || truncatedRoleImport || channelLike || indexedMissingArtist) -> fromTitle
            indexedMissingTitle -> fromFile
            else -> null
        }
        if (paired != null) {
            fun isPollutedOldCredit(old: String): Boolean {
                if (!TagAuditTextCleanup.hasLink(old) || !corroborated || creditsOf(paired.artist)?.all(::known) != true) return false
                if (TagAuditTextCleanup.isStandaloneSite(old)) return true
                val embedded = split(cleanTitle(old)) ?: return false
                return same(embedded.title,paired.title) &&
                    creditsOf(embedded.artist)?.all { name -> creditsOf(paired.artist)?.any { same(it,name) } == true } == true
            }
            val polluted = currentCredits.filter(::isPollutedOldCredit)
            finding("Title", track.title, paired.title,
                "Embedded artist/title or filename fallback; preserve recording version",
                if (!possibleReversal && (trustedPrefix || peerConfirmed || truncatedRoleImport || versionMatchesCurrent || exactLiteralTitle || currentEditor || uploaderAlias || ((artistMatches || (remixMatches && embeddedKnown) || verifiedPlaceholder || filenameTitle || reversed || polluted.isNotEmpty()) && corroborated)) && !MetadataTextRules.looseMarker.containsMatchIn(paired.title) &&
                    !TagAuditTextCleanup.hasLink(paired.title)) TagAuditConfidence.CLEAR_TEXT
                else TagAuditConfidence.REVIEW)
            if (indexedMissingArtist || !artistMatches && (corroborated || truncatedRoleImport || explicitPrefix && (fileHasPrefix || fileIsTitleOnly) || channelLike || indexedMissingTitle)) {
                // Never propose replacing multiple existing credits or a compound inferred name.
                val candidate = creditsOf(paired.artist)?.takeUnless {
                    MetadataTextRules.channel.containsMatchIn(paired.artist)
                }?.let { names ->
                    val remix = TagAuditRemixRules.fromTitle(paired.title, ::known)?.name
                    val generic = indexedMissingArtist || channelLike || uploaderAlias ||
                        key(track.artist) in setOf("various artists", "various", "va")
                    // A matching full recording is strong evidence for the
                    // literal primary credit, not proof an extra old credit is
                    // wrong. Offer the clean peer credit for manual review.
                    val peerConflict = peerConfirmed && !artistMatches && !explicitPrefix && !remixMatches && !currentEditor && !truncatedRoleImport
                    val existing = if (generic || peerConflict) emptyList() else currentCredits.filterNot { it in polluted }
                    // A legacy uploader may be the actual remixer. Preserve it
                    // and all current non-placeholder credits in the proposal.
                    (names + existing.filterNot { old -> names.any { sameCredit(it,old) } } +
                        listOfNotNull(remix?.takeIf(::known)))
                        .distinctBy(::key).joinToString("; ")
                }
                finding("Artist", track.artist, candidate,
                    if (peerConfirmed && !artistMatches && !explicitPrefix && !remixMatches && !currentEditor && !truncatedRoleImport)
                        "Exact indexed artist and full recording title agree with filename; verify conflicting original artist credit"
                    else "Possible uploader or missing artist; preserve explicit recording credits",
                    if (!possibleReversal && candidate != null && ((explicitPrefix && (fileHasPrefix || fileIsTitleOnly)) || literalRoleImport || (truncatedRoleImport && remixMatches && explicitRemix?.clear == true) || (embeddedKnown && (currentEditor || versionMatchesCurrent || uploaderAlias)) || (corroborated && ((remixMatches && embeddedKnown) || verifiedPlaceholder || reversed || polluted.isNotEmpty()))) &&
                        !TagAuditTextCleanup.hasLink(paired.title) &&
                        !MetadataTextRules.looseMarker.containsMatchIn(paired.title)) TagAuditConfidence.CLEAR_TEXT
                    else TagAuditConfidence.REVIEW)
            }
        } else {
            if (indexedMissingTitle && (!dashMix || literalFilename)) {
                val balanced = clean.count { it == '(' } == clean.count { it == ')' } &&
                    clean.count { it == '[' } == clean.count { it == ']' }
                val versionDash = separator.find(clean)?.let { match ->
                    MetadataTextRules.versionCredit(clean.substring(match.range.last + 1), ::known) != null
                } == true
                val candidate = clean.takeIf { !missing(it) && balanced &&
                    (versionDash || dashMix || !separator.containsMatchIn(it)) }
                    ?.replace(dottedNumberPattern, "")?.trim()
                    ?.takeIf { it.isNotBlank() && it != track.title }
                finding("Title", track.title, candidate,
                    "Filename-like title; preserve complete version, verify any recovered text",
                    if (candidate != null && (candidate == clean || (same(track.title,track.filename) && !indexedMissingArtist && candidate == numbered(clean))) &&
                        track.title.trim().matches(audioExtPattern) &&
                        !TagAuditTextCleanup.hasLink(clean) &&
                        !MetadataTextRules.looseMarker.containsMatchIn(clean)) TagAuditConfidence.CLEAR_TEXT
                    else TagAuditConfidence.REVIEW)
            }
            else if (clean.isNotBlank() && clean != track.title) {
                val qualityWithFilename = fromFile != null && same(fromFile.title,clean) &&
                    creditsOf(fromFile.artist)?.all { name -> currentCredits.any { sameCredit(it,name) } } == true &&
                    qualityPattern.containsMatchIn(track.title)
                val onlyExplicit = (clean == TagAuditTextCleanup.safeTitle(track.title) || qualityWithFilename) &&
                    !MetadataTextRules.looseMarker.containsMatchIn(clean) && !TagAuditTextCleanup.hasLink(clean)
                finding("Title", track.title, clean, "Possible download or formatting suffix",
                    if (onlyExplicit) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW)
            } else if (MetadataTextRules.cleanDisplayWhitespace(track.title) != track.title) {
                finding("Title", track.title, MetadataTextRules.cleanDisplayWhitespace(track.title),
                    "Normalize redundant whitespace; preserve spelling and version",
                    if (TagAuditTextCleanup.hasLink(track.title)) TagAuditConfidence.REVIEW else TagAuditConfidence.CLEAR_TEXT)
            } else if (MetadataTextRules.looseMarker.containsMatchIn(track.title) || TagAuditTextCleanup.hasLink(track.title) || track.title.contains('_') ||
                MetadataTextRules.emptyBracket.containsMatchIn(track.title) || MetadataTextRules.white.replace(track.title, " ") != track.title) {
                finding("Title", track.title, null, "Possible import or formatting artefact; verify intended title")
            } else if (fromTitle == null && separator.containsMatchIn(clean) &&
                (channelLike || indexedMissingArtist || (same(clean, file) && !dashMix))) {
                finding("Title", track.title, null, "Ambiguous artist/title separators; manual review")
            }
            if (indexedMissingArtist) {
                val candidate = fromFile?.takeIf { same(it.title, clean) }?.artist
                finding("Artist", track.artist, candidate, "Missing artist; filename candidate requires verification")
            } else if (channelLike) {
                finding("Artist", track.artist, null, "Possible YouTube channel or Topic credit; verify actual performers")
            } else if (!numberedTitleOnly && fromFile != null && same(fromFile.title, clean) &&
                !same(track.artist, fromFile.artist) &&
                track.artist.split(';').size == 1 && !evidence.knownElsewhere(track.artist, track) &&
                !MetadataTextRules.hasRemixMarker(track.title) &&
                MetadataTextRules.featuredCredits(track.title).isEmpty() &&
                TagAuditCreditRules.explicitFeatureCredits(track.artist, ::known) == null &&
                MetadataTextRules.decodeImportEntities(track.artist) == track.artist &&
                !track.artist.contains(',')) {
                finding("Artist", track.artist, null, "Artist differs from filename credit; may be uploader or alternate credit")
            }
        }
        if (!indexedMissingArtist && none { it.field == "Artist" }) {
            val credits = track.artist.split(';').map(String::trim)
            val explicit = credits.map { credit ->
                TagAuditCreditRules.explicitFeatureCredits(credit, ::known)
            }
            if (explicit.any { it != null }) {
                val normalized = credits.flatMapIndexed { i, credit -> explicit[i] ?: listOf(credit) }
                    .distinctBy(::key).joinToString("; ")
                finding("Artist", track.artist, normalized,
                    "Explicit featuring delimiter in Artist; preserve named credits", TagAuditConfidence.CLEAR_TEXT)
            } else if (TagAuditTextCleanup.artistText(track.artist,::known) != track.artist) {
                val decoded = TagAuditTextCleanup.artistText(track.artist,::known)
                finding("Artist", track.artist, creditsOf(decoded)?.joinToString("; ") ?: decoded,
                    "Decode imported HTML ampersand entity", TagAuditConfidence.CLEAR_TEXT)
            }
            val commaCredits = credits.filter { ',' in it }
            if (commaCredits.isNotEmpty() && none { it.field == "Artist" }) {
                val featured = MetadataTextRules.featuredCredits(track.title)
                    .flatMap { TagAuditCreditRules.names(it, ::known) ?: emptyList() }.map(::key).toSet()
                val remixers = TagAuditRemixRules.fromTitle(track.title, ::known)
                    ?.let { TagAuditCreditRules.names(it.name, ::known) }.orEmpty().map(::key).toSet()
                val explicit = featured + remixers
                val parts = commaCredits.associateWith { it.split(',').map(String::trim) }
                fun simpleList(pieces: List<String>): Boolean = pieces.size in 2..8 && pieces.all { name ->
                    !missing(name) && (name.any(Char::isLetter) || name.matches(numericNamePattern)) &&
                        !name.contains(punctuationPattern) &&
                        !MetadataTextRules.explicitJoin.containsMatchIn(name) &&
                        !MetadataTextRules.channel.containsMatchIn(name) &&
                        !TagAuditTextCleanup.hasLink(name)
                }
                fun fileCorroborates(whole: String): Boolean {
                    val fileWithoutNumber = numbered(file)
                    val pair = split(fileWithoutNumber)
                    if (pair != null && same(pair.artist,whole) && same(pair.title,clean)) return true
                    // Some downloads flatten the exact complete credit and
                    // title to underscores without a dash. Compare only.
                    fun importKey(value: String) = key(value.replace('_',' '))
                        .replace(commaPattern,", ").replace(spacePattern," ")
                    return file.contains('_') &&
                        importKey(numbered(file.replace(underscoreNumberPattern,""))) == importKey("$whole $clean")
                }
                fun corroborated(pieces: List<String>) = pieces.all { name ->
                    known(name) || key(name) in explicit
                } || pieces.drop(1).all { key(it) in featured } ||
                    (simpleList(pieces) && (
                        // A known/recurring artist with a different partner,
                        // plus the same complete filename credit and title.
                        (pieces.any { known(it) || evidence.recurringCollaborator(it) || key(it) in explicit } &&
                            fileCorroborates(pieces.joinToString(", "))) ||
                        // Multiple varying collaborations independently support
                        // the list syntax even when the filename has underscores.
                        pieces.any { evidence.recurringCollaborator(it) } &&
                            pieces.any(::known)
                    ))
                // Do not automatically split genuine compound names. Where the
                // parts are not corroborated, expose the comma conversion for review.
                val eligible = parts.filter { (whole, pieces) ->
                    (!evidence.knownElsewhere(whole, track) ||
                        (pieces.size == 2 && key(pieces.last()) in featured)) &&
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
                TagAuditCreditRules.names(credit) { evidence.canonicalName(it,track) != null }
                    ?.takeIf { it.size > 1 }?.map { evidence.canonicalName(it,track) ?: it }
            }
            val proposed = if (suspect.isNotEmpty() && splits.values.all { it != null }) {
                credits.flatMap { splits[it] ?: listOf(it) }.distinctBy(::key).joinToString("; ")
            } else null
            if (any { it.field == "Artist" }) {
                // Already proposed a comma normalization; never emit a competing Artist change.
            } else if (proposed != null) {
                finding("Artist", track.artist, proposed, "Separate credits independently occur in GMMP; preserve known compound names", TagAuditConfidence.CLEAR_TEXT)
            } else if (suspect.any { MetadataTextRules.explicitJoin.containsMatchIn(it) } ||
                (track.artist.contains('_') && !evidence.knownElsewhere(track.artist, track)) || track.artist.contains('\n') ||
                MetadataTextRules.white.replace(track.artist, " ") != track.artist.trim() ||
                TagAuditTextCleanup.hasLink(track.artist) || MetadataTextRules.looseMarker.containsMatchIn(track.artist)) {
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
