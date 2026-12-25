package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagReviewPolicy.Category
import io.github.alagga.gonesmart.TagReviewSession.Row
import io.github.alagga.gonesmart.TagReviewSession.Snapshot

internal object TagImportPolicy {
    val fields=TagApplyPolicy.fields.filterNot { it=="Genre" }.toSet()

    // Both identifiers must be new. A re-index can change an ID, a move can change a path.
    fun fresh(tracks:List<TagAuditTrack>,ids:Set<String>,paths:Set<String>):List<TagAuditTrack> {
        val unique=tracks.mapNotNull { it.testWriteProof }.groupingBy { it }.eachCount()
        return tracks.filter { it.key !in ids && TagApplyPolicy.readOnlyReason(it)==null &&
            it.testWriteProof !in paths && unique[it.testWriteProof]==1 }
    }
    fun actionable(r:Row)=r.items.filter { it.key.field in fields && !it.manualOnly &&
        it.category in setOf(Category.REVIEW,Category.SAFE) }
    fun automatic(r:Row):Map<String,String> {
        if(TagApplyPolicy.readOnlyReason(r.track)!=null || r.track.rawRemixer==null) return emptyMap()
        val items=actionable(r)
        if(items.any { it.category!=Category.SAFE || it.finding.remove || it.finding.proposed.isNullOrBlank() ||
            it.finding.confidence!=TagAuditConfidence.CLEAR_TEXT }) return emptyMap()
        return items.associate { it.key.field to checkNotNull(it.finding.proposed) }
    }
    fun empty()=Snapshot(emptyList(),emptyList(),fields,Category.REVIEW,0,0,
        emptySet(),emptySet(),emptyMap(),emptyMap(),emptyMap(),"")
    // Merge only the tracks actually opened. A later import can finish while reviewing.
    fun merge(current:Snapshot,edited:Snapshot,opened:Set<String>):Snapshot {
        val keep=current.rows.filter { it.track.key !in opened }
        val active=edited.rows.filter { row ->
            actionable(row).any { it.key !in edited.ignored } ||
                row.items.any { it.key in edited.manual && it.key !in edited.ignored }
        }
        val rows=(keep+active).distinctBy { it.track.key }
        val ids=active.mapTo(hashSetOf()) { it.track.key }
        fun retain(k:TagReviewPolicy.Key)=k.track !in opened && k.track !in ids
        return empty().copy(rows=rows,base=rows,
            selected=current.selected.filterTo(hashSetOf(),::retain)+edited.selected.filter { it.track in ids },
            ignored=current.ignored.filterTo(hashSetOf(),::retain)+edited.ignored.filter { it.track in ids },
            manual=current.manual.filterKeys(::retain)+edited.manual.filterKeys { it.track in ids },
            ai=current.ai.filterKeys(::retain)+edited.ai.filterKeys { it.track in ids })
    }
}
