package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TagDiagnosticId3Test {
    private fun fixture(version: Int, extra: ByteArray = byteArrayOf(), padding: Int = 0): ByteArray {
        fun frame(id: String, data: ByteArray) = id.toByteArray() + byteArrayOf(0,0,0,data.size.toByte(),0,0) + data
        val body = frame("TIT2", byteArrayOf(0) + "Title".toByteArray()) +
            frame("APIC", byteArrayOf(1,2,3,4)) + frame("PRIV", byteArrayOf(9,8,7)) + extra + ByteArray(padding)
        require(body.size < 128)
        return "ID3".toByteArray() + byteArrayOf(version.toByte(),0,0,0,0,0,body.size.toByte()) + body +
            byteArrayOf(0xff.toByte(),0xfb.toByte(),3,4,5,6,7)
    }
    @Test fun onlyScratchProjectionCanDiscardNativeAudio() {
        val source=TagDiagnosticId3.parse(fixture(4))
        val bytes=fixture(4)
        bytes[21]='X'.code.toByte()
        bytes[bytes.lastIndex]=99
        val native=TagDiagnosticId3.parse(bytes)
        val fields=setOf("TIT2")
        assertThrows(IllegalArgumentException::class.java) {
            TagDiagnosticId3.mergeNative(source,native,fields)
        }
        var reported=false
        val projected=TagDiagnosticId3.parse(TagDiagnosticId3.mergeNative(source,native,fields) { reported=true })
        assertTrue(reported)
        assertTrue(source.unchangedTail(projected))
        assertEquals("Xitle",projected.text("TIT2"))
        assertEquals(fields,source.changedFrames(projected))
    }

    @Test fun isolatedTpe4RoundTripPreservesAllOtherFramesAndTail() {
        for (version in 3..4) for (padding in listOf(0, 40)) {
            val original = TagDiagnosticId3.parse(fixture(version, padding = padding))
            val added = TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(original, listOf("First")))
            assertEquals("First", added.text("TPE4")); assertEquals(1, added.count("TPE4"))
            val multiple = TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(added, listOf("Rémi", "第二")))
            assertEquals(if (version == 3) "Rémi/第二" else "Rémi\u0000第二", multiple.text("TPE4"))
            val removed = TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(multiple, emptyList()))
            assertEquals(0, removed.count("TPE4"))
            for (s in listOf(added, multiple, removed)) {
                assertEquals(version, s.version)
                assertTrue(original.unchangedTail(s))
                assertTrue(original.changedFrames(s).all { it == "TPE4" })
            }
            assertEquals("Title", removed.text("TIT2"))
        }
    }
    @Test fun flagsTruncationAndDuplicateRemixerFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { TagDiagnosticId3.parse(fixture(3).apply { this[5]=0x80.toByte() }) }
        assertThrows(IllegalArgumentException::class.java) { TagDiagnosticId3.parse(fixture(4).copyOf(12)) }
        val frame = "TPE4".toByteArray() + byteArrayOf(0,0,0,2,0,0,0,65)
        val duplicate = TagDiagnosticId3.parse(fixture(4, frame + frame))
        assertThrows(IllegalArgumentException::class.java) { TagDiagnosticId3.setRemixer(duplicate, listOf("New")) }
    }
    @Test fun scopeOnlyAcceptsSmallRealMp3InTestsFolder() {
        val root = java.nio.file.Files.createTempDirectory("tag-diagnostic").toFile()
        try {
            val tests = File(root,"Tests").apply { mkdir() }
            val file = File(tests,"fixture.mp3").apply { writeBytes(fixture(3)) }
            assertEquals(file, TagDiagnosticId3.eligible(file.path))
            assertNull(TagDiagnosticId3.eligible(File(root,"fixture.mp3").apply { writeBytes(fixture(3)) }.path))
            assertNull(TagDiagnosticId3.eligible(File(tests,"fixture.flac").apply { writeBytes(fixture(3)) }.path))
        } finally { root.deleteRecursively() }
    }
}
