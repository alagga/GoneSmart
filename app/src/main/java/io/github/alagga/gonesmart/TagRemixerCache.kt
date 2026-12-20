package io.github.alagga.gonesmart

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Disposable companion-private snapshot, keyed by path digest. No write authority.
 * Never cache a read error. An absent TPE4 is a successful read of an empty value. */
internal object TagRemixerCache {
    data class Entry(val identity:String,val text:String,val legacy:Boolean)
    private const val MAX=6*1024*1024
    private const val VERSION=1
    private val hash=Regex("[0-9a-f]{64}")

    fun hit(saved:Entry?,current:String?,hasReceipt:Boolean):Boolean =
        !hasReceipt && saved!=null && current!=null && saved.identity==current

    fun read(file:File):Map<String,Entry> {
        if(file.length() !in 68L..(MAX+64L)) return emptyMap()
        return try {
            val bytes=file.readBytes()
            val body=bytes.copyOfRange(64,bytes.size)
            check(TagTestTransaction.hash(body)==String(bytes,0,64,Charsets.US_ASCII))
            DataInputStream(body.inputStream()).use { input ->
                check(input.readInt()==VERSION)
                val entries=HashMap<String,Entry>()
                while(input.available()>0) {
                    val key=input.readUTF()
                    val value=Entry(input.readUTF(),input.readUTF(),input.readBoolean())
                    require(hash.matches(key) && hash.matches(value.identity) && value.text.length<=4096)
                    check(entries.put(key,value)==null)
                }
                entries
            }
        } catch(_:Exception) { emptyMap() }
    }

    fun save(file:File,values:Map<String,Entry>) {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            for((path,value) in values) {
                if(bytes.size()+14000>MAX) break
                require(hash.matches(path) && hash.matches(value.identity) && value.text.length<=4096)
                out.writeUTF(path)
                out.writeUTF(value.identity)
                out.writeUTF(value.text)
                out.writeBoolean(value.legacy)
            }
        }
        val tmp=File.createTempFile("remix-",".tmp",file.parentFile)
        try {
            val body=bytes.toByteArray()
            tmp.outputStream().use { out ->
                out.write(TagTestTransaction.hash(body).toByteArray())
                out.write(body)
            }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
}
