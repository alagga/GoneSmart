package io.github.alagga.gonesmart

import java.util.Locale

/** Shared text evidence; consumers decide whether it is safe for matching or tag review. */
internal object MetadataTextRules {
    private val openSpacePattern = Regex("""([(\[])\s+""")
    private val closeSpacePattern = Regex("""\s+([)\]])""")
    private val quotedVersionPattern = Regex("""(?i)['’](bootleg|remix|rework)['’]""")
    private val leadingEditionPattern = Regex("""(?i)^(?:extended|radio|club|original|vocal|instrumental)\s+(.+)$""")
    private val genericPrefixPattern = Regex("""(?i)(?:official|unofficial|original|extended|radio|club|instrumental|vocal|dub|unknown|mix|edit)""")
    private val collaborationPattern = Regex("""[&,+/;]|(?i:\s+(?:and|vs\.?|versus|x)\s+)""")
    private val anyBracketPattern = Regex("""[\[\]()]""")
    private val dashEditPattern = Regex("""(?i)\s+[-–—]\s+(edit|mix|version)$""")
    private val mashupPattern = Regex("""(?i)\bmashup\b""")
    private val trailingEditPattern = Regex("""(?i)\s*[\[(](?:(?:19|20)\d{2}\s+)?(?:extended|radio|club|original|vocal|instrumental|edit)?\s*(?:edit|mix|version)[\])]\s*$""")

    private val absent = setOf("", "unknown", "unknown artist", "unknown title", "<unknown>", "unbekannt", "none", "?")
    private const val SPECIFIC_MARKER = "(?:official (?:music video|video|audio|lyrics? video|visuali[sz]er|music visuali[sz]er)(?: hd| hq| 4k)?|offizielles? (?:musikvideo|video|audio)|hq audio|hd audio|full song|lyrics? video|free ?(?:download|dl)|kostenloser download|out now!?|download (?:now|link)|stream/download|official upload|official musicvideo|premiere|video clip)"
    private const val MARKER = "$SPECIFIC_MARKER|official|audio|free|visuali[sz]er|lyrics?|hd|hq|4k|1080p|720p"
    val specificBracket = Regex("""(?i)\s*(?:\(\s*$SPECIFIC_MARKER\s*\)|\[\s*$SPECIFIC_MARKER\s*\])\s*$""")
    val bracketMarker = Regex("""(?i)\s*(?:\(\s*(?:$MARKER)\s*\)|\[\s*(?:$MARKER)\s*\])\s*$""")
    val emptyBracket = Regex("""\s*(?:\(\s*\)|\[\s*\])\s*$""")
    private val bareMarker = Regex("""(?i)\s+(?:[-–—|]\s+)$SPECIFIC_MARKER\s*$""")
    val looseMarker = Regex("""(?i)\b$SPECIFIC_MARKER\b""")
    val linkMarker = Regex("""(?i)(?:https?://|www\.|youtu\.be/|youtube\.com/|soundcloud\.com/|free\s+dl\b)""")
    private val extension = Regex("""(?i)\.(?:mp3|flac|m4a|aac|ogg|opus|wav|aiff|wma)$""")
    val channel = Regex("""(?i)(?:\s+-\s+topic$|\s+vevo$|vevo$|^@[\p{L}\p{N}_.-]+$)""")
    val explicitJoin = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?|vs\.?|versus\.?|pres(?:ents)?\.?|with|x)\s+""")
    val white = Regex("""\s+""")

    private val encodedAmp = Regex("""(?i)&amp[;_]|&amp(?=\s)""")
    fun decodeImportEntities(s: String) = encodedAmp.replace(s, "&")
    fun cleanDisplayWhitespace(s: String) = white.replace(s.trim(), " ")
        .replace(openSpacePattern, "$1")
        .replace(closeSpacePattern, "$1")

    fun missing(s: String) = s.trim().lowercase(Locale.ROOT) in absent
    fun key(s: String) = white.replace(s.trim(), " ").lowercase(Locale.ROOT)
    fun same(a: String, b: String) = key(a) == key(b)
    fun cleanTitle(title: String): String {
        var value = extension.replace(title.trim(), "")
        repeat(16) {
            val next = emptyBracket.replace(bracketMarker.replace(bareMarker.replace(value, ""), ""), "").trim()
            if (next == value) return value
            value = next
        }
        return value
    }


    // Matching may simplify text more than a tag-repair preview; share the
    // explicit vocabulary without changing the legacy matching fallback.
    fun cleanMatchingSuffixes(title: String): String {
        var value = title.trim()
        repeat(16) {
            val next = specificBracket.replace(bareMarker.replace(value, ""), "").trim()
            if (next == value) return value
            value = next
        }
        return value
    }

    private val versionWord = Regex("""(?i)\b(?:remix|bootleg|mashup|rework)\b""")
    private val versionLabel = Regex("""(?i)^(.+?)\s+(?:bootleg\s+remix|re[- ]?remix|remix|bootleg|rework|mashup)(?:\s+(?:mix|edit|cut|extended|radio|club|original|version|remastered|instrumental|vocal|dub|video|audio|at night|(?:19|20)\d{2}|v?\d{1,2}))*$""")
    private val versionTail = Regex("""(?i)\s+(?:extended|radio|club|dub|vocal|instrumental|original|electro|uplifting|edit|mix|(?:19|20)\d{2})$""")
    private val generic = Regex("""(?i)^(?:original|extended|radio|club|vip|official|unofficial|instrumental|vocal|dub|free|unknown|id|my|new|old|live|acoustic|remastered|mix|edit|(?:19|20)\d{2}|\d+["']?)(?:\s+.*)?$""")
    private val brackets = Regex("""\(([^()]*)\)|\[([^\[\]]*)\]""")
    private val possessive = Regex("""(?i)^(.+?)[’']s\s+.+$""")
    private val dashVersion = Regex("""\s+[-–—]\s+([^()\[\]]+)$""")
    data class Credit(val name: String, val clear: Boolean)

    fun hasRemixMarker(value: String) = versionWord.containsMatchIn(value)

    /** Parse explicit version labels; preserve known whole names before
     * removing modifiers. Unknown named editions are never silently guessed. */
    fun versionCredit(label: String, known: (String) -> Boolean = { false }): Credit? {
        val raw = label.trim().trim('\'', '"', '’', '“', '”')
        val normalized = raw.replace(quotedVersionPattern, "$1")
        val prefix = versionLabel.matchEntire(normalized)?.groupValues?.get(1)?.trim()
            ?: return null
        fun valid(name: String) = name.isNotBlank() && !missing(name) &&
            (!generic.matches(name) || known(name)) && !looseMarker.containsMatchIn(name) &&
            !linkMarker.containsMatchIn(name) && !versionWord.containsMatchIn(name) &&
            !name.startsWith("feat.", true) && !name.startsWith("feat ", true) &&
            !name.startsWith("ft.", true) && !name.contains(" - ") && !name.contains(';')
        // "Extended Skrillex Bootleg": a leading edition word is not part
        // of a name only when the complete remainder is independently known.
        val leadingEdition = leadingEditionPattern
            .matchEntire(prefix)?.groupValues?.get(1)?.trim()
        if (!known(prefix) && leadingEdition != null && known(leadingEdition) && valid(leadingEdition))
            return Credit(leadingEdition, true)
        if (!valid(prefix) || prefix.matches(genericPrefixPattern)) return null
        if (known(prefix)) return Credit(prefix, true)
        var stripped = prefix
        repeat(8) {
            val next = versionTail.replace(stripped, "").trim()
            if (next != stripped) stripped = next
        }
        if (!valid(stripped)) return null
        if (known(stripped)) return Credit(stripped, true)
        val owner = possessive.matchEntire(stripped)?.groupValues?.get(1)?.trim()
            ?: stripped.takeIf { it.endsWith("'s", true) || it.endsWith("’s", true) }?.dropLast(2)?.trim()
        if (owner != null && valid(owner) && known(owner)) return Credit(owner, true)
        // Prefer a catalogue-backed prefix only on an explicit possessive or
        // recognized modifier boundary; arbitrary multi-word edition names
        // are otherwise uncertain (not safe artist replacements).
        if (owner != null) return Credit(stripped, false)
        // Unknown named editions: a known longest prefix is a useful candidate,
        // but never green merely because the remaining words were discarded.
        val knownPrefix = stripped.indices.reversed().asSequence()
            .filter { stripped[it].isWhitespace() }
            .map { stripped.substring(0, it).trim() }
            .firstOrNull { valid(it) && known(it) }
        // Never substitute a prefix for a complete credit. A known first
        // name is not evidence that the rest is an edition (Prince Fatty,
        // Avicii vs. Philgood, Alex Gaudino & Jason Rooney).
        val plain = stripped.any(Char::isLetter) && !stripped.contains(collaborationPattern) &&
            !stripped.contains(anyBracketPattern)
        return Credit(stripped, plain && knownPrefix == null)
    }

    fun namedRemixerFromVersion(label: String): String? = versionCredit(label)?.name

    fun remixerCreditFromTitle(title: String, known: (String) -> Boolean = { false }): Credit? {
        val clean = cleanTitle(title)
        val labels = brackets.findAll(clean).map { it.groupValues[1].ifBlank { it.groupValues[2] } }
            .map { label ->
                val feature = featureMarker.find(label)
                if (feature == null) label
                else if (feature.range.first == 0)
                    featureParts(label.substring(feature.range.last + 1))?.edition.orEmpty()
                else label.substring(0, feature.range.first).trim()
            }
            .map { it.replace(dashEditPattern, " $1") }
            .filter { hasRemixMarker(it) && !it.contains(mashupPattern) }.toList()
        if (labels.size > 1) return null
        if (labels.size == 1) return versionCredit(labels.single(), known)
        // A bare dash-suffix is weaker than a bracketed credit; require
        // local catalogue corroboration before treating it as clear.
        // An explicitly generic final edit bracket can follow the named
        // dash remix without changing the remixer identity.
        val withoutTrailingEdit = trailingEditPattern
            .replace(clean, "").trim()
        val bare = dashVersion.find(withoutTrailingEdit)?.groupValues?.get(1) ?: return null
        if (bare.contains(mashupPattern)) return null
        return versionCredit(bare, known)?.let { it.copy(clear = it.clear && known(it.name)) }
    }

    fun namedRemixerFromTitle(title: String): String? = remixerCreditFromTitle(title)?.name

    // Shared feature marker syntax. Audit uses bracketed candidates only:
    // a bare feature suffix may also contain the recording's version.
    val bracketedFeature = Regex("""(?i)[\(\[]\s*(?:feat(?:uring)?\.?|ft\.?)\s+([^\)\]]+)[\)\]]""")
    val bareFeature = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+(.+)$""")
    private val featureMarker = Regex("""(?i)(?:^|[\s,])(?:feat(?:uring)?\.?|ft\.?)\s+""")
    private val versionEnding = Regex("""(?i)\b(?:remix|bootleg|rework|remode|mix|edit|version|dub|mashup)(?:\s+(?:edit|mix|extended|radio|club|version))*$""")
    private val spacedDash = Regex("""\s+[-–—]\s+""")
    private val genericEdition = Regex("""(?i)^(?:extended|original|radio|club|vocal|instrumental|acoustic|album|live|dub|electro)(?:\s+.+)?$""")
    fun isEditionSuffix(text: String): Boolean =
        versionEnding.containsMatchIn(text.trim()) || genericEdition.matches(text.trim())

    data class FeatureParts(val name: String, val edition: String?)
    fun featureParts(value: String): FeatureParts? {
        val text = decodeImportEntities(value.trim())
        val dash = spacedDash.find(text)
        val name = if (dash != null) text.substring(0, dash.range.first).trim() else text
        val edition = dash?.let { text.substring(it.range.last + 1).trim() }
        if (edition != null && !isEditionSuffix(edition)) return null
        if (missing(name) || isEditionSuffix(name) || linkMarker.containsMatchIn(name) ||
            looseMarker.containsMatchIn(name) || name.contains('(') || name.contains('[') ||
            name.contains(')') || name.contains(']')) return null
        return FeatureParts(name, edition)
    }

    /** Explicit feature credits, including a feature after a named remix.
     * Never treat an entire version label as an artist. */
    fun featuredCredits(title: String): List<String> {
        val result = mutableListOf<String>()
        val clean = cleanTitle(title)
        for (b in brackets.findAll(clean)) {
            val label = b.groupValues[1].ifBlank { b.groupValues[2] }
            val feature = featureMarker.find(label) ?: continue
            featureParts(label.substring(feature.range.last + 1))?.let { result.add(it.name) }
        }
        // Only a bare feature marker outside the bracketed credits.
        val outside = brackets.replace(clean, " ")
        val bare = bareFeature.find(outside)?.groupValues?.get(1)
        if (bare != null) featureParts(bare)?.let { result.add(it.name) }
        return result.distinctBy(::key)
    }
}
