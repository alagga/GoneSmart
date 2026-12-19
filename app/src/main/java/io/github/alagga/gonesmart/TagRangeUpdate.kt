package io.github.alagga.gonesmart

import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Private recovery journal. Only intervals that differ are recorded. Neither
 * the complete ID3 prefix nor a list of intervals needs to fit in memory. */
internal class TagRangeUpdate(private val image:File,val hash:String) {
    companion object {
        private const val BLOCK=65536
        private fun hex(md:MessageDigest)=md.digest().joinToString("") { "%02x".format(it) }

        fun stage(target:File,source:File,prefixSize:Long,tailOffset:Long,tail:ByteArray,
                  render:(OutputStream)->Unit):TagRangeUpdate? {
            val tmp=File.createTempFile("ranges-", ".tmp",checkNotNull(target.parentFile))
            try {
                val digest=MessageDigest.getInstance("SHA-256")
                var changed=false
                RandomAccessFile(source,"r").use { raw ->
                    val size=raw.length()
                    require(prefixSize in 0 until tailOffset && size==tailOffset+tail.size)
                    FileOutputStream(tmp).use { stream ->
                        val out=DataOutputStream(BufferedOutputStream(DigestOutputStream(stream,digest),BLOCK))
                        out.writeInt(2)
                        out.writeLong(size)
                        val before=ByteArray(BLOCK)
                        fun compare(bytes:ByteArray,offset:Int,n:Int) {
                            val pos=raw.filePointer
                            raw.readFully(before,0,n)
                            var first=0
                            while(first<n && before[first]==bytes[offset+first]) first++
                            if(first==n) return
                            var end=n
                            while(end>first && before[end-1]==bytes[offset+end-1]) end--
                            out.writeLong(pos+first)
                            out.writeInt(end-first)
                            out.write(before,first,end-first)
                            out.write(bytes,offset+first,end-first)
                            changed=true
                        }
                        val sink=object:OutputStream() {
                            override fun write(b:Int)=compare(byteArrayOf(b.toByte()),0,1)
                            override fun write(b:ByteArray,off:Int,len:Int) {
                                require(len<=prefixSize-raw.filePointer)
                                var done=0
                                while(done<len) {
                                    val n=minOf(BLOCK,len-done)
                                    compare(b,off+done,n)
                                    done+=n
                                }
                            }
                        }
                        val buffered=BufferedOutputStream(sink,BLOCK)
                        render(buffered)
                        buffered.flush()
                        check(raw.filePointer==prefixSize)
                        raw.seek(tailOffset)
                        compare(tail,0,tail.size)
                        out.writeLong(-1L)
                        out.flush()
                        stream.fd.sync()
                    }
                }
                if(!changed) return null
                val expected=hex(digest)
                check(Mp3Stream.hash(tmp)==expected) { "Recovery data verification failed" }
                Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                return TagRangeUpdate(target,expected)
            } finally { tmp.delete() }
        }
    }

    // v1 used one or two contiguous pairs of arrays. Split those on read too.
    private fun visit(input:RandomAccessFile,size:Long,
                      action:(Long,ByteArray,ByteArray,Int)->Unit) {
        input.seek(0)
        val version=input.readInt()
        require(version in 1..2 && input.readLong()==size)
        val count=if(version==1) input.readInt().also { require(it in 1..2) } else -1
        val before=ByteArray(BLOCK)
        val after=ByteArray(BLOCK)
        var last=0L
        var seen=0
        while(seen!=count) {
            val start=input.readLong()
            if(version==2 && start == -1L) break
            val length=input.readInt()
            require(length>0 && start>=last && start<=size-length)
            val data=input.filePointer
            require(2L*length<=input.length()-data)
            var done=0
            while(done<length) {
                val n=minOf(BLOCK,length-done)
                input.seek(data+done)
                input.readFully(before,0,n)
                input.seek(data+length+done)
                input.readFully(after,0,n)
                action(start+done,before,after,n)
                done+=n
            }
            last=start+length
            seen++
        }
        check(seen>0 && input.filePointer==input.length())
    }

    private fun validate(input:RandomAccessFile,f:RandomAccessFile,length:Long,
                         original:String,candidate:String,recover:Boolean,region:TagRegion?) {
        check(region==null || region.length==length)
        val a=region?.digest() ?: MessageDigest.getInstance("SHA-256")
        val b=region?.digest() ?: MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(262144)
        f.seek(0)
        fun until(limit:Long) {
            while(f.filePointer<limit) {
                val pos=f.filePointer
                if(region!=null && pos==region.prefix) {
                    check(limit>=region.tailOffset)
                    f.seek(region.tailOffset)
                    continue
                }
                val end=if(region!=null && pos<region.prefix) minOf(limit,region.prefix) else limit
                val n=minOf(buffer.size.toLong(),end-pos).toInt()
                f.readFully(buffer,0,n)
                a.update(buffer,0,n); b.update(buffer,0,n)
            }
        }
        visit(input,length) { offset,before,after,n ->
            check(region==null || offset+n<=region.prefix || offset>=region.tailOffset)
            until(offset)
            f.readFully(buffer,0,n)
            for(i in 0 until n) check(buffer[i]==before[i] || recover && buffer[i]==after[i]) {
                "External tag conflict"
            }
            a.update(before,0,n); b.update(after,0,n)
        }
        until(length)
        fun result(md:MessageDigest)=region?.finish(md,f) ?: hex(md)
        check(f.length()==length && result(a)==original && result(b)==candidate) { "File changed before tag update" }
    }

    fun commit(file:File,original:String,candidate:String,stamp:Long,recover:Boolean=false,region:TagRegion?=null,mark:((String)->Unit)?=null):Boolean {
        check(file.isFile && Mp3Stream.hash(image)==hash) { "Recovery data changed" }
        RandomAccessFile(image,"r").use { input ->
            RandomAccessFile(file,"rw").use { f ->
                val lock=try { f.channel.tryLock() } catch(_:IOException) { null }
                if(lock==null) {
                    check(!recover) { "Cannot lock interrupted file" }
                    return false
                }
                try {
                    val length=f.length()
                    validate(input,f,length,original,candidate,recover,region)
                    mark?.invoke("rangeCheck")
                    visit(input,length) { offset,before,after,n ->
                        f.seek(offset)
                        f.write(if(recover) before else after,0,n)
                    }
                    check(f.length()==length && file.setLastModified(stamp))
                    f.fd.sync()
                    mark?.invoke("rangeSync")
                    check((region?.hash(file) ?: Mp3Stream.hash(file))==if(recover) original else candidate) { "Tag verification failed" }
                    Mp3Stream.open(file)
                    return true
                } finally { lock.release() }
            }
        }
    }
}
