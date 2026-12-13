package io.github.alagga.gonesmart

/** Local evidence only; never fuzzy-split real artist names. */
internal object TagAuditCreditRules {
    private val feature = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+""")
    private val join = Regex("""(?i)\s+(?:&|\+|x|vs\.?|versus|and|meets|with)\s+|,\s*""")
    private val ambiguous = Regex("""(?i)[&,/+;]|\s+(?:and|vs\.?|x|feat\.?|ft\.?|with|meets|pres\.?)\s+""")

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
        if (MetadataTextRules.missing(text) || MetadataTextRules.linkMarker.containsMatchIn(text) ||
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
        val bracket = Regex("""(?i)^(.+?)\s*[\[(]\s*(?:feat(?:uring)?\.?|ft\.?)\s+([^()\[\]]+)[\])]\s*$""").matchEntire(value.trim())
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
