package io.github.alagga.gonesmart

/** Evidence from the same fresh GMMP catalogue, not a global artist whitelist. */
internal class TagAuditArtistEvidence(tracks: List<TagAuditTrack> = emptyList()) {
    private val diacriticsPattern = Regex("""\p{M}+""")

    private fun key(s: String) = MetadataTextRules.key(java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFC))
    private val counts = mutableMapOf<String, Int>()
    private val recordings = mutableMapOf<Pair<String,Set<String>>,MutableSet<String>>()
    private val commaPartners = mutableMapOf<String, MutableSet<String>>()
    private val compilationPairs = mutableMapOf<String, MutableList<Pair<String,String>>>()
    private val trustedCompilations = mutableSetOf<String>()
    private val rolePartners = mutableMapOf<String, MutableMap<String,MutableSet<String>>>()
    private val explicitJoin = Regex("""(?i)\s+(?:vs\.?|versus|x|meets)\s+""")
    private val pairJoin = Regex("""(?i)\s+(?:&|\+|and|vs\.?|versus|x|meets)\s+""")
    private val volume = Regex("""(?i)^(.+?)\s+vol(?:ume)?\.?\s*\d{1,4}(?:\s+cd\s*\d+)?$""")
    private val bareTrackNumber = Regex("""^\d{1,3}\s+""")
    private val audioFilename = Regex("""(?i).+\.(mp3|wav|flac|m4a|aac|ogg|opus|aiff|wma)""")
    private val folderMarker = Regex("""(?i)\b(?:vol(?:ume)?\.?\s*\d+|compilation|sampler|collection)\b""")
    private val aliases = mutableMapOf<String, MutableMap<String,String>>()
    private val remixTitles = mutableMapOf<String, MutableSet<String>>()
    private val literalNames = mutableMapOf<String, MutableSet<String>>()
    private val confirmedRoleNames = mutableMapOf<String, MutableSet<String>>()
    private val stemsByTrack = mutableMapOf<String,String>()
    private val explicitCollaborations = mutableMapOf<String, MutableSet<String>>()
    private val accentAliases = mutableMapOf<String, MutableSet<String>>()
    private val namedJoin = Regex("""(?i)[&,+/;]|\s+(?:and|vs\.?|versus|x|meets|with|pres\.?|presents)\s+""")
    private val editionName = Regex("""(?i)['’]s\s+|\b(?:remix|bootleg|mix|edit|official|festival|hardstyle|dnb|version|vip|download|edition|unknown|presents|pres)\b""")
    private val atomicAmpersand = Regex("""[\p{L}\p{N}.!_-]+&[\p{L}\p{N}.!_-]+""")
    private val timeLabel = Regex("""(?i)(?:^|\s)(?:[1-9]|1[0-2])\s*(?:am|pm)$""")
    private val initialDot = Regex("""(?i)(?<=^|\s)([a-z]{1,3})\.(?=\s|$)""")
    private val pairSeparator = Regex("""\s+[-–—]\s+""")
    private fun literalKey(name: String) = key(name)
    private fun folded(name: String) = java.text.Normalizer.normalize(literalKey(name),java.text.Normalizer.Form.NFD)
        .replace(diacriticsPattern,"")
    private fun literalName(name: String): Boolean = name.any(Char::isLetter) &&
        (!namedJoin.containsMatchIn(name) || atomicAmpersand.matches(name)) &&
        !editionName.containsMatchIn(name) && !timeLabel.containsMatchIn(name) &&
        !TagAuditRemixRules.isGenericRole(name) && !TagAuditRemixRules.hasEditionTail(name) &&
        name.none { it in "\"“”" } && !TagAuditTextCleanup.hasLink(name) &&
        !MetadataTextRules.channel.containsMatchIn(name) && !MetadataTextRules.missing(name) &&
        !name.contains('_') && name.none { it in "[]()" } && !name.contains(" - ")
    private fun recordLiteral(name:String, recording:String) {
        if (literalName(name)) literalNames.getOrPut(literalKey(name)) { mutableSetOf() }.add(recording)
    }
    private fun collaborationKey(parts: List<String>) = parts.joinToString("\u0000",transform=::literalKey)
    private val andJoin = Regex("""(?i)\s+and\s+""")
    private val spacedJoin = Regex("""\s*([&+])\s*""")
    private fun aliasKey(name: String) = key(name)
        .replace(andJoin, "&")
        .replace(initialDot,"$1")
        .replace(spacedJoin, "$1")
    private fun indexedCredits(track: TagAuditTrack) = (track.artist.split(';') + track.albumArtist.split(';'))
        .map(String::trim).filter { !MetadataTextRules.missing(it) && key(it) !in setOf("various artists","various","va") &&
            !TagAuditTextCleanup.hasLink(it) && !MetadataTextRules.channel.containsMatchIn(it) }.distinctBy(::key)
    private fun literalFilenameMatches(track: TagAuditTrack, title: String, file: String): Boolean =
        MetadataTextRules.same(title,file) || (folderMarker.containsMatchIn(track.album) &&
            bareTrackNumber.find(file)?.let { MetadataTextRules.same(title,file.substring(it.range.last+1)) } == true)
    private fun titleStem(track: TagAuditTrack): String {
        val clean = TagAuditTextCleanup.title(track.title)
        // Remove a literal import prefix only when the complete filename
        // corroborates it; do not strip arbitrary legitimate title dashes.
        val pair = pairSeparator.split(clean,limit=3)
        val stem = if (pair.size == 2 && MetadataTextRules.same(clean,TagAuditTextCleanup.title(track.filename))) pair[1] else clean
        return literalKey(stem.substringBefore('(').substringBefore('[').trim())
    }
    private fun recordRole(name: String, recording: String) {
        if (literalName(name) && recording.isNotBlank())
            confirmedRoleNames.getOrPut(literalKey(name)) { mutableSetOf() }.add(recording)
    }
    init {
        // GMMP's artists table, joined via both track and album credits.
        // No external/hardcoded names, no inferred fragments in this index.
        for (track in tracks) for (credit in indexedCredits(track)) {
            aliases.getOrPut(aliasKey(credit)) { mutableMapOf() }.putIfAbsent(key(credit),credit)
            accentAliases.getOrPut(folded(credit)) { mutableSetOf() }.add(literalKey(credit))
            counts[key(credit)] = (counts[key(credit)] ?: 0) + 1
        }
        for (track in tracks) {
            val title = TagAuditTextCleanup.title(track.title)
            val primary = track.artist.split(';').map(String::trim)
            // Exact indexed title and artist-set only, no fuzzy/base-title
            // match and no album artists used as recording performers.
            if (!MetadataTextRules.missing(track.title) && !TagAuditTextCleanup.hasLink(track.title) &&
                primary.all { !MetadataTextRules.missing(it) && key(it) !in setOf("various artists","various","va") &&
                    !TagAuditTextCleanup.hasLink(it) && !MetadataTextRules.channel.containsMatchIn(it) }) {
                recordings.getOrPut(key(track.title) to primary.map(::key).toSet()) { mutableSetOf() }.add(track.key)
            }
            val remix = MetadataTextRules.remixerCreditFromTitle(title)
            // Collapse alternate copies/editions of the same title before
            // counting independent occurrences. Never use an ambiguous '&'
            // compound to manufacture evidence for its individual words.
            val literalImport = key(track.artist) in setOf("various artists","various","va") &&
                audioFilename.matches(track.filename.trim()) && literalFilenameMatches(track,title,TagAuditTextCleanup.title(track.filename))
            val pair = if (literalImport) pairSeparator.split(title,limit=3) else emptyList()
            val sourceTitle = if (pair.size == 2) pair[1] else title
            val recording = literalKey(sourceTitle.substringBefore('(').substringBefore('[').trim())
            val file = TagAuditTextCleanup.title(track.filename)
            val fullTitleInFile = MetadataTextRules.same(title,file) || pairSeparator.findAll(file).any {
                MetadataTextRules.same(file.substring(it.range.last+1),title)
            }
            val stem = titleStem(track)
            stemsByTrack[track.key] = stem
            if (recording.isNotBlank()) {
                if (remix != null && !TagAuditTextCleanup.hasLink(remix.name)) {
                    remixTitles.getOrPut(key(remix.name)) { mutableSetOf() }.add(recording)
                    if (remix.clear || atomicAmpersand.matches(remix.name)) recordLiteral(remix.name,recording)
                    // A plain explicit role on another distinct recording,
                    // corroborated by the full filename, can support spelling.
                    // Never manufacture names from an unverified ampersand.
                    if (remix.clear && fullTitleInFile) recordRole(remix.name,stem)
                    TagAuditCreditRules.explicitCollaborationParts(remix.name)?.let { parts ->
                        explicitCollaborations.getOrPut(collaborationKey(parts)) { mutableSetOf() }.add(recording)
                    }
                }
                MetadataTextRules.featuredCredits(sourceTitle).forEach {
                    recordLiteral(it,recording)
                    if (fullTitleInFile) recordRole(it,stem)
                }
                if (pair.size == 2) {
                    val primary = pair[0].trim()
                    recordLiteral(primary,recording)
                    if (audioFilename.matches(track.filename.trim()) && folderMarker.containsMatchIn(track.album))
                        compilationPairs.getOrPut(key(track.album)) { mutableListOf() }.add(primary to recording)
                }
                // Varying explicit partners on different songs corroborate
                // a participant, not the individual words of an artist name.
                if (remix != null) {
                    val parts = pairJoin.split(remix.name).map(String::trim)
                    val explicit = explicitJoin.containsMatchIn(remix.name)
                    if (fullTitleInFile && parts.size == 2 && aliases[aliasKey(remix.name)] == null && parts.all(::literalName)) {
                        for (part in parts) for (other in parts.filterNot { literalKey(it)==literalKey(part) }) {
                            // A plain ampersand only supports a participant when
                            // the other complete artist is independently indexed.
                            // Two different such partners on different titles
                            // are required; never split an indexed whole group.
                            if (explicit || aliases[aliasKey(other)]?.size == 1)
                                rolePartners.getOrPut(literalKey(part)) { mutableMapOf() }
                                    .getOrPut(literalKey(other)) { mutableSetOf() }.add(recording)
                        }
                    }
                }
            }
            for (credit in track.artist.split(';').distinct()) {
                val parts = credit.split(',').map(::key)
                if (parts.size in 2..8 && parts.none(String::isBlank)) {
                    for (part in parts) commaPartners.getOrPut(part) { mutableSetOf() }
                        .addAll(parts.filterNot { it == part })
                }
            }

        }
        // The album's exact literal filename convention must already be
        // corroborated on several distinct tracks with indexed artists.
        // This verifies the import structure, never the recording identity.
        val familyEvidence = mutableMapOf<String, MutableList<Pair<String,List<Pair<String,String>>>>>()
        for ((album, rows) in compilationPairs) {
            val distinct = rows.distinctBy { it.second }
            val verified = distinct.count { (name,_) ->
                literalName(name) && (counts[key(name)] ?: 0) > 0
            }
            if (distinct.size >= 5 && verified >= 3 && verified * 4 >= distinct.size)
                trustedCompilations.add(album)
            // Transfer a demonstrated filename convention between numbered
            // volumes only; require evidence in the target volume as well.
            val family = volume.matchEntire(album)?.groupValues?.get(1)
            if (family != null && verified >= 1)
                familyEvidence.getOrPut(family) { mutableListOf() }.add(album to distinct)
        }
        for (volumes in familyEvidence.values) {
            val independent = volumes.filter { (album,_) -> album in trustedCompilations }
            val knownTitles = independent.flatMap { it.second }.filter { (name,_) ->
                literalName(name) && (counts[key(name)] ?: 0) > 0
            }.map { it.second }.distinct()
            if (independent.size >= 2 && knownTitles.size >= 8)
                volumes.filter { (_,rows) -> rows.size >= 2 }.forEach { trustedCompilations.add(it.first) }
        }
    }

    fun matchesIndexedRecording(track: TagAuditTrack, title: String, names: List<String>): Boolean =
        names.isNotEmpty() && recordings[key(title) to names.map(::key).toSet()]?.any { it != track.key } == true

    fun trustedLiteralImport(track: TagAuditTrack) = key(track.album) in trustedCompilations &&
        key(track.artist) in setOf("various artists","various","va") &&
        audioFilename.matches(track.filename.trim()) &&
        literalFilenameMatches(track,TagAuditTextCleanup.title(track.title),TagAuditTextCleanup.title(track.filename))

    fun recurringRoleParticipant(name: String): Boolean {
        val partners = rolePartners[literalKey(name)] ?: return false
        return partners.size >= 2 && partners.values.flatten().distinct().size >= 2
    }

    // Different partners across independent list-shaped catalogue credits
    // corroborate a recurring collaborator, not a single comma-name alias.
    fun recurringCollaborator(name: String): Boolean = (commaPartners[key(name)]?.size ?: 0) >= 2

    /** Exact names first; a unique ampersand spelling variant is allowed.
     * Conflicting variants or absence of other catalogue rows fail closed. */
    fun canonicalName(name: String, track: TagAuditTrack): String? {
        val entries = aliases[aliasKey(name)] ?: return null
        val exact = entries[key(name)]
        if (exact != null && knownElsewhere(exact,track)) return name
        val variant = entries.values.singleOrNull() ?: return null
        return variant.takeIf { knownElsewhere(it,track) }
    }
    fun independentRoleName(name: String, track: TagAuditTrack): Boolean =
        confirmedRoleNames[literalKey(name)]?.any { it != (stemsByTrack[track.key] ?: titleStem(track)) } == true
    fun repeatedLiteralName(name: String): Boolean = (literalNames[literalKey(name)]?.size ?: 0) >= 2
    fun repeatedExplicitCollaboration(name: String): List<String>? =
        TagAuditCreditRules.explicitCollaborationParts(name)?.takeIf {
            (explicitCollaborations[collaborationKey(it)]?.size ?: 0) >= 2
        }
    /** Narrow, same-track diacritic recovery only. Distinct indexed spellings
     * make the fold ambiguous; never do global accent-insensitive matching. */
    fun currentDiacriticName(name: String, track: TagAuditTrack): String? {
        val candidates = track.artist.split(';').map(String::trim).filter {
            folded(it) == folded(name) && literalKey(it) != literalKey(name)
        }.distinctBy(::literalKey)
        val candidate = candidates.singleOrNull() ?: return null
        return candidate.takeIf { accentAliases[folded(name)] == setOf(literalKey(it)) }
    }
    fun recurringRemixCredit(name: String): Boolean = (remixTitles[key(name)]?.size ?: 0) >= 2

    fun knownElsewhere(name: String, track: TagAuditTrack): Boolean {
        val k = key(name)
        val own = indexedCredits(track).any { key(it) == k }
        // Album artist on the same row is also an indexed artist-table
        // relation; do not infer identity from the album title itself.
        if (track.artist.split(';').none { key(it) == k } && track.albumArtist.split(';').any { key(it) == k } && own) return true
        return (counts[k] ?: 0) > if (own) 1 else 0
    }
}
