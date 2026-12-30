package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TagTestTransactionTest {
    private fun frame(id:String, data:ByteArray) = id.toByteArray()+byteArrayOf(0,0,0,data.size.toByte(),0,0)+data
    private fun fixture(title:String, sortCount:Int, v1:ByteArray):ByteArray {
        val body=frame("TIT2",byteArrayOf(3)+title.toByteArray())+
            frame("APIC",byteArrayOf(1,2,3))+
            frame("POPM",byteArrayOf(9,8))+
            List(sortCount) { frame("TSOP",byteArrayOf(3)) }.fold(byteArrayOf()){a,b->a+b}+ByteArray(12)
        require(body.size<128)
        return "ID3".toByteArray()+byteArrayOf(4,0,0,0,0,0,body.size.toByte())+body+
            byteArrayOf(0xff.toByte(),0xfb.toByte(),1,2,3)+v1
    }
    private fun legacy(title:String):ByteArray = ByteArray(128).apply {
        "TAG".toByteArray().copyInto(this)
        title.toByteArray().copyInto(this,3)
        this[100]=7
    }
    @Test fun preserveAudioArtworkRatingLegacyAndDuplicateSort() {
        val old=TagDiagnosticId3.parse(fixture("Old",2,legacy("Old")))
        val native=TagDiagnosticId3.parse(fixture("New",3,legacy("New").apply { this[100]=8 }))
        val merged=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(old,native,setOf("TIT2")))
        assertEquals("New",merged.text("TIT2"))
        assertEquals(setOf("TIT2"),old.changedFrames(merged))
        assertEquals(2,merged.count("TSOP"))
        assertEquals(7,merged.bytes[merged.bytes.size-28].toInt())
        assertArrayEquals("New".toByteArray(),merged.bytes.copyOfRange(merged.bytes.size-125,merged.bytes.size-122))
        val remix=TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(merged,listOf("Rémi","第二")))
        assertEquals(listOf("Rémi","第二"),TagDiagnosticId3.remixer(remix))
        assertTrue(merged.unchangedTail(remix))
        assertEquals(emptyList<String>(),TagDiagnosticId3.remixer(old))
        assertThrows(IllegalArgumentException::class.java) {
            val damaged=native.bytes.clone().apply { this[native.end+1]=0 }
            TagDiagnosticId3.mergeNative(old,TagDiagnosticId3.parse(damaged),setOf("TIT2"))
        }
    }
    @Test fun openReadersSurviveBothAtomicReplacements() {
        val root = Files.createTempDirectory("gs-open").toFile()
        try {
            val file = File(File(root, "Tests").apply { mkdir() }, "copy.mp3")
            val old = fixture("Old", 2, legacy("Old"))
            val next = fixture("Longer title", 2, legacy("New"))
            file.writeBytes(old)
            val journal = TagTestTransaction.prepare(File(root, "journal"), file, 42, old, next)
            file.inputStream().use { playing ->
                val first = playing.read()
                TagTestTransaction.replace(file, journal.originalHash, next)
                assertArrayEquals(next, file.readBytes())
                file.inputStream().use { queued ->
                    assertTrue(journal.restore())
                    assertArrayEquals(old, file.readBytes())
                    assertArrayEquals(old, byteArrayOf(first.toByte()) + playing.readBytes())
                    assertArrayEquals(next, queued.readBytes())
                }
            }
            journal.complete()
        } finally { root.deleteRecursively() }
    }

    @Test fun durableJournalExactUndoAndConflict() {
        val root=Files.createTempDirectory("gs-write").toFile()
        try {
            val tests=File(root,"Tests").apply { mkdir() }
            val target=File(tests,"copy.mp3")
            val old=fixture("Old",2,legacy("Old"))
            val next=fixture("New",2,legacy("New"))
            target.writeBytes(old)
            val backups=File(root,"journal")
            val j=TagTestTransaction.prepare(backups,target,42,old,next)
            assertEquals(1,TagTestTransaction.pending(backups).size)
            TagTestTransaction.replace(target,j.originalHash,next)
            assertArrayEquals(next,target.readBytes())
            assertFalse(TagTestTransaction.pending(backups).single().applied())
            j.markApplied()
            assertTrue(TagTestTransaction.pending(backups).single().applied())
            target.writeBytes(old+1.toByte())
            assertThrows(IllegalStateException::class.java) { j.restore() }
            assertArrayEquals(old+1.toByte(),target.readBytes())
            target.writeBytes(next)
            assertTrue(TagTestTransaction.pending(backups).single().restore())
            assertArrayEquals(old,target.readBytes())
            assertFalse(j.restore())
            j.complete()
            assertTrue(TagTestTransaction.pending(backups).isEmpty())
            assertArrayEquals(old,j.backup.readBytes())
        } finally { root.deleteRecursively() }
    }
}
