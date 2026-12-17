package io.github.alagga.gonesmart

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Explicit debug-only, two-copy round trip. No production library writes.
 * Native writer and refresh binding verified against GMMP 4.2.1/95618 DEX.
 */
internal object TagWriteTestHost {
    private const val LOG = "GoneSmart"
    internal data class Field(val column: String, val frame: String, val method: String, val key: String, val value: String, val multi: Boolean = false)
    internal val fields = listOf(
        Field("track_name","TIT2","TrackName","trackname","GS Test Title"),
        Field("artist","TPE1","Artist","artist","GS Alpha; GS Beta",true),
        Field("album","TALB","Album","album","GS Test Album"),
        Field("albumartist","TPE2","AlbumArtist","albumArtist","GS Album Artist",true),
        Field("composer","TCOM","Composer","composer","GS Composer",true),
        Field("genre","TCON","Genre","genre","GS House; GS Trance",true),
        Field("track_year","TDRC","Year","year","2024")
    )
    internal data class Index(val id: Long,val path: String,val values: List<String>,val stats: List<Long>,
        val albumId:Long,val albumYear:Long,val albumArt:String)
    private data class Baseline(val index:Index,val candidate:List<String>,val peers:String,
        val nativeKeys:Set<String> = fields.map { it.key }.toSet())
    private fun valuesJson(values:List<*>)=JSONArray(values)
    private fun writeBaseline(j:TagTestTransaction.Journal,b:Baseline) {
        val i=b.index
        val data=JSONObject().put("id",i.id).put("path",i.path).put("values",valuesJson(i.values))
            .put("stats",valuesJson(i.stats)).put("albumId",i.albumId).put("albumYear",i.albumYear)
            .put("albumArt",i.albumArt).put("candidate",valuesJson(b.candidate)).put("peers",b.peers)
            .put("nativeKeys",valuesJson(b.nativeKeys.toList()))
        TagTestTransaction.writeSynced(File(j.dir,"index-baseline.json"),data.toString().toByteArray(Charsets.UTF_8))
    }
    private fun readBaseline(j:TagTestTransaction.Journal):Baseline {
        val json=JSONObject(File(j.dir,"index-baseline.json").readText())
        fun strings(key:String)=json.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
        val stats=json.getJSONArray("stats").let { a -> List(a.length()) { a.getLong(it) } }
        val i=Index(json.getLong("id"),json.getString("path"),strings("values"),stats,
            json.getLong("albumId"),json.getLong("albumYear"),json.getString("albumArt"))
        val candidate=strings("candidate")
        check(i.id==j.id && i.path==j.target.path && i.values.size==fields.size && candidate.size==fields.size)
        val keys=if(json.has("nativeKeys")) strings("nativeKeys").toSet() else fields.map { it.key }.toSet()
        check(keys.all { key -> fields.any { it.key==key } })
        return Baseline(i,candidate,json.getString("peers"),keys)
    }
    private fun candidateValues():List<String> {
        val token=UUID.randomUUID().toString().take(8)
        return fields.map { f -> if(f.key=="year") f.value else
            f.value.split(';').joinToString("; ") { it.trim()+" "+token } }
    }
    private fun norm(f:Field,v:String)=if(f.multi) v.split(';').map(String::trim).filter(String::isNotEmpty).sorted().joinToString(";") else v
    internal fun matches(a:List<String>,b:List<String>)=fields.indices.all { norm(fields[it],a[it])==norm(fields[it],b[it]) }
    internal fun workerValues(values:List<String>,keys:Set<String> = fields.map { it.key }.toSet())=fields.mapIndexed { i,f ->
        f.key to if(f.multi) values[i].split(';').map(String::trim).filter(String::isNotEmpty).joinToString(";") else values[i]
    }.toMap().filterKeys { it in keys }
    internal fun peerHash(owner:Any,index:Index):String {
        val rows=GmmpReadOnlySql.query(owner,"SELECT * FROM ("+GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+
            ") WHERE album_id="+index.albumId+" AND song_id<>"+index.id+" ORDER BY song_id") { c ->
            val rows=JSONArray()
            while(c.moveToNext()) {
                check(rows.length()<2000) { "Too many shared album peers" }
                val row=JSONArray().put(c.getLong(c.getColumnIndexOrThrow("song_id")))
                fields.forEach { f -> row.put(norm(f,c.getString(c.getColumnIndexOrThrow(f.column)).orEmpty())) }
                row.put(c.getString(c.getColumnIndexOrThrow("album_art")).orEmpty())
                rows.put(row)
            }
            rows.toString()
        }
        return TagTestTransaction.hash(rows.toByteArray(Charsets.UTF_8))
    }
    internal fun preflight(owner:Any,i:Index) {
        check(i.albumId>0 && i.albumArt.isNotBlank() && i.values[2].isNotBlank() &&
            i.values[3].isNotBlank() && !i.values[3].contains(';') && i.values[6].toIntOrNull()!=null) {
            "Album identity/art or indexed year is ambiguous; no test write"
        }
        fun lit(v:String)="'"+v.replace("'","''")+"'"
        val album=lit(i.values[2]);val artist=lit(i.values[3])
        val ids=GmmpReadOnlySql.query(owner,"SELECT DISTINCT album_id FROM ("+
            GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+") WHERE album COLLATE NOCASE=$album AND albumartist COLLATE NOCASE=$artist AND album_year="+i.albumYear) { c ->
            val result=mutableListOf<Long>()
            while(c.moveToNext()) result.add(c.getLong(0))
            result
        }
        check(ids==listOf(i.albumId)) { "Original album lookup is ambiguous; no test write" }
    }
    internal fun index(owner: Any, file: File): Index {
        val path = file.path.replace("'","''")
        val sql = "SELECT * FROM ("+GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+") WHERE track_uri='$path'"
        return GmmpReadOnlySql.query(owner,sql) { c ->
            check(c.moveToFirst()) { "Test copy is not indexed" }
            val row=Index(c.getLong(c.getColumnIndexOrThrow("song_id")),file.path,
                fields.map { c.getString(c.getColumnIndexOrThrow(it.column)).orEmpty() },
                TagPlaybackPolicy.columns.map { c.getLong(c.getColumnIndexOrThrow(it)) },
                c.getLong(c.getColumnIndexOrThrow("album_id")),c.getLong(c.getColumnIndexOrThrow("album_year")),
                c.getString(c.getColumnIndexOrThrow("album_art")).orEmpty())
            check(!c.moveToNext()) { "Ambiguous indexed path" }
            row
        }
    }

    internal fun binding(context: Context): Native {
        @Suppress("DEPRECATION")
        val version=context.packageManager.getPackageInfo("gonemad.gmmp",0)
        check(version.versionName == GmmpCompatibilityPolicy.TESTED_VERSION && version.versionCode==95618) { "Unsupported GMMP version" }
        return Native(context.classLoader)
    }

    internal class Native(private val loader: ClassLoader) {
        private fun type(s:String)=Class.forName(s,false,loader)
        private val tag=type("v32")
        private val factory=type("gonemad.gmmp.audioengine.GmaeTagFactory")
        private val receiver=factory.getConstructor().newInstance()
        private val create=factory.getMethod("createWriteableTag",Int::class.javaPrimitiveType!!,String::class.java,Boolean::class.javaPrimitiveType!!)
        private val extension=type("vq").getMethod("r",String::class.java)
        private val close=tag.getMethod("close")
        private val valid=tag.getMethod("isValid")
        private val save=TagWriteObservation.save(tag) ?: error("Unknown writer")
        private val bus=type("fc1")
        private val event=type("b35").getConstructor(String::class.java,Boolean::class.javaPrimitiveType!!)
        private val getBus=bus.getMethod("b")
        private val post=bus.getMethod("f",Any::class.java)
        init { check(create.returnType==tag && getBus.returnType==bus && post.returnType==Void.TYPE) }
        private fun <T> open(file:File, action:(Any)->T):T =
            ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                val t=create.invoke(receiver,fd.fd,extension.invoke(null,file.path),true) ?: error("No native tag")
                check(tag.isInstance(t))
                try { check(valid.invoke(t)==true); action(t) } finally { close.invoke(t) }
            }
        private fun writeSelected(tmp:File,chosen:List<Field>,values:Map<String,String>) {
            open(tmp) { t ->
                for(f in chosen) {
                    val value=values.getValue(f.key)
                    val arg:Any=if(f.method=="Year") value.toInt() else value
                    tag.getMethod("set"+f.method,if(arg is Int) Int::class.javaPrimitiveType!! else String::class.java).invoke(t,arg)
                }
                check(save.invoke(t)==true) { "Native save failed" }
            }
        }
        fun checkCopy(context:Context,file:File,old:Mp3Stream,hash:String,values:Map<String,String>):String {
            check(BuildConfig.DEBUG)
            val chosen=fields.filter { it.key in values }
            check(chosen.size==values.size && chosen.isNotEmpty())
            val tmp=File.createTempFile("gonesmart-check-",".mp3",context.cacheDir)
            try {
                file.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it,262144) } }
                check(Mp3Stream.hash(tmp)==hash) { "Source changed while copying" }
                writeSelected(tmp,chosen,values)
                val saved=Mp3Stream.hash(tmp)
                val getters=open(tmp) { t ->
                    chosen.filter { tag.getMethod("get"+it.method).invoke(t)?.toString().orEmpty()!=values[it.key] }
                }
                check(saved==Mp3Stream.hash(tmp)) { "Native read-back changed the copy" }
                val result=Mp3Stream.open(tmp)
                val raw=chosen.filter { f ->
                    val expected=values.getValue(f.key).ifEmpty { null }
                    runCatching { result.text(f.frame)==expected }.getOrDefault(false).not()
                }
                val diff=old.compareNative(result,chosen.map { it.frame }.toSet(),hash)
                check(Mp3Stream.hash(file)==hash) { "Source changed during check" }
                fun report(ok:Boolean)=if(ok) "OK" else "FAILED"
                fun mismatch(list:List<Field>)=if(list.isEmpty()) "OK" else list.joinToString { it.frame }
                return "${old.format} → ${result.format} · Original SHA-256 OK"+
                    "\nGetter mismatch: ${mismatch(getters)} · Raw mismatch: ${mismatch(raw)}"+
                    "\nOther frames: ${diff.changed.joinToString(limit=12).ifEmpty { "none" }} · Reordered: ${diff.reordered}"+
                    "\nAudio: ${report(diff.audioSame)} · Other ID3v1 bytes: ${report(diff.legacySafe)}"+
                    "\nExact undo: ${report(diff.undoExact)}"
            } finally { check(tmp.delete() || !tmp.exists()) { "Could not delete the private copy" } }
        }
        fun candidate(context:Context, original:TagDiagnosticId3.Snapshot, values:Map<String,String>, remix:List<String>?):ByteArray {
            check(original.version==4) { "Only verified plain ID3v2.4 is enabled" }
            val chosen=fields.filter { it.key in values }
            check(chosen.size==values.size && (chosen.isNotEmpty() || remix!=null))
            for (f in chosen) check(original.count(f.frame)<=1 && (original.count(f.frame)==0 || original.text(f.frame)!=null))
            if("year" in values) check(original.count("TYER")==0) { "Ambiguous legacy year" }
            if(remix!=null) check(TagDiagnosticId3.remixer(original)!=null) { "Ambiguous remixer" }
            val tmp=File.createTempFile("gonesmart-stage-",".mp3",context.cacheDir)
            try {
                var merged=original
                val ids=chosen.map { it.frame }.toSet()
                if(chosen.isNotEmpty()) {
                    tmp.writeBytes(original.bytes)
                    writeSelected(tmp,chosen,values)
                    val native=TagDiagnosticId3.read(tmp)
                    for(f in chosen) {
                        val value=values.getValue(f.key)
                        check(if(value.isEmpty()) native.count(f.frame)==0 else native.text(f.frame)==value) {
                            "Native raw verification: "+f.frame
                        }
                    }
                    merged=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(original,native,ids))
                }
                check(original.changedFrames(merged).all { it in ids })
                val result=if(remix!=null) TagDiagnosticId3.setRemixer(merged,remix) else merged.bytes
                val parsed=TagDiagnosticId3.parse(result)
                if(remix!=null) check(TagDiagnosticId3.remixer(parsed)==remix && parsed.unchangedTail(merged))
                check(original.changedFrames(parsed).all { it in ids || (remix!=null && it=="TPE4") })
                if(chosen.isNotEmpty()) {
                    tmp.writeBytes(result)
                    open(tmp) { t ->
                        for(f in chosen) {
                            val reopened=tag.getMethod("get"+f.method).invoke(t)?.toString().orEmpty()
                            check(reopened==values.getValue(f.key)) { "Native reopen verification: "+f.frame }
                        }
                    }
                    check(tmp.readBytes().contentEquals(result)) { "Read-back changed file" }
                }
                return result
            } finally { tmp.delete() }
        }
        fun refresh(file:File) { post.invoke(getBus.invoke(null),event.newInstance(file.path,true)) }
    }

    internal fun verifyStats(j:TagTestTransaction.Journal, before:Index, current:Index, log:(String)->Unit) {
        check(current.id==before.id && current.id==j.id && current.path==j.target.path) { "Test copy identity changed" }
        val advanced=TagPlaybackPolicy.observeStats(j.dir,before.stats,current.stats)
        if(advanced.isNotEmpty()) log("playback advanced="+advanced.joinToString(",")+" | retained")
    }

    internal fun awaitIndex(owner:Any,j:TagTestTransaction.Journal,before:Index,values:List<String>,restore:Boolean,log:(String)->Unit):Boolean {
        var last:Index?=null
        repeat(8) {
            val current=runCatching { index(owner,j.target) }.getOrNull()
            last=current
            if(current!=null) verifyStats(j,before,current,log)
            if(current!=null &&
                matches(current.values,values) && (!restore || current.albumId==before.albumId &&
                    current.albumYear==before.albumYear && current.albumArt==before.albumArt)) {
                log("indexed fields=ALL PASS | identity/stats=PASS"+if(restore) " | original album=PASS" else "")
                return true
            }
            Thread.sleep(500)
        }
        val row=last
        log("indexed fields="+fields.mapIndexed { i,f -> f.key to (row!=null && norm(f,row.values[i])==norm(f,values[i])) }.toMap()+
            " | rowFound="+(row!=null)+" | idSame="+(row?.id==before.id)+" | statsUnchanged="+(row?.stats==before.stats)+
            " | originalAlbumSame="+(row?.albumId==before.albumId)+" | originalArtSame="+(row?.albumArt==before.albumArt))
        return false
    }

    fun run(context:Context,owner:Any,queue:()->QueueContext?,command:String,
            edits:List<TagApplyPolicy.Edit> = emptyList(), observation:(String)->Unit = {}, progress:(Int,Int)->Unit = {_,_->}):String {
        check(BuildConfig.DEBUG)
        val native=binding(context)
        val root=File(context.filesDir,"gonesmart-tag-test-journal")
        val jobs=TagNativeIndexWorker(context)
        fun log(s:String) { Log.i(LOG,"TagWriteTest | revision="+BuildConfig.GIT_REVISION+" | "+s) }
        fun probe(label:String,id:Long,file:File)=TagPlaybackProbe(context,owner,queue,id,file.path) { log("$label | $it") }
        // A persistent native WorkManager job must be terminal before undo can
        // run. Baseline is saved before the live file or GMMP index changes.
        fun restore(j:TagTestTransaction.Journal,b:Baseline,watch:TagPlaybackProbe) {
            jobs.waitOutstanding(j,::log)
            val before=b.index
            watch.sample("before-undo")
            val current=index(owner,j.target)
            verifyStats(j,before,current,::log)
            check(fields.indices.all { i ->
                val f=fields[i]
                val now=norm(f,current.values[i])
                now==norm(f,before.values[i]) || now==norm(f,b.candidate[i])
            }) { "Index conflict: external metadata edit" }
            j.restore()
            if(!matches(current.values,before.values) || current.albumId!=before.albumId) {
                check(b.nativeKeys.isNotEmpty()) { "Unexpected index modification; no metadata overwritten" }
                verifyStats(j,before,index(owner,j.target),::log)
                jobs.update(j,workerValues(before.values,b.nativeKeys),"undo",::log)
            }
            native.refresh(j.target)
            check(awaitIndex(owner,j,before,before.values,true,::log)) { "Original index not verified; retained recovery journal" }
            // Native editor normally cleans unreferenced album/artist/genre
            // relations after the edit. Defer until original album is in use again.
            if(TagTestTransaction.pending(root).none { it.dir!=j.dir } &&
                (j.dir.listFiles().orEmpty().any { it.name.startsWith("job-") } ||
                    root.listFiles().orEmpty().any { File(it,"cleanup-deferred").exists() })) {
                jobs.cleanup(::log)
                check(awaitIndex(owner,j,before,before.values,true,::log)) { "Index changed after native cleanup" }
                root.listFiles().orEmpty().forEach { File(it,"cleanup-deferred").delete() }
            } else if(j.dir.listFiles().orEmpty().any { it.name.startsWith("job-") }) {
                TagTestTransaction.writeSynced(File(j.dir,"cleanup-deferred"),byteArrayOf(1))
            }
            check(peerHash(owner,before)==b.peers) { "Shared album peers changed; retained recovery journal" }
            check(TagTestTransaction.hash(j.target.readBytes())==j.originalHash)
            watch.sample("after-undo")
            j.complete()
            log("byte-exact undo=PASS | index, album identity, shared peers restored=PASS")
        }
        if(command=="test-history") {
            val history=root.listFiles().orEmpty().filter { it.isDirectory && File(it,"manifest").isFile }
                .sortedByDescending { File(it,"manifest").lastModified() }.take(8)
            val lines=history.map { dir ->
                val name=File(File(dir,"manifest").readLines().first()).name.take(180)
                val state=when {
                    File(dir,"restored").exists() -> "Restored"
                    File(dir,"applied").exists() -> "Applied · can undo"
                    else -> "Recovery required"
                }
                "$state — $name"
            }
            return lines.joinToString("\n").ifBlank { "No recorded test changes." }
        }
        val pending=TagTestTransaction.pending(root)
        if(command=="recover-test" || command=="undo-test") {
            val undo=command=="undo-test"
            val batch=pending.filter { it.applied()==undo }
            var n=0
            val observations=mutableListOf<String>()
            for(j in batch) {
                progress(n,batch.size.coerceAtLeast(1))
                val label="Copy "+(n+1)
                probe(label,j.id,j.target).use { watch ->
                    if(File(j.dir,"index-baseline.json").isFile) restore(j,readBaseline(j),watch)
                    else {
                        check(!undo && j.dir.listFiles().orEmpty().none { it.name.startsWith("job-") })
                        val before=index(owner,j.target);check(before.id==j.id)
                        watch.sample("before-recovery")
                        j.restore();native.refresh(j.target);j.complete()
                        watch.sample("after-recovery")
                    }
                    val result=watch.summary()
                    log("$label | $result")
                    observation("$label · restored · $result")
                    observations.add("$label · $result")
                }
                n++
                progress(n,batch.size.coerceAtLeast(1))
            }
            val result=if(undo) "Undid $n applied test copies." else "Recovered $n unfinished test copies."
            return (listOf(result)+observations).joinToString("\n")
        }
        check(pending.isEmpty()) { if(pending.any { it.applied() }) "Undo the previous test batch first" else "Unfinished test: use Recover test copies first" }
        val apply=command=="apply-test"
        check(apply || command=="roundtrip-test")
        jobs.requirePresenter()
        log("automatic native track request factory ready")
        val candidates=if(apply) {
            TagApplyPolicy.checked(edits).map { e ->
                val path=GmmpReadOnlySql.query(owner,"SELECT track_uri FROM tracks WHERE track_placeholder=0 AND song_id="+e.id) { c ->
                    check(c.moveToFirst());val value=c.getString(0);check(!c.moveToNext());value
                }
                val file=TagDiagnosticId3.eligible(path) ?: error("Only disposable indexed MP3s in Tests are writable")
                check(file.name==e.filename) { "Test file identity changed; rescan first" }
                val before=index(owner,file)
                preflight(owner,before)
                check(matches(before.values,e.indexed) && TagApplyPolicy.proof(file.path,file.readBytes())==e.digest) { "Test file or metadata changed; rescan first" }
                file
            }.also { copies ->
                check(copies.map { index(owner,it).albumId }.distinct().size==copies.size) { "Test one copy at a time when both share an album" }
            }
        } else GmmpReadOnlySql.query(owner,"SELECT track_uri FROM tracks WHERE track_placeholder=0 AND track_uri LIKE '%/Tests/%.mp3' ORDER BY track_uri") { c ->
            val list=mutableListOf<File>()
            while(c.moveToNext()) {
                val file=TagDiagnosticId3.eligible(c.getString(0)) ?: continue
                list.add(file);check(list.size<=2) { "More than two test copies; keep only the two disposable MP3s in Tests" }
            }
            list
        }
        check(candidates.isNotEmpty()) { "No indexed MP3 copies in Tests" }
        val summaries=mutableListOf<String>()
        for((i,file) in candidates.withIndex()) {
            progress(i,candidates.size)
            val label="Copy "+(i+1)
            var journal:TagTestTransaction.Journal?=null
            var baseline:Baseline?=null
            var observer:TagPlaybackProbe?=null
            try {
                val before=index(owner,file);preflight(owner,before)
                val original=TagDiagnosticId3.read(file)
                val edit=if(apply) edits[i] else null
                if(edit!=null) check(before.id==edit.id && matches(before.values,edit.indexed) &&
                    TagApplyPolicy.proof(file.path,original.bytes)==edit.digest) { "Test file or metadata changed; rescan first" }
                val values=if(edit==null) candidateValues() else fields.mapIndexed { n,f ->
                    edit.replacements[TagApplyPolicy.indexedFields[n]] ?: before.values[n]
                }
                val rawKeys=if(edit==null) fields.map { it.key }.toSet() else fields.mapIndexedNotNull { n,f ->
                    f.key.takeIf { TagApplyPolicy.indexedFields[n] in edit.replacements }
                }.toSet()
                val nativeKeys=if(rawKeys.any { it=="album" || it=="albumArtist" }) rawKeys+setOf("album","albumArtist") else rawKeys
                if(apply && rawKeys.any { it=="album" || it=="albumArtist" }) {
                    val peers=GmmpReadOnlySql.query(owner,"SELECT COUNT(*) FROM tracks WHERE track_placeholder=0 AND album_id="+before.albumId+" AND song_id<>"+before.id) { c ->
                        check(c.moveToFirst());c.getLong(0)
                    }
                    check(peers>0) { "Album changes need another indexed track in the original album to preserve undo identity" }
                    val album="'"+values[2].replace("'","''")+"'"
                    val artist="'"+values[3].replace("'","''")+"'"
                    val existing=GmmpReadOnlySql.query(owner,"SELECT DISTINCT album_id FROM ("+
                        GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+") WHERE album COLLATE NOCASE=$album AND albumartist COLLATE NOCASE=$artist AND album_id<>"+before.albumId) { c -> c.moveToFirst() }
                    check(!existing) { "Use a new test album or album artist; merging existing albums is not yet enabled" }
                }
                val remix=if(edit==null) listOf("GS Rémi","GS 第二") else edit.replacements["Remixer"]?.let {
                    if(it.isEmpty()) emptyList() else it.split(';').map(String::trim)
                }
                if(nativeKeys.isNotEmpty()) {
                    jobs.preflight(before.id,workerValues(values,nativeKeys))
                    jobs.preflight(before.id,workerValues(before.values,nativeKeys))
                }
                val b=Baseline(before,values,peerHash(owner,before),nativeKeys)
                val result=native.candidate(context,original,fields.mapIndexed { n,f -> f.key to values[n] }
                    .toMap().filterKeys { it in rawKeys },remix)
                check(!original.bytes.contentEquals(result))
                log("$label | stage=PASS | unrelated frames and audio preserved")
                val watch=probe(label,before.id,file)
                observer=watch
                watch.sample("before-write",beforeWrite=true)
                val j=TagTestTransaction.prepare(root,file,before.id,original.bytes,result)
                journal=j;baseline=b
                writeBaseline(j,b)
                val latest=index(owner,file)
                verifyStats(j,before,latest,::log)
                check(latest.copy(stats=before.stats)==before && peerHash(owner,before)==b.peers) { "Index changed before commit" }
                TagTestTransaction.replace(file,j.originalHash,result)
                log("$label | durable backup and exact atomic write=PASS")
                watch.sample("file-replaced")
                if(nativeKeys.isNotEmpty()) {
                    verifyStats(j,before,index(owner,file),::log)
                    jobs.update(j,workerValues(values,nativeKeys),"apply",::log)
                }
                native.refresh(file)
                val updated=awaitIndex(owner,j,before,values,false,::log)
                watch.sample("after-write")
                log("$label | indexed postcondition="+updated+" | shared peers unchanged="+(peerHash(owner,before)==b.peers))
                check(peerHash(owner,before)==b.peers) { "Shared album peers changed" }
                check(updated) { "Index postcondition failed" }
                if(apply) {
                    // Retain original album/artist relations until explicit undo.
                    // No global orphan cleanup while an applied backup is active.
                    j.markApplied()
                    log("$label | applied=PASS | durable undo available")
                } else {
                    restore(j,b,watch)
                }
                val resultText=if(apply) "Applied and verified. Undo available." else "File, index and exact undo verified."
                val observed=watch.summary()
                log("$label | $observed")
                observation("$label · $resultText $observed")
                summaries.add("$label · $resultText\n$observed")
                progress(i+1,candidates.size)
            } catch(e:Exception) {
                log("$label | stopped: "+e.javaClass.simpleName)
                val j=journal
                val b=baseline
                val recovery=if(j==null || b==null) "No live write" else runCatching {
                    if(!File(j.dir,"index-baseline.json").isFile) {
                        check(TagTestTransaction.hash(file.readBytes())==j.originalHash)
                        j.complete()
                    } else restore(j,b,checkNotNull(observer))
                    "Original bytes and index recovered"
                }.getOrElse { "Backup retained — use Recover test copies after native job finishes; do not overwrite externally" }
                observation("$label · stopped · $recovery")
                summaries.add("$label: "+(e.message?.takeIf { e is IllegalStateException || e is IllegalArgumentException } ?: e.javaClass.simpleName)+". "+recovery)
                break
            } finally {
                observer?.close()
            }
        }
        return summaries.joinToString("\n\n")
    }
}
