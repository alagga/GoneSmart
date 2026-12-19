package io.github.alagga.gonesmart

import android.content.Context
import android.util.Log
import io.github.alagga.gonesmart.TagLedger.namesOf
import io.github.alagga.gonesmart.TagWriteTestHost as Host
import io.github.alagga.gonesmart.TagWriteTestHost.Index
import java.io.File
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** One confirmed song per serial, nonce-bound request. No path, frame bytes or SQL
 * supplied by a caller can select the target or supply the contents of an undo. */
internal class TagLibraryHost(
    private val context:Context, private val owner:Any, private val queue:()->QueueContext?,
    private val publish:(ByteArray)->Unit
) {
    private val native = Host.binding(context)
    private val jobs by lazy { TagNativeIndexWorker(context) }
    private val indexed = TagApplyPolicy.indexedFields
    private fun log(message:String) = Unit.also {
        Log.i("GoneSmart","TagLibrary | revision="+BuildConfig.GIT_REVISION+" | "+message)
    }
    private fun keys(fields:Set<String>):Set<String> {
        val names = indexed.mapIndexedNotNull { i,f -> Host.fields[i].key.takeIf { f in fields } }.toSet()
        return if ("album" in names || "albumArtist" in names) names+setOf("album","albumArtist") else names
    }
    private fun frames(fields:Set<String>) = fields.map { TagUndoPatch.frames.getValue(it) }.toSet()
    private fun JSONObject.values(name:String) = getJSONArray(name).let { a -> List(a.length()) { a.getString(it) } }
    private fun baseline(r:JSONObject) = Index(r.getLong("song"),r.getString("path"),r.values("before"),
        r.getJSONArray("stats").let { a -> List(a.length()) { a.getLong(it) } },
        r.getLong("album"),r.getLong("year"),r.getString("art"))

    private fun target(song:Long):File {
        require(song>0)
        val path=GmmpReadOnlySql.query(owner,"SELECT track_uri FROM tracks WHERE track_placeholder=0 AND song_id=$song") { c ->
            check(c.moveToFirst()) { "Track missing. Rescan first." }
            val value=c.getString(0)
            check(!c.moveToNext())
            value
        }
        val file=TagDiagnosticId3.libraryFile(path) ?: error("Requires a writable local MP3 on shared storage")
        check(file.canWrite() && file.parentFile?.canWrite()==true) { "Storage is read-only" }
        return file
    }
    // Resolve conflicts in SQL without constructing thousands of track objects.
    // Unknown schemas or a possible hit still require the full playback probe.
    private fun absentFromQueue(song:Long,file:File):Boolean = runCatching {
        val path=file.path.replace("'","''")
        GmmpReadOnlySql.query(owner,"""
            SELECT COUNT(*)=COUNT(DISTINCT q.queue_id)
                AND COUNT(CASE WHEN q.queue_track_id=$song OR t.track_uri='$path' THEN 1 END)=0
            FROM queue_table q LEFT JOIN tracks t ON t.song_id=q.queue_track_id
        """.trimIndent()) { cursor -> cursor.moveToFirst() && cursor.getInt(0)==1 }
    }.getOrDefault(false)

    private fun checkQueue(song:Long,file:File) {
        val q=runCatching { queue() }.getOrNull()
        val view=TagPlaybackPolicy.snapshot(song,file.path,q)
        check(view.role!=TagPlaybackPolicy.Role.CONFLICT) { "Ambiguous queue identity" }
        log("queue role="+view.role+" | occurrences="+view.target.size)
    }

    private companion object {
        val nativeLock=Any()
        // Bound independent reads while allowing the next file to make
        // progress when a removable-storage read stalls.
        val removableReader=java.util.concurrent.Semaphore(2,true)
        val handles=TagPreviewHandles()
        // Only read-only previews enter this pool. No arbitrary subcommands.
        val previews=java.util.concurrent.Executors.newFixedThreadPool(3) { task ->
            Thread(task,"GoneSmart-Preview").apply { isDaemon=true }
        }
    }

    private fun previewBatch(request:JSONObject):String {
        val array=request.getJSONArray("checks")
        require(array.length() in 1..TagApplyPolicy.PREVIEW_BATCH)
        val items=List(array.length()) { array.getJSONObject(it).toString() }
        val futures=items.map { raw ->
            previews.submit(java.util.concurrent.Callable {
                try { JSONObject(run("library-review",raw)) }
                catch(e:Exception) {
                    val message=if(e is IllegalStateException) e.message?.take(240) else null
                    JSONObject().put("error",message ?: "Unsupported file or unavailable storage")
                }
            })
        }
        val response=JSONArray()
        for(future in futures) response.put(future.get())
        val result=response.toString()
        return if(result.length<=TagApplyPolicy.MAX_PAYLOAD) result else "[]"
    }

    private fun verifyAlbum(before:Index, values:List<String>, names:Set<String>) {
        if ("album" !in names) return
        Host.preflight(owner,before)
        check(values[2].isNotBlank() && values[3].isNotBlank() && ';' !in values[3]) {
            "Cannot safely remove or disambiguate this album"
        }
        val peers=GmmpReadOnlySql.query(owner,"SELECT 1 FROM tracks WHERE track_placeholder=0 AND album_id="+before.albumId+
            " AND song_id<>"+before.id+" LIMIT 1") { it.moveToFirst() }
        check(peers) { "Original album must retain another track for undo" }
        fun lit(v:String)="'"+v.replace("'","''")+"'"
        val existing=GmmpReadOnlySql.query(owner,Host.albumCandidates(lit(values[2]),lit(values[3]),
            "a.album_id<>"+before.albumId)+" LIMIT 1") { it.moveToFirst() }
        check(!existing) { "Merging existing albums cannot be safely undone" }
    }

    private class Timing {
        private val start=android.os.SystemClock.elapsedRealtime()
        private var previous=start
        private val parts=StringBuilder()
        fun mark(label:String) {
            val now=android.os.SystemClock.elapsedRealtime()
            parts.append(" ").append(label).append("=").append(now-previous)
            previous=now
        }
        fun slow()=previous-start>=500
        fun summary()="ms total=${previous-start}$parts"
    }

    private fun proof(file:File,hash:String)=TagTestTransaction.hash((file.path+"\u0000"+hash).toByteArray())

    private fun diagnostic(e:Exception):String {
        val frame=e.stackTrace.firstOrNull { it.className.startsWith("io.github.alagga.gonesmart.") }
        return e.javaClass.simpleName+"@"+frame?.fileName+"#"+frame?.lineNumber
    }

    private class IndexMismatch(message:String):IllegalStateException(message)

    fun run(command:String,raw:String):String {
        var staging=false
        var liveInput:java.io.FileInputStream?=null
        return try {
            process(command,raw,{ file ->
                // Keep one reader alive across the short gaps between verification
                // passes on removable storage. Never use it as identity evidence.
                liveInput=runCatching { file.inputStream() }.getOrNull()
            }) { staging=true }
        } catch(e:Exception) {
            log("$command failure="+diagnostic(e)+" staging="+staging)
            // Exceptions escaping staging (including unconfirmed recovery) stop the batch.
            if(command!="library-apply" || staging ||
                (e !is IllegalArgumentException && e !is IllegalStateException)) throw e
            "skipped:"+(e.message?.take(180) ?: "Could not verify this track")
        } finally {
            try { liveInput?.close() } catch(_:java.io.IOException) { log("reader close failed") }
        }
    }

    private fun process(command:String,raw:String,keepReader:(File)->Unit,beginStaging:()->Unit):String {
        val clock=Timing()
        val request=JSONObject(raw)
        if(command=="library-previews") return previewBatch(request)
        if(command=="library-sync") {
            var count=0
            for(dir in TagLedger.root(context).listFiles().orEmpty().filter { it.isDirectory && it.name.toLongOrNull()!=null }) {
                for(entry in TagLedger.entries(dir)) {
                    publish(entry.readBytes())
                    count++
                }
            }
            return count.toString()
        }
        val song=request.getLong("song")
        require(song>0)
        if(command=="library-remixer") {
            val source=target(song)
            check(TagTestTransaction.hash(source.path.toByteArray())==request.getString("identity"))
            return Mp3Stream.open(source).display("TPE4").also { check(it.length<=4096) }
        }
        val root=File(TagLedger.root(context),song.toString())
        val op=TagLedger.id(request.getString("op"))
        val entries=TagLedger.entries(root).map { TagLedger.read(root,it.nameWithoutExtension) }
        val pending=entries.filter { it.getString("state")=="pending" }
        val file=target(song)
        val before=Host.index(owner,file)
        check(before.id==song)
        if(command=="library-recover") {
            val r=TagLedger.read(root,op)
            check(TagTestTransaction.hash(TagLedger.encode(TagLedger.pendingImage(r)))==request.getString("receipt"))
            check(r.getString("path")==file.path && r.getLong("song")==song)
            if(r.getString("state")=="pending") {
                checkQueue(song,file)
                check(pending.size==1) { "Multiple interrupted edits. Check backups." }
                rollback(root,r,file,request)?.let { return it }
            }
            else publish(TagLedger.encode(r))
            return r.getString("state")
        }
        check(pending.isEmpty()) { "Interrupted change. Open Undo history and recover it first." }
        check(!TagLedger.file(root,op).exists()) { "Already processed. Check Undo history." }
        val initialStamp=file.lastModified()
        clock.mark("index")
        val old=Mp3Stream.open(file,keepProbe=command=="library-apply")
        clock.mark("open")
        val batch=TagLedger.id(request.getString("batch"))
        val undo=command=="library-undo"
        val direct=command=="library-apply" && request.optBoolean("direct",false)
        val quick=!undo && request.optBoolean("quickPreview",false)
        if(direct) require(!quick && !request.has("proof") && !request.has("checks"))
        val excluded=JSONObject()
        fun result(state:String)=if(excluded.length()==0) state else
            "partial:"+JSONObject().put("state",state).put("excluded",excluded).toString()
        val fields:Set<String>
        val rawOriginal:JSONObject
        val values:List<String>
        val after:Mp3Stream
        val source:String
        val remaining:Set<String>
        val step:Int
        val stamp:Long
        var returnTo:Index?=null
        var undoHash:String?=null
        var restoredHash:String?=null
        if(undo) {
            source=TagLedger.id(request.getString("source"))
            val base=TagLedger.read(root,source)
            check(TagTestTransaction.hash(TagLedger.encode(base))==request.getString("receipt")) { "Backup identity mismatch" }
            val last=entries.filter { it.getString("source")==source && it.getString("state")=="verified" }
                .maxByOrNull { it.getInt("step") } ?: error("No verified change")
            check(last.getString("op")==request.getString("revision") && base.getString("batch")==batch) {
                "History changed. Restore history from GMMP before retrying."
            }
            check(before.albumId==last.getLong("album") || "album" in keys(last.namesOf("fields"))) {
                "Album identity changed since this edit"
            }
            undoHash=last.getString("afterHash")
            check(base.getString("path")==file.path &&
                Host.matches(before.values,last.values("after").toMutableList().apply {
                    if(last.has("verifiedArtist")) set(1,last.getString("verifiedArtist"))
                })) { "File or indexed tags changed since this edit" }
            val previous=journal(root,last,file)
            Host.verifyStats(previous,baseline(last),before,::log)
            fields=request.namesOf("fields")
            val active=last.namesOf("remaining")
            check(fields.isNotEmpty() && active.containsAll(fields))
            remaining=active-fields
            check(!("album" in keys(fields) && "album" in keys(remaining))) { "Undo album and album artist together" }
            step=last.getInt("step")+1
            val original=baseline(base)
            values=indexed.mapIndexed { i,name -> if(name in fields) original.values[i] else before.values[i] }
            after=if(remaining.isEmpty()) {
                restoredHash=base.getString("beforeHash")
                old.restorePlan(frames(base.namesOf("fields")),Base64.getDecoder().decode(base.getString("patch")))
            } else restoreBytes(old,base).retain(old,frames(remaining))
            stamp=base.getLong("stamp")
            rawOriginal=rawValues(old,fields)
            if("album" in keys(fields)) returnTo=original
        } else {
            check(command=="library-review" || command=="library-apply")
            val edit=TagApplyJson.decode(request.getString("edit")).single()
            check(edit.id==song && edit.filename==file.name && Host.matches(before.values,edit.indexed)) {
                "Indexed values changed. Rescan before writing."
            }
            clock.mark("decode")
            check(edit.digest==TagTestTransaction.hash(file.path.toByteArray())) { "Track moved since scan" }
            val requested=edit.replacements.keys
            val proposed=indexed.mapIndexed { i,name -> edit.replacements[name] ?: before.values[i] }
            val names=keys(requested)
            try { verifyAlbum(before,proposed,names) }
            catch(e:IllegalStateException) {
                if((command!="library-review" && !direct) || "album" !in names) throw e
                for(field in requested.intersect(setOf("Album","Album artist")))
                    excluded.put(field,e.message ?: "Album cannot be safely restored")
            }
            if("Year" in requested && (before.values[6].toIntOrNull() ?: 0) !in 1901..9999) {
                check(command=="library-review" || direct) { "Original year cannot be restored safely" }
                excluded.put("Year","Original year cannot be restored safely")
            }
            val blocked=excluded.keys().asSequence().toSet()
            if(blocked.isNotEmpty()) {
                log("excluded="+blocked.joinToString(","))
                if(!direct) return JSONObject().put("blocked",excluded).toString()
            }
            fields=TagApplyPolicy.allowedFields(requested,blocked)
            if(fields.isEmpty()) return "skipped:"+blocked.joinToString(" · ") { it+" · "+excluded.getString(it) }
            val replacements=edit.replacements.filterKeys { it in fields }
            values=indexed.mapIndexed { i,name -> replacements[name] ?: before.values[i] }
            clock.mark("album")
            rawOriginal=JSONObject()
            for(f in fields) {
                val id=TagUndoPatch.frames.getValue(f)
                val value=old.display(id)
                check(value.length<=4096) { "Tag too large for safe confirmation" }
                if(f=="Remixer" && request.has("remixerBefore")) {
                    check(value==request.getString("remixerBefore")) { "Remixer changed. Reopen All tags." }
                }
                rawOriginal.put(f,if(value.isEmpty() && command!="library-review") JSONObject.NULL else value)
            }
            fun candidate():Mp3Stream {
                val rawFields=indexed.mapIndexedNotNull { i,name -> replacements[name]?.let { Host.fields[i].key to it } }.toMap()
                val remix=replacements["Remixer"]?.let { if(it.isEmpty()) emptyList() else it.split(';').map(String::trim) }
                fun build(compact:Boolean):Mp3Stream {
                    val sample=old.sample(includeAudio=rawFields.isNotEmpty(),reuseProbe=compact)
                    val bytes=synchronized(nativeLock) { native.candidate(context,sample,rawFields,remix) { log("sample audio differs · projecting selected tags only") } }
                    return old.apply(TagDiagnosticId3.parse(bytes),frames(fields))
                }
                if(!direct || rawFields.isEmpty()) return build(false)
                // No library mutation here. Fall back to the original decoder clip
                // for native readers that need a longer track sample.
                return try { build(true) } catch(e:Exception) {
                    if(e is InterruptedException || Thread.currentThread().isInterrupted) throw e
                    log("retry native candidate with extended sample")
                    build(false)
                }
            }
            if(command=="library-review") {
                clock.mark("tags")
                if(Host.matches(before.values,values) && candidate().unchangedTags()) {
                    val current=Host.index(owner,file)
                    check(file.lastModified()==initialStamp && current.id==song && Host.matches(current.values,values))
                    return JSONObject().put("current",true).toString()
                }
                val evidence=mutableMapOf<String,String>()
                val removable=runCatching { android.os.Environment.isExternalStorageRemovable(file) }.getOrDefault(false)
                if(removable) removableReader.acquire()
                val digest=try {
                    clock.mark("wait")
                    if(quick) proof(file,old.reviewProof(initialStamp,evidence,old.quickContent()))
                    else if(!removable) proof(file,old.reviewProof(initialStamp,evidence))
                    else {
                        val input=file.inputStream()
                        try {
                            val hash=Mp3Stream.hashStream(input)
                            val result=proof(file,old.reviewProof(initialStamp,evidence,hash))
                            handles.retain(batch,op,input)
                            result
                        } catch(t:Throwable) {
                            input.close()
                            throw t
                        }
                    }
                } finally { if(removable) removableReader.release() }
                clock.mark("sha")
                if(clock.slow()) log("review "+clock.summary()+" bytes="+file.length()+" removable="+removable+" quick="+quick)
                return JSONObject().put("format",old.format).put("proof",digest).put("raw",rawOriginal).put("checks",JSONObject(evidence)).toString()
            }
            after=candidate()
            if(direct && Host.matches(before.values,values) && after.unchangedTags()) {
                val current=Host.index(owner,file)
                check(file.lastModified()==initialStamp && current.id==song && Host.matches(current.values,values))
                return result("current")
            }
            source=op
            step=0
            remaining=fields
            stamp=initialStamp
        }
        val names=keys(fields)
        if(names.isNotEmpty()) {
            jobs.preflight(song,Host.workerValues(values,names))
            jobs.preflight(song,Host.workerValues(before.values,names))
        }
        val patch=old.patch(frames(fields))
        clock.mark("prepare")
        var quickContent:String?=null
        val capture:((String)->Unit)?=if(quick) { value -> quickContent=value } else null
        var retained=false
        val timing=Mp3Stream.HashTiming()
        if(direct && runCatching { android.os.Environment.isExternalStorageRemovable(file) }.getOrDefault(false))
            keepReader(file)
        val (hash,candidateHash)=try {
            after.verifiedHashes(frames(fields),patch,timing,capture)
        } finally {
            if(!undo && !quick && !direct) retained=handles.release(op)
        }
        if(undo) {
            check(hash==undoHash) { "File changed since this edit" }
            if(remaining.isEmpty()) check(candidateHash==restoredHash) { "Cannot reconstruct original file exactly" }
        }
        clock.mark("sha")
        if(!undo && !direct) {
            val evidence=mutableMapOf<String,String>()
            val digest=proof(file,old.reviewProof(initialStamp,evidence,if(quick) checkNotNull(quickContent) else hash))
            if(request.getString("proof")!=digest) {
                val previous=request.optJSONObject("checks")
                val differences=evidence.filter { (name,value) -> previous?.optString(name)!=value }.keys
                log("preview mismatch="+differences.joinToString(",").ifEmpty { "path-or-request" })
                error("File changed after confirmation. Scan again before retrying.")
            }
            if(hash==candidateHash && Host.matches(before.values,values)) return "current"
        }
        if(direct && hash==candidateHash && Host.matches(before.values,values)) return result("current")
        val peers=Host.peerHash(owner,before)
        val r=JSONObject().put("version",1).put("op",op).put("batch",batch).put("source",source).put("step",step)
            .put("time",System.currentTimeMillis()).put("state","pending").put("song",song).put("path",file.path)
            .put("filename",file.name).put("fields",JSONArray(fields.toList())).put("remaining",JSONArray(remaining.toList()))
            .put("before",JSONArray(before.values)).put("after",JSONArray(values)).put("stats",JSONArray(before.stats))
            .put("album",before.albumId).put("year",before.albumYear).put("art",before.albumArt).put("peers",peers)
            .put("stamp",initialStamp).put("beforeHash",hash).put("afterHash",candidateHash)
            .put("patch",Base64.getEncoder().encodeToString(patch))
            .put("rawBefore",rawOriginal).put("rawAfter",rawValues(after,fields))
            .put("origin",if(undo) "undo" else if(direct) {
                val origins=JSONObject(request.getString("origin"))
                JSONObject().apply { fields.forEach { put(it,origins.optString(it)) } }.toString().take(512)
            } else request.getString("origin").take(512))
        beginStaging()
        val j=journal(root,r,file)
        check(j.dir.mkdirs()) { "Cannot create local backup" }
        val ranges=if(hash!=candidateHash && absentFromQueue(song,file)) {
            try { after.shortUpdate(File(j.dir,"ranges.bin")) }
            catch(_:java.io.IOException) { log("Range staging unavailable, using replacement"); null }
        } else null
        if(ranges!=null) r.put("rangeHash",ranges.hash)
        val backup=TagLedger.encode(r)
        // The companion must sync and verify before the host may proceed.
        TagLedger.save(root,backup)
        try {
            publish(backup)
        } catch(e:Exception) {
            TagLedger.save(root,TagLedger.encode(r.put("state","reverted")))
            File(j.dir,"ranges.bin").delete()
            throw e
        }
        clock.mark("backup")
        var verifiedArtist:String?=null
        var started=false
        val probe=TagPlaybackProbe(context,owner,queue,song,file.path,::log)
        try {
            val outside=absentFromQueue(song,file)
            if(!outside) probe.sample("library-before",beforeWrite=true)
            clock.mark("queue")
            val recent=Host.index(owner,file)
            Host.verifyStats(j,before,recent,::log)
            check(file.lastModified()==initialStamp && recent.copy(stats=before.stats)==before && Host.peerHash(owner,before)==peers) { "Library changed during staging" }
            started=true
            val patched=outside && ranges?.commit(file,hash,candidateHash,stamp,mark=clock::mark)==true
            if(patched) clock.mark("rangeReadback")
            else if(hash!=candidateHash) after.replace(hash,candidateHash,stamp)
            else check(Mp3Stream.hash(file)==hash) { "File changed before index update" }
            clock.mark("replace")
            if(names.isNotEmpty() && !Host.matches(before.values,values)) {
                val atWrite=Host.index(owner,file)
                Host.verifyStats(j,before,atWrite,::log)
                check(atWrite.copy(stats=before.stats)==before) { "Index changed before native update" }
                jobs.update(j,Host.workerValues(values,names),"apply",::log)
            }
            clock.mark("job")
            native.refresh(file)
            val expected=returnTo?.copy(stats=before.stats) ?: before
            val allowCase:((List<String>)->Boolean)?=if(undo || "Artist" !in fields) null else { actual ->
                val ok=TagApplyPolicy.artistOnly(actual,values) &&
                    TagApplyPolicy.nativeCase(values[1],r.getJSONObject("rawAfter").optString("Artist"),actual[1]) &&
                    backup.size+actual[1].toByteArray().size*6+64<TagLedger.LIMIT
                if(ok) verifiedArtist=actual[1]
                ok
            }
            if(!Host.awaitIndex(owner,j,expected,values,returnTo!=null || "album" !in names,::log,allowCase)) {
                val actual=Host.index(owner,file).values
                if(TagApplyPolicy.artistOnly(actual,values)) {
                    log("artist mismatch "+TagApplyPolicy.artistDifference(values[1],actual[1]))
                    throw IndexMismatch("Artist differs in GMMP")
                }
                throw IndexMismatch("GMMP index verification failed")
            }
            check(Host.peerHash(owner,before)==peers) { "Other album tracks changed" }
            check(file.lastModified()==stamp) { "File timestamp changed" }
            clock.mark("indexCheck")
            check(Mp3Stream.hash(file)==candidateHash) { "File verification failed" }
            clock.mark("finalRead")
            if(!outside || !absentFromQueue(song,file)) runCatching { probe.sample("library-after"); log(probe.summary()) }
            verifiedArtist?.let { spelling ->
                val confirmed=Host.index(owner,file)
                Host.verifyStats(j,before,confirmed,::log)
                check(confirmed.values[1]==spelling && Host.matches(confirmed.values,
                    values.toMutableList().apply { set(1,spelling) }) &&
                    TagApplyPolicy.nativeCase(values[1],Mp3Stream.open(file).display("TPE1"),spelling))
                log("verified native artist capitalization with exact MP3 credits")
            }
            clock.mark("verify")
        } catch(e:Exception) {
            log("write stopped: "+e.javaClass.simpleName)
            if(!started) {
                finish(root,r,"reverted")
                throw e
            }
            try { rollback(root,r,file) } catch(failure:Exception) {
                log("rollback pending "+diagnostic(failure))
                error("Verification incomplete. Check Undo history before retrying.")
            }
            if(command=="library-apply" && e is IndexMismatch) {
                log("batch continuing after verified rollback")
                return "rolled-back:"+e.message+". Original restored and verified."
            }
            error("Change failed. Original file and index verified after rollback.")
        } finally { probe.close() }
        verifiedArtist?.let { r.put("verifiedArtist",it) }
        finish(root,r,"verified")
        clock.mark("finish")
        log("$command "+clock.summary()+" bytes="+file.length()+" retained="+retained+" quick="+quick+" direct="+direct+
            " audioReadMs="+timing.readNanos/1_000_000+" audioDigestMs="+timing.digestNanos/1_000_000)
        return result(if(verifiedArtist!=null) "verified-case" else "verified")
    }

    private fun rawValues(s:Mp3Stream,fields:Set<String>) = JSONObject().apply {
        fields.forEach { f -> put(f,s.display(TagUndoPatch.frames.getValue(f)).ifEmpty { null } ?: JSONObject.NULL) }
    }
    private fun journal(root:File,r:JSONObject,file:File) = TagTestTransaction.Journal(
        File(root,TagLedger.id(r.getString("op"))),file,r.getLong("song"),
        r.getString("beforeHash"),r.getString("afterHash"),r.getLong("stamp"))
    private fun restoreBytes(now:Mp3Stream,r:JSONObject) = now.restore(
        frames(r.namesOf("fields")),Base64.getDecoder().decode(r.getString("patch")),r.getString("beforeHash"))
    private fun finish(root:File,r:JSONObject,state:String) {
        val bytes=TagLedger.encode(r.put("state",state))
        TagLedger.save(root,bytes)
        publish(bytes)
        if(r.has("rangeHash") || r.has("ranges")) File(File(root,TagLedger.id(r.getString("op"))),"ranges.bin").delete()
        log("journal=$state")
    }

    private fun rollback(root:File,r:JSONObject,file:File,recovery:JSONObject?=null):String? {
        val j=journal(root,r,file)
        val submitted=j.dir.listFiles().orEmpty().any { it.name.startsWith("job-") }
        if(submitted) jobs.waitOutstanding(j,::log)
        val before=baseline(r)
        val current=Host.index(owner,file)
        Host.verifyStats(j,before,current,::log)
        val after=r.values("after")
        val names=keys(r.namesOf("fields"))
        val known=Host.matches(current.values,before.values) || submitted && Host.matches(current.values,after)
        val hash=Mp3Stream.hash(file)
        if(!known) {
            check(submitted && "artist" in names && current.albumId==before.albumId &&
                current.albumYear==before.albumYear && current.albumArt==before.albumArt &&
                (hash==j.originalHash || hash==j.candidateHash) &&
                (TagApplyPolicy.artistOnly(current.values,after) || TagApplyPolicy.artistOnly(current.values,before.values)) &&
                Host.peerHash(owner,before)==r.getString("peers")) { "External index conflict. Recovery stopped." }
            val artist=current.values[1]
            val difference=TagApplyPolicy.artistDifference(after[1],artist)
            log("rollback artist "+difference)
            // A native relation can collapse duplicate credits or choose the
            // existing spelling. Never accept this as a verified write.
            val sameNames=TagApplyPolicy.sameArtistNames(after[1],artist)
            if(!sameNames) {
                check(recovery!=null) { "Artist conflict requires confirmation in Undo history." }
                val token=TagTestTransaction.hash(JSONArray(current.values).toString().toByteArray()+hash.toByteArray())
                if(!recovery.has("artistApproval")) {
                    val reply="artist-review:"+JSONObject().put("artist",artist).put("token",token).toString()
                    check(reply.length<=4096) { "Artist conflict too large to display safely." }
                    return reply
                }
                check(recovery.getString("artistApproval")==token) { "Artist changed again. Check history." }
            }
        }
        val live=Host.index(owner,file)
        Host.verifyStats(j,before,live,::log)
        check(live.copy(stats=current.stats)==current && (known || file.lastModified()==j.timestamp)) {
            "File or library changed during recovery."
        }
        if(hash==j.candidateHash && hash!=j.originalHash) {
            restoreBytes(Mp3Stream.open(file),r).replace(hash,j.originalHash,j.timestamp)
        } else if(hash!=j.originalHash) {
            check((r.has("ranges") || r.has("rangeHash")) && !submitted) { "File changed externally. Recovery stopped." }
            val image=File(j.dir,"ranges.bin")
            val digest=if(r.has("rangeHash")) r.getString("rangeHash") else {
                val bytes=Base64.getDecoder().decode(r.getString("ranges"))
                TagLedger.atomic(image,bytes)
                TagTestTransaction.hash(bytes)
            }
            TagRangeUpdate(image,digest).commit(file,j.originalHash,j.candidateHash,j.timestamp,recover=true)
        }
        Mp3Stream.open(file)
        if(!Host.matches(current.values,before.values) || current.albumId!=before.albumId) {
            check(submitted && names.isNotEmpty())
            jobs.update(j,Host.workerValues(before.values,names),"undo",::log)
        }
        native.refresh(file)
        check(Host.awaitIndex(owner,j,before,before.values,true,::log))
        check(Host.peerHash(owner,before)==r.getString("peers") && Mp3Stream.hash(file)==j.originalHash)
        finish(root,r,"reverted")
        return null
    }
}
