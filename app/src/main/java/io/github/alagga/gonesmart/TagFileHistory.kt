package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagLedger.namesOf
import java.io.File
import org.json.JSONObject

/** Read-only projection of the companion's checked receipts. A display row
 * alone never authorizes undo. The host verifies the source and revision. */
internal object TagFileHistory {
    enum class Status { INTERRUPTED, BLOCKED, ROLLED_BACK, AVAILABLE, RESTORED, ARCHIVED }
    data class Change(val base:JSONObject,val last:JSONObject,val events:List<JSONObject>,
                      val visible:Set<String> = base.namesOf("fields")) {
        val fields get()=last.namesOf("remaining").intersect(visible)
        val pending get()=last.getString("state")=="pending" && last.namesOf("fields").any { it in visible }
        val blocked get()=last.getString("state")=="pending" && !pending
        val available get()=last.getString("state")=="verified" && fields.isNotEmpty()
        val status get()=when {
            pending -> Status.INTERRUPTED
            blocked -> Status.BLOCKED
            base.getString("state")=="archived" -> Status.ARCHIVED
            base.getString("state")=="reverted" -> Status.ROLLED_BACK
            available -> Status.AVAILABLE
            else -> Status.RESTORED
        }
        val label get()=base.getString("filename")+"\n"+base.getString("path").substringBeforeLast('/')
    }

    fun changes(records:List<JSONObject>):List<Change> =
        records.groupBy { it.getString("source") }.map { (source,group) ->
            val base=group.single { it.getString("op")==source }
            check(group.all { it.getLong("song")==base.getLong("song") && it.getString("path")==base.getString("path") })
            val events=group.sortedByDescending { it.getInt("step") }
            val last=events.firstOrNull { it.getString("state")!="reverted" } ?: base
            Change(base,last,events)
        }.sortedByDescending { it.base.getLong("time") }

    // Never edit or re-encode a receipt for display. In particular the latest revision
    // remains authoritative even if the last undo touched only the other checker.
    fun scoped(changes:List<Change>,genre:Boolean):List<Change> {
        val allowed=TagApplyPolicy.checkerFields(genre)
        return changes.mapNotNull { h ->
            val visible=h.visible.intersect(allowed)
            if(visible.isEmpty()) null else h.copy(visible=visible,
                events=h.events.filter { e -> e.namesOf("fields").any { it in visible } })
        }
    }

    data class Hit(val change:Change,val matching:Set<String>,val undo:Set<String>)

    const val ALL="All fields"
    const val FILENAME="Filename"
    val filters=listOf(ALL,FILENAME)+TagApplyPolicy.fields

    // Only changed fields can authorize a selection. File and artist hits are for navigation.
    fun search(changes:List<Change>,query:String,filter:String=ALL,withinBatch:Boolean=false):List<Hit> {
        val q=query.trim()
        if(filter !in filters || (q.isEmpty() && filter==ALL && !withinBatch)) return emptyList()
        fun found(s:String?)=s?.contains(q,ignoreCase=true)==true
        return changes.mapNotNull { h ->
            val r=h.base
            if(filter==FILENAME) return@mapNotNull if(found(r.getString("filename")))
                Hit(h,emptySet(),emptySet()) else null
            val before=r.getJSONArray("before")
            val after=r.getJSONArray("after")
            fun indexed(i:Int)=found(before.optString(i)) || found(after.optString(i))
            val matching=h.visible.filterTo(linkedSetOf()) { field ->
                val i=TagApplyPolicy.indexedFields.indexOf(field)
                (filter==ALL || field==filter) && (q.isEmpty() ||
                    found(raw(r,"rawBefore",field)) || found(raw(r,"rawAfter",field)) ||
                    (i>=0 && indexed(i)) || (field=="Artist" && found(r.optString("verifiedArtist"))))
            }
            if(matching.isEmpty() && (filter!=ALL || !(found(r.getString("filename")) ||
                indexed(0) || indexed(1) || found(r.optString("verifiedArtist"))))) return@mapNotNull null
            Hit(h,matching,if(h.available) matching.intersect(h.fields) else emptySet())
        }.sortedByDescending { it.undo.isNotEmpty() }
    }

    fun batches(changes:List<Change>)=changes.groupBy { it.base.getString("batch") }.values
        .map { batch -> batch.sortedBy { it.status.ordinal } }
        .sortedByDescending { batch -> batch.any { it.pending } }

    fun matches(record:JSONObject,track:TagAuditTrack):Boolean =
        record.getLong("song").toString()==track.key &&
            record.getString("filename")==track.filename &&
            TagTestTransaction.hash(record.getString("path").toByteArray())==track.testWriteProof

    // Worker only. Keep small lookup keys instead of retaining artwork patches,
    // paths or tag values. Always reread matching receipts for state transitions.
    class Index(private val root:File) {
        private val songs=hashMapOf<String,Long>()
        fun load(track:TagAuditTrack):List<Change> {
            val song=track.key.toLongOrNull() ?: return emptyList()
            val records=TagLedger.entries(root).mapNotNull { file ->
                val key=file.nameWithoutExtension
                val known=songs[key]
                if(known!=null && known!=song) return@mapNotNull null
                val r=TagLedger.read(root,key)
                songs[key]=r.getLong("song")
                r.takeIf { matches(it,track) }
            }
            return changes(records)
        }
    }

    fun values(record:JSONObject):Map<String,String> = record.namesOf("fields").associateWith { field ->
        val i=TagApplyPolicy.indexedFields.indexOf(field)
        if(i>=0) record.getJSONArray("after").getString(i)
        else raw(record,"rawAfter",field).orEmpty()
    }

    private fun raw(r:JSONObject,key:String,field:String):String? {
        val obj=r.getJSONObject(key)
        return if(obj.isNull(field)) null else obj.getString(field).replace("\u0000","; ")
    }

    fun difference(r:JSONObject,field:String,reverse:Boolean=false):String {
        val old=raw(r,if(reverse) "rawAfter" else "rawBefore",field)
        val new=raw(r,if(reverse) "rawBefore" else "rawAfter",field)
        val i=TagApplyPolicy.indexedFields.indexOf(field)
        fun indexed(key:String)=when {
            i<0 -> null
            field=="Artist" && key=="after" && r.has("verifiedArtist") -> r.getString("verifiedArtist")
            else -> r.getJSONArray(key).getString(i)
        }
        val a=indexed(if(reverse) "after" else "before")
        val b=indexed(if(reverse) "before" else "after")
        fun display(s:String?)=s?.ifEmpty { "(empty)" } ?: "(absent)"
        return buildString {
            if(old!=new) append(display(old)+" → "+display(new))
            if(a!=b && (old!=a || new!=b)) {
                if(isNotEmpty()) append("\n")
                append("GMMP · "+display(a)+" → "+display(b))
            }
            if(isEmpty()) append(display(new)+" · Same displayed value")
        }
    }
}
