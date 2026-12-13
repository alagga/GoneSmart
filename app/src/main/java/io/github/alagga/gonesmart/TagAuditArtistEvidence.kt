package io.github.alagga.gonesmart

import java.util.Locale

/** Evidence from the same fresh GMMP catalogue, not a global artist whitelist. */
internal class TagAuditArtistEvidence(tracks: List<TagAuditTrack> = emptyList()) {
    private fun key(s: String) = s.trim().lowercase(Locale.ROOT)
    private val counts = mutableMapOf<String, Int>()
    private val commaPartners = mutableMapOf<String, MutableSet<String>>()
    private val aliases = mutableMapOf<String, MutableMap<String,String>>()
    private val remixTitles = mutableMapOf<String, MutableSet<String>>()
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
            }
            val title = TagAuditTextCleanup.title(track.title)
            val remix = MetadataTextRules.remixerCreditFromTitle(title)
            if (remix != null && !TagAuditTextCleanup.hasLink(remix.name)) {
                val base = title.substringBeforeLast('(').substringBeforeLast('[').trim()
                if (base.isNotBlank()) remixTitles.getOrPut(key(remix.name)) { mutableSetOf() }
                    .add(key(track.artist)+"|"+key(base))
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
    fun recurringRemixCredit(name: String): Boolean = (remixTitles[key(name)]?.size ?: 0) >= 2

    fun knownElsewhere(name: String, track: TagAuditTrack): Boolean {
        val k = key(name)
        val own = track.artist.split(';').any { key(it) == k }
        return (counts[k] ?: 0) > if (own) 1 else 0
    }
}
