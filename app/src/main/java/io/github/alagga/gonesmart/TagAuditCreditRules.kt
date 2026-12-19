package io.github.alagga.gonesmart

/** Local evidence only; never fuzzy-split real artist names. */
internal object TagAuditCreditRules {
    private val doubleSpacePattern = Regex("""\s{2,}""")
    private val bracketedCreditPattern = Regex("""(?i)^(.+?)\s*[\[(]\s*(?:feat(?:uring)?\.?|ft\.?)\s+([^()\[\]]+)[\])]\s*$""")

    private val feature = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+""")
    private val join = Regex("""(?i)\s+(?:&|\+|x|vs\.?|versus|and|meets|with)\s+|,\s*""")
    private val ambiguous = Regex("""(?i)[&,/+;]|\s+(?:and|vs\.?|versus|x|feat\.?|ft\.?|with|meets|pres(?:ents)?\.?)\s+""")
    private val explicitCollaboration = Regex("""(?i)\s+(?:vs\.?|versus|meets|x)\s+""")
    private val roleOrEdition = Regex("""(?i)\b(?:remix|bootleg|mix|edit|version|official|festival|hardstyle|dnb|unknown|pres(?:ents)?|feat(?:uring)?|ft)\b""")
    /** Explicit collaboration syntax only; '&' is not proof of two artists.
     * Callers must also require independent, repeated complete credit evidence. */
    fun explicitCollaborationParts(value: String, known: (String)->Boolean = { false }): List<String>? {
        val parts = explicitCollaboration.split(value.trim()).map(String::trim)
        if (parts.size !in 2..4 || parts.any { part ->
            !part.any(Char::isLetter) || MetadataTextRules.missing(part) ||
                TagAuditTextCleanup.hasLink(part) || roleOrEdition.containsMatchIn(part) ||
                (ambiguous.containsMatchIn(part) && !known(part)) || part.any { it in "[]()" } ||
                part.contains(" - ") || part.contains(" – ") || part.contains(" — ")
        } || parts.distinctBy(MetadataTextRules::key).size != parts.size) return null
        return parts
    }

    // Structural import recovery: explicit role boundaries can establish
    // literal text even when an individual name is new to the catalogue.
    // Unknown '&', comma and other ambiguous compounds still fail closed.
    private val unsafeLiteral = Regex("""(?i)\b(?:unknown|various artists|upload(?:ed)?|official|free download|remix|bootleg|mix|edit|version|records|recordings|premiere|topic|channel|presents|pres)\b""")
    fun cleanLiteralNames(value: String, known: (String)->Boolean): List<String>? {
        val clean = MetadataTextRules.decodeImportEntities(value.trim())
        val result = explicitFeatureCredits(clean,known) ?: names(clean,known) ?: return null
        return result.takeIf { parts -> parts.isNotEmpty() && parts.all { part ->
            part.any(Char::isLetter) && !unsafeLiteral.containsMatchIn(part) &&
                !TagAuditTextCleanup.hasLink(part) && !MetadataTextRules.channel.containsMatchIn(part) &&
                !part.contains('_') && part.none { it in "[]()" } &&
                !part.contains(" - ") && !part.contains(" – ") && !part.contains(" — ") &&
                !doubleSpacePattern.containsMatchIn(part) &&
                (known(part) || !ambiguous.containsMatchIn(part))
        } }
    }

    private val overlapJoin = Regex("""(?i)\s*(?:[,/]|\s+[&+]\s+|\s+(?:and|vs\.?|versus|x|meets|with|feat(?:uring)?\.?|ft\.?)\s+)\s*""")
    /** Detect exact component overlap; never guess that a compound is a set of artists. */
    fun overlapsCompound(a: String, b: String): Boolean {
        if (MetadataTextRules.same(a, b)) return false
        fun contains(whole: String, part: String): Boolean {
            val matches = overlapJoin.findAll(whole).take(9).toList()
            if (matches.isEmpty() || matches.size > 8) return false
            val starts = listOf(0) + matches.map { it.range.last + 1 }
            val ends = matches.map { it.range.first } + whole.length
            return starts.any { start -> ends.any { end ->
                end > start && MetadataTextRules.same(whole.substring(start, end), part)
            } }
        }
        return contains(a, b) || contains(b, a)
    }

    fun names(value: String, known: (String) -> Boolean): List<String>? {
        val text = MetadataTextRules.decodeImportEntities(value.trim())
        if (MetadataTextRules.missing(text) || TagAuditTextCleanup.hasLink(text) ||
            MetadataTextRules.channel.containsMatchIn(text) || text.contains(" - ") ||
            text.contains(" – ") || text.contains(" — ")) return null
        if (known(text)) return listOf(text)
        if (MetadataTextRules.isEditionSuffix(text)) return null
        if (!ambiguous.containsMatchIn(text)) return listOf(text)
        // Prefer a whole known compound over splitting its internal "&"/comma.
        // Every segment of an ambiguous collaboration must be corroborated.
        val matches = join.findAll(text).take(9).toList()
        if (matches.isEmpty() || matches.size > 8) return null
        fun split(start: Int, index: Int): List<String>? {
            val remaining = text.substring(start).trim()
            if (known(remaining)) return listOf(remaining)
            for (i in matches.lastIndex downTo index) {
                val m = matches[i]
                if (m.range.first <= start) continue
                val prefix = text.substring(start, m.range.first).trim()
                if (!known(prefix)) continue
                val rest = split(m.range.last + 1, i + 1) ?: continue
                return listOf(prefix) + rest
            }
            return null
        }
        return split(0, 0)
    }

    fun explicitFeatureCredits(value: String, known: (String) -> Boolean): List<String>? {
        // Explicit parenthesized feature credits belong to the same artist
        // list, not a literal performer named "The Him (feat LissA)".
        val bracket = bracketedCreditPattern.matchEntire(value.trim())
        val pieces = (bracket?.let { listOf(it.groupValues[1],it.groupValues[2]) }
            ?: feature.split(value)).map(String::trim)
        if (pieces.size < 2) return null
        val result = mutableListOf<String>()
        for (piece in pieces) {
            val resolved = names(piece, known) ?: return null
            result.addAll(resolved)
        }
        return result.distinctBy(MetadataTextRules::key)
    }
}
