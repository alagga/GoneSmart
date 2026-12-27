package io.github.alagga.gonesmart

import android.content.Context
import io.github.alagga.gonesmart.TagBatchFailure.Phase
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
    private val native by lazy { Host.binding(context) }
    private val jobs by lazy { TagNativeIndexWorker(context) }
    private val indexed = TagApplyPolicy.indexedFields
    private fun log(message:String) = Unit.also {
        if(message !in setOf("native apply job submitted","native job terminal=SUCCEEDED","indexed fields=ALL PASS","journal=verified"))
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

    private fun indexedGenres(value:String)=TagGenreIndex.resolve(value) { sql ->
        GmmpReadOnlySql.query(owner,sql) { c ->
            val names=mutableListOf<String>()
            while(c.moveToNext()) names.add(c.getString(0))
            names
        }
    }

    private class RecoveryConflict(message:String):IllegalStateException(message)

    private fun target(song:Long):File {
        require(song>0)
        val path=GmmpReadOnlySql.query(owner,"SELECT track_uri FROM tracks WHERE track_placeholder=0 AND song_id=$song") { c ->
            check(c.moveToFirst()) { "Track missing. Rescan first." }
            val value=c.getString(0)
            check(!c.moveToNext())
            value
        }
        val file=TagDiagnosticId3.libraryFile(path) ?: error(when {
            !path.startsWith("/storage/") || path.contains("/Android/",true) -> "Unsupported shared storage path"
            !path.endsWith(".mp3",true) -> "Unsupported file extension"
            path.any(TagApplyPolicy::unsafePathChar) -> "Invalid characters in storage path"
            !File(path).isFile -> "Indexed file missing or inaccessible on storage"
            File(path).length()<4 -> "Empty or truncated MP3 file"
            else -> "Storage path cannot be resolved safely"
        })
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
    }

    private fun verifyAlbum(before:Index, values:List<String>, names:Set<String>) {
        if ("album" !in names) return
        if(values[2].isEmpty() || before.values[2].isEmpty()) {
            check(before.albumId>0 && before.values[2]!=values[2] && values[3]==before.values[3] && ';' !in values[3]) {
                "Album clear requires an unchanged, unambiguous album artist"
            }
            fun quote(s:String)="'"+s.replace("'","''")+"'"
            val source=Host.albumCandidates(quote(before.values[2]),quote(before.values[3]),"a.album_year="+before.albumYear)
            check(GmmpReadOnlySql.query(owner,source) { c ->
                c.moveToFirst() && c.getLong(0)==before.albumId && !c.moveToNext()
            }) { "Ambiguous original album identity" }
            return
        }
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
        fun slow()=previous-start>=1500
        fun summary()="ms total=${previous-start}$parts"
    }


    private fun diagnostic(e:Exception):String {
        val frame=e.stackTrace.firstOrNull { it.className.startsWith("io.github.alagga.gonesmart.") }
        return e.javaClass.simpleName+"@"+frame?.fileName+"#"+frame?.lineNumber
    }

    private class IndexMismatch(message:String):IllegalStateException(message)

    fun run(command:String,raw:String):String {
        var phase=Phase.PREPARING
        return try {
            process(command,raw) { phase=it }
        } catch(e:Exception) {
            val detail=diagnostic(e)
            val reply=TagBatchFailure.reply(command,phase,e,detail)
            log("$command failure=$detail phase=$phase continuing="+(reply!=null))
            reply ?: throw e
        }
    }

    private fun process(command:String,raw:String,phase:(Phase)->Unit):String {
        val clock=Timing()
        val request=JSONObject(raw)
        if(command=="library-inspect") return TagScanCheck.inspect(context,owner,request)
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
        val automatic=command=="library-apply" && request.optBoolean("newImport")
        if(automatic) check(entries.isEmpty()) { "Existing history requires review" }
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
                if(request.has("accept")) {
                    val snapshot=interruptedSnapshot(r,file,before,true)
                    val accept=request.getString("accept")
                    if(accept=="preview") return snapshot.preview
                    check(accept==snapshot.token) { "Tags changed since preview. Check again." }
                    finish(root,r,snapshot.outcome.state)
                    return snapshot.outcome.state
                }
                rollback(root,r,file,request)?.let { return it }
            }
            else publish(TagLedger.encode(r))
            return r.getString("state")
        }
        if(pending.isNotEmpty()) {
            check(command=="library-apply" && !automatic && request.optBoolean("direct") &&
                !request.has("restore") && !request.has("proof") && !request.has("checks") &&
                !request.has("quickPreview") && pending.size==1) { "Check interrupted change in Undo history." }
            check(!TagLedger.file(root,op).exists())
            val edit=TagApplyJson.decode(request.getString("edit"),false).single()
            check(edit.id==song && edit.filename==file.name &&
                edit.digest==TagTestTransaction.hash(file.path.toByteArray())) { "Track changed. Scan again." }
            val r=pending.single()
            checkQueue(song,file)
            val snapshot=interruptedSnapshot(r,file,before,false)
            val done=snapshot.outcome==TagRetryPolicy.Outcome.APPLIED &&
                edit.replacements.keys==r.namesOf("fields") && edit.replacements.all { (field,value) ->
                    val i=indexed.indexOf(field)
                    val indexedValue=if(i<0) value else before.values[i]
                    indexedValue==value && r.getJSONObject("rawAfter").optString(field,"")==value
                }
            check(done || Host.matches(before.values,edit.indexed)) { "Indexed values changed. Scan again." }
            finish(root,r,snapshot.outcome.state)
            log("previous attempt closed="+snapshot.outcome.name+" alreadyCurrent="+done)
            if(done) return "current"
            // The new operation still performs every normal preflight and takes its own
            // backup and peer snapshot. Never replay a previous payload.
        }
        check(!TagLedger.file(root,op).exists()) { "Already processed. Check Undo history." }
        val initialStamp=file.lastModified()
        clock.mark("index")
        val old=Mp3Stream.open(file,keepProbe=command=="library-apply")
        clock.mark("open")
        val batch=TagLedger.id(request.getString("batch"))
        val undo=command=="library-undo"
        val direct=command=="library-apply" && request.optBoolean("direct",false)
        require(undo || direct && !request.has("proof") && !request.has("checks") && !request.has("quickPreview"))
        val portable=if(direct && request.has("restore")) request.getJSONObject("restore") else null
        var regional=portable?.getBoolean("regional") ?: true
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
        var sharedGenre=false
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
            regional=base.has("regionV1")
            check(regional==last.has("regionV1")) { "History verification format changed" }
            if(regional) check(old.sourceRegion==TagLedger.region(last,true)) { "MP3 layout changed since this edit" }
            undoHash=last.getString("afterHash")
            check(base.getString("path")==file.path &&
                Host.matches(before.values,last.values("after").toMutableList().apply {
                    if(last.has("verifiedArtist")) set(1,last.getString("verifiedArtist"))
                })) { "File or indexed tags changed since this edit" }
            val previous=journal(root,last,file)
            Host.verifyStats(previous,baseline(last),before,::log)
            fields=request.namesOf("fields")
            val active=last.namesOf("remaining")
            check(fields.isNotEmpty() && active.containsAll(fields)) { "Selected tags are no longer available for undo" }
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
            val edit=TagApplyJson.decode(request.getString("edit"),portable!=null).single()
            val originals=portable?.let { TagPortableRestore.validate(it,edit) }
            check(edit.id==song && edit.filename==file.name && Host.matches(before.values,edit.indexed)) {
                "Indexed values changed. Rescan before writing."
            }
            clock.mark("decode")
            check(edit.digest==TagTestTransaction.hash(file.path.toByteArray())) { "Track moved since scan" }
            val requested=edit.replacements.keys
            if(automatic) {
                check(portable==null && edit.replacements.all { (field,value) ->
                    if(value.isEmpty()) {
                        val index=indexed.indexOf(field)
                        index>=0 && TagImportPolicy.removable(field,before.values[index])
                    } else if(field=="Genre") TagImportPolicy.safeGenre(before.values[indexed.indexOf(field)],value)
                    else field in TagImportPolicy.fields && value.isNotBlank()
                }) { "Review automatic tag selection" }
                check(old.display("TPE4")==request.getString("remixerBefore")) { "Remixer changed since import" }
            }
            val proposed=indexed.mapIndexed { i,name -> edit.replacements[name] ?: before.values[i] }
            val names=keys(requested)
            try { verifyAlbum(before,proposed,names) }
            catch(e:IllegalStateException) {
                if("album" !in names) throw e
                for(field in requested.intersect(setOf("Album","Album artist")))
                    excluded.put(field,e.message ?: "Album cannot be safely restored")
            }
            if("Year" in requested && !TagApplyPolicy.restorableYear(before.values[6])) {
                excluded.put("Year","Original year cannot be restored safely")
            }
            val blocked=excluded.keys().asSequence().toSet()
            if(automatic) check(blocked.isEmpty()) { "Review excluded fields" }
            check(portable==null || blocked.isEmpty()) { "Cannot safely restore the complete selection" }
            if(blocked.isNotEmpty()) {
                log("excluded="+blocked.joinToString(","))
            }
            fields=TagApplyPolicy.allowedFields(requested,blocked)
            if(fields.isEmpty()) return "skipped:"+blocked.joinToString(" · ") { it+" · "+excluded.getString(it) }
            val replacements=edit.replacements.filterKeys { it in fields }
            values=indexed.mapIndexed { i,name ->
                val requestedValue=replacements[name] ?: return@mapIndexed before.values[i]
                if(name!="Genre") return@mapIndexed requestedValue
                val existing=indexedGenres(requestedValue)
                sharedGenre=existing!=requestedValue
                check(!sharedGenre || portable==null) { "Genre spelling in GMMP changed since backup" }
                if(sharedGenre) log("preserving shared GMMP genre spelling")
                existing
            }
            clock.mark("album")
            rawOriginal=JSONObject()
            for(f in fields) {
                val id=TagUndoPatch.frames.getValue(f)
                val value=old.display(id)
                check(value.length<=4096) { "Tag too large for safe confirmation" }
                if(f=="Remixer" && request.has("remixerBefore")) {
                    check(value==request.getString("remixerBefore")) { "Remixer changed. Reopen All tags." }
                }
                if(automatic && replacements[f]=="") {
                    check(old.canClearAutomatically(id,value) && TagImportPolicy.removable(f,value)) {
                        "Conflicting or ambiguous tags. Review before removing."
                    }
                }
                if(automatic && f!="Remixer") {
                    val current=before.values[indexed.indexOf(f)]
                    check(value==current || (f=="Year" && current=="0" && value.isEmpty()) ||
                        (f=="Artist" && TagApplyPolicy.artistDifference(current,value) in setOf("same","case"))) {
                        "File and index differ. Review first."
                    }
                }
                rawOriginal.put(f,if(value.isEmpty()) JSONObject.NULL else value)
            }
            fun candidate():Mp3Stream {
                val tagValues=originals ?: replacements
                val rawFields=indexed.mapIndexedNotNull { i,name -> tagValues[name]?.takeIf { it.isNotEmpty() }?.let { Host.fields[i].key to it } }.toMap()
                val remix=replacements["Remixer"]?.let { if(it.isEmpty()) emptyList() else it.split(';').map(String::trim) }
                if(rawFields.isEmpty() && remix==null) return old.apply(old.sample(false),frames(fields))
                fun build(compact:Boolean):Mp3Stream {
                    val sample=old.sample(includeAudio=rawFields.isNotEmpty(),reuseProbe=compact)
                    val bytes=synchronized(nativeLock) { native.candidate(context,sample,rawFields,remix) { log("sample audio differs · projecting selected tags only") } }
                    return old.apply(TagDiagnosticId3.parse(bytes),frames(fields))
                }
                if(rawFields.isEmpty()) return build(false)
                // No library mutation here. Fall back to the original decoder clip
                // for native readers that need a longer track sample.
                return try { build(true) } catch(e:Exception) {
                    if(e is InterruptedException || Thread.currentThread().isInterrupted) throw e
                    log("retry native candidate with extended sample")
                    build(false)
                }
            }
            after=candidate()
            if(originals!=null) {
                for((field,value) in originals)
                    check(after.display(TagUndoPatch.frames.getValue(field))==value) { "Original $field cannot be represented safely" }
            }
            if(portable==null && Host.matches(before.values,values) && after.unchangedTags()) {
                val current=Host.index(owner,file)
                check(file.lastModified()==initialStamp && current.id==song && Host.matches(current.values,values))
                if(sharedGenre) return "skipped:MP3 already correct. GMMP uses shared genre spelling."
                return result("current")
            }
            source=op
            step=0
            remaining=fields
            stamp=initialStamp
        }
        val names=keys(fields)
        if("genre" in names) {
            val position=indexed.indexOf("Genre")
            if(undo) check(indexedGenres(values[position])==values[position]) { "Shared genre changed since edit" }
            check(indexedGenres(before.values[position])==before.values[position]) { "Original genre cannot be restored safely" }
        }
        if(names.isNotEmpty()) {
            jobs.preflight(song,Host.workerValues(values,names))
            jobs.preflight(song,Host.workerValues(before.values,names))
        }
        val patch=old.patch(frames(fields))
        clock.mark("prepare")
        val (hash,candidateHash)=if(regional) after.verifiedRegions(frames(fields),patch)
            else after.verifiedHashes(frames(fields),patch)
        // Bind to the live source covered by commit and rollback before any staging.
        if(portable!=null) TagPortableRestore.checkImage(portable,regional,hash)
        if(undo) {
            check(hash==undoHash) { "File changed since this edit" }
            if(remaining.isEmpty()) check(candidateHash==restoredHash) { "Cannot reconstruct original file exactly" }
        }
        clock.mark("sha")
        if(direct && hash==candidateHash && Host.matches(before.values,values)) {
            if(sharedGenre) return "skipped:MP3 already correct. GMMP uses shared genre spelling."
            return result("current")
        }
        val peers=Host.peerHash(owner,before)
        val r=JSONObject().put("version",1).put("op",op).put("batch",batch).put("source",source).put("step",step)
            .put("time",System.currentTimeMillis()).put("state","pending").put("song",song).put("path",file.path)
            .put("filename",file.name).put("fields",JSONArray(fields.toList())).put("remaining",JSONArray(remaining.toList()))
            .put("before",JSONArray(before.values)).put("after",JSONArray(values)).put("stats",JSONArray(before.stats))
            .put("album",before.albumId).put("year",before.albumYear).put("art",before.albumArt).put("peers",peers)
            .put("stamp",initialStamp).put("beforeHash",hash).put("afterHash",candidateHash)
            .put("patch",Base64.getEncoder().encodeToString(patch))
            .put("rawBefore",rawOriginal).put("rawAfter",rawValues(after,fields))
            .put("origin",if(undo) "undo" else {
                val origins=JSONObject(request.getString("origin"))
                JSONObject().apply { fields.forEach { put(it,origins.optString(it)) } }.toString().take(512)
            })
        if(regional) r.put("regionV1",JSONArray(listOf(after.sourceRegion.prefix,after.outputRegion.prefix,
            after.sourceRegion.audioBytes,after.sourceRegion.tail.toLong())))
        val inputRegion=TagLedger.region(r,false)
        val outputRegion=TagLedger.region(r,true)
        phase(Phase.STAGING)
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
        var scanIdentity:String?=null
        var solvedV2:String?=null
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
            val patched=outside && ranges?.commit(file,hash,candidateHash,stamp,region=inputRegion,mark=clock::mark)==true
            if(patched) clock.mark("rangeReadback")
            else if(hash!=candidateHash) after.replace(hash,candidateHash,stamp,regional)
            else check((inputRegion?.hash(file) ?: Mp3Stream.hash(file))==hash) { "File changed before index update" }
            clock.mark(if(patched) "ranges" else if(hash!=candidateHash) "copy" else "indexOnly")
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
                val differing=indexed.indices.filter { actual[it]!=values[it] }.map { indexed[it] }
                throw IndexMismatch("GMMP index verification failed · "+differing.joinToString().ifEmpty { "album identity or statistics" })
            }
            check(Host.peerHash(owner,before)==peers) { "Other album tracks changed" }
            check(file.lastModified()==stamp) { "File timestamp changed" }
            clock.mark("indexCheck")
            val identity=if(regional) TagScanCheck.identity(file) else null
            if(regional && remaining.isNotEmpty())
                solvedV2=runCatching { Mp3Stream.open(file).solvedHash() }.getOrNull()
            check((outputRegion?.hash(file) ?: Mp3Stream.hash(file))==candidateHash) { "File verification failed" }
            if(identity!=null && identity==TagScanCheck.identity(file)) scanIdentity=identity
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
            log("write stopped: "+diagnostic(e))
            if(!started) {
                finish(root,r,"reverted")
                phase(Phase.UNTOUCHED)
                throw e
            }
            try { rollback(root,r,file) } catch(failure:Exception) {
                log("rollback pending "+diagnostic(failure))
                if(failure is RecoveryConflict) throw failure
                error("Verification incomplete. Check Undo history before retrying.")
            }
            // rollback only returns after byte, index, peer and receipt checks.
            if(command!="library-apply" && command!="library-undo") error("Change failed. Original file and index verified after rollback.")
            phase(Phase.RESTORED)
            throw e
        } finally { probe.close() }
        verifiedArtist?.let { r.put("verifiedArtist",it) }
        if(scanIdentity!=null && TagLedger.encode(r).size+128<TagLedger.LIMIT) r.put("scanIdentity",scanIdentity)
        if(solvedV2!=null && TagLedger.encode(r).size+128<TagLedger.LIMIT) r.put("solvedV2",solvedV2)
        finish(root,r,"verified")
        clock.mark("finish")
        if(command!="library-apply" || clock.slow() || song%100L==0L) log("$command "+clock.summary()+" bytes="+file.length()+
            " scope="+(if(regional) "regions-v1" else "legacy")+" tagBytes="+(after.outputRegion.prefix+after.outputRegion.tail))
        return result(if(verifiedArtist!=null || sharedGenre) "verified-case" else "verified")
    }

    private fun rawValues(s:Mp3Stream,fields:Set<String>) = JSONObject().apply {
        fields.forEach { f -> put(f,s.display(TagUndoPatch.frames.getValue(f)).ifEmpty { null } ?: JSONObject.NULL) }
    }
    private fun journal(root:File,r:JSONObject,file:File) = TagTestTransaction.Journal(
        File(root,TagLedger.id(r.getString("op"))),file,r.getLong("song"),
        r.getString("beforeHash"),r.getString("afterHash"),r.getLong("stamp"))
    private fun restoreBytes(now:Mp3Stream,r:JSONObject):Mp3Stream {
        val plan=now.restorePlan(frames(r.namesOf("fields")),Base64.getDecoder().decode(r.getString("patch")))
        val region=TagLedger.region(r,false)
        if(region!=null) check(plan.outputRegion==region)
        check((if(region==null) plan.hash() else plan.regionHash())==r.getString("beforeHash")) {
            "Cannot reconstruct original tags"
        }
        return plan
    }
    private fun finish(root:File,r:JSONObject,state:String) {
        val bytes=TagLedger.encode(r.put("state",state))
        TagLedger.save(root,bytes)
        publish(bytes)
        if(r.has("rangeHash") || r.has("ranges")) File(File(root,TagLedger.id(r.getString("op"))),"ranges.bin").delete()
        log("journal=$state")
    }

    private data class InterruptedSnapshot(val outcome:TagRetryPolicy.Outcome,val token:String,val preview:String)

    private fun interruptedSnapshot(r:JSONObject,file:File,live:Index,explicit:Boolean):InterruptedSnapshot {
        check(r.getInt("step")==0 && r.getString("source")==r.getString("op") &&
            r.getString("path")==file.path && r.getLong("song")==live.id &&
            r.getString("filename")==file.name && r.getString("state")=="pending") {
            "Interrupted undo or changed identity. Use Recover in Undo history."
        }
        val j=journal(TagLedger.root(context).resolve(live.id.toString()),r,file)
        check(j.dir.isDirectory) { "Missing transaction folder. Check Undo history." }
        jobs.waitOutstanding(j,::log)
        val original=baseline(r)
        Host.verifyStats(j,original,live,::log)
        val stamp=file.lastModified()
        val mp3=Mp3Stream.open(file)
        val region=TagLedger.region(r,false)
        val hash=if(region==null) Mp3Stream.hash(file) else mp3.sourceRegion.hash(file)
        val fields=r.namesOf("fields")
        val fileBefore=hash==j.originalHash && (region==null || region==mp3.sourceRegion)
        val fileAfter=hash==j.candidateHash && (region==null || TagLedger.region(r,true)==mp3.sourceRegion)
        val albumSame=live.albumId==original.albumId && live.albumYear==original.albumYear && live.albumArt==original.albumArt
        val peers=Host.peerHash(owner,original)
        val outcome=TagRetryPolicy.decide(fileBefore,albumSame && Host.matches(live.values,original.values),
            fileAfter,albumSame && Host.matches(live.values,r.values("after")),
            peers==r.getString("peers"),fields==setOf("Genre"),explicit)
            ?: error("File or index differs from the saved states. Use Recover in Undo history.")
        if(outcome==TagRetryPolicy.Outcome.APPLIED) {
            check(stamp==j.timestamp) { "File timestamp changed. Check Undo history." }
            restoreBytes(mp3,r) // validate that the recorded undo still reconstructs the original
        }
        val current=Host.index(owner,file)
        Host.verifyStats(j,original,current,::log)
        check(current.copy(stats=live.stats)==live && Host.peerHash(owner,original)==peers &&
            file.lastModified()==stamp && (if(region==null) Mp3Stream.hash(file) else mp3.sourceRegion.hash(file))==hash) {
            "Track or album changed while checking. Retry."
        }
        if(!explicit) return InterruptedSnapshot(outcome,"","")
        val token=TagTestTransaction.hash(JSONArray(listOf(r.getString("op"),hash,stamp,peers,
            JSONArray(live.values),outcome.name)).toString().toByteArray())
        val description=fields.joinToString("\n\n") { field ->
            val old=r.getJSONObject("rawBefore").optString(field,"").ifBlank { "(empty)" }
            val raw=mp3.display(TagUndoPatch.frames.getValue(field)).ifBlank { "(empty)" }
            val index=indexed.indexOf(field)
            val gmmp=if(index<0) "" else "\nGMMP · "+live.values[index].ifBlank { "(empty)" }
            "$field\nOriginal MP3 · $old\nCurrent MP3 · $raw$gmmp"
        }
        val note=when(outcome) {
            TagRetryPolicy.Outcome.ORIGINAL -> "Original state verified."
            TagRetryPolicy.Outcome.APPLIED -> "Previous edit verified. Undo will be available."
            TagRetryPolicy.Outcome.ARCHIVE -> "Other album entries differ. This attempt will be archived without an undo action."
        }
        val preview=JSONObject().put("token",token).put("message",description+"\n\n"+note).toString()
        check(preview.length<=4096) { "Values too long to compare safely. Use Recover." }
        return InterruptedSnapshot(outcome,token,preview)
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
        val original=TagLedger.region(r,false)
        val layout=if(original!=null && original.length!=file.length()) TagLedger.region(r,true) else original
        val hash=layout?.hash(file) ?: Mp3Stream.hash(file)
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
            restoreBytes(Mp3Stream.open(file),r).replace(hash,j.originalHash,j.timestamp,original!=null)
        } else if(hash!=j.originalHash) {
            check((r.has("ranges") || r.has("rangeHash")) && !submitted) { "File changed externally. Recovery stopped." }
            val image=File(j.dir,"ranges.bin")
            val digest=if(r.has("rangeHash")) r.getString("rangeHash") else {
                val bytes=Base64.getDecoder().decode(r.getString("ranges"))
                TagLedger.atomic(image,bytes)
                TagTestTransaction.hash(bytes)
            }
            TagRangeUpdate(image,digest).commit(file,j.originalHash,j.candidateHash,j.timestamp,recover=true,region=original)
        }
        Mp3Stream.open(file)
        if(!Host.matches(current.values,before.values) || current.albumId!=before.albumId) {
            check(submitted && names.isNotEmpty())
            if("genre" in names) {
                val genre=before.values[indexed.indexOf("Genre")]
                check(indexedGenres(genre)==genre) { "Shared genre changed. Undo needs review." }
            }
            jobs.update(j,Host.workerValues(before.values,names),"undo",::log)
        }
        native.refresh(file)
        check(Host.awaitIndex(owner,j,before,before.values,true,::log))
        val fileMatches=(original?.hash(file) ?: Mp3Stream.hash(file))==j.originalHash
        val peersMatch=Host.peerHash(owner,before)==r.getString("peers")
        log("rollback verified index=true file=$fileMatches peers=$peersMatch")
        TagGenreIndex.recoveryProblem(fileMatches,peersMatch)?.let { throw RecoveryConflict(it) }
        finish(root,r,"reverted")
        return null
    }
}
