package io.github.alagga.gonesmart

import java.util.Locale

/** Evidence from the same fresh GMMP catalogue, not a global artist whitelist. */
internal class TagAuditArtistEvidence(tracks: List<TagAuditTrack> = emptyList()) {
    private fun key(s: String) = s.trim().lowercase(Locale.ROOT)
    private val counts = mutableMapOf<String, Int>()
    private val commaPartners = mutableMapOf<String, MutableSet<String>>()
    init {
        for (track in tracks) {
            for (credit in track.artist.split(';').distinct()) {
                val parts = credit.split(',').map(::key)
                if (parts.size in 2..8 && parts.none(String::isBlank)) {
                    for (part in parts) commaPartners.getOrPut(part) { mutableSetOf() }
                        .addAll(parts.filterNot { it == part })
                }
            }
            track.artist.split(';').map(::key).filter(String::isNotBlank).distinct().forEach {
                counts[it] = (counts[it] ?: 0) + 1
            }
        }
    }

    // Different partners across independent list-shaped catalogue credits
    // corroborate a recurring collaborator, not a single comma-name alias.
    fun recurringCollaborator(name: String): Boolean = (commaPartners[key(name)]?.size ?: 0) >= 2

    fun knownElsewhere(name: String, track: TagAuditTrack): Boolean {
        val k = key(name)
        val own = track.artist.split(';').any { key(it) == k }
        return (counts[k] ?: 0) > if (own) 1 else 0
    }
}
