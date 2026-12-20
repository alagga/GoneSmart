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

    fun identity(file:File):String? = fingerprint(file,false)

    private fun fingerprint(file:File,cache:Boolean):String? = runCatching {
        if(android.os.Build.VERSION.SDK_INT<27) return null
        val s=android.system.Os.stat(file.path)
        if(s.st_ino<=0 || s.st_ctim.tv_sec<=0) return null
        // Do not cache recent writes within a coarse filesystem timestamp tick.
        if(cache && maxOf(s.st_ctim.tv_sec,s.st_mtim.tv_sec)>=System.currentTimeMillis()/1000-2) return null
        TagTestTransaction.hash(listOf(s.st_dev,s.st_ino,s.st_size,s.st_mtim.tv_sec,s.st_mtim.tv_nsec,
            s.st_ctim.tv_sec,s.st_ctim.tv_nsec).joinToString("/").toByteArray())
    }.getOrNull()

    data class Proof(val digest:String,val fields:Set<String>)
    private data class Latest(val time:Long,val proof:Proof?)

    fun proof(r:JSONObject,t:TagAuditTrack):Proof? {
        if(r.getString("state")!="verified" || !r.has("scanIdentity") || !TagFileHistory.matches(r,t)) return null
        val active=r.namesOf("remaining")
        if(active.isEmpty()) return null
        val values=r.getJSONArray("after")
        if(!TagApplyPolicy.baseline(t).withIndex().all { (i,v) ->
                v==if(i==1 && r.has("verifiedArtist")) r.getString("verifiedArtist") else values.getString(i)
            }) return null
        return Proof(TagTestTransaction.hash(TagLedger.encode(r)),active)
    }

    fun history(root:File,tracks:List<TagAuditTrack>):Map<String,Proof> {
        val byId=tracks.associateBy { it.key }
        val latest=HashMap<String,Latest>()
        for(file in TagLedger.entries(root)) {
            if(Thread.currentThread().isInterrupted) throw InterruptedException()
            val r=TagLedger.read(root,file.nameWithoutExtension)
            val id=r.getLong("song").toString()
            val track=byId[id] ?: continue
            val time=if(r.getString("state")=="pending") Long.MAX_VALUE else r.getLong("time")
            val previous=latest[id]
            if(previous==null || time>previous.time) latest[id]=Latest(time,proof(r,track))
            else if(time==previous.time) latest[id]=Latest(time,null)
        }
        return latest.mapNotNull { (k,v) -> v.proof?.let { k to it } }.toMap()
    }

    fun unchanged(file:File,r:JSONObject,stat:(File)->String? = ::identity):Boolean {
        val expected=r.getString("scanIdentity")
        val layout=TagLedger.region(r,true) ?: return false
        return file.path==r.getString("path") && file.length()==layout.length &&
            file.lastModified()==r.getLong("stamp") && stat(file)==expected &&
            layout.hash(file)==r.getString("afterHash") && stat(file)==expected
    }

    private fun verified(root:File,file:File,song:Long,proof:String):Boolean {
        val dir=File(root,song.toString())
        val records=TagLedger.entries(dir).map { TagLedger.read(dir,it.nameWithoutExtension) }
        if(records.any { it.getString("state")=="pending" || it.getLong("song")!=song }) return false
        val time=records.maxOfOrNull { it.getLong("time") } ?: return false
        val r=records.singleOrNull { it.getLong("time")==time } ?: return false
        return r.getString("state")=="verified" && r.namesOf("remaining").isNotEmpty() &&
            TagTestTransaction.hash(TagLedger.encode(r))==proof && unchanged(file,r)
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
        val result=JSONArray()
        var budget=90000
        for((i,item) in items.withIndex()) {
            val id=ids[i]
            val reply=JSONObject().put("song",id)
            try {
                val path=paths.getValue(id)
                check(TagTestTransaction.hash(path.toByteArray())==item.getString("identity"))
                val file=checkNotNull(TagDiagnosticId3.libraryFile(path))
                if(item.getBoolean("remix")) {
                    val before=fingerprint(file,true)
                    if(before!=null && !item.has("proof") && before==item.optString("cached")) {
                        reply.put("hit",before)
                    } else {
                        val (value,legacy)=Mp3Stream.scanRemixer(file)
                        val cost=JSONObject.quote(value).length
                        if(value.length<=4096 && cost<=budget) {
                            if(before!=null) {
                                check(before==fingerprint(file,true))
                                reply.put("stamp",before)
                            }
                            reply.put("value",value).put("legacy",legacy)
                            budget-=cost
                        }
                    }
                }
                if(item.has("proof") && verified(TagLedger.root(context),file,id,item.getString("proof")))
                    reply.put("verified",true)
            } catch(_:Exception) {
                // Inaccessible, unsupported or stale. No positive evidence for this file.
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

    /** Keep IPC serial, overlapping its file reads with the next CPU chunks. */
    fun scan(context:Context,tracks:List<TagAuditTrack>,genresOnly:Boolean,
             progress:(Int)->Unit,log:(String)->Unit):List<Row> {
        fun now()=android.os.SystemClock.elapsedRealtime()
        val start=now()
        val workers=Runtime.getRuntime().availableProcessors().coerceIn(1,3)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(workers)
        try {
            val groups=pool.submit<TagAuditRecordingEvidence> { TagAuditRecordingEvidence(tracks) }
            val saved=pool.submit<Map<String,Proof>> {
                try { history(TagLedger.root(context),tracks) }
                catch(e:InterruptedException) { throw e }
                catch(e:Exception) {
                    android.util.Log.w("GoneSmart","TagAudit | cannot validate history "+e.javaClass.simpleName)
                    emptyMap()
                }
            }
            val artists=TagAuditArtistEvidence(tracks)
            val recordings=groups.get()
            val proofs=saved.get()
            val ready=now()
            val cacheFile=File(context.cacheDir,"remixer-v1.bin")
            val cache=if(genresOnly) emptyMap() else TagRemixerCache.read(cacheFile)
            val fresh=HashMap<String,TagRemixerCache.Entry>()
            var hits=0
            var diskMs=0L
            var checked=0
            var same=0
            var unavailable=0
            var restored=0
            val result=ArrayList<Row>(tracks.size)
            val pending=ArrayList<Int>()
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
                            else if(wants(row)) cache[t.testWriteProof]?.let { put("cached",it.identity) }
                        })
                }
                val started=now()
                val reply=JSONArray(TagAuditLiveLibrary.library(context,"library-inspect",JSONObject().put("items",items)))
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
                                if(value.has("stamp")) fresh[path]=TagRemixerCache.Entry(value.getString("stamp"),raw,legacy)
                            }
                            else -> { unavailable++; null }
                        }
                    } else row.track.rawRemixer
                    val verified=if(value.optBoolean("verified")) proofs[key]?.fields.orEmpty() else emptySet()
                    val updated=if(wants(row)) reconcile(row,raw,legacy,verified)
                        else row.copy(written=verified-row.findings.map { it.field }.toSet())
                    if(updated.written.isNotEmpty()) restored++
                    if(wants(row) && updated.findings.none { it.field=="Remixer" }) same++
                    result[index]=updated
                }
                pending.clear()
            }
            // Immutable evidence is published before submission. Drain in library order.
            val jobs=tracks.chunked(128).map { chunk ->
                pool.submit<List<Row>> {
                    chunk.map { track ->
                        if(Thread.currentThread().isInterrupted) throw InterruptedException()
                        val local=TagAuditImportPolicy.inspect(track,artists)
                        val findings=recordings.enrich(track,TagAuditPolicy.inspect(track,artists,local))
                        Row(track,findings,TagAuditLookupPolicy.query(track,local,artists))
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
                }
                if(result.size<tracks.size) progress(result.size)
            }
            flush()
            if(!genresOnly && fresh!=cache && !Thread.currentThread().isInterrupted) {
                try { TagRemixerCache.save(cacheFile,fresh) }
                catch(_:Exception) { android.util.Log.w("GoneSmart","TagAudit | remixer cache unavailable") }
            }
            progress(result.size)
            log("local ms="+(now()-start)+" evidenceMs="+(ready-start)+" fileWaitMs="+diskMs+
                " workers="+workers+" cacheHits="+hits+" remixerChecked="+checked+" alreadyTagged="+same+
                " unreadable="+unavailable+" historyCandidates="+proofs.size+" solved="+restored)
            return result
        } finally { pool.shutdownNow() }
    }
}
