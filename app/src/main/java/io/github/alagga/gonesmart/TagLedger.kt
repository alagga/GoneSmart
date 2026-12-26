package io.github.alagga.gonesmart

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/** A write-ahead record is immutable except for its terminal state and verified GMMP capitalization.
 * Transfers and archives have bounded, length-prefixed records with independent checksums. */
internal object TagLedger {
    const val LIMIT = 150000
    fun root(context: android.content.Context) = File(context.noBackupFilesDir,"tag-history-v1")
    fun id(value:String) = value.also { require(TagAuditTransferPolicy.validNonce(it)) }
    fun file(dir:File,key:String) = File(dir,id(key)+".entry")
    fun atomic(target:File,bytes:ByteArray) {
        val dir=checkNotNull(target.parentFile)
        check(dir.isDirectory || dir.mkdirs())
        val tmp=File.createTempFile("record-", ".tmp",dir)
        try {
            TagTestTransaction.writeSynced(tmp,bytes)
            Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            check(target.readBytes().contentEquals(bytes))
        } finally { tmp.delete() }
    }

    private fun canonical(value:Any):String = when(value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
            JSONObject.quote(it)+":"+canonical(value.get(it))
        }
        is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }
    fun encode(record:JSONObject):ByteArray {
        val data=canonical(record).toByteArray()
        require(data.size in 1..LIMIT)
        return TagTestTransaction.hash(data).toByteArray()+data
    }
    fun pendingImage(record:JSONObject)=JSONObject(record.toString()).apply {
        remove("verifiedArtist")
        remove("scanIdentity")
        remove("solvedV2")
        put("state","pending")
    }
    fun region(record:JSONObject,after:Boolean):TagRegion? {
        if(!record.has("regionV1")) return null
        val bounds=record.getJSONArray("regionV1")
        require(bounds.length()==4 && bounds.getLong(3) in listOf(0L,128L))
        return TagRegion(bounds.getLong(if(after) 1 else 0),bounds.getLong(2),bounds.getInt(3))
    }
    fun decode(bytes:ByteArray):JSONObject {
        require(bytes.size in 65..LIMIT+64)
        val data=bytes.copyOfRange(64,bytes.size)
        check(TagTestTransaction.hash(data)==String(bytes,0,64,Charsets.US_ASCII)) { "Damaged backup" }
        val record=JSONObject(data.toString(Charsets.UTF_8))
        require(record.getInt("version")==1)
        if(record.has("scanIdentity")) require(record.getString("state")=="verified" &&
            record.has("regionV1") && record.getString("scanIdentity").matches(Regex("[a-f0-9]{64}")))
        if(record.has("solvedV2")) require(record.getString("state")=="verified" &&
            record.has("regionV1") && record.getString("solvedV2").matches(Regex("[a-f0-9]{64}")))
        val beforeRegion=region(record,false)
        val afterRegion=region(record,true)
        if(record.has("rangeHash") || record.has("ranges")) require(beforeRegion==afterRegion)
        listOf("op","source","batch").forEach { id(record.getString(it)) }
        require(record.getString("state") in setOf("pending","verified","reverted","archived"))
        if(record.getString("state")=="archived")
            require(record.getInt("step")==0 && record.getString("source")==record.getString("op"))
        require(record.getLong("song")>0 && record.getString("filename").length in 1..512)
        val fields=record.namesOf("fields")
        require(fields.isNotEmpty())
        record.namesOf("remaining")
        require(record.getLong("time")>0 && record.getInt("step") in 0..TagApplyPolicy.fields.size)
        val path=record.getString("path")
        require(path.startsWith("/storage/") && File(path).name==record.getString("filename") && path.none(TagApplyPolicy::unsafePathChar))
        for(key in listOf("beforeHash","afterHash","peers")) require(record.getString(key).matches(Regex("[a-f0-9]{64}")))
        for(key in listOf("rawBefore","rawAfter")) require(record.getJSONObject(key).keys().asSequence().toSet()==fields)
        for(key in listOf("before","after")) require(record.getJSONArray(key).length()==TagApplyPolicy.indexedFields.size)
        if(record.has("verifiedArtist")) {
            require(record.getString("state")=="verified" && record.getInt("step")==0 && "Artist" in fields)
            require(TagApplyPolicy.nativeCase(record.getJSONArray("after").getString(1),
                record.getJSONObject("rawAfter").getString("Artist"),record.getString("verifiedArtist")))
        }
        require(record.getJSONArray("stats").length()==TagPlaybackPolicy.columns.size)
        require(java.util.Base64.getDecoder().decode(record.getString("patch")).size in 13..61000)
        return record
    }
    fun JSONObject.namesOf(name:String):Set<String> {
        val array=getJSONArray(name)
        require(array.length()<=TagApplyPolicy.fields.size)
        return (0 until array.length()).map { array.getString(it) }.toSet().also {
            require(it.size==array.length() && TagApplyPolicy.fields.containsAll(it))
        }
    }
    fun read(dir:File,key:String) = decode(file(dir,key).readBytes()).also { check(it.getString("op")==key) }
    fun entries(dir:File):List<File> {
        if(!dir.exists()) return emptyList()
        return checkNotNull(dir.listFiles()).filter { it.extension=="entry" }
    }
    @Synchronized fun save(dir:File,bytes:ByteArray) {
        val r=decode(bytes)
        val key=r.getString("op")
        val target=file(dir,key)
        if(target.exists()) {
            if(target.readBytes().contentEquals(bytes)) return
            val old=read(dir,key)
            check(old.getString("state")=="pending" && r.getString("state")!="pending")
            check(canonical(old)==canonical(pendingImage(r))) { "History conflict" }
        }
        atomic(target,bytes)
    }

    @Synchronized fun export(dir:File,output:OutputStream,step:(Int,Int)->Unit={_,_->}) {
        val entries=entries(dir)
        DataOutputStream(output.buffered()).use { stream ->
            stream.writeUTF("GoneSmart-tags-1")
            stream.writeInt(entries.size)
            for((i,file) in entries.withIndex()) {
                step(i,entries.size)
                val bytes=file.readBytes()
                decode(bytes)
                stream.writeInt(bytes.size)
                stream.write(bytes)
            }
            stream.writeUTF("end")
        }
    }

    // Imported history is never authority to mutate a file. The host independently
    // verifies its own immutable record before undo or interrupted-operation recovery.
    @Synchronized fun importHistory(dir:File,input:InputStream,step:(Int,Int)->Unit={_,_->}):Int {
        check(dir.isDirectory || dir.mkdirs())
        val stage=Files.createTempDirectory(dir.toPath(),"import-").toFile()
        try {
            readArchive(input,step) { key,bytes ->
                val dest=file(dir,key)
                if(!dest.exists()) save(stage,bytes)
                else check(dest.readBytes().contentEquals(bytes)) { "Backup conflicts with newer history" }
            }
            val files=entries(stage)
            // Commit the validated batch without pausing midway through publication.
            step(files.size,files.size)
            files.forEach { save(dir,it.readBytes()) }
            return files.size
        } finally { stage.deleteRecursively() }
    }

    fun readArchive(input:InputStream,step:(Int,Int)->Unit,accept:(String,ByteArray)->Unit) {
        DataInputStream(input.buffered()).use { stream ->
            require(stream.readUTF()=="GoneSmart-tags-1")
            val count=stream.readInt()
            require(count in 0..100000)
            var total=0L
            repeat(count) { i ->
                step(i,count)
                val size=stream.readInt()
                total+=size
                require(size in 65..LIMIT+64 && total<=1024L*1024*1024)
                val bytes=ByteArray(size)
                stream.readFully(bytes)
                val key=decode(bytes).getString("op")
                accept(key,bytes)
            }
            require(stream.readUTF()=="end" && stream.read()==-1)
        }
    }
}
