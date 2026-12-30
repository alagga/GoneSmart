package io.github.alagga.gonesmart

/** Audit-only import suffixes. Never use these to simplify playback identity. */
internal object TagAuditTextCleanup {
    private val qualityDashPattern = Regex("""(?i)\s+[-–—]\s+[\[(](?:HQ|HD|Free|Official|Audio)[\])]\s*$""")

    private val url = """(?:(?:https?://|www\.)[^\s\[\]()]+|(?:deepdj\.org|dancedj\.club|cmp3\.eu|technobase\.fm|bacauhousemafia\.ro|cahulhousemafia\.net|mp3strefa\.pl|clubowe\.pl|4clubbers\.com\.pl|djwitek\.prv\.pl|drunkenbeat\.net|music-team\.net|online-audio-converter\.com|miasto-muzyki\.com|facebook\.com/[a-z0-9._-]+)(?:/[^\s\[\]()]*)?)"""
    private val trailingUrl = Regex("""(?i)(?:\s+|\s*_\s*|\s*[–—-]\s+)(?:(?:by|@)\s*)?(?:\[\s*$url\s*\]|\(\s*$url\s*\)|$url)\s*$""")
    // Explicit, observed download-site suffixes may be glued to a
    // closing version bracket. Do not remove arbitrary dotted names.
    private val attachedSite = Regex("""(?i)(?<=[)\]])(?:\s*(?:\(\s*$url\s*\)|\[\s*$url\s*\]|(?:cmp3\.eu|mp3strefa\.pl|clubowe\.pl|4clubbers\.com\.pl|djwitek\.prv\.pl|drunkenbeat\.net|music-team\.net|online-audio-converter\.com|miasto-muzyki\.com|facebook\.com/[a-z0-9._-]+)))\s*$""")
    private val platformId = Regex("""(?i)(?:_+\d{7,15}_soundcloud|_+[A-Za-z0-9_-]{11}_youtube)$""")
    private val promoIndex = Regex("""(?i)(\[\s*out now!?\s*\])\s*\[\d{1,2}_\d{1,2}\]\s*$""")
    private val promoSampler = Regex("""(?i)(\[\s*out now!?\s*\])\s*\[\s*ADE\s+Sampler\s+(?:19|20)\d{2}\s+\d{1,2}_\d{1,2}\s*\]\s*$""")
    private val upForSite = Regex("""(?i)\s+up for\s+miasto-muzyki\.com\s*$""")
    private val explicitQuality = Regex("""(?i)\s*[\[(](?:good quality|official video hd)[\])]\s*$""")
    private val danglingUpload = Regex("""(?i)(?<=[)\]])\s+(?:by\s*\.?|b)\s*$""")
    private val orphanDash = Regex("""\s+[-–—]\s*$""")
    private val promo = """(?:out now!?|free (?:download!?|dl|track)|copyright free|premiere\s*-\s*free|buy\s*=?\s*free download|buy2free dl|monstercat official music video)"""
    private val promoSuffix = Regex("""(?i)\s*(?:\[\s*$promo\s*\]|\(\s*$promo\s*\))(?:\s+(?:by|played by)(?:\s+[^()\[\]]{0,80})?|\s+b)?\s*$""")
    private val barePromo = Regex("""(?i)\s+(?:free (?:download!?|dl)(?:\s+by\s+[^()\[\]]{1,80})?|out now!?|official (?:music )?video)\s*$""")
    private val supportedBy = Regex("""(?i)\s+\*supported by [^*]{1,60}\*\s*$""")
    private val audioExt = Regex("""(?i)\.(?:mp3|flac|m4a|aac|ogg|opus|wav|aiff|wma)$""")
    private val looseAmp = Regex("""(?i)\s+amp\s+""")
    private val standaloneSite = Regex("""(?i)$url""")
    private val knownSite = Regex("""(?i)\b(?:deepdj\.org|dancedj\.club|cmp3\.eu|technobase\.fm|bacauhousemafia\.ro|cahulhousemafia\.net|mp3strefa\.pl|clubowe\.pl|4clubbers\.com\.pl|djwitek\.prv\.pl|drunkenbeat\.net|music-team\.net|online-audio-converter\.com|miasto-muzyki\.com|facebook\.com/[a-z0-9._-]+)\b""")
    fun isStandaloneSite(value: String) = standaloneSite.matches(value.trim())
    fun hasLink(value: String) = MetadataTextRules.linkMarker.containsMatchIn(value) || knownSite.containsMatchIn(value)
    /** Exact trailing markers only; middle-of-title URLs remain manual. */
    fun explicit(value: String): String {
        var current = MetadataTextRules.decodeImportEntities(value.trim())
        repeat(12) {
            val withoutSuffix = danglingUpload.replace(upForSite.replace(promoSampler.replace(audioExt.replace(current,""),"$1"),""),"")
            val next = supportedBy.replace(barePromo.replace(promoSuffix.replace(
                trailingUrl.replace(attachedSite.replace(promoIndex.replace(platformId.replace(audioExt.replace(withoutSuffix,""),""),"$1"),""),""),""),""),"").trim()
            val quality = explicitQuality.replace(next,"").trim()
            val cleaned = if (quality != current && current.contains(qualityDashPattern))
                orphanDash.replace(quality,"") else quality
            if (cleaned == current || cleaned.isBlank()) return current
            current = cleaned
        }
        return current
    }
    fun title(value: String): String {
        val raw = explicit(value)
        val clean = MetadataTextRules.cleanTitle(raw)
        return if (clean != raw && raw.contains(qualityDashPattern)) orphanDash.replace(clean,"") else clean
    }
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
