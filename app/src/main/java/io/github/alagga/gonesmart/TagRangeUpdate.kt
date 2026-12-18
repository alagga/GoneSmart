package io.github.alagga.gonesmart

import java.io.*
import java.security.MessageDigest

/** Only same-layout tag changes qualify. The private journal contains both
 * images of each modified interval before any byte on the volume is changed. */
internal class TagRangeUpdate private constructor(private val length:Long,private val ranges:List<Span>) {
    private data class Span(val offset:Long,val before:ByteArray,val after:ByteArray)
    companion object {
        const val LIMIT=2097152
        fun create(size:Long,old:ByteArray,new:ByteArray,tail:ByteArray,end:ByteArray):TagRangeUpdate? {
            if(old.size!=new.size || tail.size!=end.size || old.size+tail.size>=size) return null
            val spans=mutableListOf<Span>()
            fun diff(base:Long,a:ByteArray,b:ByteArray) {
                val start=a.indices.firstOrNull { a[it]!=b[it] } ?: return
                val stop=a.indices.last { a[it]!=b[it] }+1
                if(stop-start>LIMIT) return
                spans.add(Span(base+start,a.copyOfRange(start,stop),b.copyOfRange(start,stop)))
            }
            diff(0,old,new)
            if(spans.isEmpty() && !old.contentEquals(new)) return null
            diff(size-tail.size,tail,end)
            if(!tail.contentEquals(end) && spans.lastOrNull()?.offset?.let { it>=size-tail.size }!=true) return null
            if(spans.isEmpty() || spans.sumOf { it.before.size }>LIMIT) return null
            return TagRangeUpdate(size,spans)
        }
        fun decode(bytes:ByteArray):TagRangeUpdate=DataInputStream(bytes.inputStream()).use { input ->
            require(bytes.size<=2*LIMIT+64 && input.readInt()==1)
            val size=input.readLong()
            var last=0L
            val items=List(input.readInt().also { require(it in 1..2) }) {
                val offset=input.readLong()
                val n=input.readInt()
                require(n in 1..LIMIT && offset>=last && offset<=size-n)
                last=offset+n
                Span(offset,ByteArray(n).also { input.readFully(it) },ByteArray(n).also { input.readFully(it) })
            }
            require(input.available()==0)
            TagRangeUpdate(size,items)
        }
    }

    fun encode():ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1);out.writeLong(length);out.writeInt(ranges.size)
            for(r in ranges) {
                out.writeLong(r.offset);out.writeInt(r.before.size);out.write(r.before);out.write(r.after)
            }
        }
        return bytes.toByteArray()
    }

    // Before the first write, prove that the *same open descriptor* contains
    // either the expected preimage or an interrupted write of these exact bytes.
    // Reconstruct both complete SHA-256 digests, including untouched audio.
    private fun validate(f:RandomAccessFile,original:String,candidate:String,recover:Boolean) {
        check(f.length()==length)
        val a=MessageDigest.getInstance("SHA-256")
        val b=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(maxOf(262144,ranges.maxOf { it.before.size }))
        f.seek(0)
        fun until(limit:Long) {
            var left=limit-f.filePointer
            while(left>0) {
                val n=minOf(buffer.size.toLong(),left).toInt()
                f.readFully(buffer,0,n)
                a.update(buffer,0,n);b.update(buffer,0,n)
                left-=n
            }
        }
        for(r in ranges) {
            until(r.offset)
            f.readFully(buffer,0,r.before.size)
            check(r.before.indices.all { buffer[it]==r.before[it] || recover && buffer[it]==r.after[it] }) {
                "External tag conflict"
            }
            a.update(r.before);b.update(r.after)
        }
        until(length)
        fun hex(md:MessageDigest)=md.digest().joinToString("") { "%02x".format(it) }
        check(f.length()==length && hex(a)==original && hex(b)==candidate) { "File changed before tag update" }
    }

    fun commit(file:File,original:String,candidate:String,stamp:Long,recover:Boolean=false):Boolean {
        check(file.isFile)
        RandomAccessFile(file,"rw").use { f ->
            val lock=try { f.channel.tryLock() } catch(_:IOException) { null }
            if(lock==null) {
                check(!recover) { "Cannot lock interrupted file" }
                return false
            }
            try {
                validate(f,original,candidate,recover)
                for(r in ranges) {
                    f.seek(r.offset)
                    f.write(if(recover) r.before else r.after)
                }
                check(f.length()==length && file.setLastModified(stamp))
                f.fd.sync()
                check(Mp3Stream.hash(file)==if(recover) original else candidate) { "Tag verification failed" }
                Mp3Stream.open(file)
                return true
            } finally { lock.release() }
        }
    }
}
