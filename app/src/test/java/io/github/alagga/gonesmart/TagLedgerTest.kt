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
    @Test fun mixedReceiptKeepsItsRevisionButSplitsSearchAndUndo() {
        val both=listOf("Title","Genre")
        val original=record().put("state","verified").put("fields",JSONArray(both)).put("remaining",JSONArray(both))
        original.getJSONObject("rawBefore").put("Genre","Radio.FM")
        original.getJSONObject("rawAfter").put("Genre","House")
        fun view(genre:Boolean,vararg next:JSONObject)=TagFileHistory.scoped(
            TagFileHistory.changes(listOf(original)+next),genre).single()
        val meta=view(false)
        val genre=view(true)
        assertSame(original,meta.base)
        assertEquals(setOf("Title"),meta.fields)
        assertEquals(setOf("Genre"),genre.fields)
        assertTrue(TagFileHistory.search(listOf(meta),"Radio.FM").isEmpty())
        assertEquals(setOf("Genre"),TagFileHistory.search(listOf(genre),"Radio.FM").single().undo)
        val undo=record().put("source",original.getString("op")).put("step",1)
            .put("remaining",JSONArray(listOf("Genre")))
        assertTrue(view(false,undo).pending)
        assertTrue(view(true,undo).blocked)
        undo.put("state","verified")
        assertEquals(TagFileHistory.Status.RESTORED,view(false,undo).status)
        val remaining=view(true,undo)
        assertSame(undo,remaining.last)
        assertEquals(setOf("Genre"),remaining.fields)
        assertEquals(listOf(original),remaining.events)
        assertTrue(TagFileHistory.scoped(TagFileHistory.changes(listOf(record())),true).isEmpty())
    }

    @Test fun historySearchLimitsUndoToMatchingActiveFields() {
        val r=record().put("state","verified")
            .put("fields",JSONArray(listOf("Title","Artist")))
            .put("remaining",JSONArray(listOf("Title","Artist")))
        r.getJSONObject("rawBefore").put("Title","Song [Radio.FM]")
        r.getJSONObject("rawAfter").put("Artist","The Band")
        fun search(q:String,filter:String=TagFileHistory.ALL)=TagFileHistory.search(TagFileHistory.changes(listOf(r)),q,filter)
        assertEquals(setOf("Title"),search(" radio.fm ","Title").single().undo)
        assertEquals(setOf("Artist"),search("band").single().undo)
        assertTrue(search("band","Title").isEmpty())
        assertTrue(search("song.mp3").single().undo.isEmpty())
        assertTrue(search("  ").isEmpty())
        assertEquals(setOf("Artist"),search("","Artist").single().undo)
        assertTrue(search("band","Filename").isEmpty())
        assertTrue(search("song","Filename").single().undo.isEmpty())
        assertTrue(search("","Album").isEmpty())
        assertTrue(search("","Unknown").isEmpty())
        assertEquals(setOf("Artist","Title"),TagFileHistory.search(TagFileHistory.changes(listOf(r)),
            "",withinBatch=true).single().undo)
        r.put("remaining",JSONArray(listOf("Artist")))
        assertTrue(search("radio.fm").single().undo.isEmpty())
        r.put("state","pending")
        assertTrue(search("band").single().undo.isEmpty())
    }

    @Test fun regionalReceiptsPreserveBoundsAndRejectShiftedRangeJournals() {
        val r=record()
        assertNull(TagLedger.region(r,false))
        r.put("regionV1",JSONArray(listOf(0L,1024L,5000000000L,128L)))
        val saved=TagLedger.decode(TagLedger.encode(r))
        assertEquals(TagRegion(1024,5000000000L,128),TagLedger.region(saved,true))
        saved.put("rangeHash","a".repeat(64))
        assertTrue(runCatching { TagLedger.decode(TagLedger.encode(saved)) }.isFailure)
    }

    @Test fun newScanRequiresTimestampAndMatchingIndex() {
        val identity="a".repeat(64)
        val r=record().put("regionV1",JSONArray(listOf(10,10,64,0)))
        val track=TagAuditTrack("1","song.mp3","new","new","new","new","new","new",2022,
            testWriteProof=TagTestTransaction.hash(r.getString("path").toByteArray()))
        r.getJSONArray("after").put(6,"2022")
        val dir=Files.createTempDirectory("rescan").toFile()
        try {
            TagLedger.save(dir,TagLedger.encode(r.put("stamp",1234L)))
            assertTrue(TagScanCheck.history(dir,listOf(track)).isEmpty())
            r.put("state","verified")
            r.remove("stamp")
            assertNull(TagScanCheck.proof(r,track))
            r.put("stamp",1234L)
            assertNotNull(TagScanCheck.proof(r,track))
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
            assertTrue(TagScanCheck.unchanged(f,r))
            assertFalse(TagScanCheck.unchanged(f,r.put("path","/storage/music/other.mp3")))
            r.put("path",f.path)
            check(f.setLastModified(stamp-10000))
            assertFalse(TagScanCheck.unchanged(f,r))
            for(offset in listOf(3,60)) {
                f.writeBytes(ByteArray(74).also { it[offset]=1 })
                check(f.setLastModified(stamp))
                assertFalse(TagScanCheck.unchanged(f,r))
            }
        } finally { f.delete() }
    }

    @Test fun rescanAcrossPrivateJournalsRechecksContentEvenWhenCacheWouldHit() {
        val dir=Files.createTempDirectory("live-rescan").toFile()
        try {
            val companion=dir.resolve("companion")
            val host=dir.resolve("host")
            val file=dir.resolve("song.mp3")
            val frame="TPE4".toByteArray()+byteArrayOf(0,0,0,6,0,0,0)+"North".toByteArray()
            val tag=byteArrayOf(73,68,51,4,0,0,0,0,0,16)+frame
            val audio=byteArrayOf(-1,-5,-112,0)+ByteArray(80000)
            file.writeBytes(tag+audio)
            check(file.setLastModified(System.currentTimeMillis()-10000))
            val layout=Mp3Stream.open(file).sourceRegion
            val stamp=file.lastModified()
            val r=record().put("regionV1",JSONArray(listOf(layout.prefix,layout.prefix,layout.audioBytes,0L)))
                .put("stamp",stamp).put("afterHash",layout.hash(file))
                .put("fields",JSONArray(listOf("Remixer"))).put("remaining",JSONArray(listOf("Remixer")))
                .put("rawBefore",JSONObject().put("Remixer","")).put("rawAfter",JSONObject().put("Remixer","North"))
            r.getJSONArray("after").put(1,"B; A").put(6,"2022")
            val path=r.getString("path")
            val t=TagAuditTrack("1","song.mp3","new","A; B","new","new","new","new",2022,
                testWriteProof=TagTestTransaction.hash(path.toByteArray()))
            fun saveBoth() {
                val data=TagLedger.encode(r)
                TagLedger.save(companion,data)
                TagLedger.save(host.resolve("1"),data)
            }
            saveBoth()
            r.put("state","verified").put("scanIdentity","a".repeat(64))
            saveBoth()
            val proof=TagScanCheck.history(companion,listOf(t)).getValue("1")
            val item=JSONObject().put("song",1).put("identity",t.testWriteProof).put("remix",true)
            fun inspect()=TagScanCheck.inspectOne(host,JSONObject(item.toString()),path,file)
            val token=inspect().getString("stamp")
            item.put("cached",token)
            assertEquals(token,inspect().getString("hit"))
            item.put("proof",proof.digest)
            val reply=inspect()
            assertEquals("MATCH",reply.getString("check"))
            assertEquals("North",reply.getString("value"))
            val f=TagAuditFinding("Remixer","","North","version",TagAuditConfidence.CLEAR_TEXT)
            val row=TagReviewSession.Row(t,listOf(f),null)
            val solved=TagScanCheck.reconcile(row,reply.getString("value"),false,proof.fields)
            assertTrue(solved.findings.isEmpty())
            assertEquals(setOf("Remixer"),solved.written)
            val counter="POPM".toByteArray()+byteArrayOf(0,0,0,6,0,0,0,100,0,0,0,1)
            file.writeBytes(tag.copyOf().also { it[9]=32 }+counter+audio)
            assertEquals("MATCH",inspect().getString("check"))
            assertNotEquals(r.getString("afterHash"),Mp3Stream.open(file).sourceRegion.hash(file))
            file.writeBytes(tag+audio.copyOf().also { it[510]=1 })
            assertEquals("CONTENT",inspect().getString("check"))
            file.writeBytes(tag.copyOf().also { it[21]=83 }+audio)
            check(file.setLastModified(stamp))
            assertEquals("CONTENT",inspect().getString("check"))
            item.put("proof","0".repeat(64))
            assertEquals("HISTORY",inspect().getString("check"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun standaloneBackupAfterReinstallRestoresAbsentFrameWithFreshUndo() {
        val dir=Files.createTempDirectory("portable").toFile()
        try {
            val companion=dir.resolve("first")
            val host=dir.resolve("host")
            val stage=dir.resolve("stage").apply { mkdir() }
            val file=dir.resolve("song.mp3")
            val frame="TPE4".toByteArray()+byteArrayOf(0,0,0,6,0,0,0)+"North".toByteArray()
            val tag=byteArrayOf(73,68,51,4,0,0,0,0,0,16)+frame
            val audio=byteArrayOf(-1,-5,-112,0)+ByteArray(80000)
            file.writeBytes(tag+audio)
            val layout=Mp3Stream.open(file).sourceRegion
            val r=record().put("regionV1",JSONArray(listOf(0L,layout.prefix,layout.audioBytes,0L)))
                .put("stamp",file.lastModified()).put("afterHash",layout.hash(file)).put("state","verified")
                .put("fields",JSONArray(listOf("Remixer"))).put("remaining",JSONArray(listOf("Remixer")))
                .put("rawBefore",JSONObject().put("Remixer",JSONObject.NULL))
                .put("rawAfter",JSONObject().put("Remixer","North"))
            r.getJSONArray("after").put(6,"2022")
            val path=r.getString("path")
            val track=TagAuditTrack("987","song.mp3","new","new","new","new","new","new",2022,
                testWriteProof=TagTestTransaction.hash(path.toByteArray()))
            TagLedger.save(companion,TagLedger.encode(r))
            TagLedger.save(host.resolve("1"),TagLedger.encode(r))
            val backup=ByteArrayOutputStream()
            TagLedger.export(companion,backup)
            check(companion.deleteRecursively() && host.deleteRecursively())
            TagPortableRestore.unpack(stage,backup.toByteArray().inputStream()) { _,_-> }
            fun review(vararg tracks:TagAuditTrack)=TagPortableRestore.review(stage,tracks.toList())
            assertTrue(review(track.copy(testWriteProof="moved")).plans.isEmpty())
            assertTrue(review(track,track.copy(key="88")).plans.isEmpty())
            assertTrue(review(track.copy(title="external")).plans.isEmpty())
            val plan=review(track).plans.single()
            assertEquals(987L,plan.edit.id)
            assertFalse(plan.proof().has("patch"))
            assertFalse(plan.proof().has("path"))
            val edit=TagApplyJson.decode(TagApplyJson.encode(listOf(plan.edit),true),true).single()
            val raw=TagPortableRestore.validate(plan.proof(),edit)
            assertEquals("",raw.getValue("Remixer"))
            file.writeBytes(tag.copyOf().also { it[21]=83 }+audio)
            assertThrows(IllegalStateException::class.java) {
                TagPortableRestore.checkImage(plan.proof(),true,layout.hash(file))
            }
            file.writeBytes(tag+audio)
            val live=Mp3Stream.open(file)
            val ids=setOf("TPE4")
            val freshPatch=live.patch(ids)
            val candidate=live.apply(TagDiagnosticId3.parse(TagDiagnosticId3.setRemixer(live.sample(false),emptyList())),ids)
            val (old,next)=candidate.verifiedRegions(ids,freshPatch)
            TagPortableRestore.checkImage(plan.proof(),true,old)
            candidate.replace(old,next,file.lastModified(),true)
            assertEquals("",Mp3Stream.open(file).display("TPE4"))
            Mp3Stream.open(file).restorePlan(ids,freshPatch).replace(next,old,file.lastModified(),true)
            assertArrayEquals(tag+audio,file.readBytes())
            assertFalse(companion.exists() || host.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun portableSelectionRejectsPendingAmbiguousAndUndoneEntries() {
        val r=record().put("state","verified")
        r.getJSONArray("after").put(6,"2022")
        val track=TagAuditTrack("987","song.mp3","new","new","new","new","new","new",2022,
            testWriteProof=TagTestTransaction.hash(r.getString("path").toByteArray()))
        assertEquals("old",TagPortableRestore.plan(listOf(r),track).raw["Title"])
        assertTrue(runCatching { TagPortableRestore.plan(listOf(r),track,TagApplyPolicy.checkerFields(true)) }.isFailure)
        val other=record()
        assertTrue(runCatching { TagPortableRestore.plan(listOf(r,other),track) }.isFailure)
        other.put("state","verified")
        assertTrue(runCatching { TagPortableRestore.plan(listOf(r,other),track) }.isFailure)
        other.put("time",1235L).put("step",1).put("source",r.getString("op")).put("batch",r.getString("batch"))
            .put("remaining",JSONArray()).put("beforeHash",r.getString("afterHash"))
        assertTrue(runCatching { TagPortableRestore.plan(listOf(r,other),track) }.isFailure)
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

    @Test fun retryRequiresConsistentFileAndIndexAndTreatsChangedPeersSeparately() {
        for(fileBefore in listOf(true,false)) for(indexBefore in listOf(true,false)) {
            val decision=TagRetryPolicy.decide(fileBefore,indexBefore,!fileBefore,!indexBefore,true,true,false)
            if(fileBefore!=indexBefore) assertNull(decision)
            else assertEquals(if(fileBefore) "reverted" else "verified",decision!!.state)
        }
        assertNull(TagRetryPolicy.decide(false,false,false,false,true,true,true))
        assertEquals("archived",TagRetryPolicy.decide(true,true,false,false,false,true,false)!!.state)
        assertNull(TagRetryPolicy.decide(true,true,false,false,false,false,false))
        assertNull(TagRetryPolicy.decide(false,false,true,true,false,true,false))
        assertEquals("archived",TagRetryPolicy.decide(false,false,true,true,false,true,true)!!.state)
        assertNull(TagRetryPolicy.decide(true,false,false,true,false,true,true))
    }

    @Test fun archiveRetainsInterruptedReceiptWithoutClaimingRollbackOrUndo() {
        val dir=java.nio.file.Files.createTempDirectory("archive").toFile()
        try {
            val r=record()
            val original=TagLedger.encode(r)
            TagLedger.save(dir,original)
            TagLedger.save(dir,TagLedger.encode(r.put("state","archived")))
            val archived=TagLedger.read(dir,r.getString("op"))
            assertArrayEquals(original,TagLedger.encode(TagLedger.pendingImage(archived)))
            val change=TagFileHistory.changes(listOf(archived)).single()
            assertFalse(change.pending)
            assertFalse(change.available)
            assertEquals(TagFileHistory.Status.ARCHIVED,change.status)
            assertTrue(runCatching { TagLedger.save(dir,original) }.isFailure)
            assertTrue(runCatching { TagLedger.decode(TagLedger.encode(r.put("step",1))) }.isFailure)
        } finally { dir.deleteRecursively() }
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
