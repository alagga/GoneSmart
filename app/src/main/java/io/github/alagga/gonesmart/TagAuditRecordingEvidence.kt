package io.github.alagga.gonesmart

/** Read-only snapshot evidence from exact complete indexed recording identity.
 * No fuzzy title match, no cross-album propagation, no additional SQL. */
internal class TagAuditRecordingEvidence(tracks: List<TagAuditTrack>) {
    private data class Key(val artist: String, val title: String, val album: String)
    private fun key(t: TagAuditTrack): Key? {
        val fields = listOf(t.artist, t.title, t.album)
        if (fields.any(MetadataTextRules::missing) ||
            MetadataTextRules.key(t.artist) in setOf("various artists", "va", "various") ||
            MetadataTextRules.linkMarker.containsMatchIn(t.artist) ||
            MetadataTextRules.channel.containsMatchIn(t.artist)) return null
        return Key(MetadataTextRules.key(t.artist), MetadataTextRules.key(t.title), MetadataTextRules.key(t.album))
    }
    private val groups = tracks.mapNotNull { t -> key(t)?.let { it to t } }
        .groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }

    fun enrich(track: TagAuditTrack, findings: List<TagAuditFinding>): List<TagAuditFinding> {
        val peers = key(track)?.let { groups[it] }?.filter { it.key != track.key } ?: return findings
        if (peers.isEmpty()) return findings
        return findings.map { f ->
            if (f.proposed != null) return@map f
            val candidate = when {
                f.field == "Year" && track.year <= 1900 ->
                    peers.map { it.year }.filter { it in 1901..java.time.Year.now().value }
                        .distinct().singleOrNull()?.toString()
                f.field == "Genre" && (MetadataTextRules.missing(track.genre) ||
                    MetadataTextRules.key(track.genre) in setOf("other", "music", "sampler")) ->
                    peers.mapNotNull { TagAuditGenrePolicy.tokens(it.genre)?.joinToString("; ") }
                        .distinctBy(MetadataTextRules::key).singleOrNull()
                else -> null
            }
            if (candidate == null) f else f.copy(proposed = candidate,
                reason = "Matching local artist, full title and album; verify recording/edition",
                confidence = TagAuditConfidence.REVIEW)
        }
    }
}
