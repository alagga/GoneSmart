package io.github.alagga.gonesmart

import android.content.Context
import io.github.alagga.gonesmart.TagLedger.namesOf
import io.github.alagga.gonesmart.TagReviewSession.Row
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Read-only. Match a fresh scan to the newest verified file image in both journals.
 * No external path is accepted and nothing from this check authorizes a write. */
internal object TagScanCheck {
    const val BATCH=32

    // Mount-specific device/inode/ctime values may be different on the next
    // open. Never use them as a cross-session veto. This token is only a
    // cache hint and a race check. Solved always hashes the live file below.
    fun identity(file:File):String? {
        return token(file.length(),file.lastModified())
    }

    private fun token(size:Long,modified:Long):String? {
        if(size<4 || modified<=0) return null
        return TagTestTransaction.hash("remix-v2/$size/$modified".toByteArray())
    }

    private fun cacheToken(file:File):String? {
        val modified=file.lastModified()
        if(modified<=0 || modified>=System.currentTimeMillis()-2000) return null
        return token(file.length(),modified)
    }

    private val readers by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(3) { task ->
            Thread(task,"GoneSmart-TagRead").apply { isDaemon=true }
        }
    }

    data class Proof(val digest:String,val fields:Set<String>)
    private data class Latest(val time:Long,val proof:Proof?)

    fun proof(r:JSONObject,t:TagAuditTrack):Proof? {
        if(r.getString("state")!="verified" || !r.has("regionV1") || r.optLong("stamp")<=0L || !TagFileHistory.matches(r,t)) return null
        val active=r.namesOf("remaining")
        if(active.isEmpty()) return null
        val values=r.getJSONArray("after")
        val expected=List(TagApplyPolicy.indexedFields.size) { i ->
            if(i==1 && r.has("verifiedArtist")) r.getString("verifiedArtist") else values.getString(i)
        }
        // GMMP can enumerate the same set of artist/genre relations in a
        // different order after refresh. Use the same comparison as commit.
        if(!TagWriteTestHost.matches(TagApplyPolicy.baseline(t),expected)) return null
        return Proof(TagTestTransaction.hash(TagLedger.encode(r)),active)
    }

    fun history(root:File,tracks:List<TagAuditTrack>,recorded:MutableSet<String> = hashSetOf()):Map<String,Proof> {
        val byId=tracks.associateBy { it.key }
        val latest=HashMap<String,Latest>()
        for(file in TagLedger.entries(root)) {
            if(Thread.currentThread().isInterrupted) throw InterruptedException()
            val r=TagLedger.read(root,file.nameWithoutExtension)
            val id=r.getLong("song").toString()
            val track=byId[id] ?: continue
            recorded.add(id)
            val time=if(r.getString("state")=="pending") Long.MAX_VALUE else r.getLong("time")
            val previous=latest[id]
            if(previous==null || time>previous.time) latest[id]=Latest(time,proof(r,track))
            else if(time==previous.time) latest[id]=Latest(time,null)
        }
        return latest.mapNotNull { (k,v) -> v.proof?.let { k to it } }.toMap()
    }

    enum class Check { MATCH, HISTORY, PATH, SIZE, STAMP, CONTENT, CHANGED, ERROR }

    private fun checkFile(file:File,indexedPath:String,r:JSONObject):Check {
        val layout=TagLedger.region(r,true) ?: return Check.HISTORY
        if(indexedPath!=r.getString("path")) return Check.PATH
        if(file.length()!=layout.length) return Check.SIZE
        val stamp=r.optLong("stamp")
        if(stamp<=0 || file.lastModified()!=stamp) return Check.STAMP
        if(layout.hash(file)!=r.getString("afterHash")) return Check.CONTENT
        if(file.length()!=layout.length || file.lastModified()!=stamp) return Check.CHANGED
        return Check.MATCH
    }

    fun unchanged(file:File,r:JSONObject)=checkFile(file,file.path,r)==Check.MATCH

    internal fun verify(root:File,file:File,indexedPath:String,song:Long,proof:String,parsed:(Mp3Stream)->Unit={}):Check {
        val dir=File(root,song.toString())
        val records=TagLedger.entries(dir).map { TagLedger.read(dir,it.nameWithoutExtension) }
        if(records.any { it.getString("state")=="pending" || it.getLong("song")!=song }) return Check.HISTORY
        val time=records.maxOfOrNull { it.getLong("time") } ?: return Check.HISTORY
        val r=records.singleOrNull { it.getLong("time")==time } ?: return Check.HISTORY
        if(r.getString("state")!="verified" || r.namesOf("remaining").isEmpty() ||
            TagTestTransaction.hash(TagLedger.encode(r))!=proof) return Check.HISTORY
        if(indexedPath!=r.getString("path")) return Check.PATH
        val migration=File(dir,proof+".solved")
        val expected=if(r.has("solvedV2")) r.getString("solvedV2")
            else if(migration.length()==64L) migration.readText() else null
        val size=file.length()
        val stamp=file.lastModified()
        if(stamp<=0L) return Check.STAMP
        val current=runCatching { Mp3Stream.open(file).also(parsed).solvedHash() }.getOrNull()
        if(current==null) return checkFile(file,indexedPath,r)
        if(size!=file.length() || stamp!=file.lastModified()) return Check.CHANGED
        if(expected!=null) return if(expected==current) Check.MATCH else Check.CONTENT
        // Upgrade only after validating the old image. Never modify a receipt.
        val exact=checkFile(file,indexedPath,r)
        if(exact==Check.MATCH) runCatching { TagLedger.atomic(migration,current.toByteArray()) }
        return exact
    }

    // Keep SQL, ordered IPC, writes and recovery serial. Only read independent
    // files concurrently. Each task owns its JSON objects, file and digest.
    internal fun inspectOne(root:File,item:JSONObject,path:String,file:File):JSONObject {
        val song=item.getLong("song")
        val reply=JSONObject().put("song",song)
        check(TagTestTransaction.hash(path.toByteArray())==item.getString("identity"))
        val proof=if(item.has("proof")) item.getString("proof") else null
        val remix=item.getBoolean("remix")
        val stamp=if(remix) cacheToken(file) else null
        var opened:Mp3Stream?=null
        val outcome=if(proof!=null) verify(root,file,path,song,proof) { opened=it } else null
        if(outcome!=null) reply.put("check",outcome.name)
        if(remix) {
            val before=stamp
            if(before!=null && proof==null && before==item.optString("cached")) {
                reply.put("hit",before)
            } else {
                val (value,legacy)=if(outcome==Check.MATCH && before!=null && opened!=null) checkNotNull(opened).remixerSnapshot() else Mp3Stream.scanRemixer(file)
                if(value.length<=4096) {
                    if(before!=null) {
                        check(before==identity(file))
                        reply.put("stamp",before)
                    }
                    reply.put("value",value).put("legacy",legacy)
                }
            }
        }
        return reply
    }

    fun inspect(context:Context,owner:Any,request:JSONObject):String {
        val batch=request.getJSONArray("items")
        require(batch.length() in 1..BATCH)
        val items=List(batch.length()) { batch.getJSONObject(it) }
        val ids=items.map { it.getLong("song").also { id -> require(id>0) } }
        val paths=HashMap<Long,String>()
        GmmpReadOnlySql.query(owner,"SELECT song_id,track_uri FROM tracks WHERE track_placeholder=0 AND song_id IN ("+
            ids.joinToString(",")+")") { c ->
            while(c.moveToNext()) check(paths.put(c.getLong(0),c.getString(1))==null)
        }
        val root=TagLedger.root(context)
        val work=items.mapIndexed { i,item ->
            val id=ids[i]
            readers.submit<JSONObject> {
                try {
                    val path=paths.getValue(id)
                    val file=checkNotNull(TagDiagnosticId3.libraryFile(path))
                    inspectOne(root,item,path,file)
                } catch(_:Exception) {
                    JSONObject().put("song",id).put("check",Check.ERROR.name)
                }
            }
        }
        val result=JSONArray()
        var budget=90000
        for(task in work) {
            val reply=task.get()
            if(reply.has("value")) {
                val cost=JSONObject.quote(reply.getString("value")).length
                if(cost>budget) reply.remove("value") else budget-=cost
            }
            result.put(reply)
        }
        return result.toString().also { check(it.length<=TagApplyPolicy.MAX_PAYLOAD) }
    }

    fun reconcile(row:Row,raw:String?,legacy:Boolean,verified:Set<String>):Row {
        val findings=row.findings.mapNotNull { finding ->
            if(finding.field!="Remixer") return@mapNotNull finding
            val proposed=finding.proposed
            when {
                raw==null -> finding.copy(confidence=TagAuditConfidence.REVIEW,
                    reason="Could not read the remix artist. Check the file before writing.")
                proposed!=null && (raw==proposed || legacy && '/' !in proposed &&
                    raw==proposed.split(';').joinToString("/") { it.trim() }) -> null
                proposed==null && raw.isNotBlank() -> null
                proposed!=null && finding.confidence==TagAuditConfidence.CLEAR_TEXT &&
                    "; " in proposed && ',' !in proposed && raw==proposed.replace("; ",", ") ->
                    finding.copy(before=raw,reason="Explicit remixer credits match in order. Normalize separators.")
                raw.isNotBlank() && !proposed.isNullOrBlank() && finding.confidence==TagAuditConfidence.CLEAR_TEXT &&
                    TagAuditRemixRules.disposableSource(raw) ->
                    finding.copy(before=raw,reason="Explicit remix credit replaces a download address")
                raw.isNotBlank() -> finding.copy(before=raw,confidence=TagAuditConfidence.REVIEW,
                    reason="Existing remix artist differs. Check before replacing.")
                else -> finding.copy(before="",reason=finding.reason.replace("raw TPE4 must be checked before writing","empty remix artist tag"))
            }
        }
        // Fresh findings win even if catalogue evidence changed since the edit.
        val active=if(raw==null) emptySet() else verified-findings.map { it.field }.toSet()
        return row.copy(track=row.track.copy(rawRemixer=raw),findings=findings,written=active)
    }

    // Inspect verified edits first, preserving relative order within both partitions.
    // The UI always receives the original GMMP order.
    fun priority(tracks:List<TagAuditTrack>,keys:Set<String>):List<TagAuditTrack> {
        if(keys.isEmpty()) return tracks
        val (history,other)=tracks.partition { it.key in keys }
        return history+other
    }

    class Inspection(private val step:()->Unit={}) {
        var missed=0
            private set
        fun batch(items:JSONArray,read:()->String):JSONArray {
            step()
            if(missed==0) {
                try { return JSONArray(read()) }
                catch(_:TagAuditTransferPolicy.InspectionLost) {
                    if(Thread.currentThread().isInterrupted) throw InterruptedException()
                }
            }
            // No empty frame, cache hit or positive proof for an unanswered request.
            missed+=items.length()
            return JSONArray().apply {
                for(i in 0 until items.length()) {
                    put(JSONObject().put("song",items.getJSONObject(i).getLong("song")).put("check","OFFLINE"))
                }
            }
        }
    }

    fun genreRow(track:TagAuditTrack,styles:Set<String> = emptySet())=Row(track,listOfNotNull(TagAuditGenrePolicy.inspect(track,styles)),null)

    fun localRow(track:TagAuditTrack,artists:TagAuditArtistEvidence,recordings:TagAuditRecordingEvidence):Row {
        val local=TagAuditImportPolicy.inspect(track,artists)
        val findings=recordings.enrich(track,TagAuditPolicy.inspect(track,artists,local))
        return Row(track,findings.filterNot { it.field=="Genre" },TagAuditLookupPolicy.query(track,local,artists))
    }

    /** Keep IPC serial, overlapping its file reads with the next CPU chunks. */
    fun scan(context:Context,tracks:List<TagAuditTrack>,genresOnly:Boolean,
             progress:(Int)->Unit,inspection:Inspection,log:(String)->Unit):List<Row> {
        fun now()=android.os.SystemClock.elapsedRealtime()
        val start=now()
        val workers=Runtime.getRuntime().availableProcessors().coerceIn(1,3)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
        try {
            val groups=if(genresOnly) null else pool.submit<TagAuditRecordingEvidence> { TagAuditRecordingEvidence(tracks) }
            val recorded=hashSetOf<String>()
            var historyOk=true
            val saved=pool.submit<Map<String,Proof>> {
                try { history(TagLedger.root(context),tracks,recorded) }
                catch(e:InterruptedException) { throw e }
                catch(e:Exception) {
                    historyOk=false
                    android.util.Log.w("GoneSmart","TagAudit | cannot validate history "+e.javaClass.simpleName)
                    emptyMap()
                }
            }
            val styles=if(genresOnly) TagAuditGenrePolicy.libraryStyles(tracks) else emptySet()
            val artists=if(genresOnly) null else TagAuditArtistEvidence(tracks)
            val recordings=groups?.get()
            val allowed=TagApplyPolicy.checkerFields(genresOnly)
            val proofs=saved.get().filterValues { proof -> proof.fields.any { it in allowed } }
            val ready=now()
            val cacheFile=File(context.cacheDir,"remixer-v2.bin")
            val cache=if(genresOnly) emptyMap() else TagRemixerCache.read(cacheFile)
            val fresh=HashMap<String,TagRemixerCache.Entry>()
            val outcomes=mutableMapOf<String,Int>()
            var hits=0
            var diskMs=0L
            var checked=0
            var same=0
            var unavailable=0
            var restored=0
            val result=ArrayList<Row>(tracks.size)
            val pending=ArrayList<Int>()
            var loaded=0
            var savedAt=0
            fun checkpoint(finished:Boolean) {
                if(genresOnly || Thread.currentThread().isInterrupted) return
                if(!finished && loaded-savedAt<512) return
                val complete=finished && inspection.missed==0
                if(!complete && loaded==savedAt) return
                try {
                    val values=if(complete) fresh else cache+fresh
                    if(values!=cache || savedAt>0) TagRemixerCache.save(cacheFile,values)
                    savedAt=loaded
                } catch(_:Exception) { android.util.Log.w("GoneSmart","TagAudit | remixer cache unavailable") }
            }
            fun wants(row:Row)=!genresOnly && row.findings.any { it.field=="Remixer" }
            fun flush() {
                if(pending.isEmpty()) return
                if(Thread.currentThread().isInterrupted) throw InterruptedException()
                val items=JSONArray()
                for(index in pending) {
                    val row=result[index]
                    val t=row.track
                    items.put(JSONObject().put("song",t.key.toLong()).put("identity",t.testWriteProof)
                        .put("remix",wants(row)).apply {
                            val proof=proofs[t.key]
                            if(proof!=null) put("proof",proof.digest)
                            else if(wants(row) && historyOk && t.key !in recorded) cache[t.testWriteProof]?.let { put("cached",it.identity) }
                        })
                }
                val started=now()
                val reply=inspection.batch(items) {
                    TagAuditLiveLibrary.library(context,"library-inspect",JSONObject().put("items",items))
                }
                diskMs+=now()-started
                check(reply.length()==pending.size)
                for((j,index) in pending.withIndex()) {
                    val value=reply.getJSONObject(j)
                    val row=result[index]
                    val key=row.track.key
                    check(value.getLong("song").toString()==key)
                    val path=checkNotNull(row.track.testWriteProof)
                    var legacy=value.optBoolean("legacy")
                    val raw=if(wants(row)) {
                        checked++
                        val saved=cache[path]
                        when {
                            TagRemixerCache.hit(saved,value.optString("hit"),key in proofs) -> {
                                hits++
                                val cached=checkNotNull(saved)
                                legacy=cached.legacy
                                fresh[path]=cached
                                cached.text
                            }
                            value.has("value") -> value.getString("value").also { raw ->
                                if(value.has("stamp")) {
                                    fresh[path]=TagRemixerCache.Entry(value.getString("stamp"),raw,legacy)
                                    loaded++
                                }
                            }
                            else -> { unavailable++; null }
                        }
                    } else row.track.rawRemixer
                    val outcome=value.optString("check","missing")
                    if(key in proofs) outcomes[outcome]=(outcomes[outcome] ?: 0)+1
                    val verified=if(outcome==Check.MATCH.name) proofs[key]?.fields.orEmpty().intersect(allowed) else emptySet()
                    val updated=if(wants(row)) reconcile(row,raw,legacy,verified)
                        else row.copy(written=if(genresOnly) verified.intersect(setOf("Genre")) else verified-row.findings.map { it.field }.toSet())
                    if(updated.written.isNotEmpty()) restored++
                    if(wants(row) && updated.findings.none { it.field=="Remixer" }) same++
                    result[index]=updated
                }
                pending.clear()
                checkpoint(false)
            }
            val ordered=priority(tracks,proofs.keys)
            val jobs=ordered.chunked(128).map { chunk ->
                pool.submit<List<Row>> {
                    chunk.map { track ->
                        if(Thread.currentThread().isInterrupted) throw InterruptedException()
                        if(genresOnly) genreRow(track,styles) else localRow(track,checkNotNull(artists),checkNotNull(recordings))
                    }
                }
            }
            for(job in jobs) {
                for(row in job.get()) {
                    result.add(row)
                    if(row.track.testWriteProof!=null && (wants(row) || row.track.key in proofs)) {
                        pending.add(result.lastIndex)
                        if(pending.size==BATCH) flush()
                    }
                    if(proofs.isNotEmpty() && result.size==proofs.size) {
                        flush()
                        log("historyCandidates="+proofs.size+" checks="+outcomes+" solved="+restored)
                    }
                }
                if(result.size<tracks.size) progress(result.size)
            }
            flush()
            checkpoint(true)
            progress(result.size)
            log("local ms="+(now()-start)+" evidenceMs="+(ready-start)+" fileWaitMs="+diskMs+
                " workers="+workers+" cacheHits="+hits+" remixerChecked="+checked+" alreadyTagged="+same+
                " disconnected="+inspection.missed+" cachedEntries="+cache.size+" reusable="+fresh.size+" unreadable="+unavailable+
                " historyCandidates="+proofs.size+" checks="+outcomes+" solved="+restored)
            if(ordered===tracks) return result
            val byKey=result.associateBy { it.track.key }
            return tracks.map { byKey.getValue(it.key) }
        } finally { pool.shutdownNow() }
    }
}
