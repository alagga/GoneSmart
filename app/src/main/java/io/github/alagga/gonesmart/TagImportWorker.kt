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
            val g=TagImportStore.generation(c).orEmpty()
            val genres=TagImportStore.generation(c,true).orEmpty()
            if(g.isEmpty() && genres.isEmpty()) return
            val request=OneTimeWorkRequest.Builder(TagImportWorker::class.java)
                .setInputData(workDataOf("generation" to g,"genres" to genres)).setInitialDelay(delay,TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.SECONDS).build()
            WorkManager.getInstance(c).enqueueUniqueWork(NAME,ExistingWorkPolicy.APPEND_OR_REPLACE,request)
        }
    }

    private val app get()=applicationContext
    private val genres get()=inputData.getString("genres").orEmpty()
    private fun active(g:String)=!isStopped && TagImportStore.generation(app).orEmpty()==g &&
        TagImportStore.generation(app,true).orEmpty()==genres
    private fun idle()=LibraryOperation.jobs.isEmpty()
    private fun status(g:String,line:String) {
        if(active(g)) for(mode in listOf(false,true)) {
            if(TagImportStore.generation(app,mode)!=null)
                TagImportStore.prefs(app,mode).edit().putString(TagImportStore.STATUS,line).apply()
        }
        android.util.Log.i("GoneSmart","TagImport | "+line)
    }

    override fun doWork():Result {
        val g=inputData.getString("generation") ?: return Result.success()
        if(!active(g)) return Result.success()
        try {
            if(!idle()) return Result.retry()
            val tracks=TagAuditLiveLibrary.request(app)
            fun pending(epoch:String,genre:Boolean)=if(epoch.isEmpty()) emptySet<String>()
                else TagImportStore.pending(app,epoch,tracks,genre).mapTo(hashSetOf()) { it.key }
            val metadata=pending(g,false)
            val genreIds=pending(genres,true)
            val fresh=tracks.filter { it.key in metadata || it.key in genreIds }
            if(fresh.isEmpty()) {
                status(g,"Watching for new MP3s")
                return Result.success()
            }
            status(g,"Checking "+fresh.size+" new MP3s")
            val styles=if(genreIds.isEmpty()) emptySet() else TagAuditGenrePolicy.libraryStyles(tracks)
            val artists=if(metadata.isEmpty()) null else TagAuditArtistEvidence(tracks)
            val recordings=if(metadata.isEmpty()) null else TagAuditRecordingEvidence(tracks)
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
                    val base=if(t.key in metadata) TagScanCheck.reconcile(
                        TagScanCheck.localRow(t,checkNotNull(artists),checkNotNull(recordings)),
                        raw,data.optBoolean("legacy"),emptySet())
                    else TagScanCheck.genreRow(t.copy(rawRemixer=raw),styles)
                    val inspected=if(t.key in metadata && t.key in genreIds)
                        base.copy(findings=base.findings.filterNot { it.field=="Genre" }+
                            listOfNotNull(TagAuditGenrePolicy.inspect(t,styles)))
                    else base
                    // One verified transaction per song even when both checkers are enabled.
                    val row=inspected.copy(findings=inspected.findings.filter { f ->
                        val genre=f.field=="Genre"
                        (if(genre) t.key in genreIds else t.key in metadata) &&
                            (!f.remove || TagImportStore.clearPromotions(app,genre))
                    })
                    val actionable=TagImportPolicy.actionable(row)
                    if(actionable.isNotEmpty()) {
                        val changes=TagImportPolicy.automatic(row,true)
                        if(!active(g)) return Result.success()
                        if(changes.isNotEmpty() && applyAutomatic(row,changes,batch)) written++
                        else {
                            for(mode in actionable.map { it.key.field=="Genre" }.distinct()) {
                                TagImportStore.enqueue(app,row.copy(findings=row.findings.filter {
                                    (it.field=="Genre")==mode
                                }),mode)
                            }
                            reviews++
                        }
                    }
                    if(t.key in metadata) TagImportStore.mark(app,g,t)
                    if(t.key in genreIds) TagImportStore.mark(app,genres,t,true)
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
