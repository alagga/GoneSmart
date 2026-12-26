package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagReviewPolicy.Category
import io.github.alagga.gonesmart.TagReviewSession.Row
import io.github.alagga.gonesmart.TagReviewSession.Snapshot

internal object TagImportPolicy {
    val fields=TagApplyPolicy.fields.toSet()

    // Both identifiers must be new. A re-index can change an ID, a move can change a path.
    fun fresh(tracks:List<TagAuditTrack>,ids:Set<String>,paths:Set<String>):List<TagAuditTrack> {
        val unique=tracks.mapNotNull { it.testWriteProof }.groupingBy { it }.eachCount()
        return tracks.filter { it.key !in ids && TagApplyPolicy.readOnlyReason(it)==null &&
            it.testWriteProof !in paths && unique[it.testWriteProof]==1 }
    }
    // A broad URL match may swallow an adjacent value, e.g. www.site.com;House.
    // Require every token to be promotional, even when review offers removal.
    fun removable(field:String,value:String):Boolean {
        if(value.isBlank() || value.any(Char::isISOControl)) return false
        return when(field) {
            "Album" -> ',' !in value && ';' !in value && TagAuditPolicy.isRemovableAlbum(value)
            "Genre" -> value.split(';',',').all {
                it.isNotBlank() && !TagAuditGenrePolicy.isMissing(it) && TagAuditGenrePolicy.isRemovable(it)
            }
            else -> false
        }
    }

    fun safeGenre(before:String,value:String):Boolean {
        val proposal=TagAuditGenrePolicy.inspect(TagAuditTrack("","","","","",before)) ?: return false
        return !proposal.remove && proposal.confidence==TagAuditConfidence.CLEAR_TEXT && proposal.proposed==value
    }

    fun actionable(r:Row)=r.items.filter { !it.manualOnly && (it.key.field!="Genre" || r.findings.any { f -> f.field=="Genre" }) &&
        (it.category==Category.REMOVABLE || TagAiReviewPolicy.missingGenre(it) ||
            it.key.field in fields && it.category in setOf(Category.REVIEW,Category.SAFE)) }
    fun automatic(r:Row,clearPromotions:Boolean=false):Map<String,String> {
        if(TagApplyPolicy.readOnlyReason(r.track)!=null || r.track.rawRemixer==null) return emptyMap()
        val items=actionable(r)
        for(item in items) {
            val f=item.finding
            if(item.category==Category.REMOVABLE) {
                val current=when(item.key.field) {
                    "Album" -> r.track.album
                    "Genre" -> r.track.genre
                    else -> return emptyMap()
                }
                if(!clearPromotions || !f.remove || f.proposed!="" || f.before!=current ||
                    !removable(item.key.field,current)) return emptyMap()
            } else if(item.key.field=="Genre" && !safeGenre(r.track.genre,f.proposed.orEmpty())) return emptyMap()
            else if(item.category!=Category.SAFE || f.remove || f.proposed.isNullOrBlank() ||
                f.confidence!=TagAuditConfidence.CLEAR_TEXT) return emptyMap()
        }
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
