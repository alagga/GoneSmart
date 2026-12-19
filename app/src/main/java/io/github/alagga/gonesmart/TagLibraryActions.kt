package io.github.alagga.gonesmart

import android.text.SpannableStringBuilder
import io.github.alagga.gonesmart.TagFileHistory.Status
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.alagga.gonesmart.TagFileHistory.Change as History
import androidx.activity.result.contract.ActivityResultContracts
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
    private data class Work(val label:String,val payload:JSONObject,val plan:Plan?=null,val receipt:JSONObject?=null)
    private val cache=TagApplyPolicy.PreviewCache<Plan,Work>()
    @Volatile private var stopRequested=false
    fun stopAfterFile() { stopRequested=true }
    val applied=mutableMapOf<String,Map<String,String>>()
    private val root=TagLedger.root(activity)
    private val fileIndex=TagFileHistory.Index(root)
    val revertedIds=mutableSetOf<String>()
    val currentIds=mutableSetOf<String>()
    val restored=mutableMapOf<String,JSONObject>()
    private fun clearResults() {
        applied.clear()
        revertedIds.clear()
        currentIds.clear()
        restored.clear()
    }
    private fun uuid()=UUID.randomUUID().toString()
    private fun dialog(title:String)=CompanionDialogBuilder(activity).setTitle(title)
    private fun info(title:String,message:String) {
        dialog(title).setMessage(message).setPositiveButton("OK",null).show()
    }
    private fun post(action:()->Unit) = activity.runOnUiThread {
        if(!activity.isFinishing && !activity.isDestroyed) action()
    }
    private fun <T> task(label:String, action:()->T, resolve:(T)->Set<String> = { emptySet() }, done:(T)->Unit) {
        if(busy()) return
        stopRequested=false
        start(label)
        executor.execute {
            val result=runCatching(action)
            post {
                finish(label,result.getOrNull()?.let(resolve).orEmpty())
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
            val started=android.os.SystemClock.elapsedRealtime()
            val result=JSONArray(call("library-previews",payload))
            val ms=android.os.SystemClock.elapsedRealtime()-started
            if(ms>=500) android.util.Log.i("GoneSmart","TagLibrary | preview batch files=${checks.size} ms=$ms")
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

    private val previewPrefs by lazy { activity.getSharedPreferences("tag-preview",0) }
    private fun mode()=previewPrefs.getString("mode","Direct") ?: "Direct"

    fun previewSettings() {
        if(busy()) return
        fun saveMode(value:String) { previewPrefs.edit().putString("mode",value).apply() }
        dialog("Write mode · "+mode())
            .setMessage("Direct starts after confirmation and checks each file as it goes.\n\nFast previews tags and samples the audio. Full previews the entire file. Use Full to detect changes between preview and writing.\n\nAll modes verify the complete file when writing and save the original tags.")
            .setNeutralButton("Full") { _,_ -> saveMode("Full") }
            .setNegativeButton("Fast") { _,_ -> saveMode("Fast") }
            .setPositiveButton("Direct") { _,_ -> saveMode("Direct") }
            .show()
    }

    private fun direct(plans:List<Plan>) {
        val count=if(plans.size==1) "1 file" else plans.size.toString()+" files"
        dialog("Write tags to $count?")
            .setMessage("Replace the selected tags with your changes? Files are checked as they are written. Unsafe changes are skipped. Original tags are backed up in Undo history.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Write tags") { _,_->
                val batch=uuid()
                // Build each IPC request only when its file reaches the worker.
                execute("library-apply",object:AbstractList<Work>() {
                    override val size get()=plans.size
                    override fun get(index:Int):Work {
                        val plan=plans[index]
                        return Work(plan.track.filename,JSONObject().put("batch",batch).put("direct",true),plan)
                    }
                })
            }.show()
    }

    private fun guardRemixer(request:JSONObject,plan:Plan) {
        if("Remixer" !in plan.values) return
        val current=plan.track.rawRemixer
        if(current!=null) request.put("remixerBefore",current)
        else if(plan.origins["Remixer"]=="Manual") request.put("remixerBefore","")
    }

    private fun prepareDirect(w:Work) {
        val plan=checkNotNull(w.plan)
        val track=plan.track
        val edit=TagApplyPolicy.Edit(track.key.toLong(),track.filename,
            checkNotNull(track.testWriteProof),TagApplyPolicy.baseline(track),plan.values)
        w.payload.put("song",edit.id).put("op",uuid())
            .put("edit",TagApplyJson.encode(listOf(edit))).put("origin",JSONObject(plan.origins).toString())
        guardRemixer(w.payload,plan)
        require(w.payload.toString().length<=TagApplyPolicy.MAX_PAYLOAD)
    }

    fun review(plans:List<Plan>) {
        if(busy() || plans.isEmpty()) return
        val selectedMode=mode()
        if(selectedMode=="Direct") return direct(plans)
        val quick=selectedMode=="Fast"
        val batch=uuid()
        var reused=0
        task("Checking selected files…",{
            val current=mutableMapOf<String,Map<String,String>>()
            val ready=mutableListOf<Work>()
            val skipped=mutableListOf<String>()
            var done=0
            val start=android.os.SystemClock.elapsedRealtime()
            post { progress("Checking files",0,plans.size) }
            for(group in plans.chunked(TagApplyPolicy.PREVIEW_BATCH)) {
                if(activity.isDestroyed || stopRequested) break
                val checks=group.mapNotNull { plan ->
                    val track=plan.track
                    val cached=if(quick) null else cache.lookup(plan,android.os.SystemClock.elapsedRealtime())
                    if(cached!=null) {
                        val fresh=JSONObject(cached.payload.toString()).put("batch",batch).put("op",uuid())
                        ready.add(cached.copy(payload=fresh))
                        reused++
                        return@mapNotNull null
                    }
                    try {
                        val edit=TagApplyPolicy.Edit(track.key.toLong(),track.filename,
                            track.testWriteProof ?: error("Only indexed MP3s are supported. Rescan if needed."),
                            TagApplyPolicy.baseline(track),plan.values)
                        val request=JSONObject().put("song",edit.id).put("batch",batch).put("op",uuid())
                            .put("quickPreview",quick).put("edit",TagApplyJson.encode(listOf(edit))).put("origin",JSONObject(plan.origins).toString())
                        guardRemixer(request,plan)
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
                    val work=Work(track.filename+" · "+verified.getString("format")+"\n"+track.folder+"\n"+summary,request,plan)
                    ready.add(work)
                    if(!quick && plan.values.keys.all { raw.has(it) })
                        cache.remember(plan,work,android.os.SystemClock.elapsedRealtime())
                }
                done+=group.size
                timedProgress("Checking files",start,done,plans.size)
            }
            android.util.Log.i("GoneSmart","TagLibrary | excluded=${skipped.size} current=${current.size} ready=${ready.size}")
            android.util.Log.i("GoneSmart","TagLibrary | preview count=$done reused=$reused quick=$quick ms=${android.os.SystemClock.elapsedRealtime()-start}")
            if(reused>0) {
                val order=plans.mapIndexed { i,p -> p.track.key to i }.toMap()
                ready.sortBy { order.getValue(checkNotNull(it.plan).track.key) }
            }
            Triple(ready,skipped,current)
        },resolve={ result ->
            clearResults()
            if(!stopRequested) {
                applied.putAll(result.third)
                currentIds.addAll(applied.keys)
            }
            currentIds.toSet()
        }) { (ready,skipped,current) ->
            val resolved=if(current.isEmpty()) "" else "\nAlready up to date · ${current.size}"
            val skippedFiles=plans.size-ready.size-current.size
            if(stopRequested) info("Check stopped","No files were written. Your selection is kept.")
            else if(ready.isEmpty()) info(if(skipped.isEmpty()) "Already up to date" else "No changes available","No files were written."+resolved+"\n"+skipped.take(20).joinToString("\n"))
            else {
                val count=if(ready.size==1) "1 file" else "${ready.size} files"
                val skip=resolved+(if(skippedFiles==0) "" else "\nSkipped files · $skippedFiles") + if(skipped.isNotEmpty()) "\nSee Details for excluded tags." else ""
                val note=if(quick) "\nFast preview · Audio sampled. Each file is fully read before writing."
                    else if(reused>0) "\nRecent previews reused · $reused. Each file is checked again before writing." else ""
                val confirmation=dialog("Write tags to $count?")
                    .setMessage("Original tags are backed up automatically. You can restore them in Undo history."+skip+note)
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
        executor.execute operation@ {
            clearResults()
            val changed=mutableSetOf<String>()
            val failures=mutableListOf<String>()
            var stopped=false
            val start=android.os.SystemClock.elapsedRealtime()
            var currentCount=0
            var partialCount=0
            var completed=0
            for((i,w) in work.withIndex()) {
                if(activity.isDestroyed || stopRequested) break
                if(i==0) post { progress(label,0,work.size) }
                try {
                    w.plan?.let { cache.forget(it) }
                    w.receipt?.let { w.payload.put("receipt",TagTestTransaction.hash(TagLedger.encode(it))) }
                    val direct=command=="library-apply" && w.payload.optBoolean("direct")
                    if(direct) try {
                        prepareDirect(w)
                    } catch(e:Exception) {
                        failures.add(w.label+" · Invalid selection. Scan again.")
                        timedProgress(label,start,i+1,work.size)
                        continue
                    }
                    val reply=call(command,w.payload)
                    val partial=if(direct && reply.startsWith("partial:"))
                        JSONObject(reply.removePrefix("partial:")) else null
                    val state=partial?.getString("state") ?: reply
                    if(command=="library-recover" && state.startsWith("artist-review:")) {
                        val response=JSONObject(state.removePrefix("artist-review:"))
                        val record=TagLedger.read(root,w.payload.getString("op"))
                        val original=record.getJSONArray("before").getString(1)
                        val proposed=record.getJSONArray("after").getString(1)
                        val actual=response.getString("artist")
                        post {
                            finish("Review artist",emptySet())
                            dialog("Restore original artist?")
                                .setMessage(w.label+"\n\nOriginal · "+original+"\nRequested · "+proposed+
                                    "\nGMMP now · "+actual.ifBlank { "(empty)" }+
                                    "\n\nOnly restore if you recognize this edit. This restores all changed tags for this file and replaces the current artist.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Restore original") { _,_ ->
                                    w.payload.put("artistApproval",response.getString("token"))
                                    execute(command,listOf(w))
                                }.show()
                        }
                        return@operation
                    }
                    if(command=="library-apply" && (state.startsWith("skipped:") || state.startsWith("rolled-back:"))) {
                        if(state.startsWith("rolled-back:"))
                            revertedIds.add(w.payload.getLong("song").toString())
                        failures.add(w.label.substringBefore('\n')+" · "+state.substringAfter(':'))
                        timedProgress(label,start,i+1,work.size)
                        continue
                    }
                    val current=command=="library-apply" && state=="current"
                    val nativeCase=command=="library-apply" && state=="verified-case"
                    check(current || nativeCase || state=="verified" || state=="reverted")
                    if(current) {
                        currentCount++
                        currentIds.add(w.payload.getLong("song").toString())
                    }
                    if(command=="library-undo" && state=="verified") {
                        val receipt=TagLedger.read(root,w.payload.getString("op"))
                        check(receipt.getString("state")=="verified" &&
                            receipt.getLong("song")==w.payload.getLong("song") &&
                            receipt.getString("source")==w.payload.getString("source") &&
                            receipt.namesOf("fields")==w.payload.namesOf("fields"))
                        restored[receipt.getLong("song").toString()]=receipt
                    }
                    if(command=="library-apply" && (state=="verified" || nativeCase || current)) {
                        val edit=TagApplyJson.decode(w.payload.getString("edit")).single()
                        val accepted=if(partial==null) edit.replacements else {
                            val excluded=partial.getJSONObject("excluded")
                            val blocked=excluded.keys().asSequence().toSet()
                            val allowed=TagApplyPolicy.allowedFields(edit.replacements.keys,blocked)
                            check(allowed.isNotEmpty())
                            partialCount++
                            failures.add(w.label+" · "+blocked.joinToString(" · ") { it+" · "+excluded.getString(it) })
                            edit.replacements.filterKeys { it in allowed }
                        }
                        applied[edit.id.toString()]=if(nativeCase) {
                            val receipt=TagLedger.read(root,w.payload.getString("op"))
                            check(receipt.getLong("song")==edit.id && receipt.getString("state")=="verified")
                            accepted+("Artist" to receipt.getString("verifiedArtist"))
                        } else accepted
                    }
                    if(command=="library-recover" && state=="reverted") {
                        revertedIds.add(w.payload.getLong("song").toString())
                    } else changed.add(w.payload.getLong("song").toString())
                    completed++
                    timedProgress(label,start,i+1,work.size)
                } catch(e:Exception) {
                    stopped=true
                    failures.add(w.label.substringBefore('\n')+" · "+(e.message ?: "Check Undo history"))
                    break
                }
            }
            val elapsed=android.os.SystemClock.elapsedRealtime()-start
            val summary=if(command=="library-recover" && revertedIds.isNotEmpty())
                "Recovery completed · Original restored and verified"
            else "$label · $completed of ${work.size} completed in ${elapsed/1000}.${elapsed/100%10} s" +
                (if(currentCount>0) " · $currentCount already up to date" else "") +
                (if(partialCount>0) " · $partialCount partial" else "")
            post {
                finish(summary,changed)
                if(failures.isNotEmpty()) dialog(if(stopped) "Stopped · check Undo history" else if(partialCount>0) "Some tags skipped · $partialCount partial" else "${failures.size} skipped · $completed completed")
                    .setItems(failures.toTypedArray(),null).setPositiveButton("Close",null).show()
                else android.widget.Toast.makeText(activity,summary,android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Opening Solved must not trigger a GMMP read or reset the list position.
    fun fileHistory(row:TagReviewSession.Row,openTags:()->Unit) {
        if(busy()) return
        val track=row.track
        val skin=LibraryToolUi(activity)
        val content=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(skin.dp(16),skin.dp(8),skin.dp(16),skin.dp(4))
        }
        val view=ScrollView(activity).apply { addView(content) }
        val window=dialog("File history").setView(view)
            .setNeutralButton("All tags") { _,_ -> openTags() }
            .setNegativeButton("Close",null).show()
        content.addView(skin.text(track.filename,16f,LibraryToolUi.TEXT,true))
        content.addView(skin.text(track.folder,12f))
        val loading=skin.text("Reading saved changes…")
        content.addView(loading)
        executor.execute {
            val result=runCatching { fileIndex.load(track) }
            post {
                if(!window.isShowing) return@post
                content.removeView(loading)
                val changes=result.getOrElse {
                    content.addView(skin.text("Unable to verify saved history. Check Tag backups."))
                    return@post
                }
                if(row.alreadyCurrent.isNotEmpty()) {
                    content.addView(skin.text("Already up to date · No write",14f,LibraryToolUi.ACCENT,true))
                    content.addView(skin.text(row.alreadyCurrent.joinToString("\n") { field ->
                        val value=TagApplyPolicy.manualField(track,field).finding.before
                        field+" · "+value.ifBlank { "(absent)" }
                    }))
                }
                if(changes.isEmpty()) {
                    val message=if(row.written.isNotEmpty() && row.alreadyCurrent==row.written)
                        "No change to undo." else "No saved changes for this file. Already correct tags do not create a backup."
                    content.addView(skin.text(message))
                    return@post
                }
                val next=changes.firstOrNull { it.pending } ?: changes.firstOrNull { it.available }
                val date=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT)
                for(change in changes) {
                    for(event in change.events) {
                        val card=LinearLayout(activity).apply {
                            orientation=LinearLayout.VERTICAL
                            background=skin.rounded(LibraryToolUi.BG,10)
                            setPadding(skin.dp(12),skin.dp(8),skin.dp(12),skin.dp(10))
                        }
                        val kind=when {
                            event.getString("state")=="pending" -> "Interrupted"
                            event.getString("state")=="reverted" -> "Rolled back"
                            event.getInt("step")>0 -> "Restored"
                            else -> "Updated"
                        }
                        card.addView(skin.text(kind+" · "+date.format(Date(event.getLong("time"))),13f,when(kind) {
                            "Interrupted" -> red
                            "Rolled back" -> amber
                            "Updated" -> green
                            else -> LibraryToolUi.SECONDARY
                        },true))
                        for(field in event.namesOf("fields")) {
                            card.addView(skin.text(field,14f,LibraryToolUi.ACCENT,true))
                            card.addView(skin.text(TagFileHistory.difference(event,field),14f,LibraryToolUi.TEXT))
                        }
                        if(change===next && event===change.last) {
                            if(change.pending) card.addView(skin.button("Check interrupted change") {
                                window.dismiss()
                                details(change)
                            }) else {
                                card.addView(skin.text("Undo for this file · "+change.fields.joinToString(),13f))
                                card.addView(skin.button("Undo this file") {
                                    window.dismiss()
                                    confirm(listOf(change to change.fields))
                                })
                                if(change.fields.size>1) card.addView(skin.button("Choose individual tags") {
                                    window.dismiss()
                                    details(change)
                                })
                            }
                        }
                        content.addView(card,LinearLayout.LayoutParams(-1,-2).apply { topMargin=skin.dp(8) })
                    }
                }
            }
        }
    }

    private val red=0xFFFF5C68.toInt()
    private val amber=0xFFFFC857.toInt()
    private val green=0xFF4CC96A.toInt()
    private val historyUi by lazy { LibraryToolUi(activity) }
    private val date by lazy { DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT) }
    private fun time(h:History)=date.format(Date(h.base.getLong("time")))
    private fun badge(status:Status,count:Int?=null):CharSequence {
        val n=count?.let { "$it " }.orEmpty()
        return when(status) {
            Status.INTERRUPTED -> historyUi.reviewLabel("! ",n+"Interrupted",red)
            Status.ROLLED_BACK -> historyUi.reviewLabel("↶",n+"Rolled back",amber)
            Status.AVAILABLE -> historyUi.reviewLabel("✓",if(count==null) "Can undo" else n+"available",green)
            Status.RESTORED -> historyUi.reviewLabel("↩",n+"Restored",LibraryToolUi.SECONDARY)
        }
    }

    private fun trackLine(h:History)=SpannableStringBuilder().apply {
        append(badge(h.status))
        if(h.pending) append(" · Check now")
        if(h.base.has("verifiedArtist")) append(" · GMMP artist casing")
        append("\n").append(h.base.getString("filename"))
        val fields=if(h.available) h.fields else h.last.namesOf("fields")
        append("\n").append(historyUi.reviewLabel("·",fields.joinToString(),LibraryToolUi.SECONDARY))
    }

    private data class HistoryRow(val label:CharSequence,val open:()->Unit)
    fun history() {
        task("Reading tag history…",{
            val all=TagLedger.entries(root).map { TagLedger.read(root,it.nameWithoutExtension) }
            TagFileHistory.batches(TagFileHistory.changes(all))
        }) { batches ->
            if(batches.isEmpty()) dialog("Undo history").setMessage("No changes recorded here. After reinstalling GoneSmart, use Tag backups to retrieve missing undo records.").setPositiveButton("OK",null).show()
            else overview(batches)
        }
    }

    private fun overview(batches:List<List<History>>) {
        val rows=mutableListOf<HistoryRow>()
        val pending=batches.flatMap { it.filter { h -> h.pending } }
        for(h in pending) {
            rows.add(HistoryRow(trackLine(h).append("\n").append(time(h))) {
                details(h) { overview(batches) }
            })
        }
        for(group in batches) {
            if(group.size==1 && group.first().pending) continue
            val first=group.minByOrNull { it.base.getLong("time") } ?: continue
            val counts=group.groupingBy { it.status }.eachCount()
            val label=SpannableStringBuilder().apply {
                append(time(first)).append(" · ").append(if(group.size==1) "1 file" else group.size.toString()+" files")
                for(state in Status.values()) counts[state]?.let {
                    append("\n").append(badge(state,it))
                }
                if(group.size==1) append("\n").append(first.base.getString("filename"))
            }
            rows.add(HistoryRow(label) {
                if(group.size==1) details(first) { overview(batches) }
                else batch(group) { overview(batches) }
            })
        }
        val title=if(pending.isEmpty()) "Undo history" else "Undo history · "+pending.size+" to check"
        dialog(title).setAdapter(historyUi.historyRows(rows) { it.label }) { _,i -> rows[i].open() }
            .setNegativeButton("Close",null).show()
    }

    private fun batch(entries:List<History>,back:()->Unit) {
        val active=entries.filter { it.available }
        val builder=dialog("Changes · "+entries.size+" files")
            .setAdapter(historyUi.historyRows(entries) { trackLine(it) }) { _,i ->
                details(entries[i]) { batch(entries,back) }
            }
            .setOnCancelListener { back() }.setNegativeButton("Back") { _,_->back() }
        if(active.isNotEmpty() && entries.none { it.pending })
            builder.setPositiveButton("Undo batch ("+active.size+")") { _,_-> confirm(active.map { it to it.fields }) { batch(entries,back) } }
        builder.show()
    }

    private fun details(h:History,back:(()->Unit)?=null) {
        val names=h.base.namesOf("fields").toList()
        val title=SpannableStringBuilder().append(badge(h.status))
        val header=h.label+"\n"+time(h)
        val builder=CompanionDialogBuilder(activity).setTitle(title)
            .setOnCancelListener { back?.invoke() }
            .setNegativeButton(if(back==null) "Close" else "Back") { _,_->back?.invoke() }
        if(h.pending) {
            val r=h.last
            val changes=r.namesOf("fields").joinToString("\n\n") { it+" · "+TagFileHistory.difference(r,it) }
            builder.setMessage(header+"\n\nAttempted changes\n"+changes+
                "\n\nCheck this file and restore its previous state if unfinished. A verified change will be kept.")
                .setPositiveButton("Recover") { _,_->
                    val request=JSONObject().put("op",r.getString("op")).put("song",r.getLong("song"))
                    execute("library-recover",listOf(Work(h.label,request,receipt=r)))
                }.show()
            return
        }
        fun difference(f:String)=f+"\n"+TagFileHistory.difference(h.base,f)
        if(!h.available) {
            val note=if(h.status==Status.ROLLED_BACK) "Attempt rolled back. No action needed." else "Original tags restored."
            builder.setMessage(header+"\n\n"+note+"\n\n"+names.joinToString("\n\n",transform=::difference)).show()
            return
        }
        val active=names.filter { it in h.fields }
        val chosen=active.toMutableSet()
        val previous=names.filterNot { it in h.fields }
        val restored=if(previous.isEmpty()) "" else "\nRestored · "+previous.joinToString()
        val body=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(historyUi.dp(18),historyUi.dp(6),historyUi.dp(18),historyUi.dp(6))
            addView(historyUi.text(header+restored,13f))
            addView(historyUi.text("Select tags to undo",15f,LibraryToolUi.TEXT,true))
        }
        val window=builder.setView(ScrollView(activity).apply { addView(body) })
            .setPositiveButton("Review undo") { _,_->
                if(chosen.isNotEmpty()) confirm(listOf(h to chosen.toSet())) { details(h,back) }
            }.create()
        for(field in active) {
            val check=android.widget.CheckBox(activity).apply {
                text=difference(field)
                textSize=14f
                setTextColor(LibraryToolUi.TEXT)
                buttonTintList=android.content.res.ColorStateList.valueOf(LibraryToolUi.ACCENT)
                minimumHeight=historyUi.dp(48)
                setPadding(historyUi.dp(8),historyUi.dp(10),0,historyUi.dp(10))
                isChecked=true
                setOnCheckedChangeListener { _,on ->
                    if(on) chosen.add(field) else chosen.remove(field)
                    window.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled=chosen.isNotEmpty()
                }
            }
            body.addView(check)
        }
        window.show()
    }

    private fun confirm(targets:List<Pair<History,Set<String>>>,back:(()->Unit)?=null) {
        val actions=targets.map { (h,fields) ->
            val request=JSONObject().put("op",uuid()).put("song",h.base.getLong("song"))
                .put("source",h.base.getString("op")).put("batch",h.base.getString("batch"))
                .put("revision",h.last.getString("op")).put("fields",JSONArray(fields.toList()))
            val preview=if(targets.size==1) fields.joinToString("\n") { field ->
                field+" · "+TagFileHistory.difference(h.base,field,reverse=true)
            } else fields.joinToString()
            Work(h.label+"\n"+preview,request,receipt=h.base)
        }
        dialog("Undo selected changes?").setMessage("Restore these fields from history. If a file has changed, the operation stops.\n\n"+
            actions.joinToString("\n\n") { it.label })
            .setOnCancelListener { back?.invoke() }.setNegativeButton("Cancel") { _,_->back?.invoke() }.setPositiveButton("Undo") { _,_->execute("library-undo",actions) }.show()
    }
}
