package io.github.alagga.gonesmart

/** Audit vocabulary, separate from Auto-DJ provider ranking. */
internal object TagAuditGenrePolicy {
    private val aliases = mapOf(
        "танцевальная музыка" to "Dance", "рок" to "Rock",
        "альтернативная музыка" to "Alternative", "электронная музыка" to "Electronic",
        "поп" to "Pop", "ダンス" to "Dance",
        "german hip hop" to "German Hip Hop", "deutsch rap" to "German Hip Hop",
        "hip hop/rap" to "Hip Hop", "rap/hip hop" to "Hip Hop", "hip hop rap" to "Hip Hop",
        "hip hop" to "Hip Hop", "hands up!" to "Hands Up", "hands up" to "Hands Up",
        "dnb" to "Drum and Bass", "d&b" to "Drum and Bass",
        "drum & bass" to "Drum and Bass", "drum n bass" to "Drum and Bass",
        "r&b" to "R&B", "rnb" to "R&B", "r and b" to "R&B",
        "r&b/soul" to "R&B; Soul", "soul and r&b" to "Soul; R&B",
        "rock & roll" to "Rock & Roll",
        "raop" to "Raop", "mash up" to "Mashup", "mashup" to "Mashup",
        "progresive house" to "Progressive House", "рrogressive house" to "Progressive House",
        "electrohouse" to "Electro House", "dub step" to "Dubstep", "dusbtep" to "Dubstep",
        "handsup" to "Hands Up", "hand's up" to "Hands Up", "liquid funk" to "Liquid Drum and Bass",
        "hiphop" to "Hip Hop", "psychadelic" to "Psychedelic", "ポップ" to "Pop",
        "поп музыка" to "Pop", "singer & songwriter" to "Singer/Songwriter",
        "pop rnb" to "Pop; R&B", "pop rock" to "Pop Rock",
        "progessive house" to "Progressive House", "prgoressive house" to "Progressive House",
        "melbourne boumce" to "Melbourne Bounce", "handup" to "Hands Up",
        "electrónica" to "Electronic", "rock & roll/rockabilly" to "Rock & Roll; Rockabilly",
        "rock pop" to "Pop Rock", "dancecore hands up" to "Dancecore; Hands Up",
        "club house" to "Club House", "dance house" to "Dance House",
        "films/games" to "Soundtrack", "dance & dj" to "Dance",
        "pop, dance..." to "Pop; Dance", "r'n'b" to "R&B", "ドラムンベース" to "Drum and Bass",
        "elektro" to "Electro", "soundtracks" to "Soundtrack",
        "dance indie dance" to "Dance; Indie Dance", "alternative& electro" to "Alternative; Electro"
    )
    private val additional = setOf("dance", "rap", "alternative", "electro", "electronic",
        "punk rock", "classic rock", "pop punk", "rock & roll", "grunge", "post grunge",
        "german hip hop", "future bass", "big room", "hands up", "dance club", "electronica",
        "edm", "trap", "hard rock", "alternative metal", "rap metal", "rap rock",
        "southern rock", "soundtrack", "singer/songwriter", "indie", "indie dance", "ska",
        "country rock", "pop rock", "nu metal", "instrumental hip hop", "disco funk",
        "drumstep", "midtempo", "afro house", "organic house", "dance pop", "electro pop",
        "melodic house & techno", "psychedelic", "folk house", "bigroom house", "future rave",
        "moombahton", "future bounce", "groove house", "disco house", "nu disco", "breaks",
        "acid", "minimal", "jackin' house", "pop folk", "urban pop", "progressive groove house",
        "deutschrock", "jumpstyle", "uk rap", "dancecore", "grime", "garage rock", "folk punk", "world",
        "film scores", "progressive euro", "raop", "mashup",
        "tribal house", "eurodance", "psychedelic trance", "brazilian bass", "melodic dubstep",
        "britpop", "electro soul", "retrowave", "deep progressive house", "dutch house",
        "big room house", "hard dance", "uk hardcore", "rockabilly", "latin", "acoustic",
        "melbourne bounce", "funky / groove / jackin' house", "club house", "dance house",
        "funky house", "humour", "film music", "game soundtrack", "acid house", "progressive electro", "fusion")
    private val generic = setOf("other", "music", "sampler", "mixtape", "verschiedenes", "unknown genre", "no genre", "genre")
    private val separators = Regex("""\s*(?:;|,|/|\s+&\s+)\s*""")
    private fun key(value: String) = MetadataTextRules.key(value.replace('-', ' '))
    private fun atom(value: String): String? {
        val cleaned = value.trim().let { if (it.startsWith("[") && it.endsWith("]")) it.drop(1).dropLast(1).trim() else it }
        val k = key(cleaned)
        if (k in generic || MetadataTextRules.missing(value)) return null
        aliases[k]?.let { return it }
        if (k in additional) return cleaned
        return ExternalGenrePolicy.normalizedGenre(cleaned)?.let { cleaned }
    }

    /** Parse only when all tokens are recognized; preserve semantic compound
     * labels, and do not silently discard unknown portions of existing tags. */
    fun tokens(value: String): List<String>? {
        if (value.isBlank()) return null
        val parts = value.split(';')
        val result = mutableListOf<String>()
        for (part in parts) {
            val v = part.trim()
            val whole = atom(v)
            if (whole != null) {
                result.addAll(whole.split(';').map(String::trim))
                continue
            }
            val matches = separators.findAll(v).take(25).toList()
            if (matches.isEmpty() || matches.size > 24) return null
            var start = 0
            while (start < v.length) {
                val ends = matches.filter { it.range.first > start }.map { it.range.first } + v.length
                val end = ends.asReversed().firstOrNull { atom(v.substring(start, it)) != null } ?: return null
                result.addAll(atom(v.substring(start, end))!!.split(';').map(String::trim))
                if (end == v.length) break
                val delimiter = matches.firstOrNull { it.range.first == end } ?: return null
                start = delimiter.range.last + 1
            }
        }
        return result.takeIf { it.isNotEmpty() }?.distinctBy(::key)
    }

    private val domain = Regex("""(?i)^(?:www\.)?[a-z0-9][a-z0-9.-]*\.(?:com|net|org|ru|pl|club|info|eu|de|in|biz|co|io|fm|me)$""")
    private val promoWhole = Regex("""(?i)(?:spe+edy\s*edm(?:\s+(?:19|20)\d{2})?|free\s*(?:download|dl)|official\s+(?:music\s+video|audio|video)|@[a-z0-9_.-]+|(?:https?://|www\.)[^\s]+)""")
    private fun isPromo(value: String) = promoWhole.matches(value.trim()) || domain.matches(value.trim()) ||
        (value.trim().matches(Regex("""(?i)^(?:upload(?:ed)?\s+by|www\.)[^;,\n]{1,160}$""")) &&
            MetadataTextRules.linkMarker.containsMatchIn(value)) ||
        value.trim().matches(Regex("""(?i)^@[a-z0-9_.-]+\s+(?:on\s+)?(?:facebook|telegram|instagram|soundcloud)(?:\s*[-/]++\s*(?:facebook|telegram|instagram|soundcloud))*$"""))
    fun isMissing(value: String) = MetadataTextRules.missing(value) || key(value) in generic
    fun isRemovable(value: String): Boolean {
        val raw = value.trim()
        if (';' !in raw && ',' !in raw && isPromo(raw)) return true
        val parts = raw.split(Regex("""\s*[;,]\s*""")).filter(String::isNotBlank)
        return parts.isNotEmpty() && parts.any(::isPromo) && parts.all { isPromo(it) || isMissing(it) }
    }

    fun validAiValue(value:String)=value.length in 1..4096 && value.split(';',',').all {
        it.isNotBlank() && !isMissing(it) && !isPromo(it) && !it.contains("://") && !it.contains("www.",true)
    }

    private val placeholder=Regex("""(?i)^(?:unknown|unverified|unbekannt|unspecified|undefined|untagged|no genre|no style|n/a|n\.a\.|null|various|miscellaneous)(?:\s+(?:[\p{L}]+\s+)*(?:genre|style))?$""")
    private val noise=Regex("""(?i)(?:\bspe+edy\s*edm\b|\bfree\s*download\b|\bupload(?:ed)?\s+by\b|\bofficial (?:video|audio)\b|[\p{L}\d.-]+\.(?:com|net|org|biz|ru|de|fm|info)\b|(?:^|\s)@|\b\d+\s*kbps\b|\.(?:mp3|flac|m4a)$)""")
    private val shape=Regex("""[\p{L}\p{M}\p{N} &+.#'’!()‐–—/-]+""")

    // This is a plausibility check, not an assertion about the musical style.
    private fun plausible(value:String):Boolean {
        if(value.length !in 1..96 || value.none(Char::isLetter) || isMissing(value) ||
            placeholder.matches(value) || isPromo(value) || MetadataTextRules.linkMarker.containsMatchIn(value) ||
            noise.containsMatchIn(value) || !shape.matches(value)) return false
        if(value.first() in "&/-" || value.last() in "&/-" || "//" in value || "&&" in value) return false
        var depth=0
        for(ch in value) {
            if(ch=='(') depth++
            if(ch==')' && --depth<0) return false
        }
        return depth==0
    }

    // Built once per GMMP snapshot. A compound never proves its own components.
    fun libraryStyles(tracks:List<TagAuditTrack>):Set<String> {
        val styles=hashSetOf<String>()
        for(t in tracks) for(part in t.genre.split(';')) {
            val value=part.trim()
            if(value.length in 1..96 && '/' !in value && ',' !in value)
                styles.add(MetadataTextRules.key(value))
        }
        return styles
    }

    private fun inspectOpenList(raw:String,styles:Set<String>):TagAuditFinding? {
        val normalized=mutableListOf<String>()
        var review=false
        fun unsure()=TagAuditFinding("Genre",raw,null,
            "Missing, promotional or malformed genre text. Check the original value.",TagAuditConfidence.REVIEW)
        for(part in raw.split(';')) {
            val value=part.trim()
            if(value.isBlank()) continue
            if(isPromo(value) || isMissing(value) || placeholder.matches(value)) return unsure()
            val known=tokens(value)
            if(known!=null) {
                normalized.addAll(known)
                continue
            }
            if(',' in value || '/' in value) {
                val pieces=value.split(',', '/').map(String::trim)
                val separate=pieces.size in 2..12 && pieces.all { piece ->
                    atom(piece)!=null || (plausible(piece) && MetadataTextRules.key(piece) in styles)
                }
                if(separate) {
                    normalized.addAll(pieces)
                    review=true
                    continue
                }
                if(pieces.any { !plausible(it) } || ',' in value) return unsure()
            }
            if(!plausible(value)) return unsure()
            normalized.add(value)
        }
        if(normalized.isEmpty()) return unsure()
        val proposed=normalized.distinctBy(MetadataTextRules::key).joinToString("; ")
        if(MetadataTextRules.same(raw,proposed)) return null
        return if(review) TagAuditFinding("Genre",raw,proposed,
            "These styles also occur separately. Check the split.",TagAuditConfidence.REVIEW)
        else TagAuditFinding("Genre",raw,proposed,
            "Normalize separators, known spellings and duplicates. Keep other styles.",TagAuditConfidence.CLEAR_TEXT)
    }

    fun inspect(track: TagAuditTrack, styles:Set<String> = emptySet()): TagAuditFinding? {
        val raw = track.genre
        if (isMissing(raw))
            return TagAuditFinding("Genre", raw, null, "Missing or non-specific genre", TagAuditConfidence.REVIEW)
        if (isRemovable(raw)) return TagAuditFinding("Genre", raw, "",
            "Explicit promotional genre; remove or replace after review", TagAuditConfidence.REVIEW, remove = true)
        val parsed = tokens(raw)
        if (parsed == null) {
            // Protect standalone URL tokens (including path slashes) before
            // considering slash-delimited style lists; never drop mixed text.
            val coarse = raw.split(Regex("""\s*[;,]\s*""")).filter(String::isNotBlank)
            val parts = coarse.flatMap { part ->
                if (isPromo(part) || tokens(part) != null) listOf(part)
                else part.split(Regex("""\s*/\s*""")).filter(String::isNotBlank)
            }
            // Preserve all recognizable genre information. Drop only explicit
            // promotional domains or non-specific placeholders, not unknown styles.
            val remaining = parts.filterNot { isPromo(it) || key(it) in generic || MetadataTextRules.missing(it) }
            val cleaned = if (remaining.isNotEmpty() && remaining.size < parts.size)
                tokens(remaining.joinToString("; ")) else null
            if (cleaned != null) return TagAuditFinding("Genre", raw, cleaned.joinToString("; "),
                "Remove explicit non-genre or promotional tokens; preserve recognized styles", TagAuditConfidence.CLEAR_TEXT)
            return inspectOpenList(raw,styles)
        }
        val proposed = parsed.joinToString("; ")
        if (MetadataTextRules.same(raw, proposed)) return null
        return TagAuditFinding("Genre", raw, proposed, "Normalize recognized genre credits and remove duplicates",
            TagAuditConfidence.CLEAR_TEXT)
    }

    fun providerGenres(tags: List<LastFmGenreTag>): List<String> =
        tags.asSequence().filter { it.count > 0 }
            .mapNotNull { t ->
                atom(t.name)?.takeUnless { ';' in it }?.let { it.lowercase(java.util.Locale.ROOT) to t.count }
            }.groupBy({ it.first }, { it.second })
            .map { (name, counts) -> name to counts.max() }
            .sortedByDescending { (name, score) -> score + if (' ' in name) 18 else 0 }
            .take(3).map { it.first }
}
