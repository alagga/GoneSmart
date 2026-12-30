package io.github.alagga.gonesmart

import java.io.*
import java.util.zip.*
import org.junit.Assert.*
import org.junit.Test

class TagReviewSessionTest {
    private val t=TagAuditTrack("9","file.mp3","Title","Artist","Album","Genre",folder="/Music",year=2020,
        rawRemixer="Original",testWriteProof="proof")
    private val key=TagReviewPolicy.Key("9","Remixer")
    private val row=TagReviewSession.Row(t,emptyList(),TagAuditLookupPolicy.Query("Artist","Title","local"))
    private val session=TagReviewSession.Snapshot(listOf(row),listOf(row),setOf("Title","Artist"),TagReviewPolicy.Category.SELECTED,
        15,-6,emptySet(),emptySet(),emptyMap(),emptyMap(),emptyMap(),"")
    @Test fun legacyReviewNeverRestoresForeignDraftsOrSolvedCounts() {
        val genre=TagReviewPolicy.Key(t.key,"Genre")
        val keys=setOf(key,genre)
        val mixed=row.copy(written=setOf("Genre","Title"),alreadyCurrent=setOf("Genre"))
        val s=session.copy(rows=listOf(mixed),base=listOf(mixed),selected=keys,manual=keys.associateWith { "New" })
        val metadata=TagReviewSession.scoped(s,false)
        assertEquals(setOf(key),metadata.selected)
        assertEquals(setOf(key),metadata.manual.keys)
        assertEquals(setOf("Title"),metadata.rows.single().written)
        assertTrue(metadata.rows.single().alreadyCurrent.isEmpty())
        val genres=TagReviewSession.scoped(s,true)
        assertEquals(setOf(genre),genres.selected)
        assertEquals(setOf(genre),genres.manual.keys)
        assertEquals(setOf("Genre"),genres.base.single().written)
    }

    @Test fun onlyExplicitlyIgnoredKeepSurvivesRescan() {
        for(field in listOf("Title","Genre")) {
            val k=TagReviewPolicy.Key(t.key,field)
            val item=row.copy(findings=listOf(TagAuditFinding(field,"old","new","check",TagAuditConfidence.REVIEW)))
            val keep=TagAiReviewPolicy.Draft(k,null,"no edits",true)
            fun retained(d:TagAiReviewPolicy.Draft,ignored:Set<TagReviewPolicy.Key> = setOf(k))=
                TagReviewSession.retainedIgnores(session.copy(rows=listOf(item),ai=mapOf(k to d),ignored=ignored),listOf(item))
            assertEquals(setOf(k),retained(keep))
            assertTrue(retained(keep,emptySet()).isEmpty())
            assertTrue(retained(keep.copy(solved=false)).isEmpty())
            assertTrue(retained(keep.copy(value="replacement")).isEmpty())
        }
    }

    @Test fun rescanRetainsOnlyIdenticalLocalDecisionsIncludingAfterUndo() {
        val titleKey=TagReviewPolicy.Key(t.key,"Title")
        val restored=row.restored(mapOf("Title" to "Title (Radio.fm)"))
        val previous=session.copy(rows=listOf(restored),ignored=setOf(titleKey))
        val f=restored.findings.single().copy(reason="Local check",confidence=TagAuditConfidence.CLEAR_TEXT)
        val fresh=restored.copy(findings=listOf(f))
        fun keep(r:TagReviewSession.Row)=TagReviewSession.retainedIgnores(previous,listOf(r))
        assertEquals(setOf(titleKey),keep(fresh))
        assertTrue(keep(fresh.copy(track=fresh.track.copy(testWriteProof="another"))).isEmpty())
        assertTrue(keep(fresh.copy(findings=listOf(f.copy(before="different")))).isEmpty())
        assertTrue(keep(fresh.copy(findings=listOf(f.copy(proposed="different")))).isEmpty())
        assertTrue(TagReviewSession.retainedIgnores(previous.copy(ignored=emptySet()),listOf(fresh)).isEmpty())
    }

    @Test fun restartRetriesOnlyInterruptedInspectionAndPreservesEarlierChecks() {
        val tracks=listOf(t.copy(key="1"),t,t.copy(key="2"))
        assertEquals(listOf("9","1","2"),TagScanCheck.priority(tracks,setOf("9")).map { it.key })
        val scan=TagScanCheck.Inspection()
        fun request(song:Int)=org.json.JSONArray().put(org.json.JSONObject().put("song",song))
        var attempts=0
        val verified=scan.batch(request(9)) {
            TagAuditTransferPolicy.inspectWithReconnect {
                if(++attempts==1) throw TagAuditTransferPolicy.InspectionLost()
                request(9).apply { getJSONObject(0).put("check","MATCH") }.toString()
            }
        }
        assertEquals(2,attempts)
        assertEquals(0,scan.missed)
        val offline=scan.batch(request(1)) {
            TagAuditTransferPolicy.inspectWithReconnect<String> {
                attempts++
                throw TagAuditTransferPolicy.InspectionLost()
            }
        }
        assertEquals(4,attempts)
        assertEquals("OFFLINE",offline.getJSONObject(0).getString("check"))
        assertFalse(offline.getJSONObject(0).has("value"))
        val skipped=scan.batch(request(2)) { error("Repeated timeout") }
        assertEquals(2,skipped.getJSONObject(0).getInt("song"))
        assertEquals(2,scan.missed)
        assertEquals("MATCH",verified.getJSONObject(0).getString("check"))
        for(failure in listOf(InterruptedException(),IllegalStateException("protocol"))) {
            var calls=0
            val thrown=runCatching {
                TagAuditTransferPolicy.inspectWithReconnect<String> { calls++; throw failure }
            }.exceptionOrNull()
            assertSame(failure,thrown)
            assertEquals(1,calls)
        }
    }

    @Test fun compactScanBindsPathAndRetainsColumns() {
        val path="/storage/AB/Mix/José – 水.MP3"
        val data=org.json.JSONArray(listOf("11",path,"Song","Artist","Album","Genre","Various","Writer",2021))
        val t=TagScanWire.decode(org.json.JSONArray(data.toString()))
        assertEquals("José – 水.MP3",t.filename)
        assertEquals("/storage/AB/Mix",t.folder)
        assertEquals("11",t.key)
        assertEquals(listOf("Song","Artist","Album","Various","Writer","Genre","2021"),TagApplyPolicy.baseline(t))
        assertEquals(TagTestTransaction.hash(path.toByteArray()),t.testWriteProof)
        assertNull(TagScanWire.decode(data.put(1,path+".m4a")).testWriteProof)
        assertTrue(runCatching { TagScanWire.decode(data.put("unexpected")) }.isFailure)
    }

    @Test fun remixerCacheChecksIdentityAndRejectsDamage() {
        val file=File.createTempFile("remix","cache")
        try {
            val a="a".repeat(64)
            val b="b".repeat(64)
            val entry=TagRemixerCache.Entry(b,"Rémi; 東",true)
            val entries=mapOf(a to entry,b to entry.copy(text=""))
            TagRemixerCache.save(file,entries)
            assertEquals(entries,TagRemixerCache.read(file))
            assertTrue(TagRemixerCache.hit(entry,b,false))
            assertFalse(TagRemixerCache.hit(entry,a,false))
            assertFalse(TagRemixerCache.hit(entry,b,true))
            assertFalse(TagRemixerCache.hit(entry,null,false))
            file.writeBytes(file.readBytes().dropLast(1).toByteArray())
            assertTrue(TagRemixerCache.read(file).isEmpty())
        } finally { file.delete() }
    }

    @Test fun remixLabelsAndSiteOnlyTagsDoNotOverrideConflictingCredits() {
        val label="Tune (Nova River Remix)"
        assertTrue(TagAuditRemixRules.literalRemix("Nova River",label,label+".mp3"))
        assertFalse(TagAuditRemixRules.literalRemix("Nova River",label,"Tune.mp3"))
        assertFalse(TagAuditRemixRules.literalRemix("Nova River",label+" (Other Remix)",label))
        assertFalse(TagAuditRemixRules.literalRemix("Deep House","(Deep House Remix)","(Deep House Remix)"))
        val f=TagAuditFinding("Remixer","","Nova River","version",TagAuditConfidence.CLEAR_TEXT)
        fun checkValue(raw:String,proposal:TagAuditFinding=f)=TagScanCheck.reconcile(
            row.copy(findings=listOf(proposal)),raw,false,emptySet()).findings.single().confidence
        assertEquals(TagAuditConfidence.CLEAR_TEXT,checkValue("www.example.com"))
        assertEquals(TagAuditConfidence.CLEAR_TEXT,checkValue("TraxCrate.com"))
        assertEquals(TagAuditConfidence.CLEAR_TEXT,checkValue("North, South",f.copy(proposed="North; South")))
        assertEquals(TagAuditConfidence.REVIEW,checkValue("South, North",f.copy(proposed="North; South")))
        assertEquals(TagAuditConfidence.REVIEW,checkValue("Other; www.example.com"))
        assertEquals(TagAuditConfidence.REVIEW,checkValue("Other.Name"))
        assertEquals(TagAuditConfidence.REVIEW,checkValue("www.example.com",f.copy(confidence=TagAuditConfidence.REVIEW)))
    }

    @Test fun rescanUsesRealRemixerAndKeepsOtherFindings() {
        val proposal=TagAuditFinding("Remixer","","North; South","version",TagAuditConfidence.CLEAR_TEXT)
        val title=TagAuditFinding("Title","Title","Song","title",TagAuditConfidence.CLEAR_TEXT)
        val input=row.copy(findings=listOf(proposal,title))
        for((raw,legacy) in listOf("North; South" to false,"North/South" to true)) {
            val result=TagScanCheck.reconcile(input,raw,legacy,setOf("Remixer","Title"))
            assertEquals(listOf(title),result.findings)
            assertEquals(setOf("Remixer"),result.written)
            assertEquals(raw,result.track.rawRemixer)
            assertTrue(result.items.any { it.key.field=="Title" })
        }
        val changed=TagScanCheck.reconcile(input,"Other",false,emptySet())
        assertEquals("Other",changed.findings.first().before)
        assertEquals(TagAuditConfidence.REVIEW,changed.findings.first().confidence)
        val missing=TagScanCheck.reconcile(input,"",false,emptySet())
        assertEquals(TagAuditConfidence.CLEAR_TEXT,missing.findings.first().confidence)
        val unknown=TagScanCheck.reconcile(input,null,false,setOf("Remixer"))
        assertTrue(unknown.written.isEmpty())
        assertEquals(TagAuditConfidence.REVIEW,unknown.findings.first().confidence)
    }

    @Test fun privateReviewRoundTripPreservesOnlineAndManualDecisions() {
        val edited=row.copy(findings=listOf(TagAuditFinding("Title","Title","Song","online",TagAuditConfidence.REVIEW)))
        val file=File.createTempFile("gonesmart","snapshot")
        val drafts=mapOf(key to "Rémi; 東")
        val title=TagReviewPolicy.Key("9","Title")
        val s=session.copy(rows=TagReviewSession.withDrafts(listOf(edited),drafts),manual=drafts,selected=setOf(key),
            ignored=setOf(TagReviewPolicy.Key("9","Composer")),ai=mapOf(title to TagAiReviewPolicy.Draft(title,null,"Keep",true)),
            outcomes=mapOf("9" to "matched"))
        try {
            TagReviewSession.save(file,s)
            assertEquals(s,TagReviewSession.load(file))
            file.writeBytes(file.readBytes().dropLast(4).toByteArray())
            assertTrue(runCatching { TagReviewSession.load(file) }.isFailure)
        } finally { file.delete() }
    }
    private val line="""{"id":"9","field":"Remixer","filename":"file.mp3","artist":"Artist","title":"Title","album":"Album","before":"Original","manual":"New","selected":true,"category":"REVIEW"}"""
    private fun report(body:String):InputStream {
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use {
            it.putNextEntry(ZipEntry("tag-review.jsonl"))
            it.write(("""{"genreMode":false,"revision":"old","requested":["Title"]}"""+"\n"+body+"\n").toByteArray())
        }
        return output.toByteArray().inputStream()
    }
    @Test fun importMergesOnlyMatchingTracksWithoutChangingSource() {
        val imported=TagReviewSession.importZip(report(line+"\n"+line.replace("\"9\"","\"8\"")),session,false)
        assertEquals(1,imported.skipped)
        assertEquals(setOf(key),imported.snapshot.selected)
        assertEquals("New",imported.snapshot.manual[key])
        assertEquals(t,imported.snapshot.rows.single().track)
        assertTrue(session.selected.isEmpty())
    }
    @Test fun duplicateStaleAndWrongModeInputsLeaveOriginalUntouched() {
        for(body in listOf(line+"\n"+line,line.replace("Original","Stale"),line.replace("file.mp3","foreign.mp3"))) {
            assertTrue(runCatching { TagReviewSession.importZip(report(body),session,false) }.isFailure)
        }
        assertTrue(runCatching { TagReviewSession.importZip(report(line),session,true) }.isFailure)
        assertTrue(session.manual.isEmpty())
    }
    @Test fun notificationButtonsFollowQueueState() {
        assertEquals(listOf("Pause","Cancel"),OnlineAuditStatusPolicy.controls("RUNNING"))
        assertEquals(listOf("Resume","Cancel"),OnlineAuditStatusPolicy.controls("PAUSED"))
        assertTrue(OnlineAuditStatusPolicy.controls("COMPLETE").isEmpty())
    }

    @Test fun verifiedFieldsLeaveReviewAndSurviveResume() {
        val edited=row.copy(findings=listOf(
            TagAuditFinding("Title","Title","Updated","local",TagAuditConfidence.REVIEW),
            TagAuditFinding("Artist","Artist","Other","local",TagAuditConfidence.REVIEW)))
            .verified(mapOf("Title" to "Updated","Remixer" to "Kygo"))
        assertEquals("Updated",edited.track.title)
        assertEquals("Kygo",edited.track.rawRemixer)
        assertFalse(edited.items.any { it.key.field=="Title" })
        assertTrue(edited.items.any { it.key.field=="Artist" })
        val data=session.copy(rows=listOf(edited),base=listOf(edited),category=TagReviewPolicy.Category.SOLVED)
        val file=File.createTempFile("gonesmart","snapshot")
        try {
            TagReviewSession.save(file,data)
            assertEquals(data,TagReviewSession.load(file))
        } finally { file.delete() }
    }

    @Test fun currentTagsSurviveResumeAndUndoOnlyReopensTheAffectedField() {
        val prior=row.copy(findings=listOf(TagAuditFinding("Album","Album","Other","Check album",TagAuditConfidence.REVIEW)))
        val solved=prior.verified(mapOf("Remixer" to "Original"),current=true)
            .verified(mapOf("Title" to "Fixed","Artist" to "New artist"))
        val data=session.copy(rows=listOf(solved),base=listOf(solved),category=TagReviewPolicy.Category.SOLVED)
        val file=File.createTempFile("gonesmart","snapshot")
        try {
            TagReviewSession.save(file,data)
            val result=TagReviewSession.load(file).rows.single().restored(mapOf("Title" to "Title"))
            assertEquals(setOf("Remixer","Artist"),result.written)
            assertEquals(setOf("Remixer"),result.alreadyCurrent)
            assertEquals("Title",result.track.title)
            assertEquals("New artist",result.track.artist)
            assertTrue(result.items.any { it.key.field=="Album" })
            assertEquals(TagReviewPolicy.Category.REVIEW,result.items.single { it.key.field=="Title" }.category)
            assertTrue(result.verified(mapOf("Remixer" to "New")).alreadyCurrent.isEmpty())
        } finally { file.delete() }
    }
}
