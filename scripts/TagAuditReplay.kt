package io.github.alagga.gonesmart

import java.util.Base64

/** Host-only runner: production policies, no Android, no network or writes to music. */
fun main() {
    val decoder = Base64.getDecoder()
    val encoder = Base64.getEncoder()
    fun decode(s: String) = String(decoder.decode(s), Charsets.UTF_8)
    fun encode(s: String) = encoder.encodeToString(s.toByteArray(Charsets.UTF_8))
    val tracks = generateSequence(::readLine).filter { it.isNotBlank() }.map { line ->
        val v = line.split('\t').map(::decode)
        require(v.size == 9)
        TagAuditTrack(v[0],v[1],v[2],v[3],v[4], "House", v[5],v[6],
            v[7].toIntOrNull() ?: 0,yearIndexed=v[8]=="true")
    }.toList()
    val evidence = TagAuditArtistEvidence(tracks)
    val recordingEvidence = TagAuditRecordingEvidence(tracks)
    val fields = setOf("Title","Artist","Album","Album artist","Composer","Remixer","Year")
    for (track in tracks) {
        val local = TagAuditImportPolicy.inspect(track,evidence)
        val findings = recordingEvidence.enrich(track,TagAuditPolicy.inspect(track,evidence,local))
        for (item in TagReviewPolicy.items(track,findings,fields)) {
            if (item.key.field !in fields) continue
            println(listOf(track.key,item.key.field,item.category.name,item.finding.proposed.orEmpty(),
                item.finding.reason).joinToString("\t",transform=::encode))
        }
    }
}
