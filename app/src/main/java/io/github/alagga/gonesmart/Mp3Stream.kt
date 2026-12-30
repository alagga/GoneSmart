package io.github.alagga.gonesmart

import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Immutable edit plan over byte ranges. Only selected text and the two small
 * headers enter memory. Offsets and all audio lengths are 64 bit. */
internal class Mp3Stream private constructor(
    private val source: File, private val audio:Long, private val audioEnd:Long,
    private val header:ByteArray, private val extra:ByteArray,
    private val parts:List<Part>, private val legacy:ByteArray,
    private val probe:ByteArray?=null,
    private val continuation:Long=0L
) {
    private data class Part(val key:String,val offset:Long,val size:Int,val data:ByteArray?=null)
    private val version get()=header.getOrNull(3)?.toInt() ?: 0
    private val flags get()=header.getOrNull(5)?.toInt()?.and(255) ?: 0
    private val footer get()=version==4 && flags and 16!=0
    private val capacity get()=if(version==0) 0 else number(header,6,4,true)
    val format get()=listOfNotNull(if(version>0) "ID3v2.$version" else null,
        if(legacy.isNotEmpty()) if(legacy[125].toInt()==0 && legacy[126].toInt()!=0) "ID3v1.1" else "ID3v1" else null)
        .joinToString(" + ").ifEmpty { "No ID3" }

    companion object {
        private val short=mapOf("TIT2" to "TT2","TPE1" to "TP1","TALB" to "TAL","TPE2" to "TP2",
            "TCOM" to "TCM","TCON" to "TCO","TDRC" to "TYE","TPE4" to "TP4")
        private val ranges=mapOf("TIT2" to 3..32,"TPE1" to 33..62,"TALB" to 63..92,"TDRC" to 93..96,"TCON" to 127..127)
        private val chars=Regex("[A-Z0-9]{3,4}")
        private fun number(b:ByteArray,p:Int,n:Int,sync:Boolean):Int {
            var v=0L
            for(i in p until p+n) {
                val x=b[i].toInt() and 255
                require(!sync || x<128)
                v=(v shl (if(sync) 7 else 8))+x
            }
            require(v<=Int.MAX_VALUE)
            return v.toInt()
        }
        private fun put(b:ByteArray,p:Int,n:Int,value:Int,sync:Boolean) {
            require(value>=0 && (!sync || value<=0x0fffffff))
            for(i in 0 until n) b[p+n-1-i]=((value ushr (i*(if(sync) 7 else 8))) and (if(sync) 127 else 255)).toByte()
        }
        private fun canonical(name:String,v:Int):String = when {
            v==3 && name.endsWith('\u0000') -> canonical(name.take(3),2)
            v==2 -> short.entries.firstOrNull { it.value==name }?.key ?: name
            name=="TYER" -> "TDRC"
            else -> name
        }
        private fun read(f:RandomAccessFile,start:Long,size:Int)=ByteArray(size).also { f.seek(start); f.readFully(it) }
        private fun copy(f:RandomAccessFile,start:Long,length:Long,out:OutputStream,buffer:ByteArray) {
            f.seek(start)
            var left=length
            while(left>0) {
                val n=minOf(buffer.size.toLong(),left).toInt()
                f.readFully(buffer,0,n)
                out.write(buffer,0,n)
                left-=n
            }
        }
        private val sink=object:OutputStream() {
            override fun write(b:Int) {}
            override fun write(b:ByteArray,off:Int,len:Int) {}
        }
        private fun stream()=DigestOutputStream(sink,MessageDigest.getInstance("SHA-256"))
        private fun DigestOutputStream.finish()=buildString(64) {
            val hex="0123456789abcdef"
            for(b in messageDigest.digest()) {
                append(hex[b.toInt() ushr 4 and 15]); append(hex[b.toInt() and 15])
            }
        }
        private fun digest(action:(OutputStream)->Unit)=stream().also(action).finish()
        // One sequential channel read feeds both hashes. Direct buffers let
        // Android's native SHA provider consume blocks without a heap copy.
        private val buffers=java.util.concurrent.ArrayBlockingQueue<ByteBuffer>(2)
        private fun absorb(channel:FileChannel,start:Long,length:Long,
                           original:MessageDigest,projected:MessageDigest?=null,
                           sample:AudioSample?=null,timing:HashTiming?=null) {
            val block=buffers.poll() ?: ByteBuffer.allocateDirect(512*1024)
            try {
                channel.position(start)
                var left=length
                while(left>0) {
                    block.clear()
                    block.limit(minOf(left,block.capacity().toLong()).toInt())
                    val started=if(timing!=null) System.nanoTime() else 0L
                    val n=channel.read(block)
                    val received=if(timing!=null) System.nanoTime() else 0L
                    if(n<=0) throw EOFException("Incomplete audio read")
                    block.flip()
                    sample?.accept(length-left,block)
                    original.update(block)
                    if(projected!=null) {
                        block.rewind()
                        projected.update(block)
                    }
                    if(timing!=null) {
                        timing.readNanos+=received-started
                        timing.digestNanos+=System.nanoTime()-received
                    }
                    left-=n
                }
            } finally { buffers.offer(block) }
        }
        fun hash(file:File):String=file.inputStream().use { hashStream(it) }

        fun hashStream(input:FileInputStream):String {
            val output=stream()
            val length=input.channel.size()
            absorb(input.channel,0,length,output.messageDigest)
            check(input.channel.size()==length) { "Source size changed" }
            return output.finish()
        }
        private fun unsync(b:ByteArray,encode:Boolean):ByteArray {
            val out=ByteArrayOutputStream()
            for(i in b.indices) {
                val x=b[i].toInt() and 255
                if(!encode && x==0 && i>0 && b[i-1].toInt()==-1) continue
                out.write(x)
                if(encode && x==255 && (i==b.lastIndex || b[i+1].toInt()==0 || (b[i+1].toInt() and 255)>=224)) out.write(0)
            }
            return out.toByteArray()
        }
        // v2.2 and v2.3 frame lengths count decoded bytes. Walk embedded images
        // in bounded blocks even when the whole tag uses unsynchronisation.
        private fun encodedLength(f:RandomAccessFile,start:Long,count:Int,end:Long):Int {
            val buffer=ByteArray(65536)
            var pos=start
            var left=count
            var ff=false
            f.seek(start)
            while(left>0) {
                val n=minOf(end-pos,buffer.size.toLong(),left.toLong()).toInt()
                require(n>0)
                f.readFully(buffer,0,n)
                for(i in 0 until n) {
                    if(!(ff && buffer[i].toInt()==0)) left--
                    ff=buffer[i].toInt()==-1
                }
                pos+=n
            }
            if(ff && pos<end && f.read()==0) pos++
            return (pos-start).toInt()
        }
        private fun header(v:Int,size:Int):ByteArray = byteArrayOf(73,68,51,v.toByte(),0,0,0,0,0,0).also { put(it,6,4,size,true) }
        fun open(file:File,keepProbe:Boolean=false):Mp3Stream=parse(file,keepProbe,false)

        // Scan only. The prefix-only object cannot escape to a write or an undo.
        fun scanRemixer(file:File):Pair<String,Boolean> {
            val tag=parse(file,false,true)
            return tag.remixerSnapshot()
        }

        private fun parse(file:File,keepProbe:Boolean,prefixOnly:Boolean):Mp3Stream=RandomAccessFile(file,"r").use { f ->
            val length=f.length()
            require(length>=4)
            val h=if(String(read(f,0,3),Charsets.US_ASCII)=="ID3") read(f,0,10) else byteArrayOf()
            val v=h.getOrNull(3)?.toInt() ?: 0
            val flags=h.getOrNull(5)?.toInt()?.and(255) ?: 0
            check(h.isEmpty() || (v in 2..4 && h[4].toInt()==0 && flags and (when(v){2->127;3->31;else->15})==0)) {
                "Unknown or compressed ID3 layout"
            }
            val end=if(h.isEmpty()) 0L else 10L+number(h,6,4,true)
            val footer=v==4 && flags and 16!=0
            val primaryEnd=end+if(footer) 10 else 0
            var audio=primaryEnd
            check(audio<length) { "Truncated ID3 tag" }
            // Only follow contiguous tags at a declared boundary. Never scan artwork for sync.
            var blocks=0
            while(!prefixOnly && audio>0 && length-audio>=10) {
                val next=read(f,audio,10)
                if(String(next,0,3,Charsets.US_ASCII)!="ID3") break
                val version=next[3].toInt()
                val bits=next[5].toInt() and 255
                check(++blocks<=4 && version in 2..4 && next[4].toInt()==0 &&
                    bits and (when(version){2->127;3->31;else->15})==0) { "Unsupported stacked ID3 header" }
                audio+=10L+number(next,6,4,true)
                if(version==4 && bits and 16!=0) {
                    check(length-audio>=10 && read(f,audio,10).contentEquals("3DI".toByteArray()+next.copyOfRange(3,10))) {
                        "Invalid stacked ID3 footer"
                    }
                    audio+=10
                }
                check(audio<=268435475L && length-audio>=4) { "Invalid stacked ID3 length" }
            }
            if(footer) check(read(f,end,10).contentEquals("3DI".toByteArray()+h.copyOfRange(3,10)))
            var pos=h.size.toLong()
            var ext=byteArrayOf()
            if(flags and 64!=0) {
                val n=number(read(f,pos,4),0,4,v==4)
                check((v==3 && n==6)||(v==4 && n==6)) { "Extended ID3 checksum or restrictions require manual review" }
                ext=read(f,pos,if(v==3) 10 else 6)
                check(ext[5].toInt()==0 && ext[4].toInt()==(if(v==3) 0 else 1))
                pos+=ext.size
            }
            val parts=mutableListOf<Part>()
            val size=if(v==2) 6 else 10
            val global=v<4 && flags and 128!=0
            // A small read-ahead window avoids seeking twice for each short frame.
            // Jump over artwork instead of reading its payload during a remixer scan.
            var start=-1L
            var window=byteArrayOf()
            while(pos<end) {
                if(start<0 || pos+size>start+window.size) {
                    start=pos
                    window=read(f,start,minOf(8192L,end-start).toInt())
                }
                val offset=(pos-start).toInt()
                if(window[offset].toInt()==0) break
                require(pos+size<=end)
                val headSize=if(global) encodedLength(f,pos,size,end) else size
                val raw=if(global) read(f,pos,headSize) else window.copyOfRange(offset,offset+size)
                val head=if(global) unsync(raw,false) else raw
                val name=String(head,0,if(v==2) 3 else 4,Charsets.US_ASCII)
                require(chars.matches(name) || (v==3 && name.endsWith('\u0000') && chars.matches(name.take(3)))) {
                    "Invalid ID3 frame name at offset $pos"
                }
                val n=if(v==2) number(head,3,3,false) else number(head,4,4,v==4)
                require(n>0 && pos+headSize+n<=end) { "Invalid ID3 frame length at offset $pos" }
                val total=headSize+if(global) encodedLength(f,pos+headSize,n,end) else n
                parts.add(Part(canonical(name,v),pos,total))
                pos+=total
            }
            require(pos<=end)
            val pad=ByteArray(minOf(65536L,end-pos).toInt())
            f.seek(pos)
            while(pos<end) {
                val n=minOf(end-pos,pad.size.toLong()).toInt()
                f.readFully(pad,0,n)
                check((0 until n).all { pad[it].toInt()==0 }) { "Nonzero ID3 padding" }
                pos+=n
            }
            if(prefixOnly) {
                val remix=parts.filter { it.key=="TPE4" }.map {
                    require(it.size<=60000)
                    val at=(it.offset-start).toInt()
                    it.copy(data=if(at>=0 && at+it.size<=window.size) window.copyOfRange(at,at+it.size)
                        else read(f,it.offset,it.size))
                }
                return@use Mp3Stream(file,audio,length,h,ext,remix,byteArrayOf())
            }
            val tail=if(length-audio>=128 && String(read(f,length-128,3),Charsets.US_ASCII)=="TAG")
                read(f,length-128,128) else byteArrayOf()
            val audioEnd=length-tail.size
            require(audioEnd-audio>=4)
            val sample=read(f,audio,minOf(65536L,audioEnd-audio).toInt())
            check((0..sample.size-4).any { i ->
                val second=sample[i+1].toInt() and 255
                val third=sample[i+2].toInt() and 255
                sample[i].toInt()==-1 && second and 0xe6==0xe2 && second and 24!=8 &&
                    third and 0xf0!=0xf0 && third and 12!=12
            }) { "No MPEG Layer III audio found" }
            Mp3Stream(file,audio,audioEnd,h,ext,parts,tail,if(keepProbe) sample else null,audio-primaryEnd)
        }
    }

    fun remixerSnapshot()=display("TPE4") to (version in 2..3)
    private fun data(part:Part,opened:RandomAccessFile?=null):ByteArray {
        check(part.size<=60000) { "Selected text frame exceeds the undo record limit" }
        return part.data ?: if(opened!=null) read(opened,part.offset,part.size) else RandomAccessFile(source,"r").use { read(it,part.offset,part.size) }
    }
    private fun selected(key:String):Part? {
        val matches=parts.filter { it.key==key }
        check(matches.size<=1) { "Duplicate $key frames" }
        return matches.singleOrNull()
    }
    fun text(key:String):String?=text(key,null)
    private fun text(key:String,opened:RandomAccessFile?):String? {
        val part=selected(key) ?: return null
        val raw=data(part,opened)
        val frame=if(version<4 && flags and 128!=0) unsync(raw,false) else raw
        val p=if(version==2) 6 else 10
        val mode=if(version==2) 0 else frame[9].toInt() and 255
        check(version==2 || frame[8].toInt()==0 && (mode==0 || version==4 && mode==2)) { "Protected $key frame" }
        var body=frame.copyOfRange(p,frame.size)
        if(version==4 && (flags and 128!=0 || mode==2)) body=unsync(body,false)
        return TagDiagnosticId3.Frame(key,ByteArray(10)+body).text() ?: error("Invalid $key encoding")
    }
    // Review identity only. Decode the fields supported by TagApplyPolicy,
    // skip pictures and player-owned frames, retain audio length and probes.
    fun solvedHash():String = RandomAccessFile(source,"r").use { file ->
        val md=MessageDigest.getInstance("SHA-256")
        md.update("GoneSmart/solved/2/${sourceRegion.audioBytes}/".toByteArray())
        for(key in short.keys.sorted()) {
            val value=text(key,file)
            val bytes=value?.toByteArray(Charsets.UTF_8)
            md.update("$key/${bytes?.size ?: -1}/".toByteArray())
            if(bytes!=null) md.update(bytes)
        }
        // Include only indexed ID3v1 fields, never padding or comments.
        for(range in ranges.values) if(legacy.isNotEmpty())
            md.update(legacy,range.first,range.count())
        sourceRegion.finish(md,file)
    }

    fun display(key:String):String {
        text(key)?.let { return it.replace("\u0000","; ") }
        return legacyValue(key)
    }

    // Do not silently erase a different ID3v1 credit or hide a later tag block.
    fun canClearAutomatically(key:String,value:String):Boolean {
        if(continuation!=0L || key !in setOf("TALB","TCON") || value.isBlank()) return false
        val fallback=legacyValue(key)
        return fallback.isEmpty() || fallback==value
    }

    private fun legacyValue(key:String):String {
        if(legacy.isEmpty()) return ""
        val range=ranges[key] ?: return ""
        if(key=="TCON" && legacy[127].toInt()==-1) return ""
        if(key=="TCON") return "ID3v1 #"+(legacy[127].toInt() and 255)
        return String(legacy,range.first,range.count(),Charsets.ISO_8859_1).trimEnd('\u0000',' ')
    }

    // GMMP writes and reopens only a bounded private v2.4 staging sample.
    // The sample's audio never becomes part of the output.
    fun sample(includeAudio:Boolean=true,reuseProbe:Boolean=false):TagDiagnosticId3.Snapshot {
        // A TPE4-only plan edits an in-memory frame and never opens GMMP's decoder.
        val clip=if(includeAudio && reuseProbe && probe!=null) probe else if(includeAudio) RandomAccessFile(source,"r").use {
            read(it,audio,minOf(524288L,audioEnd-audio).toInt())
        } else byteArrayOf()
        // Keep a valid tag even when the only requested edit removes a field.
        val pad=ByteArray(1024)
        "TXXX".toByteArray().copyInto(pad)
        pad[7]=5
        byteArrayOf(3,71,83,0,49).copyInto(pad,10)
        return TagDiagnosticId3.parse(header(4,pad.size)+pad+clip+legacy)
    }

    fun apply(native:TagDiagnosticId3.Snapshot, ids:Set<String>):Mp3Stream {
        val v=if(version==0) 4 else version
        val next=ids.mapNotNull { key ->
            val value=native.text(key) ?: return@mapNotNull null
            val converted=if(v<4 && key=="TPE4") value.replace("\u0000","/") else value
            check(v==4 || key!="TPE4" || '/' !in value) { "Ambiguous legacy remixer delimiter" }
            val name=when(v) { 2->short.getValue(key); 3->if(key=="TDRC") "TYER" else key; else->key }
            val head=ByteArray(if(v==2) 6 else 10)
            name.toByteArray().copyInto(head)
            var body=if(v==4) byteArrayOf(3)+converted.toByteArray() else byteArrayOf(1)+converted.toByteArray(Charsets.UTF_16)
            if(v==4 && flags and 128!=0) { body=unsync(body,true); head[9]=2 }
            if(v==2) put(head,3,3,body.size,false) else put(head,4,4,body.size,v==4)
            val raw=if(v<4 && flags and 128!=0) unsync(head+body,true) else head+body
            Part(key,0,raw.size,raw)
        }
        val tail=if(legacy.isEmpty()) legacy else native.bytes.takeLast(128).toByteArray()
        if(tail.isNotEmpty()) for(key in ids) {
            val range=ranges[key] ?: continue
            if(native.text(key)==null) tail.fill(if(key=="TCON") -1 else 0,range.first,range.last+1)
        }
        val result=merge(next,tail,ids)
        ids.forEach { key ->
            val expected=native.text(key)
            check(result.text(key)==if(v<4 && key=="TPE4") expected?.replace("\u0000","/") else expected)
        }
        return result
    }

    fun retain(current:Mp3Stream,ids:Set<String>)=merge(current.parts.filter { it.key in ids },current.legacy,ids)
    private fun merge(newParts:List<Part>,tail:ByteArray,ids:Set<String>):Mp3Stream {
        val changes=newParts.associateBy { it.key }.toMutableMap()
        val out=parts.mapNotNull { if(it.key in ids) changes.remove(it.key) else it }+changes.values
        val v=if(version==0) 4 else version
        val needed=extra.size+out.sumOf { it.size.toLong() }
        require(needed<=0x0fffffff)
        val n=if(footer) needed.toInt() else maxOf(capacity,needed.toInt())
        val h=if(version==0) header(v,n) else header.clone().also { put(it,6,4,n,true) }
        val ext=extra.clone()
        if(v==3 && ext.isNotEmpty()) put(ext,6,4,n-needed.toInt(),false)
        val end=legacy.clone()
        if(end.isNotEmpty()) for(id in ids) ranges[id]?.forEach { end[it]=tail[it] }
        return Mp3Stream(source,audio,audioEnd,h,ext,out,end,continuation=continuation)
    }

    // Compare two actual files, never a virtual edit plan. Hash large frames in place.
    internal data class NativeDiff(val changed:List<String>,val reordered:Boolean,
        val audioSame:Boolean,val legacySafe:Boolean,val undoExact:Boolean)

    fun compareNative(other:Mp3Stream,ids:Set<String>,originalHash:String):NativeDiff {
        val buffer=ByteArray(262144)
        fun fingerprints(mp3:Mp3Stream)=RandomAccessFile(mp3.source,"r").use { file ->
            val frames=mp3.parts.filter { it.key !in ids }.map { part ->
                check(part.data==null)
                part.key to digest { copy(file,part.offset,part.size.toLong(),it,buffer) }
            }
            val audioHash=digest { copy(file,mp3.audio,mp3.audioEnd-mp3.audio,it,buffer) }
            frames to audioHash
        }
        val (before,a)=fingerprints(this)
        val (after,b)=fingerprints(other)
        val left=before.groupBy { it.first }
        val right=after.groupBy { it.first }
        val changed=(left.keys+right.keys).filter { left[it]!=right[it] }
        val common=left.keys.intersect(right.keys)
        val allowed=ids.mapNotNull { ranges[it] }
        val safe=legacy.size==other.legacy.size && legacy.indices.all { i ->
            legacy[i]==other.legacy[i] || allowed.any { i in it }
        }
        val exact=runCatching { other.restore(ids,patch(ids),originalHash) }.isSuccess
        return NativeDiff(changed,before.map { it.first }.filter { it in common } !=
            after.map { it.first }.filter { it in common },a==b,safe,exact)
    }

    fun patch(ids:Set<String>):ByteArray {
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(2)
            out.writeInt(header.size); out.write(header)
            out.writeInt(extra.size); out.write(extra)
            out.writeBoolean(legacy.isNotEmpty()); out.write(legacy)
            val selected=parts.withIndex().filter { it.value.key in ids }
            require(selected.distinctBy { it.value.key }.size==selected.size)
            out.writeInt(selected.size)
            for((index,part) in selected) {
                out.writeInt(index); out.writeInt(part.size); out.write(data(part))
            }
        }
        return buffer.toByteArray().also { check(it.size<=61000) { "Undo record too large" } }
    }

    fun restore(ids:Set<String>,patch:ByteArray,expected:String):Mp3Stream =
        inverse(ids,patch).also { check(it.hash()==expected) { "Cannot reconstruct original file exactly" } }

    // A full undo can verify the expected original in the same pass as
    // the live source. Partial undo and rollback still use restore().
    fun restorePlan(ids:Set<String>,patch:ByteArray)=inverse(ids,patch)

    private fun inverse(ids:Set<String>,patch:ByteArray):Mp3Stream {
        val list=parts.filterNot { it.key in ids }.toMutableList()
        return DataInputStream(patch.inputStream()).use { input ->
            val schema=input.readInt()
            require(schema in 1..2)
            fun sized(max:Int)=ByteArray(input.readInt().also { require(it in 0..max) }).also { input.readFully(it) }
            val h=if(schema==1) header(4,input.readInt()-10) else sized(10)
            val ext=if(schema==1) byteArrayOf() else sized(10)
            val tail=if(input.readBoolean()) ByteArray(128).also { input.readFully(it) } else byteArrayOf()
            require(tail.size==legacy.size)
            val v=h.getOrNull(3)?.toInt() ?: 0
            repeat(input.readInt().also { require(it in 0..ids.size) }) {
                val pos=input.readInt()
                val raw=sized(60000)
                val key=canonical(String(raw,0,if(v==2) 3 else 4,Charsets.US_ASCII),v)
                require(key in ids)
                list.add(pos,Part(key,0,raw.size,raw))
            }
            require(input.available()==0)
            Mp3Stream(source,audio,audioEnd,h,ext,list,tail,continuation=continuation)
        }
    }

    // Opt-in preview only. Every tag byte (including artwork) and up to
    // 48 KiB of audio are bound to approval. Apply still hashes both entire
    // images. Capture these same windows from that pass without extra reads.
    private class AudioSample(length:Long) {
        val windows=if(length<=49152L) listOf(0L until length) else {
            val center=length/2
            listOf(0L until 16384L,center-8192L until center+8192L,length-16384L until length)
        }
        private val hash=MessageDigest.getInstance("SHA-256")
        fun accept(offset:Long,block:ByteBuffer) {
            for(range in windows) {
                val start=maxOf(offset,range.first)
                val end=minOf(offset+block.remaining(),range.last+1)
                if(start>=end) continue
                val view=block.duplicate()
                view.position(block.position()+(start-offset).toInt())
                view.limit(block.position()+(end-offset).toInt())
                hash.update(view)
            }
        }
        fun finish(prefix:String,tail:ByteArray)="sample-v1/"+digest {
            it.write(prefix.toByteArray())
            it.write(hash.digest())
            it.write(tail)
        }
    }

    fun quickContent():String=RandomAccessFile(source,"r").use { f ->
        check(f.length()==audioEnd+legacy.size)
        val prefix=digest { copy(f,0,audio,it,ByteArray(65536)) }
        val sample=AudioSample(audioEnd-audio)
        for(range in sample.windows) {
            val bytes=read(f,audio+range.first,(range.last-range.first+1).toInt())
            sample.accept(range.first,ByteBuffer.wrap(bytes))
        }
        val tail=read(f,audioEnd,legacy.size)
        check(tail.contentEquals(legacy) && f.length()==audioEnd+legacy.size)
        sample.finish(prefix,tail)
    }

    // Do not bind a confirmation to Android's transient fileKey. The host
    // also binds the canonical path and song. Reuse the raw apply digest.
    fun reviewProof(stamp:Long,parts:MutableMap<String,String>?=null,content:String=hash(source)):String {
        val length=source.length()
        check(length==audioEnd+legacy.size && source.lastModified()==stamp)
        val layout="$length/$audio/$audioEnd"
        parts?.put("layout",digest { it.write(layout.toByteArray()) })
        parts?.put("timestamp",digest { it.write("$stamp".toByteArray()) })
        parts?.put("content",content)
        return digest { it.write("$layout/$stamp/$content".toByteArray()) }
    }

    // Audio is copied unchanged by construction. Check the rendered prefix
    // and ID3v1 bytes without reading the common audio or staging a journal.
    fun unchangedTags():Boolean=RandomAccessFile(source,"r").use { f ->
        if(f.length()!=audioEnd+legacy.size ||
            !read(f,audioEnd,legacy.size).contentEquals(legacy)) return@use false
        val buffer=ByteArray(65536)
        val window=prefixWindow(f)
        digest { if(window!=null) it.write(window) else copy(f,0,audio,it,buffer) } ==
            digest { prefix(f,it,buffer,window) }
    }

    fun shortUpdate(journal:File):TagRangeUpdate? {
        if(header.isEmpty() || header.size.toLong()+capacity+(if(footer) 10 else 0)!=audio) return null
        return RandomAccessFile(source,"r").use { f ->
            TagRangeUpdate.stage(journal,source,audio,audioEnd,legacy) { out ->
                prefix(f,out,ByteArray(65536))
            }
        }
    }

    class HashTiming {
        var readNanos=0L
        var digestNanos=0L
    }

    fun verifiedHashes(ids:Set<String>,patch:ByteArray,timing:HashTiming?=null,quickResult:((String)->Unit)?=null):Pair<String,String> {
        val sample=if(quickResult!=null) AudioSample(audioEnd-audio) else null
        val undo=inverse(ids,patch)
        val raw=stream()
        val candidate=stream()

        val buffer=ByteArray(262144)
        RandomAccessFile(source,"r").use { f ->
            check(f.length()==audioEnd+legacy.size) { "Source size changed" }
            // The inverse shares the exact audio interval. Validate its
            // prefix and tail separately instead of hashing audio a third time.
            val window=prefixWindow(f)
            val originalPrefix=stream()
            if(window!=null) {
                originalPrefix.write(window)
                raw.write(window)
            } else copy(f,0,audio,object:OutputStream() {
                override fun write(b:Int) { raw.write(b); originalPrefix.write(b) }
                override fun write(b:ByteArray,off:Int,len:Int) {
                    raw.write(b,off,len); originalPrefix.write(b,off,len)
                }
            },buffer)
            val prefixHash=originalPrefix.finish()
            check(prefixHash==digest { undo.prefix(f,it,buffer,window) }) {
                "Cannot reconstruct original file exactly"
            }
            prefix(f,candidate,buffer,window)
            absorb(f.channel,audio,audioEnd-audio,raw.messageDigest,candidate.messageDigest,sample,timing)
            check(f.length()==audioEnd+legacy.size) { "Source size changed" }
            val tail=read(f,audioEnd,legacy.size)
            check(tail.contentEquals(undo.legacy)) { "Cannot reconstruct original file exactly" }
            quickResult?.invoke(checkNotNull(sample).finish(prefixHash,tail))
            raw.write(tail)
            candidate.write(legacy)
        }
        val original=raw.finish()
        return original to candidate.finish()
    }

    // Reuse a single bounded read of common tag layouts for all projections.
    // Large covers keep the existing streamed path without a size restriction.
    private fun prefixWindow(f:RandomAccessFile):ByteArray? =
        if(audio<=512*1024L) read(f,0,audio.toInt()) else null

    private fun prefix(f:RandomAccessFile,out:OutputStream,buffer:ByteArray,window:ByteArray?=null) {
        out.write(header)
        out.write(extra)
        for(part in parts) {
            when {
                part.data!=null -> out.write(part.data)
                window!=null -> out.write(window,part.offset.toInt(),part.size)
                else -> copy(f,part.offset,part.size.toLong(),out,buffer)
            }
        }
        var padding=capacity-extra.size-parts.sumOf { it.size }
        require(padding>=0)
        buffer.fill(0)
        while(padding>0) {
            val n=minOf(padding,buffer.size)
            out.write(buffer,0,n); padding-=n
        }
        if(footer) out.write("3DI".toByteArray()+header.copyOfRange(3,10))
        if(continuation>0) copy(f,audio-continuation,continuation,out,buffer)
    }

    private fun render(out:OutputStream) {
        val buffer=ByteArray(262144)
        RandomAccessFile(source,"r").use { f ->
            prefix(f,out,buffer)
            copy(f,audio,audioEnd-audio,out,buffer)
            out.write(legacy)
        }
    }
    fun hash()=digest(::render)
    val sourceRegion get()=TagRegion(audio,audioEnd-audio,legacy.size)
    val outputRegion get()=TagRegion(header.size.toLong()+capacity+(if(footer) 10 else 0)+continuation,audioEnd-audio,legacy.size)

    fun regionHash():String = RandomAccessFile(source,"r").use { f ->
        val layout=outputRegion
        check(f.length()==sourceRegion.length)
        val md=layout.digest()
        prefix(f,DigestOutputStream(sink,md),ByteArray(65536),prefixWindow(f))
        md.update(legacy)
        layout.finish(md,f,audio)
    }

    fun verifiedRegions(ids:Set<String>,patch:ByteArray):Pair<String,String> {
        val undo=inverse(ids,patch)
        check(undo.outputRegion==sourceRegion)
        // The inverse must reconstruct every tag byte. Both projections share
        // the unchanged audio interval, so feed each window to both digests once.
        return RandomAccessFile(source,"r").use { f ->
            check(f.length()==sourceRegion.length)
            val window=prefixWindow(f)
            val buffer=ByteArray(65536)
            val raw=sourceRegion.digest()
            val oldPrefix=stream()
            if(window!=null) {
                oldPrefix.write(window)
                raw.update(window)
            } else {
                f.seek(0)
                var left=audio
                while(left>0) {
                    val n=minOf(left,buffer.size.toLong()).toInt()
                    f.readFully(buffer,0,n)
                    oldPrefix.write(buffer,0,n)
                    raw.update(buffer,0,n)
                    left-=n
                }
            }
            check(oldPrefix.finish()==digest { undo.prefix(f,it,buffer,window) }) {
                "Cannot reconstruct original tags exactly"
            }
            val tail=read(f,audioEnd,legacy.size)
            check(tail.contentEquals(undo.legacy)) { "Original ID3v1 changed" }
            raw.update(tail)
            val next=outputRegion.digest()
            prefix(f,DigestOutputStream(sink,next),buffer,window)
            next.update(legacy)
            val original=sourceRegion.finish(raw,f,audio,next)
            original to TagRegion.hex(next)
        }
    }

    fun replace(expected:String,candidate:String,stamp:Long,regional:Boolean=false) {
        val initialStamp=source.lastModified()
        fun verify(file:File,layout:TagRegion)=if(regional) layout.hash(file) else hash(file)
        val tmp=File.createTempFile(".gonesmart-tags-",".tmp",source.parentFile)
        try {
            FileOutputStream(tmp).use { render(it); it.fd.sync() }
            check(tmp.setLastModified(stamp)) { "Cannot preserve timestamp" }
            // open validates framing, padding, footer and audio. Hash actual disk
            // bytes once, comparing them to the independent edit-plan digest.
            check(verify(tmp,outputRegion)==candidate) { "Staged file verification failed" }
            val reopened=open(tmp)
            check(reopened.header.contentEquals(header) && reopened.legacy.contentEquals(legacy)) { "Staged MP3 did not reopen" }
            for(part in parts) if(part.data!=null) {
                val match=checkNotNull(reopened.selected(part.key))
                check(reopened.data(match).contentEquals(part.data)) { "Frame verification failed" }
            }
            check(verify(source,sourceRegion)==expected && source.lastModified()==initialStamp) { "File changed before commit" }
            Files.move(tmp.toPath(),source.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            check(verify(source,outputRegion)==candidate) { "Atomic file verification failed" }
        } finally { tmp.delete() }
    }
}

/** Receipt boundaries also work when a torn write makes the live ID3 header unreadable.
 * V1 hashes the layout, complete prefix and tail, then bounded audio windows in order. */
internal data class TagRegion(val prefix:Long,val audioBytes:Long,val tail:Int) {
    init {
        require(prefix in 0L..268435475L && (tail==0 || tail==128))
        require(audioBytes in 4L..(Long.MAX_VALUE-prefix-tail))
    }
    val tailOffset get()=prefix+audioBytes
    val length get()=tailOffset+tail
    fun digest()=MessageDigest.getInstance("SHA-256").apply {
        update("GoneSmart/regions/1/$prefix/$audioBytes/$tail/".toByteArray())
    }
    companion object {
        private const val HEX="0123456789abcdef"
        fun hex(md:MessageDigest)=buildString(64) {
            for(b in md.digest()) {
                append(HEX[(b.toInt() ushr 4) and 15])
                append(HEX[b.toInt() and 15])
            }
        }
    }

    fun finish(md:MessageDigest,f:RandomAccessFile,start:Long=prefix,second:MessageDigest?=null):String {
        check(f.length()==start+audioBytes+tail)
        val width=minOf(16384L,audioBytes).toInt()
        val block=ByteArray(width)
        val last=audioBytes-width
        for(offset in linkedSetOf(0L,last/2,last)) {
            f.seek(start+offset)
            f.readFully(block)
            md.update(block)
            second?.update(block)
        }
        check(f.length()==start+audioBytes+tail)
        return hex(md)
    }
    fun hash(file:File):String=RandomAccessFile(file,"r").use { f ->
        check(f.length()==length) { "File size changed" }
        val md=digest()
        val buffer=ByteArray(65536)
        var left=prefix
        while(left>0) {
            val n=minOf(left,buffer.size.toLong()).toInt()
            f.readFully(buffer,0,n)
            md.update(buffer,0,n)
            left-=n
        }
        if(tail>0) {
            f.seek(tailOffset)
            f.readFully(buffer,0,tail)
            md.update(buffer,0,tail)
        }
        finish(md,f)
    }
}
