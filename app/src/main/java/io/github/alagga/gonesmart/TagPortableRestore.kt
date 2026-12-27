package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagLedger.namesOf
import java.io.File
import org.json.JSONObject

/** Treat an archive as proposed values only. Never transfer its path, patch,
 * playback stats, album IDs, operation IDs or native journal to the host. */
internal object TagPortableRestore {
    private val indexed=TagApplyPolicy.indexedFields
    data class Plan(val edit:TagApplyPolicy.Edit,val path:String,val display:String,
                    val raw:Map<String,String>,val expected:String,val regional:Boolean) {
        fun proof()=JSONObject().put("hash",expected).put("regional",regional).put("values",JSONObject(raw))
    }
    data class Review(val plans:List<Plan>,val skipped:Int)
    private fun original(base:JSONObject,field:String):String {
        val values=base.getJSONObject("rawBefore")
        return if(values.isNull(field)) "" else (values.get(field) as String).replace("\u0000","; ")
    }

    // Only the newest verified state per exact path may be offered. Never
    // fall through to an earlier edit on ambiguity, pending work or full undo.
    fun unpack(dir:File,input:java.io.InputStream,step:(Int,Int)->Unit) {
        TagLedger.readArchive(input,step) { key,bytes ->
            val dest=TagLedger.file(dir,key)
            check(dest.createNewFile()) { "Duplicate history entry" }
            dest.writeBytes(bytes)
        }
    }

    fun review(dir:File,tracks:List<TagAuditTrack>,step:(Int,Int)->Unit={_,_->},allowed:List<String> = TagApplyPolicy.fields):Review {
        val live=tracks.filter { it.testWriteProof!=null }.groupBy { it.testWriteProof }
        val paths=linkedMapOf<String,MutableList<String>>()
        val files=TagLedger.entries(dir)
        for((i,file) in files.withIndex()) {
            step(i,files.size)
            val key=file.nameWithoutExtension
            val record=TagLedger.read(dir,key)
            paths.getOrPut(record.getString("path")) { mutableListOf() }.add(key)
        }
        val plans=mutableListOf<Plan>()
        for((i,group) in paths.entries.withIndex()) {
            step(i,paths.size)
            val path=group.key
            val identity=TagTestTransaction.hash(path.toByteArray())
            val track=live[identity]?.singleOrNull() ?: continue
            val proposal=try {
                val rows=group.value.map { TagLedger.read(dir,it) }
                plan(rows,track,allowed)
            } catch(_:Exception) { null }
            if(proposal!=null) plans.add(proposal)
        }
        return Review(plans.sortedBy { it.path },paths.size-plans.size)
    }

    fun plan(rows:List<JSONObject>,track:TagAuditTrack,allowed:List<String> = TagApplyPolicy.fields):Plan {
        require(rows.none { it.getString("state")=="pending" })
        val verified=rows.filter { it.getString("state")=="verified" }
        val time=verified.maxOf { it.getLong("time") }
        require(rows.none { it.getString("state")=="archived" && it.getLong("time")>=time })
        val last=verified.single { it.getLong("time")==time }
        val path=last.getString("path")
        val digest=TagTestTransaction.hash(path.toByteArray())
        require(track.testWriteProof==digest && track.filename==last.getString("filename"))
        require(rows.all { it.getString("path")==path })
        val chain=verified.filter { it.getString("source")==last.getString("source") }.sortedBy { it.getInt("step") }
        val base=chain.first()
        require(base.getString("source")==base.getString("op") && chain.last()===last)
        var active=base.namesOf("fields")
        for((i,row) in chain.withIndex()) {
            require(row.getInt("step")==i && row.getLong("song")==base.getLong("song") &&
                row.getString("batch")==base.getString("batch"))
            if(i>0) {
                val removed=row.namesOf("fields")
                require(active.containsAll(removed) && chain[i-1].getString("afterHash")==row.getString("beforeHash"))
                active=active-removed
            }
            require(active==row.namesOf("remaining"))
        }
        active=active.intersect(allowed)
        require(active.isNotEmpty())
        val expected=indexed.indices.map { i ->
            if(i==1 && last.has("verifiedArtist")) last.getString("verifiedArtist")
            else last.getJSONArray("after").get(i) as String
        }
        val current=TagApplyPolicy.baseline(track)
        require(TagWriteTestHost.matches(current,expected))
        val raw=active.associateWith { original(base,it) }
        val values=active.associateWith { field ->
            val i=indexed.indexOf(field)
            if(i<0) raw.getValue(field) else base.getJSONArray("before").get(i) as String
        }
        val edit=TagApplyPolicy.Edit(track.key.toLong(),track.filename,digest,current,values)
        val label=path+"\n"+active.joinToString("\n") { f ->
            f+" · "+TagFileHistory.difference(base,f,reverse=true)
        }
        val plan=Plan(edit,path,label,raw,last.getString("afterHash"),last.has("regionV1"))
        validate(plan.proof(),edit)
        return plan
    }

    fun validate(proof:JSONObject,edit:TagApplyPolicy.Edit):Map<String,String> {
        require(proof.getString("hash").matches(Regex("[a-f0-9]{64}")))
        proof.getBoolean("regional")
        val values=proof.getJSONObject("values")
        require(values.keys().asSequence().toSet()==edit.replacements.keys)
        TagApplyPolicy.checked(listOf(edit),restore=true)
        return edit.replacements.keys.associateWith { f ->
            val raw=values.get(f) as String
            require(TagApplyPolicy.validText(f,raw,edit.indexed))
            if(f=="Year" && raw.isNotEmpty()) require(TagApplyPolicy.restorableYear(raw))
            if(f=="Remixer") require(raw==edit.replacements[f])
            raw
        }
    }

    fun checkImage(proof:JSONObject,regional:Boolean,hash:String) {
        check(proof.getBoolean("regional")==regional && proof.getString("hash")==hash) {
            "File changed since the backup. No tags written."
        }
    }
}
