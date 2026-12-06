package io.github.alagga.gonesmart

/** External evidence is always a draft; a recording is not a release edition. */
internal object MetadataOnlinePolicy {
    data class Release(val title: String, val artist: String, val year: Int?)
    data class Evidence(val title: String, val artists: List<String>, val remixers: List<String>,
                        val composers: List<String>, val releases: List<Release>, val completeReleases: Boolean)
    data class Result(val evidence: Evidence?, val status: String)
    private fun key(value: String) = MetadataTextRules.key(java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFC))
    private fun valid(value: String) = !MetadataTextRules.missing(value) &&
        !MetadataTextRules.linkMarker.containsMatchIn(value) &&
        !MetadataTextRules.channel.containsMatchIn(value)
    private fun parts(value: String) = value.split(';').map(String::trim).filter(::valid)
    private fun merge(old: String, names: List<String>) =
        (parts(old).filterNot { key(it) in setOf("various artists","various","va") } + names.filter(::valid))
            .distinctBy(::key).joinToString("; ")
    fun suggestions(track: TagAuditTrack, local: List<TagAuditFinding>, e: Evidence): List<TagAuditFinding> {
        fun effective(field: String, old: String): String {
            val f = local.filter { it.field == field }.singleOrNull()
            return if (f?.confidence == TagAuditConfidence.CLEAR_TEXT && !f.proposed.isNullOrBlank()) f.proposed else old
        }
        val result = mutableListOf<TagAuditFinding>()
        fun propose(field: String, old: String, candidate: String?, reason: String) {
            if (candidate.isNullOrBlank() || !valid(candidate) || key(effective(field,old)) == key(candidate)) return
            result.add(TagAuditFinding(field,old,candidate,"MusicBrainz exact recording; "+reason,TagAuditConfidence.REVIEW))
        }
        val artist = effective("Artist",track.artist)
        // The provider may omit featured/remix credits; never delete existing artists.
        propose("Artist",track.artist,merge(artist,e.artists+e.remixers),"credited artist/remixer addition; preserve existing performers")
        // Exact full title is the lookup guard. Do not invent title corrections.
        propose("Title",track.title,e.title,"compare the complete recording title")
        val localRemix = local.singleOrNull { it.field == "Remixer" }?.proposed.orEmpty()
        if (e.remixers.isNotEmpty() && !parts(localRemix).map(::key).containsAll(e.remixers.map(::key)))
            propose("Remixer","",merge(localRemix,e.remixers),"explicit remixer relationship; raw frame not read")
        if (e.composers.isNotEmpty()) propose("Composer",track.composer,merge(effective("Composer",track.composer),e.composers),"explicit work composer relationships")
        val album = effective("Album",track.album)
        val matching = e.releases.filter { key(it.title)==key(album) }
        val albumAbsent = MetadataTextRules.missing(album) || TagAuditPolicy.isRemovableAlbum(album)
        val eligible = if (matching.isNotEmpty()) matching else if (albumAbsent && e.completeReleases &&
            e.releases.map { key(it.title) }.distinct().size == 1) e.releases else emptyList()
        if (eligible.isNotEmpty()) {
            val title = eligible.map { it.title }.distinctBy(::key).singleOrNull()
            if (albumAbsent) propose("Album",track.album,title,"one observed release title; verify edition")
            val aa = eligible.map { it.artist }.takeIf { it.all(::valid) }?.distinctBy(::key)?.singleOrNull()
            propose("Album artist",track.albumArtist,aa,"release artist credit; verify edition")
            val years = eligible.map { it.year }
            val year = years.takeIf { it.all { y -> y != null } }?.distinct()?.singleOrNull()
            if (track.yearIndexed && year != null && year in 1901..java.time.Year.now().value)
                propose("Year",track.year.takeIf { it != 0 }?.toString().orEmpty(),year.toString(),"matching release year; verify edition, not date added")
        }
        return result
    }
}
