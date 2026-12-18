package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagLedger.namesOf
import java.io.File
import org.json.JSONObject

/** Read-only projection of the companion's checked receipts. A display row
 * alone never authorizes undo. The host verifies the source and revision. */
internal object TagFileHistory {
    data class Change(val base:JSONObject,val last:JSONObject,val events:List<JSONObject>) {
        val fields get()=last.namesOf("remaining")
        val pending get()=last.getString("state")=="pending"
        val available get()=last.getString("state")=="verified" && fields.isNotEmpty()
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
        val a=if(i<0) null else r.getJSONArray(if(reverse) "after" else "before").getString(i)
        val b=if(i<0) null else r.getJSONArray(if(reverse) "before" else "after").getString(i)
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
