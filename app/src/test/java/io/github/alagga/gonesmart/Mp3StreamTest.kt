package io.github.alagga.gonesmart

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class Mp3StreamTest {
    private val audio=byteArrayOf(-1,-5,-112,0)+ByteArray(4096){ (it%251).toByte() }
    private fun header(v:Int,n:Int,flags:Int=0)=byteArrayOf(73,68,51,v.toByte(),0,flags.toByte(),
        (n shr 21).toByte(),(n shr 14 and 127).toByte(),(n shr 7 and 127).toByte(),(n and 127).toByte())
    private fun frame(v:Int,id:String,text:String):ByteArray {
        val bytes=byteArrayOf(0)+text.toByteArray()
        return id.toByteArray()+(if(v==2) byteArrayOf(0,0,bytes.size.toByte())
            else byteArrayOf(0,0,0,bytes.size.toByte(),0,0))+bytes
    }
    private fun native():TagDiagnosticId3.Snapshot {
        val body=frame(4,"TIT2","New title")+frame(4,"TPE1","New artist")+frame(4,"TDRC","2022")
        val tag=TagDiagnosticId3.parse(header(4,body.size)+body+audio+legacy("New title",true))
        return TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(tag,listOf("Rémi","東")))
    }
    private fun legacy(title:String,v11:Boolean)=ByteArray(128).apply {
        "TAG".toByteArray().copyInto(this)
        title.toByteArray().copyInto(this,3)
        if(v11) this[126]=5
        this[127]=17
    }
    private fun fixture(v:Int):ByteArray {
        if(v==0) return audio
        val body=frame(v,if(v==2) "TT2" else "TIT2","Old")+
            frame(v,if(v==2) "PIC" else "APIC","image")+frame(v,if(v==2) "TYE" else if(v==3) "TYER" else "TDRC","1990")+ByteArray(12)
        return header(v,body.size)+body+audio
    }
    private fun testFile(block:(File)->Unit) {
        val dir=Files.createTempDirectory("mp3").toFile()
        try { block(dir.resolve("track.mp3")) } finally { dir.deleteRecursively() }
    }
    private val ids=setOf("TIT2","TPE1","TDRC","TPE4")

    @Test fun allVersionsWithAndWithoutLegacyAndPartialUndo()=testFile { file ->
        for(v in listOf(0,2,3,4)) for(tail in listOf(byteArrayOf(),legacy("Old",false),legacy("Old",true))) {
            val original=fixture(v)+tail
            file.writeBytes(original)
            val stamp=file.lastModified()
            val old=Mp3Stream.open(file)
            val hash=Mp3Stream.hash(file)
            assertEquals(hash,old.hash())
            val patch=old.patch(ids)
            val next=old.apply(native(),ids)
            assertEquals(hash,next.restore(ids,patch,hash).hash())
            val written=next.hash()
            assertEquals(hash to written,next.verifiedHashes(ids,patch))
            file.inputStream().use { reader ->
                next.replace(hash,written,stamp)
                assertArrayEquals(original,reader.readBytes())
            }
            val current=Mp3Stream.open(file)
            assertTrue(current.format.startsWith("ID3v2."+(if(v==0) 4 else v)))
            assertEquals("New title",current.text("TIT2"))
            assertEquals("2022",current.text("TDRC"))
            assertTrue(current.text("TPE4")!!.contains("東"))
            val partial=current.restore(ids,patch,hash).retain(current,ids-"TIT2")
            val partialHash=partial.hash()
            val title=setOf("TIT2")
            assertEquals(written to partialHash,partial.verifiedHashes(title,current.patch(title)))
            partial.replace(written,partialHash,stamp)
            val now=Mp3Stream.open(file)
            assertEquals(if(v==0) null else "Old",now.text("TIT2"))
            assertEquals("New artist",now.text("TPE1"))
            now.restore(ids,patch,hash).replace(partialHash,hash,stamp)
            assertArrayEquals(original,file.readBytes())
        }
    }

    @Test fun readAheadCrossesFrameBoundaryAndRejectsDamagedTail()=testFile { file ->
        val body=frame(4,"TIT2","Old") + ByteArray(8173)
        val cover="APIC".toByteArray()+byteArrayOf(0,0,63,113,0,0)+ByteArray(8177)
        val frames=cover+frame(4,"TPE4","Reader")+body
        file.writeBytes(header(4,frames.size)+frames+audio+legacy("Old",true))
        val old=Mp3Stream.open(file)
        assertEquals("Reader",Mp3Stream.scanRemixer(file).first)
        val title=setOf("TIT2")
        val plan=old.apply(native(),title)
        val patch=old.patch(title)
        assertEquals(old.sourceRegion.hash(file) to plan.regionHash(),plan.verifiedRegions(title,patch))
        RandomAccessFile(file,"rw").use { it.seek(it.length()-1); it.write(12) }
        assertTrue(runCatching { plan.verifiedRegions(title,patch) }.isFailure)
    }

    @Test fun largeAudioAndArtworkAreStreamed()=testFile { file ->
        val art=18*1024*1024
        file.outputStream().use { out ->
            out.write(header(3,10+art))
            out.write("APIC".toByteArray()+byteArrayOf(1,32,0,0,0,0))
        }
        RandomAccessFile(file,"rw").use { f ->
            f.seek(20L+art)
            f.write(audio)
            f.setLength(61L*1024*1024)
        }
        val original=Mp3Stream.hash(file)
        val old=Mp3Stream.open(file)
        val stamp=file.lastModified()
        val patch=old.patch(ids)
        val next=old.apply(native(),ids)
        val hash=next.hash()
        assertEquals(original to hash,next.verifiedHashes(ids,patch))
        assertEquals(old.sourceRegion.hash(file) to next.regionHash(),next.verifiedRegions(ids,patch))
        next.replace(original,hash,stamp)
        val now=Mp3Stream.open(file)
        assertEquals("New artist",now.text("TPE1"))
        now.restore(ids,patch,original).replace(hash,original,stamp)
        assertEquals(original,Mp3Stream.hash(file))
    }

    @Test fun existingVersionOnePatchStillRestores()=testFile { file ->
        val original=fixture(4)
        val old=TagDiagnosticId3.parse(original)
        val patch=TagUndoPatch.capture(old,ids)
        file.writeBytes(TagDiagnosticId3.mergeNative(old,native(),ids))
        val expected=TagTestTransaction.hash(original)
        assertEquals(expected,Mp3Stream.open(file).restore(ids,patch,expected).hash())
    }

    @Test fun unsynchronisedAndFooterTagsRoundTrip()=testFile { file ->
        for(v in listOf(2,3,4)) {
            val body=frame(v,if(v==2) "TT2" else "TIT2","Old")
            val h=header(v,body.size,if(v==4) 16 else 128)
            val footer=if(v==4) "3DI".toByteArray()+h.copyOfRange(3,10) else byteArrayOf()
            file.writeBytes(h+body+footer+audio)
            val old=Mp3Stream.open(file)
            val orig=old.hash()
            val next=old.apply(native(),ids)
            val patch=old.patch(ids)
            assertEquals(orig to next.hash(),next.verifiedHashes(ids,patch))
            next.replace(orig,next.hash(),file.lastModified())
            val current=Mp3Stream.open(file)
            assertEquals("New title",current.text("TIT2"))
            assertEquals(orig,current.restore(ids,patch,orig).hash())
        }
    }

    @Test fun externalChangeCannotBeOverwritten()=testFile { file ->
        file.writeBytes(fixture(3))
        val old=Mp3Stream.open(file)
        val next=old.apply(native(),ids)
        val expected=old.hash()
        val target=next.hash()
        file.appendBytes(byteArrayOf(7))
        assertThrows(IllegalStateException::class.java) { next.replace(expected,target,file.lastModified()) }
        assertArrayEquals(fixture(3)+byteArrayOf(7),file.readBytes())
    }

    @Test fun directSaveCanBreakUndoEvenWithExactTitleAndAudio()=testFile { file ->
        val original=fixture(4)+legacy("Old",true)
        file.writeBytes(original)
        val old=Mp3Stream.open(file)
        val hash=Mp3Stream.hash(file)
        val copy=file.resolveSibling("copy.mp3")
        val title=setOf("TIT2")
        val art=frame(4,"APIC","image")
        val year=frame(4,"TDRC","1990")
        fun inspect(rest:ByteArray,sound:ByteArray=audio,tail:ByteArray=legacy("New",true)):Mp3Stream.NativeDiff {
            val body=frame(4,"TIT2","New")+rest+ByteArray(36)
            copy.writeBytes(header(4,body.size)+body+sound+tail)
            return old.compareNative(Mp3Stream.open(copy),title,hash)
        }
        assertEquals(Mp3Stream.NativeDiff(emptyList(),false,true,true,true),inspect(art+year))
        val sort=inspect(art+year+frame(4,"TSOP",""))
        assertEquals(Mp3Stream.NativeDiff(listOf("TSOP"),false,true,true,false),sort)
        val filtered=old.apply(TagDiagnosticId3.parse(copy.readBytes()),title)
        assertEquals("New",filtered.text("TIT2"))
        assertNull(filtered.text("TSOP"))
        assertEquals(hash,filtered.restore(title,old.patch(title),hash).hash())
        assertTrue(inspect(year+art).reordered)
        assertEquals(listOf("APIC"),inspect(art+art+year).changed)
        assertFalse(inspect(art+year,audio.clone().apply { this[100]=0 }).audioSame)
        assertFalse(inspect(art+year,tail=legacy("New",true).apply { this[126]=6 }).legacySafe)
        assertArrayEquals(original,file.readBytes())
    }

    @Test fun combinedProofRejectsDifferentInverseAndDetectsAudioMutation()=testFile { file ->
        val bytes=fixture(4)+legacy("Old",true)
        file.writeBytes(bytes)
        val old=Mp3Stream.open(file)
        val next=old.apply(native(),ids)
        val patch=old.patch(ids)
        val reviewed=Mp3Stream.hash(file)
        val corrupt=patch.clone().apply { this[lastIndex]=42 }
        assertThrows(IllegalStateException::class.java) { next.verifiedHashes(ids,corrupt) }
        RandomAccessFile(file,"rw").use { it.seek(bytes.size-200L); it.write(254) }
        val (observed,projection)=next.verifiedHashes(ids,patch)
        assertNotEquals(reviewed,observed)
        assertEquals(Mp3Stream.hash(file),observed)
        assertEquals(next.hash(),projection)
        assertThrows(IllegalStateException::class.java) { next.replace(reviewed,projection,file.lastModified()) }
        assertEquals(observed,Mp3Stream.hash(file))
    }

    @Test fun directProbeAndRangeUndoPreserveAllOriginalBytes()=testFile { file ->
        val title=setOf("TIT2")
        val bytes=fixture(4)+ByteArray(650000) { (it%251).toByte() }+legacy("Old",true)
        file.writeBytes(bytes)
        val stamp=file.lastModified()
        val old=Mp3Stream.open(file,keepProbe=true)
        val compact=old.sample(reuseProbe=true).bytes
        val extended=old.sample().bytes
        assertEquals(524288-65536,extended.size-compact.size)
        assertArrayEquals(extended.take( compact.size-128 ).toByteArray(),compact.copyOf(compact.size-128))
        assertArrayEquals(legacy("Old",true),compact.takeLast(128).toByteArray())
        val patch=old.patch(title)
        val next=old.apply(native(),title)
        val timing=Mp3Stream.HashTiming()
        val (a,b)=next.verifiedHashes(title,patch,timing)
        assertEquals(TagTestTransaction.hash(bytes),a)
        assertEquals(next.hash(),b)
        val forward=checkNotNull(next.shortUpdate(File(file.parentFile,"apply.bin")))
        assertTrue(forward.commit(file,a,b,stamp))
        val live=Mp3Stream.open(file)
        val undo=live.restorePlan(title,patch)
        assertEquals(b to a,undo.verifiedHashes(title,live.patch(title)))
        val reverse=checkNotNull(undo.shortUpdate(File(file.parentFile,"undo.bin")))
        assertTrue(reverse.commit(file,b,a,stamp))
        assertArrayEquals(bytes,file.readBytes())
        // An interrupted undo must be able to recover the prior edited image.
        assertTrue(reverse.commit(file,b,a,stamp,recover=true))
        assertEquals(b,Mp3Stream.hash(file))
    }

    @Test fun rejectAutomaticRemovalWhenAnotherTagMightDisagree()=testFile { file ->
        val frames=frame(3,"TALB","Free Download")+frame(3,"TCON","Free DL")
        val body=header(3,frames.size)+frames
        file.writeBytes(body+audio)
        assertTrue(Mp3Stream.open(file).canClearAutomatically("TALB","Free Download"))
        val old=legacy("Old",true).also { "Real album".toByteArray().copyInto(it,63) }
        file.writeBytes(body+audio+old)
        val mixed=Mp3Stream.open(file)
        assertFalse(mixed.canClearAutomatically("TALB","Free Download"))
        assertFalse(mixed.canClearAutomatically("TCON","Free DL"))
        file.writeBytes(body+body+audio)
        assertFalse(Mp3Stream.open(file).canClearAutomatically("TALB","Free Download"))
    }

    @Test fun mixedLegacyIdsStackedTagsAndRemovalsRoundTrip()=testFile { file ->
        val main=frame(3,"TT2\u0000","Old")+frame(3,"TALB","Link")+frame(3,"TCO\u0000","Rock")+ByteArray(60)
        val tail=legacy("Old",true).also { "Link".toByteArray().copyInto(it,63) }
        val fields=setOf("TIT2","TALB","TCON")
        for(size in listOf(0,246940,556032)) {
            val other=if(size==0) byteArrayOf() else header(4,size)+ByteArray(size).apply {
                frame(4,"TIT2","Other").copyInto(this)
                header(4,99).copyInto(this,50)
            }
            val original=header(3,main.size)+main+other+audio+tail
            file.writeBytes(original)
            val old=Mp3Stream.open(file)
            assertEquals("Old",old.display("TIT2"))
            val patch=old.patch(fields)
            val next=old.apply(native(),fields)
            val (a,b)=next.verifiedRegions(fields,patch)
            next.replace(a,b,file.lastModified(),true)
            val live=Mp3Stream.open(file)
            assertEquals("New title",live.display("TIT2"))
            assertEquals("",live.display("TALB"))
            assertEquals("",live.display("TCON"))
            assertArrayEquals(other+audio,file.readBytes().copyOfRange(10+main.size,original.size-128))
            live.restorePlan(fields,patch).replace(b,a,file.lastModified(),true)
            assertArrayEquals(original,file.readBytes())
        }
        file.writeBytes(header(3,main.size)+main+header(4,0xfffffff)+audio)
        assertTrue(runCatching { Mp3Stream.open(file) }.isFailure)
    }

    @Test fun addMissingRemixerAndUndoAcrossTagVersions()=testFile { file ->
        val ids=setOf("TPE4")
        for(v in listOf(0,2,3,4)) {
            val original=fixture(v)
            file.writeBytes(original)
            val old=Mp3Stream.open(file)
            assertEquals("",old.display("TPE4"))
            val proposal=TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(old.sample(false),listOf("New artist")))
            val next=old.apply(proposal,ids)
            val patch=old.patch(ids)
            val (a,b)=next.verifiedHashes(ids,patch)
            next.replace(a,b,file.lastModified())
            val current=Mp3Stream.open(file)
            assertEquals("New artist",current.display("TPE4"))
            current.restorePlan(ids,patch).replace(b,a,file.lastModified())
            assertArrayEquals(original,file.readBytes())
        }
    }

    @Test fun scanRemixerMatchesWriterForEveryLayout()=testFile { file ->
        for(v in listOf(0,2,3,4)) {
            file.writeBytes(fixture(v))
            assertEquals("",Mp3Stream.scanRemixer(file).first)
            val old=Mp3Stream.open(file)
            val next=old.apply(native(),ids)
            next.replace(old.hash(),next.hash(),file.lastModified())
            assertEquals(Mp3Stream.open(file).display("TPE4") to (v in 2..3),Mp3Stream.scanRemixer(file))
        }
    }

    @Test fun regionReplacementAndUndoAcrossLayouts()=testFile { file ->
        for(v in listOf(0,2,3,4)) for(tail in listOf(byteArrayOf(),legacy("Old",true))) {
            val original=fixture(v)+tail
            file.writeBytes(original)
            val stamp=file.lastModified()
            val old=Mp3Stream.open(file)
            val patch=old.patch(ids)
            val next=old.apply(native(),ids)
            val (a,b)=next.verifiedRegions(ids,patch)
            assertEquals(old.sourceRegion.hash(file),a)
            next.replace(a,b,stamp,true)
            val live=Mp3Stream.open(file)
            assertEquals(live.sourceRegion.hash(file),b)
            val undo=live.restorePlan(ids,patch)
            assertEquals(b to a,undo.verifiedRegions(ids,live.patch(ids)))
            undo.replace(b,a,stamp,true)
            assertArrayEquals(original,file.readBytes())
        }
    }

    @Test fun regionConflictsAndTornRecovery()=testFile { file ->
        val title=setOf("TIT2")
        val original=fixture(4)+ByteArray(256*1024)+legacy("Old",true)
        file.writeBytes(original)
        val stamp=file.lastModified()
        val old=Mp3Stream.open(file)
        val layout=old.sourceRegion
        val next=old.apply(native(),title)
        val (a,b)=next.verifiedRegions(title,old.patch(title))
        val op=checkNotNull(next.shortUpdate(File(file.parentFile,"regional.bin")))
        for(pos in listOf(0,layout.prefix.toInt()+30,layout.prefix.toInt()+layout.audioBytes.toInt()/2,
                original.size-140,original.lastIndex)) {
            val changed=original.clone()
            changed[pos]=(changed[pos].toInt() xor 1).toByte()
            file.writeBytes(changed)
            assertTrue(runCatching { op.commit(file,a,b,stamp,region=layout) }.isFailure)
            assertArrayEquals(changed,file.readBytes())
        }
        // Outside the three windows, changes are deliberately invisible and preserved.
        original[65000]=42
        file.writeBytes(original)
        assertEquals(a,layout.hash(file))
        assertTrue(op.commit(file,a,b,stamp,region=layout))
        val torn=file.readBytes()
        original.copyInto(torn,layout.tailOffset.toInt(),layout.tailOffset.toInt())
        file.writeBytes(torn)
        assertTrue(op.commit(file,a,b,stamp,recover=true,region=layout))
        assertArrayEquals(original,file.readBytes())
    }

    @Test fun smallWriteAndInterruptedRecovery()=testFile { file ->
        val title=setOf("TIT2")
        val original=fixture(4)+legacy("Old",true)
        file.writeBytes(original)
        val stamp=file.lastModified()
        val old=Mp3Stream.open(file)
        val proof=old.reviewProof(stamp)
        val next=old.apply(native(),title)
        val (a,b)=next.verifiedHashes(title,old.patch(title))
        val update=checkNotNull(next.shortUpdate(File(file.parentFile,"ranges.bin")))
        assertTrue(update.commit(file,a,b,stamp))
        assertEquals(stamp,file.lastModified())
        assertEquals(b,Mp3Stream.hash(file))
        assertNotEquals(proof,Mp3Stream.open(file).reviewProof(stamp))
        val torn=file.readBytes()
        original.copyInto(torn,23,23)
        file.writeBytes(torn)
        assertNotEquals(a,Mp3Stream.hash(file))
        assertNotEquals(b,Mp3Stream.hash(file))
        assertTrue(update.commit(file,a,b,stamp,recover=true))
        assertArrayEquals(original,file.readBytes())
        torn[500]=(torn[500]+1).toByte()
        file.writeBytes(torn)
        assertTrue(runCatching { update.commit(file,a,b,stamp,recover=true) }.isFailure)
        assertArrayEquals(torn,file.readBytes())
    }

    @Test fun shiftedAudioRequiresReplacement()=testFile { file ->
        file.writeBytes(fixture(4))
        assertNull(Mp3Stream.open(file).apply(native(),ids).shortUpdate(File(file.parentFile,"ranges.bin")))
    }

    @Test fun shiftedArtworkUsesRecoverableShortWrite()=testFile { file ->
        val body=frame(4,"TIT2","Old")+"APIC".toByteArray()+byteArrayOf(2,64,0,0,0,0)+
            ByteArray(5*1024*1024) { (it%251).toByte() }+ByteArray(32)
        val original=header(4,body.size)+body+audio
        file.writeBytes(original)
        val stamp=file.lastModified()
        val title=setOf("TIT2")
        val old=Mp3Stream.open(file)
        val next=old.apply(native(),title)
        val (a,b)=next.verifiedHashes(title,old.patch(title))
        val image=File(file.parentFile,"ranges.bin")
        val op=checkNotNull(next.shortUpdate(image))
        assertTrue(image.length()>9L*1024*1024)
        assertTrue(op.commit(file,a,b,stamp))
        assertEquals(b,Mp3Stream.hash(file))
        val modified=file.readBytes()
        // Simulate process death in the middle of a later block, then reopen the journal.
        RandomAccessFile(file,"rw").use {
            val pos=3145751
            it.seek(pos.toLong())
            it.write(original,pos,original.size-pos)
        }
        assertNotEquals(a,Mp3Stream.hash(file))
        assertNotEquals(b,Mp3Stream.hash(file))
        assertTrue(TagRangeUpdate(image,op.hash).commit(file,a,b,stamp,true))
        assertArrayEquals(original,file.readBytes())
        RandomAccessFile(image,"rw").use { it.setLength(it.length()-1) }
        assertTrue(runCatching { op.commit(file,a,b,stamp) }.isFailure)
        assertArrayEquals(original,file.readBytes())

        // An older journal stores before and after as a single consecutive pair.
        val n=320000
        val oldJournal=File(file.parentFile,"old.bin")
        java.io.DataOutputStream(oldJournal.outputStream()).use {
            it.writeInt(1); it.writeLong(original.size.toLong()); it.writeInt(1)
            it.writeLong(0); it.writeInt(n)
            it.write(original,0,n); it.write(modified,0,n)
        }
        RandomAccessFile(file,"rw").use { it.write(modified,0,n) }
        val mixed=Mp3Stream.hash(file)
        RandomAccessFile(file,"rw").use { it.write(original,0,100000) }
        assertTrue(TagRangeUpdate(oldJournal,Mp3Stream.hash(oldJournal)).commit(file,a,mixed,stamp,true))
        assertArrayEquals(original,file.readBytes())
    }

    @Test fun unchangedLargeArtworkDoesNotFillJournal()=testFile { file ->
        val body="APIC".toByteArray()+byteArrayOf(2,0,0,0,0,0)+ByteArray(4194304)+
            frame(4,"TIT2","Old")+ByteArray(32)
        file.writeBytes(header(4,body.size)+body+audio)
        val old=Mp3Stream.open(file)
        val title=setOf("TIT2")
        val next=old.apply(native(),title)
        val image=File(file.parentFile,"ranges.bin")
        val patch=old.patch(title)
        val op=checkNotNull(next.shortUpdate(image))
        assertTrue(image.length() in 1L..1024L)
        val (a,b)=next.verifiedHashes(title,old.patch(title))
        assertTrue(op.commit(file,a,b,file.lastModified()))
        assertEquals(b,Mp3Stream.hash(file))
        Mp3Stream.open(file).restore(title,patch,a).replace(b,a,file.lastModified())
        assertEquals(a,Mp3Stream.hash(file))
    }

    @Test fun previewDetectsContentChangeEvenWithRestoredTimestamp()=testFile { file ->
        val bytes=fixture(4)
        file.writeBytes(bytes)
        val stamp=file.lastModified()
        val first=mutableMapOf<String,String>()
        val a=Mp3Stream.open(file).reviewProof(stamp,first)
        assertEquals(a,Mp3Stream.open(file).reviewProof(stamp))
        RandomAccessFile(file,"rw").use { it.seek(500); it.write(bytes[500].toInt() xor 1) }
        assertTrue(file.setLastModified(stamp))
        val next=mutableMapOf<String,String>()
        assertNotEquals(a,Mp3Stream.open(file).reviewProof(stamp,next))
        assertEquals(setOf("content"),first.keys.filter { first[it]!=next[it] }.toSet())
    }

    @Test fun quickPreviewMatchesStreamingWindowsWithoutChangingEitherFullHash()=testFile { file ->
        for(v in listOf(0,2,3,4)) for(size in listOf(4100,49152,49153,1048579)) {
            file.writeBytes(fixture(v)+ByteArray(size-audio.size) { (it%197).toByte() }+legacy("Old",true))
            val old=Mp3Stream.open(file)
            val projected=old.apply(native(),ids)
            var seen=""
            val pair=projected.verifiedHashes(ids,old.patch(ids)) { seen=it }
            assertEquals(old.quickContent(),seen)
            assertEquals(Mp3Stream.hash(file),pair.first)
            assertEquals(projected.hash(),pair.second)
            assertNotEquals(old.reviewProof(file.lastModified()),old.reviewProof(file.lastModified(),content=seen))
        }
    }

    @Test fun quickPreviewChecksBothTagsAndThreeAudioRegionsButOnlyFullHashCoversGaps()=testFile { file ->
        val bytes=fixture(4)+ByteArray(1024*1024)+legacy("Old",true)
        file.writeBytes(bytes)
        val stamp=file.lastModified()
        val old=Mp3Stream.open(file)
        val quick=old.quickContent()
        val full=Mp3Stream.hash(file)
        for(pos in listOf(21,1000,bytes.size/2,bytes.size-500,bytes.size-100,200000)) {
            val changed=bytes.clone()
            changed[pos]=(changed[pos].toInt() xor 1).toByte()
            file.writeBytes(changed)
            assertTrue(file.setLastModified(stamp))
            val live=Mp3Stream.open(file)
            if(pos==200000) assertEquals(quick,live.quickContent())
            else assertNotEquals(quick,live.quickContent())
            val pair=live.apply(native(),ids).verifiedHashes(ids,live.patch(ids))
            assertNotEquals(full,pair.first)
            assertEquals(Mp3Stream.hash(file),pair.first)
        }
    }

    @Test fun stableAcrossNewFileKeyButRejectMiddleAudioChange()=testFile { file ->
        val bytes=fixture(4)+ByteArray(200000)
        file.writeBytes(bytes)
        val stamp=file.lastModified()
        val proof=Mp3Stream.open(file).reviewProof(stamp)
        val other=File(file.parentFile,"replacement.mp3")
        other.writeBytes(bytes)
        Files.move(other.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        assertTrue(file.setLastModified(stamp))
        val old=Mp3Stream.open(file)
        assertEquals(proof,old.reviewProof(stamp))
        val hashes=old.apply(native(),ids).verifiedHashes(ids,old.patch(ids))
        assertEquals(proof,old.reviewProof(stamp,content=hashes.first))
        RandomAccessFile(file,"rw").use { it.seek(100000); it.write(1) }
        assertTrue(file.setLastModified(stamp))
        assertNotEquals(proof,Mp3Stream.open(file).reviewProof(stamp))
    }

    @Test fun alreadyCurrentRequiresBothTagRegions()=testFile { file ->
        file.writeBytes(fixture(4)+legacy("Old",true))
        val old=Mp3Stream.open(file)
        assertTrue(old.unchangedTags())
        val next=old.apply(native(),ids)
        assertFalse(next.unchangedTags())
        next.replace(Mp3Stream.hash(file),next.hash(),file.lastModified())
        val written=Mp3Stream.open(file)
        assertTrue(written.apply(native(),ids).unchangedTags())
        RandomAccessFile(file,"rw").use { it.seek(it.length()-1); it.write(123) }
        assertFalse(written.unchangedTags())
    }

    @Test fun channelDigestHandlesShortFinalBlocksAndReusedBuffers()=testFile { file ->
        for(size in listOf(524289,1024,524288,0,1310721)) {
            val bytes=ByteArray(size) { (it%251).toByte() }
            file.writeBytes(bytes)
            assertEquals(TagTestTransaction.hash(bytes),Mp3Stream.hash(file))
        }
    }

    @Test fun remixerOnlyPlanAndSinglePassFullUndoMatchTheCompleteFile()=testFile { file ->
        for(v in listOf(0,2,3,4)) for(tail in listOf(byteArrayOf(),legacy("Old",true))) {
            val bytes=fixture(v)+ByteArray(600031)+tail
            file.writeBytes(bytes)
            val stamp=file.lastModified()
            val old=Mp3Stream.open(file)
            val fields=setOf("TPE4")
            fun next(sample:TagDiagnosticId3.Snapshot)=old.apply(
                TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(sample,listOf("A","B"))),fields)
            val plan=next(old.sample(includeAudio=false))
            assertEquals(next(old.sample()).hash(),plan.hash())
            val patch=old.patch(fields)
            val hashes=plan.verifiedHashes(fields,patch)
            assertEquals(TagTestTransaction.hash(bytes),hashes.first)
            assertEquals(plan.hash(),hashes.second)
            plan.replace(hashes.first,hashes.second,stamp)
            val live=Mp3Stream.open(file)
            val undo=live.restorePlan(fields,patch)
            assertEquals(hashes.second to hashes.first,undo.verifiedHashes(fields,live.patch(fields)))
            undo.replace(hashes.second,hashes.first,stamp)
            assertArrayEquals(bytes,file.readBytes())
        }
    }

    @Test fun retainedPreviewCannotMaskAReplacementWithTheSameTimestamp()=testFile { file ->
        val bytes=fixture(4)+ByteArray(1024*1024)
        file.writeBytes(bytes)
        val stamp=file.lastModified()
        val handles=TagPreviewHandles(2)
        val stream=file.inputStream()
        try {
            val hash=Mp3Stream.hashStream(stream)
            val proof=Mp3Stream.open(file).reviewProof(stamp,content=hash)
            handles.retain("batch","song",stream)
            val replacement=File(file.parentFile,"replacement.mp3")
            replacement.writeBytes(bytes.clone().apply { this[700000]=43 })
            Files.move(replacement.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            assertTrue(file.setLastModified(stamp))
            val live=Mp3Stream.open(file)
            val observed=live.apply(native(),ids).verifiedHashes(ids,live.patch(ids)).first
            assertNotEquals(proof,live.reviewProof(stamp,content=observed))
            assertTrue(handles.release("song"))
            assertFalse(stream.channel.isOpen)
        } finally { handles.clear(); stream.close() }
    }

    @Test fun previewDescriptorsAreBoundedAndClosedOnReplacementOrNewBatch()=testFile { file ->
        file.writeBytes(fixture(4))
        val handles=TagPreviewHandles(2)
        val streams=List(5) { file.inputStream() }
        try {
            handles.retain("A","one",streams[0])
            handles.retain("A","two",streams[1])
            handles.retain("A","three",streams[2])
            assertFalse(streams[0].channel.isOpen)
            handles.retain("A","three",streams[3])
            assertFalse(streams[2].channel.isOpen)
            assertTrue(streams[1].channel.isOpen)
            handles.retain("B","one",streams[4])
            assertFalse(streams[1].channel.isOpen)
            assertFalse(streams[3].channel.isOpen)
            assertFalse(handles.release("three"))
            handles.clear()
            assertFalse(streams[4].channel.isOpen)
        } finally { handles.clear(); streams.forEach { it.close() } }
    }

    @Test fun cancelledPreviewExpiresWithoutAnApply()=testFile { file ->
        file.writeBytes(fixture(4))
        val handles=TagPreviewHandles(1,30)
        file.inputStream().use { input ->
            handles.retain("A","one",input)
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while(input.channel.isOpen && System.nanoTime()<deadline) Thread.sleep(10)
            assertFalse(input.channel.isOpen)
        }
    }
}
