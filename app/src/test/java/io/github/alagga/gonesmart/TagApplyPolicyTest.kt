package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagApplyPolicyTest {
    private val baseline = listOf("Title","Artist","Album","Album artist","","House","2020")
    private val digest = "a".repeat(64)
    private fun edit(id:Long=1, values:Map<String,String> = mapOf("Title" to "New title")) =
        TagApplyPolicy.Edit(id,"Track.mp3",digest,baseline,values)
    private fun rejected(block:()->Unit) {
        try { block(); fail("Expected validation failure") } catch (_:IllegalArgumentException) { }
    }
    @Test fun selectedOnlyAndMultiRemixer() {
        val changes=mapOf("Remixer" to "Remi; 第二","Artist" to "Artist; Remi")
        assertEquals(changes,TagApplyPolicy.checked(listOf(edit(values=changes))).single().replacements)
        assertEquals("",TagApplyPolicy.checked(listOf(edit(values=mapOf("Genre" to "")))).single().replacements["Genre"])
    }
    @Test fun rejectsDuplicateAndOversizedBatches() {
        rejected { TagApplyPolicy.checked(listOf(edit(),edit())) }
        rejected { TagApplyPolicy.checked(listOf(edit(),edit(2),edit(3))) }
        rejected { TagApplyPolicy.checked(emptyList()) }
    }
    @Test fun rejectsUnchangedUnknownFieldInvalidYearAndPath() {
        rejected { TagApplyPolicy.checked(listOf(edit(values=mapOf("Title" to "Title")))) }
        rejected { TagApplyPolicy.checked(listOf(edit(values=mapOf("Filename" to "Other.mp3")))) }
        rejected { TagApplyPolicy.checked(listOf(edit(values=mapOf("Year" to "1900")))) }
        rejected { TagApplyPolicy.checked(listOf(edit(values=mapOf("Artist" to "")))) }
        rejected { TagApplyPolicy.checked(listOf(edit().copy(filename="../Track.mp3"))) }
        rejected { TagApplyPolicy.checked(listOf(edit().copy(digest="wrong"))) }
    }
    @Test fun manualEditorUsesTheExactIndexedTrackAndNeverInventsAProposal() {
        val track=TagAuditTrack("7","copy.mp3","Title","Artist","Album","House","Album artist",
            "Composer",2020,rawRemixer="Remix Artist")
        val expected=listOf("Title","Artist","Album","Album artist","Composer","House","2020","Remix Artist")
        TagApplyPolicy.fields.forEachIndexed { index,field ->
            val item=TagApplyPolicy.manualField(track,field)
            assertEquals(TagReviewPolicy.Key("7",field),item.key)
            assertTrue(item.manualOnly)
            assertEquals(expected[index],item.finding.before)
            assertNull(item.finding.proposed)
            assertFalse(TagAiReviewPolicy.eligible(item,null))
        }
        val manual=TagApplyPolicy.manualField(track,"Artist")
        val scanned=manual.copy(manualOnly=false)
        assertEquals(listOf(manual),TagReviewPolicy.withManualFields(emptyList(),listOf(manual)))
        assertEquals(listOf(scanned),TagReviewPolicy.withManualFields(listOf(scanned),listOf(manual)))
        rejected { TagApplyPolicy.manualField(track,"Path") }
    }

    @Test fun proofBindsBytesAndPath() {
        val bytes=byteArrayOf(1,2,3)
        val a=TagApplyPolicy.proof("/music/Tests/Track.mp3",bytes)
        assertEquals(a,TagApplyPolicy.proof("/music/Tests/Track.mp3",bytes))
        assertNotEquals(a,TagApplyPolicy.proof("/other/Tests/Track.mp3",bytes))
        assertNotEquals(a,TagApplyPolicy.proof("/music/Tests/Track.mp3",byteArrayOf(1,2,4)))
    }

    @Test fun nonMp3AndMissingScanProofAreReadOnlyBeforeSelection() {
        val track=TagAuditTrack("7","copy.MP3","Title","Artist","Album","Genre",testWriteProof=digest)
        assertNull(TagApplyPolicy.readOnlyReason(track))
        assertFalse(TagApplyPolicy.unsupportedFormat(track.copy(testWriteProof=null)))
        for(name in listOf("song.m4a","song.M4A","song.mp3.flac","track.ogg","file")) {
            assertTrue(TagApplyPolicy.unsupportedFormat(track.copy(filename=name)))
        }
        assertNotNull(TagApplyPolicy.readOnlyReason(track.copy(filename="copy.flac")))
        assertNotNull(TagApplyPolicy.readOnlyReason(track.copy(testWriteProof=null)))
    }
}
