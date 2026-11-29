package io.github.alagga.gonesmart

import java.util.Locale

/** Evidence from the same fresh GMMP catalogue, not a global artist whitelist. */
internal class TagAuditArtistEvidence(tracks: List<TagAuditTrack> = emptyList()) {
    private fun key(s: String) = s.trim().lowercase(Locale.ROOT)
    private val counts = mutableMapOf<String, Int>()
    init {
        for (track in tracks) {
            track.artist.split(';').map(::key).filter(String::isNotBlank).distinct().forEach {
                counts[it] = (counts[it] ?: 0) + 1
            }
        }
    }

    fun knownElsewhere(name: String, track: TagAuditTrack): Boolean {
        val k = key(name)
        val own = track.artist.split(';').any { key(it) == k }
        return (counts[k] ?: 0) > if (own) 1 else 0
    }
}
