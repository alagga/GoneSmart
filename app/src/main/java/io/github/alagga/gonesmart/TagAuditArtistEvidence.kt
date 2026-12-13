package io.github.alagga.gonesmart

import java.util.Locale

/** Evidence from the same fresh GMMP catalogue, not a global artist whitelist. */
internal class TagAuditArtistEvidence(tracks: List<TagAuditTrack> = emptyList()) {
    private fun key(s: String) = s.trim().lowercase(Locale.ROOT)
    private val counts = mutableMapOf<String, Int>()
    private val commaPartners = mutableMapOf<String, MutableSet<String>>()
    private val aliases = mutableMapOf<String, MutableMap<String,String>>()
    private val remixTitles = mutableMapOf<String, MutableSet<String>>()
    private val literalNames = mutableMapOf<String, MutableSet<String>>()
    private val explicitCollaborations = mutableMapOf<String, MutableSet<String>>()
    private val accentAliases = mutableMapOf<String, MutableSet<String>>()
    private val namedJoin = Regex("""(?i)[&,+/;]|\s+(?:and|vs\.?|versus|x|meets|with|pres\.?|presents)\s+""")
    private val editionName = Regex("""(?i)['’]s\s+|\b(?:remix|bootleg|mix|edit|official|festival|hardstyle|dnb|version|vip|download|edition|unknown|presents|pres)\b""")
    private val atomicAmpersand = Regex("""[\p{L}\p{N}.!_-]+&[\p{L}\p{N}.!_-]+""")
    private val pairSeparator = Regex("""\s+[-–—]\s+""")
    private fun literalKey(name: String) = MetadataTextRules.key(name)
    private fun folded(name: String) = java.text.Normalizer.normalize(literalKey(name),java.text.Normalizer.Form.NFD)
        .replace(Regex("""\p{M}+"""),"")
    private fun literalName(name: String): Boolean = name.any(Char::isLetter) &&
        (!namedJoin.containsMatchIn(name) || atomicAmpersand.matches(name)) &&
        !editionName.containsMatchIn(name) && !TagAuditTextCleanup.hasLink(name) &&
        !MetadataTextRules.channel.containsMatchIn(name) && !MetadataTextRules.missing(name) &&
        !name.contains('_') && name.none { it in "[]()" } && !name.contains(" - ")
    private fun recordLiteral(name:String, recording:String) {
        if (literalName(name)) literalNames.getOrPut(literalKey(name)) { mutableSetOf() }.add(recording)
    }
    private fun collaborationKey(parts: List<String>) = parts.joinToString("\u0000",transform=::literalKey)
    private val andJoin = Regex("""(?i)\s+and\s+""")
    private val spacedJoin = Regex("""\s*([&+])\s*""")
    private fun aliasKey(name: String) = MetadataTextRules.key(name)
        .replace(andJoin, "&")
        .replace(spacedJoin, "$1")
    init {
        for (track in tracks) {
            for (credit in track.artist.split(';').map(String::trim).filter(String::isNotBlank)) {
                if (!TagAuditTextCleanup.hasLink(credit))
                    aliases.getOrPut(aliasKey(credit)) { mutableMapOf() }.putIfAbsent(key(credit),credit)
                accentAliases.getOrPut(folded(credit)) { mutableSetOf() }.add(literalKey(credit))
            }
            val title = TagAuditTextCleanup.title(track.title)
            val remix = MetadataTextRules.remixerCreditFromTitle(title)
            // Collapse alternate copies/editions of the same title before
            // counting independent occurrences. Never use an ambiguous '&'
            // compound to manufacture evidence for its individual words.
            val literalImport = key(track.artist) in setOf("various artists","various","va") &&
                MetadataTextRules.same(track.title,track.filename)
            val pair = if (literalImport) pairSeparator.split(title,limit=3) else emptyList()
            val sourceTitle = if (pair.size == 2) pair[1] else title
            val recording = literalKey(sourceTitle.substringBefore('(').substringBefore('[').trim())
            if (recording.isNotBlank()) {
                if (remix != null && !TagAuditTextCleanup.hasLink(remix.name)) {
                    remixTitles.getOrPut(key(remix.name)) { mutableSetOf() }.add(recording)
                    if (remix.clear || atomicAmpersand.matches(remix.name)) recordLiteral(remix.name,recording)
                    TagAuditCreditRules.explicitCollaborationParts(remix.name)?.let { parts ->
                        explicitCollaborations.getOrPut(collaborationKey(parts)) { mutableSetOf() }.add(recording)
                    }
                }
                MetadataTextRules.featuredCredits(sourceTitle).forEach { recordLiteral(it,recording) }
                if (pair.size == 2) recordLiteral(pair[0].trim(),recording)
            }
            for (credit in track.artist.split(';').distinct()) {
                val parts = credit.split(',').map(::key)
                if (parts.size in 2..8 && parts.none(String::isBlank)) {
                    for (part in parts) commaPartners.getOrPut(part) { mutableSetOf() }
                        .addAll(parts.filterNot { it == part })
                }
            }
            track.artist.split(';').map(::key).filter(String::isNotBlank).distinct().forEach {
                counts[it] = (counts[it] ?: 0) + 1
            }
        }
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
        val own = track.artist.split(';').any { key(it) == k }
        return (counts[k] ?: 0) > if (own) 1 else 0
    }
}
