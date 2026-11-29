package io.github.alagga.gonesmart

import java.util.Locale

/** Local-only import artefact detection. Never treats a filename as verified recording identity. */
internal object TagAuditImportPolicy {
    private val absent = setOf("", "unknown", "unknown artist", "unknown title", "<unknown>", "unbekannt", "none", "?")
    private const val SPECIFIC_MARKER = "(?:official (?:music video|video|audio|lyrics? video|visuali[sz]er|music visuali[sz]er)|offizielles? (?:musikvideo|video|audio)|hq audio|hd audio|full song|lyrics? video|free (?:download|dl)|kostenloser download|out now!?|download (?:now|link)|stream/download|official upload|official musicvideo|premiere|video clip)"
    private const val MARKER = "$SPECIFIC_MARKER|official|audio|free|visuali[sz]er|lyrics?|hd|hq|4k|1080p|720p"
    private val specificBracket = Regex("""(?i)\s*(?:\(\s*$SPECIFIC_MARKER\s*\)|\[\s*$SPECIFIC_MARKER\s*\])\s*$""")
    private val bracketMarker = Regex("""(?i)\s*(?:\(\s*(?:$MARKER)\s*\)|\[\s*(?:$MARKER)\s*\])\s*$""")
    private val emptyBracket = Regex("""\s*(?:\(\s*\)|\[\s*\])\s*$""")
    private val bareMarker = Regex("""(?i)\s+(?:[-–—|]\s+)$SPECIFIC_MARKER\s*$""")
    private val looseMarker = Regex("""(?i)\b$SPECIFIC_MARKER\b""")
    private val linkMarker = Regex("""(?i)(?:https?://|www\.|youtu\.be/|youtube\.com/|soundcloud\.com/|free\s+dl\b)""")
    private val possibleJoin = Regex("""\s+[&+]\s+""")
    private val extension = Regex("""(?i)\.(?:mp3|flac|m4a|aac|ogg|opus|wav|aiff|wma)$""")
    private val separator = Regex("""\s+[-–—]\s+""")
    private val channel = Regex("""(?i)(?:\s+-\s+topic$|\s+vevo$|vevo$|^@[\p{L}\p{N}_.-]+$)""")
    private val explicitJoin = Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?|vs\.?|versus\.?|pres(?:ents)?\.?|with|x)\s+""")
    private val white = Regex("""\s+""")

    fun missing(s: String) = s.trim().lowercase(Locale.ROOT) in absent
    private fun key(s: String) = white.replace(s.trim(), " ").lowercase(Locale.ROOT)
    private fun same(a: String, b: String) = key(a) == key(b)
    fun cleanTitle(title: String): String {
        var value = extension.replace(title.trim(), "")
        repeat(16) {
            val next = emptyBracket.replace(bracketMarker.replace(bareMarker.replace(value, ""), ""), "").trim()
            if (next == value) return value
            value = next
        }
        return value
    }

    private data class PairCandidate(val artist: String, val title: String)

    /** A single top-level spaced dash only; preserve punctuation inside version brackets. */
    private fun split(value: String): PairCandidate? {
        val matches = separator.findAll(value).toList()
        var depth = 0
        var i = 0
        val top = mutableListOf<IntRange>()
        for (match in matches) {
            while (i < match.range.first) {
                when (value[i++]) {
                    '(', '[' -> depth++
                    ')', ']' -> depth--
                }
                if (depth < 0) return null
            }
            if (depth == 0) top.add(match.range)
        }
        while (i < value.length) {
            when (value[i++]) {
                '(', '[' -> depth++
                ')', ']' -> depth--
            }
            if (depth < 0) return null
        }
        if (depth != 0 || top.size != 1) return null
        val range = top.single()
        val artist = value.substring(0, range.first).trim()
        val title = value.substring(range.last + 1).trim()
        if (missing(artist) || missing(title) || artist.all { it.isDigit() }) return null
        return PairCandidate(artist, title)
    }

    fun inspect(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()): List<TagAuditFinding> = buildList {
        fun finding(field: String, before: String, proposed: String?, reason: String,
                    confidence: TagAuditConfidence = TagAuditConfidence.REVIEW) {
            add(TagAuditFinding(field, before, proposed, reason, confidence))
        }
        val clean = cleanTitle(track.title)
        val file = cleanTitle(track.filename)
        val fromTitle = split(clean)
        val fromFile = split(file)
        val indexedMissingTitle = missing(track.title) || same(track.title, track.filename) ||
            (fromFile != null && same(clean, file))
        val indexedMissingArtist = missing(track.artist)
        val channelLike = channel.containsMatchIn(track.artist.trim())
        val corroborated = fromTitle != null && fromFile != null &&
            same(fromTitle.artist, fromFile.artist) && same(fromTitle.title, fromFile.title)
        val artistMatches = fromTitle != null && same(track.artist, fromTitle.artist)
        val paired = when {
            fromTitle != null && (artistMatches || corroborated || channelLike || indexedMissingArtist) -> fromTitle
            indexedMissingTitle -> fromFile
            else -> null
        }
        if (paired != null) {
            finding("Title", track.title, paired.title,
                "Possible embedded artist/title or filename fallback; verify complete recording version")
            if (indexedMissingArtist || !artistMatches && (corroborated || channelLike || indexedMissingTitle)) {
                // Never propose replacing multiple existing credits or a compound inferred name.
                val candidate = paired.artist.takeIf { !track.artist.contains(';') && !it.contains(';') &&
                    (!explicitJoin.containsMatchIn(it) || evidence.knownElsewhere(it, track)) && !channel.containsMatchIn(it) }
                finding("Artist", track.artist, candidate,
                    "Possible uploader or missing artist; title/filename are not independent recording evidence")
            }
        } else {
            if (indexedMissingTitle) finding("Title", track.title, null,
                "Missing or filename-like indexed title; no unambiguous artist/title split")
            else if (clean.isNotBlank() && clean != track.title) {
                val onlyExplicit = specificBracket.containsMatchIn(track.title) &&
                    clean == specificBracket.replace(track.title, "").trim() && !looseMarker.containsMatchIn(clean)
                finding("Title", track.title, clean, "Possible download or formatting suffix",
                    if (onlyExplicit) TagAuditConfidence.CLEAR_TEXT else TagAuditConfidence.REVIEW)
            } else if (looseMarker.containsMatchIn(track.title) || linkMarker.containsMatchIn(track.title) || track.title.contains('_') ||
                emptyBracket.containsMatchIn(track.title) || white.replace(track.title, " ") != track.title) {
                finding("Title", track.title, null, "Possible import or formatting artefact; verify intended title")
            } else if (fromTitle == null && separator.containsMatchIn(clean) &&
                (channelLike || indexedMissingArtist || same(clean, file))) {
                finding("Title", track.title, null, "Ambiguous artist/title separators; manual review")
            }
            if (indexedMissingArtist) {
                val candidate = fromFile?.takeIf { same(it.title, clean) }?.artist
                finding("Artist", track.artist, candidate, "Missing artist; filename candidate requires verification")
            } else if (channelLike) {
                finding("Artist", track.artist, null, "Possible YouTube channel or Topic credit; verify actual performers")
            } else if (fromFile != null && same(fromFile.title, clean) && !same(track.artist, fromFile.artist) &&
                track.artist.split(';').none { same(it, fromFile.artist) }) {
                finding("Artist", track.artist, null, "Artist differs from filename credit; may be uploader or alternate credit")
            }
        }
        if (!indexedMissingArtist && none { it.field == "Artist" }) {
            val credits = track.artist.split(';').map(String::trim)
            val suspect = credits.filter { credit ->
                !evidence.knownElsewhere(credit, track) &&
                    (explicitJoin.containsMatchIn(credit) || possibleJoin.containsMatchIn(credit))
            }
            val splits = suspect.associateWith { credit ->
                val pieces = credit.split(Regex("""(?i)\s+(?:[&+]|feat(?:uring)?\.?|ft\.?|vs\.?|versus\.?|pres(?:ents)?\.?|with|x)\s+"""))
                    .map(String::trim)
                pieces.takeIf { it.size == 2 && it.all { name -> evidence.knownElsewhere(name, track) } }
            }
            val proposed = if (suspect.isNotEmpty() && splits.values.all { it != null }) {
                credits.flatMap { splits[it] ?: listOf(it) }.distinctBy(::key).joinToString("; ")
            } else null
            if (proposed != null) {
                finding("Artist", track.artist, proposed, "Separate credits occur elsewhere in GMMP; verify collaboration")
            } else if (suspect.any { explicitJoin.containsMatchIn(it) } ||
                track.artist.contains('_') || track.artist.contains('\n') ||
                white.replace(track.artist, " ") != track.artist.trim() ||
                linkMarker.containsMatchIn(track.artist) || looseMarker.containsMatchIn(track.artist)) {
                finding("Artist", track.artist, null, "Possible artist separator or formatting issue; preserve actual performer names")
            }
        }
    }

    // Genre lookups must not silently send suspected wrong artist/title or use
    // speculative replacements. User can correct metadata and rescan first.
    fun canLookup(track: TagAuditTrack, evidence: TagAuditArtistEvidence = TagAuditArtistEvidence()): Boolean =
        !missing(track.artist) && !missing(track.title) && inspect(track, evidence).none {
            it.field == "Title" || it.field == "Artist"
        }
}
