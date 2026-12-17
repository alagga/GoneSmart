package io.github.alagga.gonesmart

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*

class TagLedgerTest {
    private fun record():JSONObject {
        val id=UUID.randomUUID().toString()
        return JSONObject().put("version",1).put("song",1).put("op",id).put("source",id)
            .put("batch",UUID.randomUUID().toString()).put("step",0).put("time",1234)
            .put("state","pending").put("path","/storage/music/song.mp3").put("filename","song.mp3")
            .put("fields",JSONArray(listOf("Title"))).put("remaining",JSONArray(listOf("Title")))
            .put("beforeHash","a".repeat(64)).put("afterHash","b".repeat(64)).put("peers","c".repeat(64))
            .put("before",JSONArray(List(7) { "old" })).put("after",JSONArray(List(7) { "new" }))
            .put("stats",JSONArray(List(8) { 0 })).put("patch",Base64.getEncoder().encodeToString(ByteArray(13)))
            .put("rawBefore",JSONObject().put("Title","old")).put("rawAfter",JSONObject().put("Title","new"))
    }
    @Test fun pendingSurvivesRestartThenExactlyOneTerminalState() {
        val root=Files.createTempDirectory("ledger").toFile()
        try {
            val r=record()
            val key=r.getString("op")
            TagLedger.save(root,TagLedger.encode(r))
            val reopened=TagLedger.read(root,key)
            assertEquals("pending",reopened.getString("state"))
            TagLedger.save(root,TagLedger.encode(reopened.put("state","verified")))
            assertThrows(IllegalStateException::class.java) {
                TagLedger.save(root,TagLedger.encode(r.put("state","reverted")))
            }
            assertEquals("verified",TagLedger.read(root,key).getString("state"))
        } finally { root.deleteRecursively() }
    }
    @Test fun validatedArchiveRejectsTamperTruncationAndOtherVersions() {
        val root=Files.createTempDirectory("history").toFile()
        try {
            val r=record()
            val from=root.resolve("a")
            val to=root.resolve("b")
            TagLedger.save(from,TagLedger.encode(r))
            val out=ByteArrayOutputStream()
            TagLedger.export(from,out)
            val bytes=out.toByteArray()
            assertThrows(Exception::class.java) { TagLedger.importHistory(to,bytes.copyOf(bytes.size-1).inputStream()) }
            assertTrue(TagLedger.entries(to).isEmpty())
            assertThrows(IllegalStateException::class.java) {
                TagLedger.importHistory(to,bytes.clone().apply { this[50]=0 }.inputStream())
            }
            assertEquals(1,TagLedger.importHistory(to,bytes.inputStream()))
            assertEquals(0,TagLedger.importHistory(to,bytes.inputStream()))
            assertThrows(IllegalArgumentException::class.java) { TagLedger.decode(TagLedger.encode(r.put("version",2))) }
            assertThrows(IllegalArgumentException::class.java) { TagLedger.id("../escape") }
        } finally { root.deleteRecursively() }
    }
}
