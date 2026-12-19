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
    @Test fun regionalReceiptsPreserveBoundsAndRejectShiftedRangeJournals() {
        val r=record()
        assertNull(TagLedger.region(r,false))
        r.put("regionV1",JSONArray(listOf(0L,1024L,5000000000L,128L)))
        val saved=TagLedger.decode(TagLedger.encode(r))
        assertEquals(TagRegion(1024,5000000000L,128),TagLedger.region(saved,true))
        saved.put("rangeHash","a".repeat(64))
        assertTrue(runCatching { TagLedger.decode(TagLedger.encode(saved)) }.isFailure)
    }

    @Test fun newScanRequiresFreshIdentityAndMatchingIndex() {
        val identity="a".repeat(64)
        val r=record().put("regionV1",JSONArray(listOf(10,10,64,0)))
        val track=TagAuditTrack("1","song.mp3","new","new","new","new","new","new",2022,
            testWriteProof=TagTestTransaction.hash(r.getString("path").toByteArray()))
        r.getJSONArray("after").put(6,"2022")
        val dir=Files.createTempDirectory("rescan").toFile()
        try {
            TagLedger.save(dir,TagLedger.encode(r))
            assertTrue(TagScanCheck.history(dir,listOf(track)).isEmpty())
            r.put("state","verified")
            assertNull(TagScanCheck.proof(r,track))
            r.put("scanIdentity",identity)
            TagLedger.save(dir,TagLedger.encode(r))
            assertEquals(setOf("Title"),TagScanCheck.history(dir,listOf(track)).getValue("1").fields)
            assertNull(TagScanCheck.proof(r,track.copy(title="external")))
            assertNull(TagScanCheck.proof(r,track.copy(testWriteProof="moved")))
            val pending=record().put("time",1235).put("source",r.getString("op"))
                .put("batch",r.getString("batch")).put("step",1).put("remaining",JSONArray())
                .put("regionV1",JSONArray(listOf(10,10,64,0)))
            TagLedger.save(dir,TagLedger.encode(pending))
            assertTrue(TagScanCheck.history(dir,listOf(track)).isEmpty())
            pending.put("state","verified").put("scanIdentity",identity)
            TagLedger.save(dir,TagLedger.encode(pending))
            assertTrue(TagScanCheck.history(dir,listOf(track)).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun fileChecksRejectReplacementTagAndTimestampChanges() {
        val f=Files.createTempFile("identity",".mp3").toFile()
        try {
            f.writeBytes(ByteArray(74))
            val stamp=f.lastModified()
            val r=record().put("regionV1",JSONArray(listOf(10,10,64,0))).put("path",f.path)
                .put("stamp",stamp).put("scanIdentity","original").put("afterHash",TagRegion(10,64,0).hash(f))
            assertTrue(TagScanCheck.unchanged(f,r) { "original" })
            assertFalse(TagScanCheck.unchanged(f,r) { "replacement" })
            assertFalse(TagScanCheck.unchanged(f,r) { null })
            check(f.setLastModified(stamp-10000))
            assertFalse(TagScanCheck.unchanged(f,r) { "original" })
            for(offset in listOf(3,60)) {
                f.writeBytes(ByteArray(74).also { it[offset]=1 })
                check(f.setLastModified(stamp))
                assertFalse(TagScanCheck.unchanged(f,r) { "original" })
            }
        } finally { f.delete() }
    }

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
    @Test fun nativeCapitalizationKeepsOriginalReceiptAndExactUndoBaseline() {
        val root=Files.createTempDirectory("artist").toFile()
        try {
            val r=record().put("fields",JSONArray(listOf("Artist"))).put("remaining",JSONArray(listOf("Artist")))
                .put("rawBefore",JSONObject().put("Artist","old")).put("rawAfter",JSONObject().put("Artist","new"))
            val bytes=TagLedger.encode(r)
            TagLedger.save(root,bytes)
            r.put("state","verified").put("verifiedArtist","NEW")
            TagLedger.save(root,TagLedger.encode(r))
            val saved=TagLedger.read(root,r.getString("op"))
            assertArrayEquals(bytes,TagLedger.encode(TagLedger.pendingImage(saved)))
            assertEquals("old → new\nGMMP · old → NEW",TagFileHistory.difference(saved,"Artist"))
            assertThrows(IllegalArgumentException::class.java) {
                TagLedger.decode(TagLedger.encode(saved.put("verifiedArtist","Other")))
            }
            assertTrue(TagApplyPolicy.nativeCase("A; B","A; B","B; a"))
            assertFalse(TagApplyPolicy.nativeCase("A; B","a; B","B; a"))
            assertFalse(TagApplyPolicy.nativeCase("A; B","A; B","A; B; B"))
            assertFalse(TagApplyPolicy.nativeCase("A; B","A; B","A"))
        } finally { root.deleteRecursively() }
    }

    @Test fun interruptedFirstAndRollbackDistinctFromUndo() {
        val pending=record()
        val reverted=record().put("state","reverted").put("batch",pending.getString("batch"))
        val verified=record().put("state","verified").put("time",9999)
        val restored=record().put("state","verified").put("remaining",JSONArray())
        val groups=TagFileHistory.batches(TagFileHistory.changes(listOf(verified,reverted,restored,pending)))
        assertEquals(listOf(TagFileHistory.Status.INTERRUPTED,TagFileHistory.Status.ROLLED_BACK),
            groups.first().map { it.status })
        assertEquals(TagFileHistory.Status.AVAILABLE,groups[1].single().status)
        assertEquals(TagFileHistory.Status.RESTORED,groups[2].single().status)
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

    @Test fun fileHistoryRequiresSongAndExactPathAndRefreshesCachedReceipts() {
        val root=Files.createTempDirectory("history-index").toFile()
        try {
            val r=record()
            val track=TagAuditTrack("1","song.mp3","Title","Artist","Album","Genre",folder="/storage/music",
                testWriteProof=TagTestTransaction.hash("/storage/music/song.mp3".toByteArray()))
            val index=TagFileHistory.Index(root)
            TagLedger.save(root,TagLedger.encode(r))
            TagLedger.save(root,TagLedger.encode(record().put("song",2)))
            TagLedger.save(root,TagLedger.encode(record().put("path","/storage/other/song.mp3")))
            assertTrue(index.load(track).single().pending)
            assertTrue(index.load(track.copy(testWriteProof=null)).isEmpty())
            assertTrue(index.load(track.copy(key="3")).isEmpty())
            TagLedger.save(root,TagLedger.encode(r.put("state","verified")))
            assertTrue(index.load(track).single().available)
            val undo=record().put("source",r.getString("op")).put("step",1)
                .put("batch",r.getString("batch")).put("remaining",JSONArray()).put("state","verified")
            TagLedger.save(root,TagLedger.encode(undo))
            val history=index.load(track).single()
            assertFalse(history.available)
            assertEquals(listOf(1,0),history.events.map { it.getInt("step") })
            assertEquals("old → new",TagFileHistory.difference(history.base,"Title"))
            assertEquals("new → old",TagFileHistory.difference(history.base,"Title",reverse=true))
            assertEquals(mapOf("Title" to "new"),TagFileHistory.values(history.base))
        } finally { root.deleteRecursively() }
    }

    @Test fun rolledBackUndoDoesNotHideTheActiveEditOrFabricateRawChanges() {
        val r=record().put("state","verified")
        r.getJSONObject("rawBefore").put("Title","new")
        val failed=record().put("state","reverted").put("step",1).put("source",r.getString("op"))
        val h=TagFileHistory.changes(listOf(failed,r)).single()
        assertTrue(h.available)
        assertSame(r,h.last)
        assertEquals("GMMP · old → new",TagFileHistory.difference(h.base,"Title"))
        assertThrows(IllegalStateException::class.java) {
            TagFileHistory.changes(listOf(failed.put("song",999),r))
        }
    }
}
