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
