package io.github.alagga.gonesmart

import java.util.Locale

/** Shared text evidence; consumers decide whether it is safe for matching or tag review. */
internal object MetadataTextRules {
    private val absent = setOf("", "unknown", "unknown artist", "unknown title", "<unknown>", "unbekannt", "none", "?")
    private const val SPECIFIC_MARKER = "(?:official (?:music video|video|audio|lyrics? video|visuali[sz]er|music visuali[sz]er)|offizielles? (?:musikvideo|video|audio)|hq audio|hd audio|full song|lyrics? video|free (?:download|dl)|kostenloser download|out now!?|download (?:now|link)|stream/download|official upload|official musicvideo|premiere|video clip)"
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

    private val namedVersion = Regex("""(?i)^(.+?)\s+(?:remix|bootleg|mashup|rework)$""")
    private val trailingVersion = Regex("""(?:\(([^()]+)\)|\[([^\[\]]+)\])\s*$""")
    private val genericRemixer = Regex("""(?i)^(?:original|extended|radio|club|vip|official|unofficial|instrumental|vocal|dub|free|unknown|my|new|old|live|acoustic|remastered|(?:19|20)\d{2})(?:\s+.*)?$""")
    private val versionWord = Regex("""(?i)\b(?:remix|bootleg|mashup|rework)\b""")

    fun hasRemixMarker(value: String) = versionWord.containsMatchIn(value)

    fun namedRemixerFromVersion(label: String): String? {
        val name = namedVersion.matchEntire(label.trim())?.groupValues?.get(1)?.trim() ?: return null
        return name.takeIf { it.isNotBlank() && !missing(it) && !genericRemixer.matches(it) &&
            !looseMarker.containsMatchIn(it) && !linkMarker.containsMatchIn(it) &&
            !versionWord.containsMatchIn(it) }
    }

    fun namedRemixerFromTitle(title: String): String? {
        val bracket = trailingVersion.find(cleanTitle(title)) ?: return null
        val label = bracket.groupValues[1].ifBlank { bracket.groupValues[2] }
        // A mashup credit does not necessarily identify a remixer for TPE4.
        if (label.endsWith(" mashup", ignoreCase = true)) return null
        return namedRemixerFromVersion(label)
    }

    // Shared feature marker syntax. Audit uses bracketed candidates only:
    // a bare feature suffix may also contain the recording's version.
    val bracketedFeature = Regex("""(?i)[\(\[]\s*(?:feat(?:uring)?\.?|ft\.?)\s+([^\)\]]+)[\)\]]""")
    val bareFeature = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+(.+)$""")
}
