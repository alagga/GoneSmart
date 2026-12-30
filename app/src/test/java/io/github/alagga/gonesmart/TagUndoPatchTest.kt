package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagUndoPatchTest {
    private fun track(title:String?,artist:String,remix:String?=null,padding:Int=2):TagDiagnosticId3.Snapshot {
        fun frame(id:String,value:String?):ByteArray {
            if(value==null) return byteArrayOf()
            val b=value.toByteArray()
            return id.toByteArray()+byteArrayOf(0,0,0,(b.size+1).toByte(),0,0,3)+b
        }
        val payload=frame("TIT2",title)+frame("APIC","art")+frame("TPE1",artist)+frame("TPE4",remix)+
            frame("TSOP","1")+frame("TSOP","2")+ByteArray(padding)
        check(payload.size<128)
        val v1=ByteArray(128)
        "TAG".toByteArray().copyInto(v1)
        title?.toByteArray()?.copyInto(v1,3)
        artist.toByteArray().copyInto(v1,33)
        return TagDiagnosticId3.parse("ID3".toByteArray()+byteArrayOf(4,0,0,0,0,0,payload.size.toByte())+
            payload+byteArrayOf(-1,-5,1,2,3)+v1)
    }
    @Test fun restoreSubsetThenEntireOriginalIncludingLegacyAndPadding() {
        val old=track("Title","Artist")
        val ids=setOf("TIT2","TPE1","TPE4")
        val hash=TagTestTransaction.hash(old.bytes)
        val patch=TagUndoPatch.capture(old,ids)
        val changed=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(old,track("Longer title","B","Remix"),ids))
        val recovered=TagUndoPatch.restore(changed,ids,patch,hash)
        assertArrayEquals(old.bytes,recovered)
        val partial=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(TagDiagnosticId3.parse(recovered),changed,setOf("TPE1","TPE4")))
        assertEquals("Title",partial.text("TIT2"))
        assertEquals("B",partial.text("TPE1"))
        assertEquals("Remix",partial.text("TPE4"))
        assertArrayEquals(old.bytes,TagUndoPatch.restore(partial,ids,patch,hash))
        val inverse=TagUndoPatch.capture(changed,setOf("TIT2"))
        assertArrayEquals(changed.bytes,TagUndoPatch.restore(partial,setOf("TIT2"),inverse,TagTestTransaction.hash(changed.bytes)))
    }

    @Test fun restoreRemovedFrameAndRejectChangedAudioOrCorruptPatch() {
        val old=track("Title","A",padding=22)
        val ids=setOf("TIT2")
        val patch=TagUndoPatch.capture(old,ids)
        val changed=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(old,track(null,"A"),ids))
        val hash=TagTestTransaction.hash(old.bytes)
        assertNull(changed.text("TIT2"))
        assertArrayEquals(old.bytes,TagUndoPatch.restore(changed,ids,patch,hash))
        assertThrows(IllegalArgumentException::class.java) {
            TagUndoPatch.restore(changed,ids,patch.clone().apply { this[3]=2 },hash)
        }
        changed.bytes[changed.end+2]=8
        assertThrows(IllegalStateException::class.java) { TagUndoPatch.restore(changed,ids,patch,hash) }
    }
}
