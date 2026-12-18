package io.github.alagga.gonesmart

import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.alagga.gonesmart.TagLedger.namesOf
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.ExecutorService

/** Companion UI owns approval and the durable mirror. Only the GMMP process touches music. */
internal class TagLibraryActions(
    private val activity:AppCompatActivity, private val executor:ExecutorService,
    private val busy:()->Boolean, private val start:(String)->Unit,
    private val progress:(String,Int,Int)->Unit, private val finish:(String,Set<String>)->Unit
) {
    data class Plan(val track:TagAuditTrack,val values:Map<String,String>,val origins:Map<String,String>)
    private data class Work(val label:String,val payload:JSONObject)
    private data class History(val base:JSONObject,val last:JSONObject) {
        val fields get()=last.namesOf("remaining")
        val pending get()=last.getString("state")=="pending"
        val label get()=base.getString("filename")+"\n"+base.getString("path").substringBeforeLast('/')
    }
    @Volatile private var stopRequested=false
    fun stopAfterFile() { stopRequested=true }
    val applied=mutableMapOf<String,Map<String,String>>()
    private val root=TagLedger.root(activity)
    private fun uuid()=UUID.randomUUID().toString()
    private fun dialog(title:String)=AlertDialog.Builder(activity).setTitle(title)
    private fun info(title:String,message:String) {
        dialog(title).setMessage(message).setPositiveButton("OK",null).show()
    }
    private fun post(action:()->Unit) = activity.runOnUiThread {
        if(!activity.isFinishing && !activity.isDestroyed) action()
    }
    private fun <T> task(label:String, action:()->T, done:(T)->Unit) {
        if(busy()) return
        stopRequested=false
        start(label)
        executor.execute {
            val result=runCatching(action)
            post {
                finish(label,emptySet())
                result.fold(done) { error ->
                    info("Operation stopped",error.message ?: "Check storage and Undo history before retrying.")
                }
            }
        }
    }
    private fun call(command:String,payload:JSONObject) =
        TagAuditLiveLibrary.library(activity.applicationContext,command,payload)
    private val save=activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if(uri!=null) task("Saving tag history…", {
            TagLedger.export(root,checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")))
        }) { info("Backup saved","Includes original tag data and file locations. Store it privately.") }
    }
    private val load=activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) task("Checking backup…", {
            TagLedger.importHistory(root,checkNotNull(activity.contentResolver.openInputStream(uri)))
        }) { n -> info("Backup imported","$n history entries added. No music changed. Undo requires matching records in GMMP.") }
    }

    fun archive() {
        if(busy()) return
        dialog("Tag history backups").setItems(arrayOf("Export private backup","Import backup","Retrieve missing undo records")) { _,i ->
            when(i) {
                0 -> dialog("Export history?").setMessage("Includes private file paths and original tag data. Keep the backup private. Undo also requires the matching GMMP records.")
                    .setPositiveButton("Export") { _,_->save.launch("GoneSmart-tags-${System.currentTimeMillis()}.gsbackup") }
                    .setNegativeButton("Cancel",null).show()
                1 -> load.launch(arrayOf("*/*"))
                else -> dialog("Retrieve undo records?")
                    .setMessage("After reinstalling GoneSmart, copy its saved undo records from GMMP back into this app. This does not restore songs or undo any edits.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Retrieve") { _,_ ->
                        task("Reading GMMP history…",{ call("library-sync",JSONObject()) }) {
                            info("History checked","$it records checked. No music changed.")
                        }
                    }.show()
            }
        }.show()
    }

    private data class Check(val plan:Plan,val edit:TagApplyPolicy.Edit,val request:JSONObject)
    private fun previews(checks:List<Check>):List<JSONObject> {
        if(checks.isEmpty()) return emptyList()
        val payload=JSONObject().put("checks",JSONArray(checks.map { it.request }))
        if(payload.toString().length<=TagApplyPolicy.MAX_PAYLOAD) {
            val result=JSONArray(call("library-previews",payload))
            if(result.length()==checks.size) return List(result.length()) { result.getJSONObject(it) }
            check(result.length()==0)
        }
        // Large tags can exceed the IPC limit as a group. Split only reads.
        if(checks.size==1) return listOf(JSONObject(call("library-review",checks.single().request)))
        val split=checks.size/2
        return previews(checks.take(split))+previews(checks.drop(split))
    }

    private fun timedProgress(label:String,start:Long,done:Int,total:Int) {
        val elapsed=android.os.SystemClock.elapsedRealtime()-start
        val eta=if(done>=3 && done<total && elapsed>=1000L) {
            val sec=elapsed*(total-done)/done/1000L
            when {
                sec>=3600 -> " · ~${sec/3600} h ${sec/60%60} min left"
                sec>=60 -> " · ~${sec/60} min left"
                else -> " · ~${sec+1} s left"
            }
        } else ""
        post { progress(label+eta,done,total) }
    }

    fun review(plans:List<Plan>) {
        val batch=uuid()
        task("Checking selected files…",{
            val current=mutableMapOf<String,Map<String,String>>()
            val ready=mutableListOf<Work>()
            val skipped=mutableListOf<String>()
            var done=0
            val start=android.os.SystemClock.elapsedRealtime()
            for(group in plans.chunked(TagApplyPolicy.PREVIEW_BATCH)) {
                if(activity.isDestroyed || stopRequested) break
                val checks=group.mapNotNull { plan ->
                    val track=plan.track
                    try {
                        val edit=TagApplyPolicy.Edit(track.key.toLong(),track.filename,
                            track.testWriteProof ?: error("Only indexed MP3s are supported. Rescan if needed."),
                            TagApplyPolicy.baseline(track),plan.values)
                        val request=JSONObject().put("song",edit.id).put("batch",batch).put("op",uuid())
                            .put("edit",TagApplyJson.encode(listOf(edit))).put("origin",JSONObject(plan.origins).toString())
                        Check(plan,edit,request)
                    } catch(e:Exception) {
                        val reason=when {
                            !track.filename.endsWith(".mp3",true) -> "not-mp3"
                            track.testWriteProof==null -> "missing-scan-identity"
                            else -> "invalid-edit"
                        }
                        android.util.Log.i("GoneSmart","TagLibrary | preview skipped=$reason")
                        skipped.add(track.filename+" · "+(e.message ?: "Cannot verify file"))
                        null
                    }
                }
                val results=previews(checks)
                for((index,check) in checks.withIndex()) {
                    val (plan,edit,request)=check
                    val track=plan.track
                    var verified=results[index]
                    if(verified.has("blocked")) {
                        val blocked=verified.getJSONObject("blocked")
                        val allowed=edit.replacements.filterKeys { !blocked.has(it) }
                        for(name in blocked.keys()) skipped.add(track.filename+" · "+name+" · "+blocked.getString(name))
                        if(allowed.isEmpty()) continue
                        val partial=edit.copy(replacements=allowed)
                        request.put("edit",TagApplyJson.encode(listOf(partial)))
                            .put("origin",JSONObject(plan.origins.filterKeys { it in allowed }).toString())
                        verified=previews(listOf(Check(plan,partial,request))).single()
                        if(verified.has("blocked")) {
                            skipped.add(track.filename+" · Library changed. Scan again.")
                            continue
                        }
                    }
                    if(verified.has("error")) {
                        skipped.add(track.filename+" · "+verified.getString("error"))
                        continue
                    }
                    if(verified.optBoolean("current")) {
                        val checked=TagApplyJson.decode(request.getString("edit")).single()
                        current[checked.id.toString()]=checked.replacements
                        continue
                    }
                    request.put("proof",verified.getString("proof")).put("checks",verified.getJSONObject("checks"))
                    val raw=verified.getJSONObject("raw")
                    val summary=plan.values.filterKeys { raw.has(it) }.entries.joinToString("\n") { (field,value) ->
                        val previous=raw.getString(field)
                        val idx=TagApplyPolicy.indexedFields.indexOf(field)
                        val indexed=edit.indexed.getOrNull(idx)
                        val difference=if(indexed!=null && indexed!=previous) " (GMMP: ${indexed.ifBlank { "empty" }})" else ""
                        "$field · ${plan.origins[field]}\n${previous.ifBlank { "empty" }}$difference → ${value.ifEmpty { "remove" }}"
                    }
                    ready.add(Work(track.filename+" · "+verified.getString("format")+"\n"+track.folder+"\n"+summary,request))
                }
                done+=group.size
                timedProgress("Checking files",start,done,plans.size)
            }
            android.util.Log.i("GoneSmart","TagLibrary | skipped=${skipped.size} ready=${ready.size}")
            android.util.Log.i("GoneSmart","TagLibrary | preview count=$done ms=${android.os.SystemClock.elapsedRealtime()-start}")
            Triple(ready,skipped,current)
        }) { (ready,skipped,current) ->
            if(!stopRequested && current.isNotEmpty()) {
                applied.clear()
                applied.putAll(current)
                finish("Already up to date · ${current.size}",current.keys.toSet())
            }
            val resolved=if(current.isEmpty()) "" else "\nAlready up to date · ${current.size}"
            val skippedFiles=plans.size-ready.size-current.size
            if(stopRequested) info("Check stopped","No files were written. Your selection is kept.")
            else if(ready.isEmpty()) info(if(skipped.isEmpty()) "Already up to date" else "No changes available","No files were written."+resolved+"\n"+skipped.take(20).joinToString("\n"))
            else {
                val count=if(ready.size==1) "1 file" else "${ready.size} files"
                val skip=resolved+(if(skippedFiles==0) "" else "\nSkipped files · $skippedFiles") + if(skipped.isNotEmpty()) "\nSee Details for excluded tags." else ""
                val confirmation=dialog("Write tags to $count?")
                    .setMessage("Original tags are backed up automatically. You can restore them in Undo history."+skip)
                    .setNegativeButton("Cancel",null)
                    .setNeutralButton("Details",null)
                    .setPositiveButton("Write tags") { _,_->execute("library-apply",ready) }.create()
                confirmation.setOnShowListener {
                    confirmation.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                        val entries=ready.map { it.label.substringBefore('\n') }+
                            skipped.map { "Skipped · "+it }
                        val list=dialog("Tag changes").setItems(entries.toTypedArray(),null)
                            .setNegativeButton("Back",null).show()
                        list.listView.setOnItemClickListener { _,_,index,_ ->
                            info("Tag changes",ready.getOrNull(index)?.label ?: skipped[index-ready.size])
                        }
                    }
                }
                confirmation.show()
            }
        }
    }

    private fun execute(command:String,work:List<Work>) {
        if(busy()) return
        val label=when(command) {
            "library-apply" -> "Writing tags"
            "library-undo" -> "Undoing changes"
            else -> "Recovering files"
        }
        stopRequested=false
        start(label)
        executor.execute {
            applied.clear()
            val changed=mutableSetOf<String>()
            val failures=mutableListOf<String>()
            var stopped=false
            val start=android.os.SystemClock.elapsedRealtime()
            var currentCount=0
            var completed=0
            for((i,w) in work.withIndex()) {
                if(activity.isDestroyed || stopRequested) break
                if(i==0) post { progress(label,0,work.size) }
                try {
                    if(command=="library-apply") work.getOrNull(i+1)?.payload?.let { next ->
                        val edit=TagApplyJson.decode(next.getString("edit")).single()
                        w.payload.put("nextSong",edit.id).put("nextIdentity",edit.digest)
                    }
                    val state=call(command,w.payload)
                    if(command=="library-apply" && state.startsWith("skipped:")) {
                        failures.add(w.label.substringBefore('\n')+" · "+state.removePrefix("skipped:"))
                        timedProgress(label,start,i+1,work.size)
                        continue
                    }
                    val current=command=="library-apply" && state=="current"
                    check(current || state=="verified" || state=="reverted")
                    if(current) currentCount++
                    if(command=="library-apply" && (state=="verified" || current)) {
                        val edit=TagApplyJson.decode(w.payload.getString("edit")).single()
                        applied[edit.id.toString()]=edit.replacements
                    }
                    changed.add(w.payload.getLong("song").toString())
                    completed++
                    timedProgress(label,start,i+1,work.size)
                } catch(e:Exception) {
                    stopped=true
                    failures.add(w.label.substringBefore('\n')+" · "+(e.message ?: "Check Undo history"))
                    break
                }
            }
            val elapsed=android.os.SystemClock.elapsedRealtime()-start
            val summary="$label · $completed of ${work.size} completed in ${elapsed/1000}.${elapsed/100%10} s" +
                if(currentCount>0) " · $currentCount already up to date" else ""
            post {
                finish(summary,changed)
                if(failures.isNotEmpty()) dialog(if(stopped) "Stopped · check Undo history" else "${failures.size} skipped · $completed completed")
                    .setItems(failures.toTypedArray(),null).setPositiveButton("Close",null).show()
                else android.widget.Toast.makeText(activity,summary,android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun history() {
        task("Reading tag history…",{
            val all=TagLedger.entries(root).map { TagLedger.read(root,it.nameWithoutExtension) }
            val groups=all.groupBy { it.getString("source") }
            groups.map { (id,records) ->
                val base=records.single { it.getString("op")==id }
                val last=records.filter { it.getString("state")!="reverted" }
                    .maxByOrNull { it.getInt("step") } ?: base
                History(base,last)
            }.sortedByDescending { it.base.getLong("time") }.groupBy { it.base.getString("batch") }.values.toList()
        }) { batches ->
            if(batches.isEmpty()) info("Undo history","No changes recorded here. After reinstalling GoneSmart, use Tag backups to retrieve missing undo records.")
            else {
                val titles=batches.map { batch ->
                    val date=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(batch.last().base.getLong("time")))
                    val pending=batch.count { it.pending }
                    val active=batch.count { available(it) }
                    "$date · $active of ${batch.size} available"+(if(pending>0) " · $pending interrupted" else "")+"\n"+batch.first().label
                }
                dialog("Undo history").setItems(titles.toTypedArray()) { _,i -> batch(batches[i]) }
                    .setNegativeButton("Close",null).show()
            }
        }
    }

    private fun available(h:History) = h.last.getString("state")=="verified" && h.fields.isNotEmpty()
    private fun batch(entries:List<History>) {
        val active=entries.filter(::available)
        val titles=entries.map { h ->
            val state=when {
                h.pending -> "Check interrupted change"
                available(h) -> h.fields.joinToString()
                else -> "Restored"
            }
            h.label+"\n"+state
        }
        val builder=dialog("Choose a track").setItems(titles.toTypedArray()) { _,i -> details(entries[i]) }
            .setNegativeButton("Back") { _,_->history() }
        if(active.isNotEmpty()) builder.setPositiveButton("Undo batch") { _,_-> confirm(active.map { it to it.fields }) }
        builder.show()
    }

    private fun details(h:History) {
        if(h.pending) {
            val r=h.last
            dialog("Recover interrupted change?").setMessage(h.label+"\nCheck the last operation and roll back any unfinished changes. A verified change will be kept.")
                .setNegativeButton("Cancel",null).setPositiveButton("Recover") { _,_->
                    val request=JSONObject().put("op",r.getString("op")).put("song",r.getLong("song"))
                        .put("receipt",TagTestTransaction.hash(TagLedger.encode(r)))
                    execute("library-recover",listOf(Work(h.label,request)))
                }.show()
            return
        }
        val names=h.base.namesOf("fields").toList()
        val labels=names.map { f ->
            fun value(key:String):String {
                val raw=h.base.getJSONObject(key)
                return if(raw.isNull(f)) "(absent)" else raw.getString(f).replace("\u0000","; ")
            }
            "$f · ${value("rawBefore")} → ${value("rawAfter")}"+(if(!available(h) || f !in h.fields) " · restored" else "")
        }
        if(!available(h)) { info(h.label,labels.joinToString("\n")); return }
        val indices=names.indices.filter { names[it] in h.fields }
        val chosen=BooleanArray(indices.size) { true }
        dialog(h.label).setMultiChoiceItems(indices.map { labels[it] }.toTypedArray(),chosen) { _,i,on -> chosen[i]=on }
            .setPositiveButton("Review undo") { _,_->
                val fields=indices.filterIndexed { i,_ -> chosen[i] }.map { names[it] }.toSet()
                if(fields.isNotEmpty()) confirm(listOf(h to fields))
            }.setNegativeButton("Cancel",null).show()
    }

    private fun confirm(targets:List<Pair<History,Set<String>>>) {
        val actions=targets.map { (h,fields) ->
            val request=JSONObject().put("op",uuid()).put("song",h.base.getLong("song"))
                .put("source",h.base.getString("op")).put("batch",h.base.getString("batch"))
                .put("revision",h.last.getString("op")).put("fields",JSONArray(fields.toList()))
                .put("receipt",TagTestTransaction.hash(TagLedger.encode(h.base)))
            Work(h.label+"\n"+fields.joinToString(),request)
        }
        dialog("Undo selected changes?").setMessage("Restore these fields from history. If a file has changed, the operation stops.\n\n"+
            actions.joinToString("\n\n") { it.label })
            .setNegativeButton("Cancel",null).setPositiveButton("Undo") { _,_->execute("library-undo",actions) }.show()
    }
}
