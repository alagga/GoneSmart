package io.github.alagga.gonesmart

/** Explicit genre lookup query, not verified recording identity.
 * No fuzzy title rewrite or speculative artist replacement. */
internal object TagAuditLookupPolicy {
    data class Query(val artist: String, val title: String, val evidence: String)

    fun query(track: TagAuditTrack, local: List<TagAuditFinding>,
              evidence: TagAuditArtistEvidence): Query? {
        fun value(field: String, original: String): String? {
            val findings = local.filter { it.field == field }
            if (findings.isEmpty()) return original
            return findings.singleOrNull()?.takeIf {
                it.confidence == TagAuditConfidence.CLEAR_TEXT && !it.proposed.isNullOrBlank()
            }?.proposed
        }
        val artist = value("Artist", track.artist)?.trim() ?: return null
        val title = value("Title", track.title)?.trim() ?: return null
        if (MetadataTextRules.missing(artist) || MetadataTextRules.missing(title) ||
            MetadataTextRules.key(artist) in setOf("various artists", "va", "various") ||
            MetadataTextRules.channel.containsMatchIn(artist) ||
            MetadataTextRules.linkMarker.containsMatchIn(artist) ||
            MetadataTextRules.linkMarker.containsMatchIn(title) ||
            MetadataTextRules.looseMarker.containsMatchIn(title)) return null
        val credits = artist.split(';').map(String::trim).filter(String::isNotBlank)
            .distinctBy(MetadataTextRules::key)
        if (credits.isEmpty()) return null
        // The GMMP aggregate may not retain primary-artist order. Only
        // narrow the query when explicit feature/remix credits leave one
        // original performer; otherwise keep the complete indexed credit.
        fun known(name: String) = credits.any { MetadataTextRules.same(it, name) } ||
            evidence.knownElsewhere(name, track)
        val additional = MetadataTextRules.featuredCredits(title)
            .flatMap { TagAuditCreditRules.names(it, ::known).orEmpty() }.toMutableList()
        val remix = MetadataTextRules.remixerCreditFromTitle(title, ::known)
        if (remix?.clear == true) additional.addAll(TagAuditCreditRules.names(remix.name, ::known).orEmpty())
        val original = credits.filterNot { c -> additional.any { MetadataTextRules.same(c, it) } }
        val narrowed = credits.size > 1 && original.size == 1
        return Query(if (narrowed) original.single() else credits.joinToString("; "), title,
            if (narrowed) "explicit feature/remix evidence; full version retained"
            else if (artist != track.artist || title != track.title) "safe local text cleanup; full version retained"
            else "indexed identity")
    }
}
