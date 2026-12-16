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
    private data class Field(val column: String, val frame: String, val method: String, val key: String, val value: String, val multi: Boolean = false)
    private val fields = listOf(
        Field("track_name","TIT2","TrackName","trackname","GS Test Title"),
        Field("artist","TPE1","Artist","artist","GS Alpha; GS Beta",true),
        Field("album","TALB","Album","album","GS Test Album"),
        Field("albumartist","TPE2","AlbumArtist","albumArtist","GS Album Artist",true),
        Field("composer","TCOM","Composer","composer","GS Composer",true),
        Field("genre","TCON","Genre","genre","GS House; GS Trance",true),
        Field("track_year","TDRC","Year","year","2024")
    )
    private data class Index(val id: Long,val path: String,val values: List<String>,val stats: List<Long>,
        val albumId:Long,val albumYear:Long,val albumArt:String)
    private data class Baseline(val index:Index,val candidate:List<String>,val peers:String)
    private fun valuesJson(values:List<*>)=JSONArray(values)
    private fun writeBaseline(j:TagTestTransaction.Journal,b:Baseline) {
        val i=b.index
        val data=JSONObject().put("id",i.id).put("path",i.path).put("values",valuesJson(i.values))
            .put("stats",valuesJson(i.stats)).put("albumId",i.albumId).put("albumYear",i.albumYear)
            .put("albumArt",i.albumArt).put("candidate",valuesJson(b.candidate)).put("peers",b.peers)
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
        return Baseline(i,candidate,json.getString("peers"))
    }
    private fun candidateValues():List<String> {
        val token=UUID.randomUUID().toString().take(8)
        return fields.map { f -> if(f.key=="year") f.value else
            f.value.split(';').joinToString("; ") { it.trim()+" "+token } }
    }
    private fun norm(f:Field,v:String)=if(f.multi) v.split(';').map(String::trim).filter(String::isNotEmpty).sorted().joinToString(";") else v
    private fun matches(a:List<String>,b:List<String>)=fields.indices.all { norm(fields[it],a[it])==norm(fields[it],b[it]) }
    private fun workerValues(values:List<String>)=fields.mapIndexed { i,f ->
        f.key to if(f.multi) values[i].split(';').map(String::trim).filter(String::isNotEmpty).joinToString(";") else values[i]
    }.toMap()
    private fun peerHash(owner:Any,index:Index):String {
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
    private fun preflight(owner:Any,i:Index) {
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
    private fun index(owner: Any, file: File): Index {
        val path = file.path.replace("'","''")
        val sql = "SELECT * FROM ("+GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+") WHERE track_uri='$path'"
        return GmmpReadOnlySql.query(owner,sql) { c ->
            check(c.moveToFirst()) { "Test copy is not indexed" }
            val row=Index(c.getLong(c.getColumnIndexOrThrow("song_id")),file.path,
                fields.map { c.getString(c.getColumnIndexOrThrow(it.column)).orEmpty() },
                listOf("song_rating","playcount","skipcount","track_date_added","track_last_played","track_no","disc_no","track_duration").map { c.getLong(c.getColumnIndexOrThrow(it)) },
                c.getLong(c.getColumnIndexOrThrow("album_id")),c.getLong(c.getColumnIndexOrThrow("album_year")),
                c.getString(c.getColumnIndexOrThrow("album_art")).orEmpty())
            check(!c.moveToNext()) { "Ambiguous indexed path" }
            row
        }
    }

    private fun binding(context: Context): Native {
        check(BuildConfig.DEBUG)
        @Suppress("DEPRECATION")
        val version=context.packageManager.getPackageInfo("gonemad.gmmp",0)
        check(version.versionName == GmmpCompatibilityPolicy.TESTED_VERSION && version.versionCode==95618) { "Unsupported GMMP version" }
        return Native(context.classLoader)
    }

    private class Native(private val loader: ClassLoader) {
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
        fun candidate(context:Context, original:TagDiagnosticId3.Snapshot, values:List<String>):ByteArray {
            check(original.version==4) { "Only verified plain ID3v2.4 is enabled" }
            // Duplicate or unsupported selected frames are ambiguous, not an overwrite authorization.
            for (f in fields) check(original.count(f.frame)<=1 && (original.count(f.frame)==0 || original.text(f.frame)!=null))
            check(original.count("TYER")==0) { "Ambiguous legacy year" }
            check(TagDiagnosticId3.remixer(original)!=null) { "Ambiguous remixer" }
            val tmp=File.createTempFile("gonesmart-stage-",".mp3",context.cacheDir)
            try {
                tmp.writeBytes(original.bytes)
                open(tmp) { t ->
                    for ((i,f) in fields.withIndex()) {
                        val arg:Any=if(f.method=="Year") values[i].toInt() else values[i]
                        tag.getMethod("set"+f.method,if(arg is Int) Int::class.javaPrimitiveType!! else String::class.java).invoke(t,arg)
                    }
                    check(save.invoke(t)==true) { "Native save failed" }
                }
                val native=TagDiagnosticId3.read(tmp)
                for ((i,f) in fields.withIndex()) check(native.text(f.frame)==values[i]) { "Native raw verification: "+f.frame }
                // Restore every unrelated frame from original, even if the native writer
                // rearranged or duplicated TSOP. Preserve artwork, POPM, lyrics, etc.
                val ids=fields.map { it.frame }.toSet()
                val merged=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(original,native,ids))
                check(original.changedFrames(merged).all { it in ids })
                val remix=listOf("GS Rémi","GS 第二")
                val result=TagDiagnosticId3.setRemixer(merged,remix)
                val parsed=TagDiagnosticId3.parse(result)
                check(TagDiagnosticId3.remixer(parsed)==remix && parsed.unchangedTail(merged))
                check(original.changedFrames(parsed).all { it in ids+"TPE4" })
                tmp.writeBytes(result)
                open(tmp) { t -> for((i,f) in fields.withIndex()) check(tag.getMethod("get"+f.method).invoke(t).toString()==values[i]) }
                check(tmp.readBytes().contentEquals(result)) { "Read-back changed file" }
                return result
            } finally { tmp.delete() }
        }
        fun refresh(file:File) { post.invoke(getBus.invoke(null),event.newInstance(file.path,true)) }
    }

    private fun awaitIndex(owner:Any,file:File,before:Index,values:List<String>,restore:Boolean,log:(String)->Unit):Boolean {
        var last:Index?=null
        repeat(8) {
            val current=runCatching { index(owner,file) }.getOrNull()
            last=current
            if(current!=null && current.id==before.id && current.stats==before.stats &&
                matches(current.values,values) && (!restore || current.albumId==before.albumId &&
                    current.albumYear==before.albumYear && current.albumArt==before.albumArt)) {
                log("indexed fields=ALL PASS | identity/stats=PASS"+if(restore) " | original album=PASS" else "")
                return true
            }
            Thread.sleep(500)
        }
        val row=last
        log("indexed fields="+fields.mapIndexed { i,f -> f.key to (row!=null && norm(f,row.values[i])==norm(f,values[i])) }.toMap()+
            " | rowFound="+(row!=null)+" | idSame="+(row?.id==before.id)+" | statsSame="+(row?.stats==before.stats)+
            " | originalAlbumSame="+(row?.albumId==before.albumId)+" | originalArtSame="+(row?.albumArt==before.albumArt))
        return false
    }

    fun run(context:Context,owner:Any,queue:()->QueueContext?,recoverOnly:Boolean):String {
        val native=binding(context)
        val root=File(context.filesDir,"gonesmart-tag-test-journal")
        val jobs=TagNativeIndexWorker(context)
        fun safe(id:Long,file:File) {
            val q=queue() ?: error("Playback queue unavailable")
            check(q.items.none { it.track.id==id || it.track.path==file.path }) { "Test copy is in playback queue; clear it first" }
        }
        fun log(s:String) { Log.i(LOG,"TagWriteTest | revision="+BuildConfig.GIT_REVISION+" | "+s) }
        // A persistent native WorkManager job must be terminal before undo can
        // run. Baseline is saved before the live file or GMMP index changes.
        fun restore(j:TagTestTransaction.Journal,b:Baseline) {
            jobs.waitOutstanding(j,::log)
            val before=b.index
            val current=index(owner,j.target)
            check(current.id==before.id && current.stats==before.stats) { "Index identity or statistics changed externally" }
            safe(j.id,j.target)
            check(fields.indices.all { i ->
                val f=fields[i]
                val now=norm(f,current.values[i])
                now==norm(f,before.values[i]) || now==norm(f,b.candidate[i])
            }) { "Index conflict: external metadata edit" }
            j.restore()
            if(!matches(current.values,before.values) || current.albumId!=before.albumId) {
                jobs.update(j,workerValues(before.values),"undo",::log)
            }
            native.refresh(j.target)
            check(awaitIndex(owner,j.target,before,before.values,true,::log)) { "Original index not verified; retained recovery journal" }
            // Native editor normally cleans unreferenced album/artist/genre
            // relations after the edit. Defer until original album is in use again.
            if(j.dir.listFiles().orEmpty().any { it.name.startsWith("job-") }) {
                jobs.cleanup(::log)
                check(awaitIndex(owner,j.target,before,before.values,true,::log)) { "Index changed after native cleanup" }
            }
            check(peerHash(owner,before)==b.peers) { "Shared album peers changed; retained recovery journal" }
            check(TagTestTransaction.hash(j.target.readBytes())==j.originalHash)
            j.complete()
            log("byte-exact undo=PASS | index, album identity, shared peers restored=PASS")
        }
        val pending=TagTestTransaction.pending(root)
        if(recoverOnly) {
            var n=0
            for(j in pending) {
                if(File(j.dir,"index-baseline.json").isFile) restore(j,readBaseline(j))
                else {
                    // Older test revision did not invoke a persistent DB worker.
                    check(j.dir.listFiles().orEmpty().none { it.name.startsWith("job-") })
                    val before=index(owner,j.target);check(before.id==j.id)
                    safe(j.id,j.target);j.restore();native.refresh(j.target);j.complete()
                }
                n++
            }
            return "Recovered $n test copies. Older test journals may require a GMMP rescan."
        }
        check(pending.isEmpty()) { "Unfinished test: use Recover test copies first" }
        jobs.requirePresenter()
        val candidates=GmmpReadOnlySql.query(owner,"SELECT track_uri FROM tracks WHERE track_placeholder=0 AND track_uri LIKE '%/Tests/%.mp3' ORDER BY track_uri") { c ->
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
            val label="Copy "+(i+1)
            var journal:TagTestTransaction.Journal?=null
            var baseline:Baseline?=null
            try {
                val before=index(owner,file);safe(before.id,file);preflight(owner,before)
                val values=candidateValues()
                jobs.preflight(before.id,workerValues(values))
                jobs.preflight(before.id,workerValues(before.values))
                val b=Baseline(before,values,peerHash(owner,before))
                val original=TagDiagnosticId3.read(file)
                val result=native.candidate(context,original,values)
                check(!original.bytes.contentEquals(result))
                log("$label | stage=PASS | unrelated frames and audio preserved")
                val j=TagTestTransaction.prepare(root,file,before.id,original.bytes,result)
                journal=j;baseline=b
                writeBaseline(j,b)
                safe(before.id,file)
                check(index(owner,file)==before && peerHash(owner,before)==b.peers) { "Index changed before commit" }
                TagTestTransaction.replace(file,j.originalHash,result)
                log("$label | durable backup and exact atomic write=PASS")
                jobs.update(j,workerValues(values),"apply",::log)
                native.refresh(file)
                val updated=awaitIndex(owner,file,before,values,false,::log)
                log("$label | indexed postcondition="+updated+" | shared peers unchanged="+(peerHash(owner,before)==b.peers))
                check(peerHash(owner,before)==b.peers) { "Shared album peers changed" }
                restore(j,b)
                summaries.add("$label: file write and exact undo PASS; index "+if(updated) "PASS" else "not verified")
            } catch(e:Exception) {
                log("$label | stopped: "+e.javaClass.simpleName)
                val j=journal
                val b=baseline
                val recovery=if(j==null || b==null) "No live write" else runCatching {
                    if(!File(j.dir,"index-baseline.json").isFile) {
                        check(TagTestTransaction.hash(file.readBytes())==j.originalHash)
                        j.complete()
                    } else restore(j,b)
                    "Original bytes and index recovered"
                }.getOrElse { "Backup retained — use Recover test copies after native job finishes; do not overwrite externally" }
                summaries.add("$label: "+(e.message?.takeIf { e is IllegalStateException || e is IllegalArgumentException } ?: e.javaClass.simpleName)+". "+recovery)
                break
            }
        }
        return summaries.joinToString("\n\n")
    }
}
