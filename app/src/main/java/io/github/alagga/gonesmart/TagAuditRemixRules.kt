package io.github.alagga.gonesmart

/** Catalogue-backed version modifier cleanup for audit only (not playback matching). */
internal object TagAuditRemixRules {
    private val modifiers = setOf(
        "killer","rolling","encore","speed","stadium","new generation extended fmif",
        "born to do it","work machine","at huggeland","lovefest","paradise garage",
        "private","82","festival trap","140","dance","hs","dark matter","2k17","2k23",
        "chester forever","tribal","arena","short","city life","kick some ass",
        "only 4 isi","sunset","sunrise","extended sunrise","ultra",
        "tribute","shiny summer","without papapow","orchestral","official",
        "edc vegas","endless summer","festival","whatz up","digital dreamin","house",
        "echoes of life","unreleased","4am","banging","juicy","directors cut late night antics",
        "main","downtempo dance","ultra miami","ultra edc","alternative","6am","handzup",
        "dnb","hardstyle","full","future xl","afro house","summer rave","atlanta with love",
        "jump & run","hands up for","hands up for electro","only 4 chrisi",
        "underwater","world","rockz ur face","vip","bday","new generation","drum and bass dnb"
    )
    private val punctuationOnly = Regex("""^[\p{P}\p{S}\s]+$""")
    fun normalize(credit: MetadataTextRules.Credit?, known: (String)->Boolean): MetadataTextRules.Credit? {
        val raw = credit?.name?.let(MetadataTextRules::cleanDisplayWhitespace) ?: return null
        if (punctuationOnly.matches(raw) || MetadataTextRules.missing(raw) ||
            raw.endsWith("&") || raw.endsWith("+") || raw.endsWith(",")) return null
        if (known(raw)) return credit.copy(name=raw,clear=true)
        fun proven(name: String): Boolean =
            known(name) || TagAuditCreditRules.names(name,known)?.let { it.size > 1 && it.all(known) } == true
        // Explicit possessive boundaries or a complete observed edition suffix.
        // Never shorten an arbitrary known first name (Prince Fatty etc.).
        val boundaries = raw.indices.reversed().filter { raw[it].isWhitespace() }
        for (i in boundaries) {
            val prefix = raw.substring(0,i).trim().removeSuffix("'s").removeSuffix("’s").trim()
            val suffix = raw.substring(i).trim().trim('\'','"','’','“','”','.').trim()
            if (MetadataTextRules.key(suffix) in modifiers && !known(suffix) && proven(prefix))
                return MetadataTextRules.Credit(prefix,true)
        }
        // A clearly named bracketed multiword artist is already safe extraction
        // when no competing known prefix/compound or edition ambiguity exists.
        return credit.copy(name=raw)
    }
    fun fromTitle(title: String,known: (String)->Boolean): MetadataTextRules.Credit? {
        // Preserve numeric artists such as 1991 when the shared parser would
        // otherwise strip a year immediately after an explicit join.
        val numeric = Regex("""(?i)[(\[]([^()\[\]]+?\s+(?:&|vs\.?|and|x)\s+(?:19|20)\d{2})\s+remix[)\]]""")
            .find(title)?.groupValues?.get(1)
        val parsed = MetadataTextRules.remixerCreditFromTitle(TagAuditTextCleanup.title(title),known) ?: return null
        if (numeric != null && (parsed.name.endsWith("&") || MetadataTextRules.same(parsed.name,numeric))) {
            val names = TagAuditCreditRules.names(numeric,known)
            return MetadataTextRules.Credit(numeric,names != null && names.all(known))
        }
        return normalize(parsed,known)
    }
}
