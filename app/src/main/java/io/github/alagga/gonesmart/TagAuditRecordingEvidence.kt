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
    private data class Identity(val artist: String, val title: String)
    private fun identity(t: TagAuditTrack): Identity? {
        if (MetadataTextRules.missing(t.artist) || MetadataTextRules.missing(t.title) ||
            MetadataTextRules.key(t.artist) in setOf("various artists", "va", "various") ||
            MetadataTextRules.channel.containsMatchIn(t.artist) || MetadataTextRules.linkMarker.containsMatchIn(t.artist) ||
            MetadataTextRules.linkMarker.containsMatchIn(t.title)) return null
        return Identity(MetadataTextRules.key(t.artist), MetadataTextRules.key(t.title))
    }
    private val identities = tracks.mapNotNull { t -> identity(t)?.let { it to t } }
        .groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }
    private val groups = tracks.mapNotNull { t -> key(t)?.let { it to t } }
        .groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }

    fun enrich(track: TagAuditTrack, findings: List<TagAuditFinding>): List<TagAuditFinding> {
        val identityPeers = identity(track)?.let { identities[it] }.orEmpty().filter { it.key != track.key }
        val missingAlbum = MetadataTextRules.missing(track.album) || TagAuditPolicy.isRemovableAlbum(track.album)
        val albums = if (missingAlbum) identityPeers.map { it.album }.filterNot {
            MetadataTextRules.missing(it) || TagAuditPolicy.isRemovableAlbum(it) ||
                MetadataTextRules.linkMarker.containsMatchIn(it) || MetadataTextRules.looseMarker.containsMatchIn(it)
        }.distinctBy(MetadataTextRules::key) else emptyList()
        val album = albums.singleOrNull()
        val withAlbum = if (albums.size > 1 && findings.none { it.field == "Album" && it.proposed != null && !it.remove }) {
            findings.filterNot { it.field == "Album" } + TagAuditFinding("Album", track.album, null,
                "Exact local artist and full title have conflicting albums; verify edition", TagAuditConfidence.REVIEW)
        } else if (album != null && findings.none { it.field == "Album" && it.proposed != null && !it.remove }) {
            findings.filterNot { it.field == "Album" } + TagAuditFinding("Album", track.album, album,
                "Exact local artist and full title; one observed album, verify edition", TagAuditConfidence.REVIEW)
        } else findings
        val peers = key(track)?.let { groups[it] }?.filter { it.key != track.key }.orEmpty()
        if (peers.isEmpty()) return withAlbum
        return withAlbum.map { f ->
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
