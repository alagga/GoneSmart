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
    private val activity:AppCompatActivity, private val executor:ExecutorService, private val panel:LibraryPanel, private val genreMode:Boolean,
    private val busy:()->Boolean, private val start:(String)->Unit,
    private val progress:(String,Int,Int)->Unit, private val finish:(String,Set<String>)->Unit
) {
    data class Plan(val track:TagAuditTrack,val values:Map<String,String>,val origins:Map<String,String>)
    private data class Work(val label:String,val payload:JSONObject,val plan:Plan?=null,val receipt:JSONObject?=null,
                            val portable:TagPortableRestore.Plan?=null)
    @Volatile private var stopRequested=false
    fun stopAfterFile() { stopRequested=true }
    val applied=mutableMapOf<String,Map<String,String>>()
    private val root=TagLedger.root(activity)
    private val allowed=TagApplyPolicy.checkerFields(genreMode)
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
        val op=checkNotNull(panel.job)
        executor.execute {
            val result=runCatching { op.await(); action() }
            post {
                panel.end(if(result.isSuccess) "Complete" else "Operation stopped")
                finish(label,result.getOrNull()?.let(resolve).orEmpty())
                result.fold(done) { error ->
                    if(!op.gate.cancelled) info("Operation stopped",error.message ?: "Check storage and Undo history before retrying.")
                }
            }
        }
    }
    private fun call(command:String,payload:JSONObject) =
        TagAuditLiveLibrary.library(activity.applicationContext,command,payload)
    private val save=activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if(uri!=null) task("Saving tag history…", {
            TagLedger.export(root,checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")),::step)
        }) { info("Backup saved","Includes original tag data and file locations. Store it privately.") }
    }
    private val load=activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) task("Checking backup…", {
            TagLedger.importHistory(root,checkNotNull(activity.contentResolver.openInputStream(uri)),::step)
        }) { n ->
            dialog("History imported").setMessage("$n history entries added. No music changed. If the original GMMP history is missing, review tag values from this backup.")
                .setNegativeButton("Close",null).setPositiveButton("Review restore") { _,_->prepareRestore(uri) }.show()
        }
    }

    private val restorePicker=activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) prepareRestore(uri)
    }

    private fun prepareRestore(uri:android.net.Uri) {
        task("Checking restore candidates…",{
            val dir=java.nio.file.Files.createTempDirectory(activity.cacheDir.toPath(),"tag-restore-").toFile()
            try {
                TagPortableRestore.unpack(dir,checkNotNull(activity.contentResolver.openInputStream(uri)),::step)
                val op=checkNotNull(panel.job)
                op.await()
                val tracks=TagAuditLiveLibrary.request(activity.applicationContext) { _,done,total ->
                    op.progress("Matching GMMP tracks",done,total)
                    post { progress("Matching GMMP tracks",done,total) }
                }
                op.await()
                val review=TagPortableRestore.review(dir,tracks,::step,allowed)
                op.await()
                review
            } finally { dir.deleteRecursively() }
        }) { review ->
            if(review.plans.isEmpty()) info("Nothing to restore",
                "No eligible changes among ${review.skipped} files. Check that GMMP has scanned the original paths and the indexed tags still match.")
            else chooseRestore(review,BooleanArray(review.plans.size))
        }
    }

    private fun chooseRestore(review:TagPortableRestore.Review,selected:BooleanArray) {
        val plans=review.plans
        val window=dialog("Restore tags · ${review.skipped} skipped")
            .setMultiChoiceItems(plans.map { it.display }.toTypedArray(),selected) { _,i,on -> selected[i]=on }
            .setPositiveButton("Review",null).setNeutralButton("Select all",null)
            .setNegativeButton("Cancel",null).show()
        val all=window.getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
        val confirm=window.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        fun update() {
            val count=selected.count { it }
            all.text=if(count==plans.size) "Clear" else "Select all"
            confirm.text="Review ($count)"
            confirm.isEnabled=count>0
        }
        window.listView.setOnItemClickListener { _,_,i,_ ->
            selected[i]=window.listView.isItemChecked(i)
            update()
        }
        all.setOnClickListener {
            selected.fill(!selected.all { it })
            for(i in selected.indices) window.listView.setItemChecked(i,selected[i])
            update()
        }
        confirm.setOnClickListener {
            val chosen=plans.filterIndexed { i,_ -> selected[i] }
            if(chosen.isEmpty()) return@setOnClickListener
            window.dismiss()
            dialog("Restore tags in ${chosen.size} files?")
                .setMessage("Only use backups you trust. Restore the original values from the latest active edit per file. Changed files will be skipped. Each successful restore creates a new undo record. Playback statistics stay in GMMP.")
                .setNegativeButton("Back") { _,_->chooseRestore(review,selected) }
                .setPositiveButton("Restore tags") { _,_->
                    val batch=uuid()
                    execute("library-apply",object:AbstractList<Work>() {
                        override val size get()=chosen.size
                        override fun get(index:Int)=Work(chosen[index].edit.filename,
                            JSONObject().put("batch",batch).put("direct",true),portable=chosen[index])
                    })
                }.show()
        }
        update()
    }

    private fun step(n:Int,total:Int) {
        val op=checkNotNull(panel.job)
        op.await()
        op.progress("History records",n,total)
        if(n%32==0 || n==total) post { progress("History records",n,total) }
    }
    fun archive() {
        if(busy()) return
        dialog("Tag history backups").setItems(arrayOf("Export private backup","Import backup","Retrieve missing undo records","Restore tags from backup")) { _,i ->
            when(i) {
                0 -> dialog("Export history?").setMessage("Saves tag history for both checkers, including file paths and original values. Keep it private. This does not back up audio.")
                    .setPositiveButton("Export") { _,_->save.launch("GoneSmart-tags-${System.currentTimeMillis()}.gsbackup") }
                    .setNegativeButton("Cancel",null).show()
                1 -> load.launch(arrayOf("*/*"))
                3 -> restorePicker.launch(arrayOf("*/*"))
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
        post { panel.job?.progress(label,done,total); progress(label+eta,done,total) }
    }

    private fun direct(plans:List<Plan>) {
        val count=if(plans.size==1) "1 file" else plans.size.toString()+" files"
        dialog("Write tags to $count?")
            .setMessage("Replace the selected tags with your changes? Tags are checked in full and audio is sampled. Unsafe changes are skipped. Original tags are backed up in Undo history.")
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
        request.put("remixerBefore",current.orEmpty())
    }

    private fun prepareDirect(w:Work) {
        w.portable?.let { plan ->
            w.payload.put("song",plan.edit.id).put("op",uuid())
                .put("edit",TagApplyJson.encode(listOf(plan.edit),restore=true))
                .put("restore",plan.proof())
                .put("origin",JSONObject(plan.raw.keys.associateWith { "Backup restore" }).toString())
            require(w.payload.toString().length<=TagApplyPolicy.MAX_PAYLOAD)
            return
        }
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
        if(plans.any { !allowed.containsAll(it.values.keys) }) return info("Review changed","Reopen the correct checker and select tags again.")
        direct(plans)
    }

    private fun execute(command:String,work:List<Work>) {
        if(busy()) return
        val label=when(command) {
            "library-apply" -> if(work.firstOrNull()?.portable!=null) "Restoring tags" else "Writing tags"
            "library-undo" -> "Undoing changes"
            else -> "Recovering files"
        }
        stopRequested=false
        start(label)
        val op=checkNotNull(panel.job)
        op.progress(label,0,work.size)
        executor.execute operation@ {
            clearResults()
            val changed=mutableSetOf<String>()
            val failures=mutableListOf<TagBatchReport.Issue>()
            fun issue(w:Work,state:String,reason:String) {
                failures.add(TagBatchReport.Issue(w.label.substringBefore('\n').substringAfterLast('/'),state,
                    reason.take(512),w.payload.optString("song",w.plan?.track?.key.orEmpty())))
            }
            var stopped=false
            val start=android.os.SystemClock.elapsedRealtime()
            var currentCount=0
            var partialCount=0
            var completed=0
            var attempted=0
            var saved=false
            val startedAt=System.currentTimeMillis()
            fun checkpoint(state:String) {
                if(command!="library-apply" && command!="library-undo") return
                val elapsed=android.os.SystemClock.elapsedRealtime()-start
                val info=JSONObject().put("command",command).put("startedAt",startedAt).put("state",state).put("total",work.size)
                    .put("unattempted",work.size-attempted)
                    .put("attempted",attempted).put("completed",completed).put("partial",partialCount)
                    .put("current",currentCount).put("elapsedMs",elapsed)
                saved=TagBatchReport.save(activity,info,failures,genreMode)
                android.util.Log.i("GoneSmart","TagLibrary | batch "+info)
            }
            for((i,w) in work.withIndex()) {
                if(activity.isDestroyed || stopRequested || !op.gate.proceed()) break
                if(i%100==0) checkpoint("in progress")
                attempted=i+1
                if(i==0) post { progress(label,0,work.size) }
                try {
                    w.receipt?.let { w.payload.put("receipt",TagTestTransaction.hash(TagLedger.encode(it))) }
                    val direct=command=="library-apply" && w.payload.optBoolean("direct")
                    if(direct) try {
                        prepareDirect(w)
                    } catch(e:Exception) {
                        issue(w,"invalid",e.message?.takeIf { it.startsWith("Invalid ") || it.startsWith("An unchanged") }
                            ?: "Selection or scan proof is invalid · "+e.javaClass.simpleName)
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
                            panel.end("Artist review required")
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
                    if(TagBatchFailure.canContinue(command,state)) {
                        if(command=="library-apply" && state.startsWith("rolled-back:"))
                            revertedIds.add(w.payload.getLong("song").toString())
                        issue(w,state.substringBefore(':'),state.substringAfter(':'))
                        timedProgress(label,start,i+1,work.size)
                        continue
                    }
                    val current=command=="library-apply" && state=="current"
                    val nativeCase=command=="library-apply" && state=="verified-case"
                    if(command=="library-recover" && state=="archived") {
                        post {
                            panel.end("History updated")
                            finish("History updated",emptySet())
                            info("Already archived","Current file kept. Reopen Undo history.")
                        }
                        return@operation
                    }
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
                        val edit=w.portable?.edit ?: TagApplyJson.decode(w.payload.getString("edit")).single()
                        val accepted=if(partial==null) edit.replacements else {
                            val excluded=partial.getJSONObject("excluded")
                            val blocked=excluded.keys().asSequence().toSet()
                            val allowed=TagApplyPolicy.allowedFields(edit.replacements.keys,blocked)
                            check(allowed.isNotEmpty())
                            partialCount++
                            issue(w,"partial",blocked.joinToString(" · ") { it+" · "+excluded.getString(it) })
                            edit.replacements.filterKeys { it in allowed }
                        }

                        if(w.portable!=null && !current) {
                            val receipt=TagLedger.read(root,w.payload.getString("op"))
                            check(receipt.getLong("song")==edit.id && receipt.getString("state")=="verified")
                            restored[edit.id.toString()]=receipt
                        } else applied[edit.id.toString()]=if(nativeCase) {
                            val receipt=TagLedger.read(root,w.payload.getString("op"))
                            check(receipt.getLong("song")==edit.id && receipt.getString("state")=="verified")
                            accepted.toMutableMap().apply {
                                if(receipt.has("verifiedArtist")) put("Artist",receipt.getString("verifiedArtist"))
                                if("Genre" in accepted) put("Genre",receipt.getJSONArray("after")
                                    .getString(TagApplyPolicy.indexedFields.indexOf("Genre")))
                            }
                        } else accepted
                    }
                    if(command=="library-recover" && state=="reverted") {
                        revertedIds.add(w.payload.getLong("song").toString())
                    } else changed.add(w.payload.getLong("song").toString())
                    completed++
                    timedProgress(label,start,i+1,work.size)
                } catch(e:Exception) {
                    stopped=true
                    android.util.Log.w("GoneSmart","TagLibrary | stopped position=$attempted/${work.size} type="+e.javaClass.simpleName)
                    issue(w,"stopped","File $attempted of ${work.size} · "+(e.message ?: "Check Undo history"))
                    break
                }
            }
            val elapsed=android.os.SystemClock.elapsedRealtime()-start
            checkpoint(when { stopped -> "stopped"; attempted<work.size -> "cancelled"; else -> "finished" })
            val summary=if(command=="library-recover" && revertedIds.isNotEmpty())
                "Recovery completed · Original restored and verified"
            else "$label · $completed of ${work.size} completed in ${elapsed/1000}.${elapsed/100%10} s" +
                (if(currentCount>0) " · $currentCount already up to date" else "") +
                (if(partialCount>0) " · $partialCount partial" else "") +
                (if(attempted<work.size) " · ${work.size-attempted} not attempted" else "")
            post {
                val outcome=summary+(if(failures.isEmpty()) "" else " · ${failures.size} issues")+
                    when {
                        stopped -> " · Stopped"
                        attempted<work.size -> " · Cancelled"
                        else -> ""
                    }
                panel.end(outcome)
                finish(outcome,changed)
                if(failures.isNotEmpty()) {
                    val groups=failures.groupBy { it.category }.entries.sortedByDescending { it.value.size }
                    fun showGroups() {
                        val builder=dialog(if(stopped) "Stopped · check Undo history" else "${failures.size} issues · $completed completed")
                            .setAdapter(historyUi.historyRows(groups) { it.key+" · "+it.value.size+"  ›" }) { _,n ->
                                val group=groups[n]
                                dialog(group.key).setAdapter(historyUi.historyRows(group.value) { it.name+"\n"+it.reason },null)
                                    .setNegativeButton("Back") { _,_ -> showGroups() }.setPositiveButton("Close",null).show()
                            }.setPositiveButton("Close",null)
                        if(saved) builder.setNeutralButton("Export issues") { _,_ -> TagBatchReport.share(activity,genreMode) }
                        builder.show()
                    }
                    showGroups()
                }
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
            .setNeutralButton(if(genreMode) "Edit genre" else "Edit metadata") { _,_ -> openTags() }
            .setNegativeButton("Close",null).show()
        content.addView(skin.text(track.filename,16f,LibraryToolUi.TEXT,true))
        content.addView(skin.text(track.folder,12f))
        val loading=skin.text("Reading saved changes…")
        content.addView(loading)
        executor.execute {
            val result=runCatching { TagFileHistory.scoped(fileIndex.load(track),genreMode) }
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
                            event.getString("state")=="archived" -> "Archived · album changed"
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
                        for(field in event.namesOf("fields").intersect(change.visible)) {
                            card.addView(skin.text(field,14f,LibraryToolUi.ACCENT,true))
                            card.addView(skin.text(TagFileHistory.difference(event,field),14f,LibraryToolUi.TEXT))
                        }
                        if(change===next && event===change.events.firstOrNull { it.getString("state")!="reverted" }) {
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
            Status.BLOCKED -> historyUi.reviewLabel("! ",n+"Waiting for recovery",amber)
            Status.ARCHIVED -> historyUi.reviewLabel("·",n+"Archived",amber)
            Status.INTERRUPTED -> historyUi.reviewLabel("! ",n+"Interrupted",red)
            Status.ROLLED_BACK -> historyUi.reviewLabel("↶",n+"Rolled back",amber)
            Status.AVAILABLE -> historyUi.reviewLabel("✓",if(count==null) "Can undo" else n+"available",green)
            Status.RESTORED -> historyUi.reviewLabel("↩",n+"Restored",LibraryToolUi.SECONDARY)
        }
    }

    private fun trackLine(h:History)=SpannableStringBuilder().apply {
        append(badge(h.status))
        if(h.pending) append(" · Check now")
        if("Artist" in h.visible && h.base.has("verifiedArtist")) append(" · GMMP artist casing")
        append("\n").append(h.base.getString("filename"))
        val fields=if(h.available) h.fields else h.visible
        append("\n").append(historyUi.reviewLabel("·",fields.joinToString(),LibraryToolUi.SECONDARY))
    }

    private data class HistoryRow(val label:CharSequence,val open:()->Unit)
    fun history() {
        task("Reading tag history…",{
            val entries=TagLedger.entries(root)
            val all=entries.mapIndexed { i,file -> step(i,entries.size); TagLedger.read(root,file.nameWithoutExtension) }
            TagFileHistory.batches(TagFileHistory.scoped(TagFileHistory.changes(all),genreMode))
        }) { batches ->
            if(batches.isEmpty()) dialog("Undo history").setMessage("No changes recorded here. After reinstalling GoneSmart, use Tag backups to retrieve missing undo records.").setPositiveButton("OK",null).show()
            else overview(batches)
        }
    }

    private fun overview(batches:List<List<History>>) {
        val ui=historyUi
        val changes=batches.flatten()
        val window=android.app.Dialog(activity,android.R.style.Theme_Material_NoActionBar)
        var batch:List<History>?=null
        var position=0
        var scope=TagFileHistory.ALL
        lateinit var refresh:()->Unit
        val input=android.widget.EditText(activity).apply {
            hint="Search old and new values"
            setSingleLine(true)
            textSize=16f
            minimumHeight=ui.dp(48)
            setPadding(ui.dp(16),ui.dp(8),ui.dp(16),ui.dp(8))
            background=ui.rounded(LibraryToolUi.SURFACE)
            setTextColor(LibraryToolUi.TEXT)
            setHintTextColor(LibraryToolUi.SECONDARY)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        fun reset() {
            scope=TagFileHistory.ALL
            if(input.text.isEmpty()) refresh() else input.text.clear()
        }
        fun back() {
            when {
                input.text.isNotEmpty() || scope!=TagFileHistory.ALL -> reset()
                batch!=null -> { batch=null; refresh() }
                else -> window.dismiss()
            }
        }
        val screen=ui.root("Undo history") { back() }
        val toolbar=screen.getChildAt(0) as com.google.android.material.appbar.MaterialToolbar
        toolbar.menu.clear()
        val box=ui.body(screen).apply { setPadding(ui.dp(16),ui.dp(6),ui.dp(16),ui.dp(8)) }
        val filter=ui.button("All fields ▾") {
            val options=if(genreMode) listOf(TagFileHistory.ALL,TagFileHistory.FILENAME) else TagFileHistory.filters-"Genre"
            dialog("Search in").setItems(options.map { if(it==scope) "✓  $it" else it }.toTypedArray()) { _,i ->
                if(scope!=options[i]) { scope=options[i]; refresh() }
            }.setNegativeButton("Cancel",null).show()
        }
        val clear=ui.button("Reset") { reset() }
        val hint=ui.text().apply { setPadding(ui.dp(4),ui.dp(6),ui.dp(4),0) }
        val list=android.widget.ListView(activity).also { ui.list(it) }
        val selected=linkedMapOf<String,Pair<History,Set<String>>>()
        var hits=emptyList<TagFileHistory.Hit>()
        var count=0
        fun reopen() { if(!activity.isFinishing && !activity.isDestroyed) window.show() }
        fun open(h:History,matched:Set<String>?=null) {
            window.dismiss()
            details(h,::reopen,matched)
        }
        val overview=mutableListOf<HistoryRow>()
        val pending=changes.filter { it.pending }
        for(h in pending) overview.add(HistoryRow(trackLine(h).append("\n").append(time(h))) { open(h) })
        for(group in batches) {
            if(group.size==1 && group.first().pending) continue
            val first=group.minByOrNull { it.base.getLong("time") } ?: continue
            val counts=group.groupingBy { it.status }.eachCount()
            val label=SpannableStringBuilder().apply {
                append(time(first))
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,length,33)
                append("  ·  ").append(if(group.size==1) "1 file" else group.size.toString()+" files")
                append(ui.reviewLabel("  ›","",LibraryToolUi.ACCENT))
                if(group.size==1) append("\n").append(first.base.getString("filename"))
                for(state in Status.values()) counts[state]?.let { append("\n").append(badge(state,it)) }
            }
            overview.add(HistoryRow(label) {
                if(group.size==1) open(first) else {
                    position=list.firstVisiblePosition
                    batch=group
                    refresh()
                }
            })
        }
        val all=ui.button("Select all") {}
        val review=ui.button("Review undo",true) {
            if(selected.isNotEmpty()) {
                window.dismiss()
                confirm(selected.values.toList(),::reopen)
            }
        }
        val actions=ui.buttonRow(all,review)
        fun buttons() {
            actions.visibility=if(count>0) android.view.View.VISIBLE else android.view.View.GONE
            all.text=if(count>0 && selected.size==count) "Clear selection" else "Select all"
            review.isEnabled=selected.isNotEmpty()
            review.text="Review undo ("+selected.size+")"
        }
        all.setOnClickListener {
            if(selected.size==count) selected.clear()
            else for(hit in hits) if(hit.undo.isNotEmpty())
                selected[hit.change.base.getString("op")]=hit.change to hit.undo
            (list.adapter as? android.widget.BaseAdapter)?.notifyDataSetChanged()
            buttons()
        }
        box.addView(input)
        box.addView(ui.buttonRow(filter,clear))
        box.addView(hint)
        box.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        box.addView(actions)
        window.setContentView(screen)
        window.setOnKeyListener { _,key,event ->
            if(key!=android.view.KeyEvent.KEYCODE_BACK) false else {
                if(event.action==android.view.KeyEvent.ACTION_UP) back()
                true
            }
        }
        var generation=0
        val update=Runnable {
            val token=generation
            val query=input.text.toString()
            val field=scope
            val group=batch
            executor.execute {
                val result=TagFileHistory.search(group ?: changes,query,field,group!=null)
                post {
                    if(!window.isShowing || generation!=token) return@post
                    hits=result
                    count=result.count { it.undo.isNotEmpty() }
                    hint.text=when {
                        result.isEmpty() -> "No matches. Try another field or reset."
                        count==0 -> "${result.size} matches · Tap for details"
                        else -> "${result.size} matches · $count selectable · Check rows to undo matching fields"
                    }
                    list.adapter=ui.rows(result,
                        selected={ selected.containsKey(it.change.base.getString("op")) },
                        onSelection={ hit,on ->
                            val id=hit.change.base.getString("op")
                            if(on) selected[id]=hit.change to hit.undo else selected.remove(id)
                            buttons()
                        },canSelect={ it.undo.isNotEmpty() }) { hit ->
                        val h=hit.change
                        SpannableStringBuilder().apply {
                            append(h.base.getString("filename"))
                            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,length,33)
                            append("\n").append(badge(h.status)).append("  ·  ").append(time(h))
                            for(fieldName in hit.matching) {
                                append("\n").append(ui.reviewLabel("›",fieldName,LibraryToolUi.ACCENT))
                                if(fieldName !in hit.undo) append(" (history)")
                                append("\n").append(TagFileHistory.difference(h.base,fieldName))
                            }
                        }
                    }
                    list.setOnItemClickListener { _,_,i,_ -> open(result[i].change,result[i].undo) }
                    buttons()
                }
            }
        }
        refresh={
            generation++
            input.removeCallbacks(update)
            selected.clear()
            count=0
            hits=emptyList()
            buttons()
            val filtered=input.text.isNotBlank() || scope!=TagFileHistory.ALL
            clear.isEnabled=filtered
            filter.text=if(genreMode && scope==TagFileHistory.ALL) "Genre or file ▾" else "$scope ▾"
            toolbar.title=if(batch==null) "Undo history" else "Batch · "+time(batch!!.first())
            input.hint=if(scope==TagFileHistory.FILENAME) "Search filenames" else "Search old and new values"
            if(!filtered && batch==null) {
                hint.text="${batches.size} batches · ${changes.size} records"+
                    if(pending.isEmpty()) "" else " · ${pending.size} interrupted"
                list.adapter=ui.rows(overview) { it.label }
                list.setOnItemClickListener { _,_,i,_ -> overview[i].open() }
                list.setSelection(position)
            } else {
                hint.text="Searching…"
                list.adapter=null
                input.postDelayed(update,if(input.text.isBlank()) 0L else 180L)
            }
        }
        input.addTextChangedListener(object:android.text.TextWatcher {
            override fun afterTextChanged(s:android.text.Editable?)=refresh()
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
        })
        window.setOnDismissListener { input.removeCallbacks(update) }
        window.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        window.show()
        refresh()
    }

    private fun acceptCurrent(r:JSONObject) {
        fun request(action:String)=JSONObject().put("op",r.getString("op")).put("song",r.getLong("song"))
            .put("receipt",TagTestTransaction.hash(TagLedger.encode(TagLedger.pendingImage(r))))
            .put("accept",action)
        task("Checking current tags…",{ call("library-recover",request("preview")) }) { reply ->
            if(!reply.startsWith("{")) {
                info("History updated","This attempt is already closed. Reopen Undo history.")
                return@task
            }
            val preview=JSONObject(reply)
            dialog("Accept current state?")
                .setMessage(r.getString("filename")+"\n\n"+preview.getString("message")+
                    "\n\nKeep these values and close the interruption. The backup stays in history. No music files will be written.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Accept") { _,_ ->
                    task("Checking tags again…",{
                        val state=call("library-recover",request(preview.getString("token")))
                        check(state in setOf("verified","reverted","archived"))
                        state
                    }) { info("History updated","Current tags kept. Scan again to refresh the review.") }
                }.show()
        }
    }

    private fun details(h:History,back:(()->Unit)?=null,matched:Set<String>?=null) {
        val names=h.visible.toList()
        val title=SpannableStringBuilder().append(badge(h.status))
        val header=h.label+"\n"+time(h)
        val builder=CompanionDialogBuilder(activity).setTitle(title)
            .setOnCancelListener { back?.invoke() }
            .setNegativeButton(if(back==null) "Close" else "Back") { _,_->back?.invoke() }
        if(h.blocked) {
            val other=if(genreMode) "ID3 Tag Checker" else "Genre Checker"
            builder.setMessage("Resolve the interrupted change in $other before undoing this edit.").show()
            return
        }
        if(h.pending) {
            val r=h.last
            val mixed=r.namesOf("fields").any { it !in allowed }
            if(mixed && !genreMode) {
                builder.setMessage("This interrupted write also includes Genre. Open Genre Checker → Undo history to review the complete recovery.").show()
                return
            }
            val warning=if(mixed) "Recovery must restore the entire interrupted write, including metadata.\n\n" else ""
            val changes=r.namesOf("fields").joinToString("\n\n") { it+" · "+TagFileHistory.difference(r,it) }
            if(r.getInt("step")==0) builder.setNeutralButton("Accept current state") { _,_-> acceptCurrent(r) }
            builder.setMessage(warning+header+"\n\nAttempted changes\n"+changes+
                "\n\nSet tags checks the current state when you retry. Recover restores the previous state if unfinished.")
                .setPositiveButton("Recover") { _,_->
                    val request=JSONObject().put("op",r.getString("op")).put("song",r.getLong("song"))
                    execute("library-recover",listOf(Work(h.label,request,receipt=r)))
                }.show()
            return
        }
        fun difference(f:String)=f+"\n"+TagFileHistory.difference(h.base,f)
        if(!h.available) {
            val note=when(h.status) {
                Status.ARCHIVED -> "Current file kept. Other album entries changed. Attempted edits are shown below for reference."
                Status.ROLLED_BACK -> "Attempt rolled back. No action needed."
                else -> "Original tags restored."
            }
            builder.setMessage(header+"\n\n"+note+"\n\n"+names.joinToString("\n\n",transform=::difference)).show()
            return
        }
        val active=names.filter { it in h.fields }
        val chosen=active.filterTo(linkedSetOf()) { matched==null || it in matched }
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
                if(chosen.isNotEmpty()) confirm(listOf(h to chosen.toSet())) { details(h,back,chosen.toSet()) }
            }.create()
        for(field in active) {
            val check=android.widget.CheckBox(activity).apply {
                text=difference(field)
                textSize=14f
                setTextColor(LibraryToolUi.TEXT)
                buttonTintList=android.content.res.ColorStateList.valueOf(LibraryToolUi.ACCENT)
                minimumHeight=historyUi.dp(48)
                setPadding(historyUi.dp(8),historyUi.dp(10),0,historyUi.dp(10))
                isChecked=field in chosen
                setOnCheckedChangeListener { _,on ->
                    if(on) chosen.add(field) else chosen.remove(field)
                    window.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled=chosen.isNotEmpty()
                }
            }
            body.addView(check)
        }
        window.show()
        window.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled=chosen.isNotEmpty()
    }

    private fun confirm(targets:List<Pair<History,Set<String>>>,back:(()->Unit)?=null) {
        if(targets.any { (h,fields) -> !h.available || fields.isEmpty() || !allowed.containsAll(fields) || !h.fields.containsAll(fields) }) return info("Undo unavailable","Reopen history and select available fields.")
        val actions=targets.map { (h,fields) ->
            val request=JSONObject().put("op",uuid()).put("song",h.base.getLong("song"))
                .put("source",h.base.getString("op")).put("batch",h.base.getString("batch"))
                .put("revision",h.last.getString("op")).put("fields",JSONArray(fields.toList()))
            val preview=if(targets.size==1 || (back!=null && targets.size<=50)) fields.joinToString("\n") { field ->
                field+" · "+TagFileHistory.difference(h.base,field,reverse=true)
            } else fields.joinToString()
            Work(h.label+"\n"+preview,request,receipt=h.base)
        }
        dialog("Undo selected changes?").setMessage("Restore these fields from history. Changed files are skipped. An uncertain write stops the operation.\n\n"+
            actions.joinToString("\n\n") { it.label })
            .setOnCancelListener { back?.invoke() }.setNegativeButton("Cancel") { _,_->back?.invoke() }.setPositiveButton("Undo") { _,_->execute("library-undo",actions) }.show()
    }
}
