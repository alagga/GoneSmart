package io.github.alagga.gonesmart

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File

/**
 * Explicit debug-only, two-copy round trip. No production library writes.
 * Native writer and refresh binding verified against GMMP 4.2.1/95618 DEX.
 */
internal object TagWriteTestHost {
    private const val LOG = "GoneSmart"
    private data class Field(val column: String, val frame: String, val method: String, val value: String)
    private val fields = listOf(
        Field("track_name","TIT2","TrackName","GS Test Title"),
        Field("artist","TPE1","Artist","GS Alpha; GS Beta"),
        Field("album","TALB","Album","GS Test Album"),
        Field("albumartist","TPE2","AlbumArtist","GS Album Artist"),
        Field("composer","TCOM","Composer","GS Composer"),
        Field("genre","TCON","Genre","House; Trance"),
        Field("track_year","TDRC","Year","2024")
    )
    private data class Index(val id: Long,val path: String,val values: List<String>,val stats: List<Long>)
    private fun index(owner: Any, file: File): Index {
        val path = file.path.replace("'","''")
        val sql = "SELECT * FROM ("+GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()+") WHERE track_uri='$path'"
        return GmmpReadOnlySql.query(owner,sql) { c ->
            check(c.moveToFirst()) { "Test copy is not indexed" }
            val row=Index(c.getLong(c.getColumnIndexOrThrow("song_id")),file.path,
                fields.map { c.getString(c.getColumnIndexOrThrow(it.column)).orEmpty() },
                listOf("song_rating","playcount","skipcount","track_date_added","track_last_played").map { c.getLong(c.getColumnIndexOrThrow(it)) })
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
        fun candidate(context:Context, original:TagDiagnosticId3.Snapshot):ByteArray {
            check(original.version==4) { "Only verified plain ID3v2.4 is enabled" }
            // Duplicate or unsupported selected frames are ambiguous, not an overwrite authorization.
            for (f in fields) check(original.count(f.frame)<=1 && (original.count(f.frame)==0 || original.text(f.frame)!=null))
            check(original.count("TYER")==0) { "Ambiguous legacy year" }
            check(TagDiagnosticId3.remixer(original)!=null) { "Ambiguous remixer" }
            val tmp=File.createTempFile("gonesmart-stage-",".mp3",context.cacheDir)
            try {
                tmp.writeBytes(original.bytes)
                open(tmp) { t ->
                    for (f in fields) {
                        val arg:Any=if(f.method=="Year") f.value.toInt() else f.value
                        tag.getMethod("set"+f.method,if(arg is Int) Int::class.javaPrimitiveType!! else String::class.java).invoke(t,arg)
                    }
                    check(save.invoke(t)==true) { "Native save failed" }
                }
                val native=TagDiagnosticId3.read(tmp)
                for (f in fields) check(native.text(f.frame)==f.value) { "Native raw verification: "+f.frame }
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
                open(tmp) { t -> for(f in fields) check(tag.getMethod("get"+f.method).invoke(t).toString()==f.value) }
                check(tmp.readBytes().contentEquals(result)) { "Read-back changed file" }
                return result
            } finally { tmp.delete() }
        }
        fun refresh(file:File) { post.invoke(getBus.invoke(null),event.newInstance(file.path,true)) }
    }

    private fun awaitIndex(owner:Any,file:File,before:Index,values:List<String>):Boolean {
        fun norm(v:String)=v.split(';').map(String::trim).sorted().joinToString(";")
        repeat(10) {
            val current=runCatching { index(owner,file) }.getOrNull()
            if(current!=null && current.id==before.id && current.stats==before.stats &&
                current.values.map(::norm)==values.map(::norm)) return true
            Thread.sleep(1000)
        }
        return false
    }

    fun run(context:Context,owner:Any,queue:()->QueueContext?,recoverOnly:Boolean):String {
        val native=binding(context)
        val root=File(context.filesDir,"gonesmart-tag-test-journal")
        fun safe(id:Long,file:File) {
            val q=queue() ?: error("Playback queue unavailable")
            check(q.items.none { it.track.id==id || it.track.path==file.path }) { "Test copy is in playback queue; clear it first" }
        }
        fun log(s:String) { Log.i(LOG,"TagWriteTest | revision="+BuildConfig.GIT_REVISION+" | "+s) }
        // Recovery is never automatic on startup, never overwrites an external edit.
        val pending=TagTestTransaction.pending(root)
        if(recoverOnly) {
            var n=0
            for(j in pending) {
                val before=index(owner,j.target);check(before.id==j.id)
                safe(j.id,j.target)
                j.restore();native.refresh(j.target)
                // Physical recovery proven; the library still requires an independent scan.
                j.complete();n++
            }
            return "Recovered $n test copies (exact original bytes). Rescan GMMP if indexed metadata is stale."
        }
        check(pending.isEmpty()) { "Unfinished test: use Recover test copies first" }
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
            try {
                val before=index(owner,file);safe(before.id,file)
                val original=TagDiagnosticId3.read(file)
                val result=native.candidate(context,original)
                check(!original.bytes.contentEquals(result))
                log("$label | stage=PASS | unrelated frames and audio preserved")
                val j=TagTestTransaction.prepare(root,file,before.id,original.bytes,result)
                journal=j
                safe(before.id,file)
                TagTestTransaction.replace(file,j.originalHash,result)
                log("$label | durable backup and exact atomic write=PASS")
                native.refresh(file)
                val updated=awaitIndex(owner,file,before,fields.map { it.value })
                log("$label | indexed postcondition="+updated)
                safe(before.id,file)
                j.restore()
                native.refresh(file)
                val restored=awaitIndex(owner,file,before,before.values)
                check(file.readBytes().contentEquals(original.bytes))
                log("$label | byte-exact undo=PASS | index restored=$restored")
                j.complete()
                summaries.add("$label: write and undo PASS; index "+if(updated&&restored) "PASS" else "not verified (rescan required)")
            } catch(e:Exception) {
                log("$label | stopped: "+e.javaClass.simpleName)
                val j=journal
                val recovery=if(j==null) "No live write" else runCatching {
                    safe(j.id,file);j.restore();native.refresh(file);j.complete();"Original bytes recovered"
                }.getOrElse { "Backup retained — use Recover test copies; do not overwrite externally" }
                summaries.add("$label: "+(e.message?.takeIf { e is IllegalStateException || e is IllegalArgumentException } ?: e.javaClass.simpleName)+". "+recovery)
                break
            }
        }
        return summaries.joinToString("\n\n")
    }
}
