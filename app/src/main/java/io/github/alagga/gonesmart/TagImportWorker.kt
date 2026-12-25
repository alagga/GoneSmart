package io.github.alagga.gonesmart

import android.content.Context
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import io.github.alagga.gonesmart.TagReviewSession.Row

/** Only a local user-enabled generation can authorize work. Broadcast data is never tag input. */
class TagImportWorker(context:Context,params:WorkerParameters):Worker(context,params) {
    companion object {
        private const val NAME="gonesmart_new_mp3s"
        fun schedule(c:Context,delay:Long=8) {
            val g=TagImportStore.generation(c) ?: return
            val request=OneTimeWorkRequest.Builder(TagImportWorker::class.java)
                .setInputData(workDataOf("generation" to g)).setInitialDelay(delay,TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS).build()
            WorkManager.getInstance(c).enqueueUniqueWork(NAME,ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }

    private val app get()=applicationContext
    private fun active(g:String)=!isStopped && TagImportStore.generation(app)==g
    private fun idle()=LibraryOperation.jobs.isEmpty()
    private fun status(g:String,line:String) {
        if(active(g)) TagImportStore.prefs(app).edit().putString(TagImportStore.STATUS,line).apply()
        android.util.Log.i("GoneSmart","TagImport | "+line)
    }

    override fun doWork():Result {
        val g=inputData.getString("generation") ?: return Result.success()
        if(!active(g)) return Result.success()
        try {
            if(!idle()) return Result.retry()
            val tracks=TagAuditLiveLibrary.request(app)
            val fresh=TagImportStore.pending(app,g,tracks)
            if(fresh.isEmpty()) {
                status(g,"Watching for new MP3s")
                return Result.success()
            }
            status(g,"Checking "+fresh.size+" new MP3s")
            val artists=TagAuditArtistEvidence(tracks)
            val recordings=TagAuditRecordingEvidence(tracks)
            val batch=UUID.randomUUID().toString()
            var written=0
            var reviews=0
            val start=android.os.SystemClock.elapsedRealtime()
            for(chunk in fresh.asSequence().chunked(TagScanCheck.BATCH)) {
                if(!active(g)) return Result.success()
                if(!idle()) return Result.retry()
                if(android.os.SystemClock.elapsedRealtime()-start>300000) {
                    schedule(app,1)
                    return Result.success()
                }
                val items=JSONArray()
                for(t in chunk) items.put(JSONObject().put("song",t.key.toLong())
                    .put("identity",t.testWriteProof).put("remix",true))
                val reply=JSONArray(TagAuditLiveLibrary.library(app,"library-inspect",JSONObject().put("items",items)))
                check(reply.length()==chunk.size)
                for((i,t) in chunk.withIndex()) {
                    if(!active(g)) return Result.success()
                    if(!idle()) return Result.retry()
                    val data=reply.getJSONObject(i)
                    check(data.getLong("song").toString()==t.key)
                    val raw=if(data.has("value")) data.getString("value") else null
                    val inspected=TagScanCheck.reconcile(TagScanCheck.localRow(t,artists,recordings),
                        raw,data.optBoolean("legacy"),emptySet())
                    val clear=TagImportStore.clearPromotions(app)
                    val row=if(!clear && inspected.findings.any { it.remove })
                        inspected.copy(findings=inspected.findings.filterNot { it.remove }) else inspected
                    val actionable=TagImportPolicy.actionable(row)
                    if(actionable.isNotEmpty()) {
                        val changes=TagImportPolicy.automatic(row,clear)
                        if(changes.isNotEmpty() && active(g) && applyAutomatic(row,changes,batch)) written++
                        else {
                            TagImportStore.enqueue(app,row)
                            reviews++
                        }
                    }
                    TagImportStore.mark(app,g,t)
                }
            }
            status(g,"${fresh.size} checked · $written updated · $reviews for review")
            return Result.success()
        } catch(e:Exception) {
            if(!active(g)) return Result.success()
            android.util.Log.w("GoneSmart","TagImport | "+e.javaClass.simpleName)
            if(runAttemptCount<5) {
                status(g,"Waiting for GMMP · retry scheduled")
                return Result.retry()
            }
            status(g,"Check pending · open GMMP and retry")
            return Result.success()
        }
    }

    private fun applyAutomatic(row:Row,values:Map<String,String>,batch:String):Boolean {
        val t=row.track
        val edit=TagApplyPolicy.Edit(t.key.toLong(),t.filename,checkNotNull(t.testWriteProof),TagApplyPolicy.baseline(t),values)
        val payload=try {
            JSONObject().put("batch",batch).put("direct",true).put("newImport",true)
                .put("song",edit.id).put("op",UUID.randomUUID().toString())
                .put("edit",TagApplyJson.encode(listOf(edit)))
                .put("origin",JSONObject(values.mapValues { (_,value) -> if(value.isEmpty()) "New import · Removable tags" else "New import · Safe changes" }).toString())
                .put("remixerBefore",checkNotNull(t.rawRemixer))
        } catch(_:IllegalArgumentException) { return false }
        if(payload.toString().length>TagApplyPolicy.MAX_PAYLOAD) return false
        val result=TagAuditLiveLibrary.library(app,"library-apply",payload)
        if(result=="current") return true
        if(result.startsWith("skipped:") || result.startsWith("rolled-back:")) return false
        check(result=="verified" || result=="verified-case")
        val receipt=TagLedger.read(TagLedger.root(app),payload.getString("op"))
        check(receipt.getLong("song")==edit.id && receipt.getString("state")=="verified")
        return true
    }
}
