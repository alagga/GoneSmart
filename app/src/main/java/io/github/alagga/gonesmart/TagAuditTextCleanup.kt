package io.github.alagga.gonesmart

/** Audit-only import suffixes. Never use these to simplify playback identity. */
internal object TagAuditTextCleanup {
    private val url = """(?:(?:https?://|www\.)[^\s\[\]()]+|(?:deepdj\.org|dancedj\.club|cmp3\.eu|technobase\.fm|bacauhousemafia\.ro|cahulhousemafia\.net)(?:/[^\s\[\]()]*)?)"""
    private val trailingUrl = Regex("""(?i)(?:\s+|\s*_\s*|\s*[–—-]\s+)(?:(?:by|@)\s*)?(?:\[\s*$url\s*\]|\(\s*$url\s*\)|$url)\s*$""")
    private val promo = """(?:out now!?|free (?:download!?|dl|track)|copyright free|premiere\s*-\s*free|buy\s*=\s*free download|buy2free dl|monstercat official music video)"""
    private val promoSuffix = Regex("""(?i)\s*(?:\[\s*$promo\s*\]|\(\s*$promo\s*\))(?:\s+(?:by|played by)(?:\s+[^()\[\]]{0,80})?|\s+b)?\s*$""")
    private val barePromo = Regex("""(?i)\s+(?:free (?:download!?|dl)(?:\s+by\s+[^()\[\]]{1,80})?|out now!?|official (?:music )?video)\s*$""")
    private val supportedBy = Regex("""(?i)\s+\*supported by [^*]{1,60}\*\s*$""")
    private val audioExt = Regex("""(?i)\.(?:mp3|flac|m4a|aac|ogg|opus|wav|aiff|wma)$""")
    private val looseAmp = Regex("""(?i)\s+amp\s+""")
    private val standaloneSite = Regex("""(?i)$url""")
    private val knownSite = Regex("""(?i)\b(?:deepdj\.org|dancedj\.club|cmp3\.eu|technobase\.fm|bacauhousemafia\.ro|cahulhousemafia\.net)\b""")
    fun isStandaloneSite(value: String) = standaloneSite.matches(value.trim())
    fun hasLink(value: String) = MetadataTextRules.linkMarker.containsMatchIn(value) || knownSite.containsMatchIn(value)
    /** Exact trailing markers only; middle-of-title URLs remain manual. */
    fun explicit(value: String): String {
        var current = MetadataTextRules.decodeImportEntities(value.trim())
        repeat(12) {
            val next = supportedBy.replace(barePromo.replace(promoSuffix.replace(
                trailingUrl.replace(audioExt.replace(current,""),""),""),""),"").trim()
            if (next == current || next.isBlank()) return current
            current = next
        }
        return current
    }
    fun title(value: String): String = MetadataTextRules.cleanTitle(explicit(value))
    fun safeTitle(value: String): String = MetadataTextRules.cleanMatchingSuffixes(explicit(value))
    fun artistText(value: String, known: (String)->Boolean): String {
        val decoded = MetadataTextRules.decodeImportEntities(value)
        val candidate = looseAmp.replace(decoded," & ")
        if (candidate == decoded) return decoded
        // Bare 'amp' may be a literal name. Require independently known full
        // compound or every component, rather than blindly rewriting the word.
        val names = TagAuditCreditRules.names(candidate,known)
        return if (names != null && names.all(known)) candidate else decoded
    }
}
