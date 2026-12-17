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
        val file=TagDiagnosticId3.libraryFile(path) ?: error("Requires a local MP3 up to 32 MiB on shared storage")
        check(file.canWrite() && file.parentFile?.canWrite()==true) { "Storage is read-only" }
        return file
    }
    private fun checkQueue(song:Long,file:File) {
        val q=queue()
        if(q==null) {
            val empty=GmmpReadOnlySql.query(owner,"SELECT 1 FROM queue_table LIMIT 1") { !it.moveToFirst() }
            check(empty) { "Cannot identify active playback. Retry when the queue is available." }
            return
        }
        val view=TagPlaybackPolicy.snapshot(song,file.path,q)
        check(view.current!=null && view.role!=TagPlaybackPolicy.Role.CONFLICT) { "Ambiguous queue identity" }
        check(view.role!=TagPlaybackPolicy.Role.CURRENT && view.role!=TagPlaybackPolicy.Role.NEXT) {
            "Playing or next. Retry after playback moves on."
        }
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
        val existing=GmmpReadOnlySql.query(owner,"SELECT 1 FROM ("+GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+
            ") WHERE album COLLATE NOCASE="+lit(values[2])+" AND albumartist COLLATE NOCASE="+lit(values[3])+
            " AND album_id<>"+before.albumId+" LIMIT 1") { it.moveToFirst() }
        check(!existing) { "Merging existing albums cannot be safely undone" }
    }

    fun run(command:String,raw:String):String {
        val request=JSONObject(raw)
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
        val root=File(TagLedger.root(context),song.toString())
        val op=TagLedger.id(request.getString("op"))
        val entries=TagLedger.entries(root).map { TagLedger.read(root,it.nameWithoutExtension) }
        val pending=entries.filter { it.getString("state")=="pending" }
        val file=target(song)
        val before=Host.index(owner,file)
        check(before.id==song)
        if(command=="library-recover") {
            val r=TagLedger.read(root,op)
            check(TagTestTransaction.hash(TagLedger.encode(JSONObject(r.toString()).put("state","pending")))==request.getString("receipt"))
            check(r.getString("path")==file.path && r.getLong("song")==song)
            if(r.getString("state")=="pending") {
                checkQueue(song,file)
                rollback(root,r,file)
            }
            else publish(TagLedger.encode(r))
            return r.getString("state")
        }
        check(pending.isEmpty()) { "Interrupted change. Open Undo history and recover it first." }
        check(!TagLedger.file(root,op).exists()) { "Already processed. Check Undo history." }
        checkQueue(song,file)
        val initialStamp=file.lastModified()
        val old=TagDiagnosticId3.read(file)
        check(old.version==4) { "Only plain ID3v2.4 MP3 files are supported" }
        val hash=TagTestTransaction.hash(old.bytes)
        val batch=TagLedger.id(request.getString("batch"))
        val undo=command=="library-undo"
        val fields:Set<String>
        val values:List<String>
        val bytes:ByteArray
        val source:String
        val remaining:Set<String>
        val step:Int
        val stamp:Long
        var returnTo:Index?=null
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
            check(base.getString("path")==file.path && last.getString("afterHash")==hash &&
                Host.matches(before.values,last.values("after"))) { "File or indexed tags changed since this edit" }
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
            val restored=restoreBytes(old,base)
            bytes=if(remaining.isEmpty()) restored else
                TagDiagnosticId3.mergeNative(TagDiagnosticId3.parse(restored),old,frames(remaining))
            stamp=base.getLong("stamp")
            if("album" in keys(fields)) returnTo=original
        } else {
            check(command=="library-review" || command=="library-apply")
            val edit=TagApplyJson.decode(request.getString("edit")).single()
            check(edit.id==song && edit.filename==file.name && Host.matches(before.values,edit.indexed)) {
                "Indexed values changed. Rescan before writing."
            }
            val proof=TagApplyPolicy.proof(file.path,old.bytes)
            check(edit.digest==TagTestTransaction.hash(file.path.toByteArray())) { "Track moved since scan" }
            fields=edit.replacements.keys
            values=indexed.mapIndexed { i,name -> edit.replacements[name] ?: before.values[i] }
            val names=keys(fields)
            verifyAlbum(before,values,names)
            if("Year" in fields) check((before.values[6].toIntOrNull() ?: 0) in 1901..9999) { "Original year cannot be restored safely" }
            val rawBefore=JSONObject()
            for(f in fields) {
                val id=TagUndoPatch.frames.getValue(f)
                val value=if(f=="Remixer") TagDiagnosticId3.remixer(old)?.joinToString("; ") ?: error("Ambiguous remixer")
                    else if(old.count(id)==0) "" else old.text(id)?.replace("\u0000","; ") ?: error("Ambiguous or unsupported $f")
                check(value.length<=4096) { "Tag too large for safe confirmation" }
                rawBefore.put(f,value)
            }
            if(command=="library-review") {
                return JSONObject().put("proof",proof).put("raw",rawBefore).toString()
            }
            check(request.getString("proof")==proof) { "File changed after confirmation" }
            val rawFields=indexed.mapIndexedNotNull { i,name -> edit.replacements[name]?.let { Host.fields[i].key to it } }.toMap()
            val remix=edit.replacements["Remixer"]?.let { if(it.isEmpty()) emptyList() else it.split(';').map(String::trim) }
            bytes=native.candidate(context,old,rawFields,remix)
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
        val after=TagDiagnosticId3.parse(bytes)
        check(old.changedFrames(after).all { it in frames(fields) })
        val patch=TagUndoPatch.capture(old,frames(fields))
        TagUndoPatch.restore(after,frames(fields),patch,hash)
        val candidateHash=TagTestTransaction.hash(bytes)
        check(hash!=candidateHash || !Host.matches(before.values,values)) { "Already up to date" }
        val peers=Host.peerHash(owner,before)
        val r=JSONObject().put("version",1).put("op",op).put("batch",batch).put("source",source).put("step",step)
            .put("time",System.currentTimeMillis()).put("state","pending").put("song",song).put("path",file.path)
            .put("filename",file.name).put("fields",JSONArray(fields.toList())).put("remaining",JSONArray(remaining.toList()))
            .put("before",JSONArray(before.values)).put("after",JSONArray(values)).put("stats",JSONArray(before.stats))
            .put("album",before.albumId).put("year",before.albumYear).put("art",before.albumArt).put("peers",peers)
            .put("stamp",initialStamp).put("beforeHash",hash).put("afterHash",candidateHash)
            .put("patch",Base64.getEncoder().encodeToString(patch))
            .put("rawBefore",rawValues(old,fields)).put("rawAfter",rawValues(after,fields))
            .put("origin",if(undo) "undo" else request.getString("origin").take(512))
        val j=journal(root,r,file)
        check(j.dir.mkdirs()) { "Cannot create local backup" }
        val backup=TagLedger.encode(r)
        // The companion must sync and verify before the host may proceed.
        TagLedger.save(root,backup)
        try {
            publish(backup)
        } catch(e:Exception) {
            TagLedger.save(root,TagLedger.encode(r.put("state","reverted")))
            throw e
        }
        var started=false
        try {
            checkQueue(song,file)
            val recent=Host.index(owner,file)
            Host.verifyStats(j,before,recent,::log)
            check(file.lastModified()==initialStamp && recent.copy(stats=before.stats)==before && Host.peerHash(owner,before)==peers) { "Library changed during staging" }
            started=true
            if(hash!=candidateHash) TagTestTransaction.replaceLibrary(file,hash,bytes,stamp)
            else check(TagTestTransaction.hash(file.readBytes())==hash) { "File changed before index update" }
            if(names.isNotEmpty() && !Host.matches(before.values,values)) {
                val atWrite=Host.index(owner,file)
                Host.verifyStats(j,before,atWrite,::log)
                check(atWrite.copy(stats=before.stats)==before) { "Index changed before native update" }
                jobs.update(j,Host.workerValues(values,names),"apply",::log)
            }
            native.refresh(file)
            val expected=returnTo?.copy(stats=before.stats) ?: before
            check(Host.awaitIndex(owner,j,expected,values,returnTo!=null || "album" !in names,::log)) { "GMMP index verification failed" }
            check(Host.peerHash(owner,before)==peers) { "Other album tracks changed" }
            check(file.lastModified()==stamp) { "File timestamp changed" }
            check(TagTestTransaction.hash(file.readBytes())==candidateHash) { "File verification failed" }
        } catch(e:Exception) {
            log("write stopped: "+e.javaClass.simpleName)
            if(!started) {
                finish(root,r,"reverted")
                throw e
            }
            try { rollback(root,r,file) } catch(_:Exception) { error("Verification incomplete. Check Undo history before retrying.") }
            error("Change failed. Original file and index verified after rollback.")
        }
        finish(root,r,"verified")
        return "verified"
    }

    private fun rawValues(s:TagDiagnosticId3.Snapshot,fields:Set<String>) = JSONObject().apply {
        fields.forEach { f -> put(f,s.text(TagUndoPatch.frames.getValue(f)) ?: JSONObject.NULL) }
    }
    private fun journal(root:File,r:JSONObject,file:File) = TagTestTransaction.Journal(
        File(root,TagLedger.id(r.getString("op"))),file,r.getLong("song"),
        r.getString("beforeHash"),r.getString("afterHash"),r.getLong("stamp"))
    private fun restoreBytes(now:TagDiagnosticId3.Snapshot,r:JSONObject) = TagUndoPatch.restore(now,
        frames(r.namesOf("fields")),Base64.getDecoder().decode(r.getString("patch")),r.getString("beforeHash"))
    private fun finish(root:File,r:JSONObject,state:String) {
        val bytes=TagLedger.encode(r.put("state",state))
        TagLedger.save(root,bytes)
        publish(bytes)
        log("journal=$state")
    }

    private fun rollback(root:File,r:JSONObject,file:File) {
        val j=journal(root,r,file)
        val submitted=j.dir.listFiles().orEmpty().any { it.name.startsWith("job-") }
        if(submitted) jobs.waitOutstanding(j,::log)
        val before=baseline(r)
        val current=Host.index(owner,file)
        Host.verifyStats(j,before,current,::log)
        val after=r.values("after")
        val names=keys(r.namesOf("fields"))
        check(Host.matches(current.values,before.values) || submitted && Host.matches(current.values,after)) { "External index conflict" }
        val bytes=TagDiagnosticId3.read(file)
        val hash=TagTestTransaction.hash(bytes.bytes)
        if(hash!=j.originalHash) {
            check(hash==j.candidateHash) { "File changed externally. Recovery stopped." }
            TagTestTransaction.replaceLibrary(file,hash,restoreBytes(bytes,r),j.timestamp)
        }
        if(!Host.matches(current.values,before.values) || current.albumId!=before.albumId) {
            check(submitted && names.isNotEmpty())
            jobs.update(j,Host.workerValues(before.values,names),"undo",::log)
        }
        native.refresh(file)
        check(Host.awaitIndex(owner,j,before,before.values,true,::log))
        check(Host.peerHash(owner,before)==r.getString("peers") && TagTestTransaction.hash(file.readBytes())==j.originalHash)
        finish(root,r,"reverted")
    }
}
