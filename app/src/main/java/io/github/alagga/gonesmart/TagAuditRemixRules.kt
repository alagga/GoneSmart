package io.github.alagga.gonesmart

/** Catalogue-backed version modifier cleanup for audit only (not playback matching). */
internal object TagAuditRemixRules {
    private val doubleSpacePattern = Regex("""\s{2,}""")
    private val pairedCreditPattern = Regex("""(?i)[(\[]([^()\[\]]+?\s+(?:&|vs\.?|and|x)\s+(?:19|20)\d{2})\s+remix[)\]]""")

    // Only an entire recognized download address, never an arbitrary dotted name.
    private val downloadHost=Regex("""(?i)(?:traxcrate|trackscrate|clapcrate)\.com""")
    fun disposableSource(raw:String):Boolean {
        val value=raw.trim()
        return value.none { it in ";," } &&
            (downloadHost.matches(value) || TagAuditTextCleanup.isStandaloneSite(value))
    }

    private val literalPair=Regex("""[\p{Lu}][\p{Ll}]{2,24} [\p{Lu}][\p{Ll}]{2,24}""")
    private val labels=Regex("""(?i)[(\[]([^()\[\]]+) remix[)\]]""")
    private val editionWord=Regex("""(?i)\b(?:official|radio|original|festival|extended|club|instrumental|vocal|dub|dance|summer|winter|house|trance|bass|mix|edit|version|remix|bootleg|private|special|free|download|live|unknown|various|and|versus|presents|with|feat|meets)\b""")
    // Exact, unsplit text only. Exclude ambiguous descriptors, competing versions
    // and generic labels even when the filename repeats them.
    fun literalRemix(name:String,title:String,file:String):Boolean {
        if(!literalPair.matches(name) || editionWord.containsMatchIn(name) ||
            hasEditionTail(name) || isGenericRole(name) || MetadataTextRules.isEditionSuffix(name)) return false
        fun explicit(text:String):Boolean {
            val label=labels.findAll(text).singleOrNull() ?: return false
            return label.groupValues[1]==name && !MetadataTextRules.hasRemixMarker(text.removeRange(label.range))
        }
        return explicit(title) && explicit(file)
    }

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
        "underwater","world","rockz ur face","vip","bday","new generation","drum and bass dnb","bambu","ultra miami 2016"
    )
    private val timeEdition = Regex("""(?i)^(?:[1-9]|1[0-2])\s*(?:am|pm)$""")
    private val genericRole = Regex("""(?i)^(?:drum\s*(?:&|and)\s*bass|dnb|hardstyle|dubstep|house|trance|techno|festival trap)(?:\s+vip)?$""")
    fun isGenericRole(value: String) = genericRole.matches(value.trim())
    fun hasEditionTail(value: String): Boolean = value.indices.any { i ->
        value[i].isWhitespace() && (MetadataTextRules.key(value.substring(i).trim().trim('\'','"','’','“','”','.')) in modifiers ||
            timeEdition.matches(value.substring(i).trim()))
    }
    private val punctuationOnly = Regex("""^[\p{P}\p{S}\s]+$""")
    fun normalize(credit: MetadataTextRules.Credit?, known: (String)->Boolean): MetadataTextRules.Credit? {
        val raw = credit?.name?.let(MetadataTextRules::cleanDisplayWhitespace) ?: return null
        if (punctuationOnly.matches(raw) || MetadataTextRules.missing(raw) ||
            raw.endsWith("&") || raw.endsWith("+") || raw.endsWith(",")) return null
        if (isGenericRole(raw)) return null
        if (known(raw)) return credit.copy(name=raw,clear=true)
        // Some imports lose a literal ampersand, leaving a doubled space.
        // Restore only a unique split into independently known artists.
        val spaced = credit.name.trim()
        val gap = doubleSpacePattern.findAll(spaced).toList()
        if (gap.size == 1) {
            val a = spaced.substring(0,gap.single().range.first).trim()
            val b = spaced.substring(gap.single().range.last+1).trim()
            if (known(a) && known(b)) return MetadataTextRules.Credit("$a & $b",true)
        }
        // Ordinary spaces are part of real multiword artist names. Do not
        // infer a collaboration solely because both words are known separately.
        fun proven(name: String): Boolean =
            known(name) || TagAuditCreditRules.names(name,known)?.let { it.size > 1 && it.all(known) } == true
        // Explicit possessive boundaries or a complete observed edition suffix.
        // Never shorten an arbitrary known first name (Prince Fatty etc.).
        val boundaries = raw.indices.reversed().filter { raw[it].isWhitespace() }
        for (i in boundaries) {
            val prefix = raw.substring(0,i).trim().removeSuffix("'s").removeSuffix("’s").removeSuffix("'").removeSuffix("’").trim()
            val suffix = raw.substring(i).trim().trim('\'','"','’','“','”','.').trim()
            if ((MetadataTextRules.key(suffix) in modifiers || timeEdition.matches(suffix)) && (!known(suffix) || timeEdition.matches(suffix) || MetadataTextRules.key(suffix) in setOf("official","vip","hardstyle","dnb")) && proven(prefix))
                return MetadataTextRules.Credit(prefix,true)
            // Explicit possessive + recognized edition wording is useful
            // even without a known owner, but not safe identity evidence.
            if ((raw.substring(0,i).endsWith("'s") || raw.substring(0,i).endsWith("’s") ||
                raw.substring(0,i).endsWith("’") || raw.substring(0,i).endsWith("'") ||
                raw.substring(i).trim().startsWith("'") || raw.substring(i).trim().startsWith("’")) &&
                MetadataTextRules.key(suffix) in modifiers && !known(suffix) && prefix.isNotBlank())
                return MetadataTextRules.Credit(prefix,false)
            // A terminal VIP/Official modifier must not become a name.
            // If part of a compound is unverified, keep the full credit
            // text without this marker as a review candidate.
            if (MetadataTextRules.key(suffix) in setOf("vip","official","hardstyle","dnb") &&
                !known(suffix) && prefix.any(Char::isLetter) && !prefix.endsWith("&"))
                return MetadataTextRules.Credit(prefix,false)
        }
        // A clearly named bracketed multiword artist is already safe extraction
        // when no competing known prefix/compound or edition ambiguity exists.
        return credit.copy(name=raw)
    }
    private val quotedMix = Regex("""(?i)[(\[]([^()\[\]]{1,160}?)\s+(?:'[^']{1,100}'|"[^"]{1,100}"|‘[^’]{1,100}’|“[^”]{1,100}”)\s+mix[)\]]""")
    private val mixWord=Regex("""(?i)\bmix\b""")
    private val possessive=Regex("""(?i)['’]s$""")
    private fun quotedOwner(title:String,known:(String)->Boolean):MetadataTextRules.Credit? {
        if(!mixWord.containsMatchIn(title) || MetadataTextRules.hasRemixMarker(title)) return null
        val match=quotedMix.findAll(title).singleOrNull() ?: return null
        if(mixWord.containsMatchIn(title.removeRange(match.range))) return null
        val literal=match.groupValues[1].trim()
        val name=if(known(literal)) literal else literal.replace(possessive,"").trim()
        if(name.isBlank() || isGenericRole(name) || MetadataTextRules.missing(name)) return null
        val names=TagAuditCreditRules.names(name,known) ?: return null
        if(names.isEmpty() || !names.all(known)) return null
        return MetadataTextRules.Credit(name,true)
    }

    fun fromTitle(title: String,known: (String)->Boolean): MetadataTextRules.Credit? {
        quotedOwner(title,known)?.let { return it }
        // Preserve numeric artists such as 1991 when the shared parser would
        // otherwise strip a year immediately after an explicit join.
        val numeric = pairedCreditPattern
            .find(title)?.groupValues?.get(1)
        val parsed = MetadataTextRules.remixerCreditFromTitle(TagAuditTextCleanup.title(title),known) ?: return null
        if (numeric != null && (parsed.name.endsWith("&") || MetadataTextRules.same(parsed.name,numeric))) {
            val names = TagAuditCreditRules.names(numeric,known)
            return MetadataTextRules.Credit(numeric,names != null && names.all(known))
        }
        return normalize(parsed,known)
    }
}
