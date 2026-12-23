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
    @Test fun preserveLegacyNamesAndRestoreMissingYears() {
        val existing="Example\u0081"
        val source=baseline.toMutableList().also { it[1]=existing }
        val request=edit(values=mapOf("Artist" to "$existing; New")).copy(filename="A\u009c.mp3",indexed=source)
        TagApplyPolicy.checked(listOf(request))
        rejected { TagApplyPolicy.checked(listOf(request.copy(filename="A\n.mp3"))) }
        rejected { TagApplyPolicy.checked(listOf(request.copy(replacements=mapOf("Artist" to "New\u0081")))) }
        for(year in listOf("0","13","1899")) {
            val item=edit(values=mapOf("Year" to year))
            rejected { TagApplyPolicy.checked(listOf(item)) }
            TagApplyPolicy.checked(listOf(item),restore=true)
        }
        rejected { TagApplyPolicy.checked(listOf(edit(values=mapOf("Year" to "-1"))),restore=true) }
        TagApplyPolicy.checked(listOf(edit(values=mapOf("Album" to "","Genre" to ""))))
    }
    @Test fun groupsKeepRollbackAndPartialDistinct() {
        fun category(state:String)=TagBatchReport.Issue("a.mp3",state,"Album","1").category
        assertEquals("Album",category("skipped"))
        assertEquals("Partially applied",category("partial"))
        assertEquals("Rolled back",category("rolled-back"))
    }

    @Test fun directApplyCanOnlyNarrowTheConfirmedFields() {
        val fields=setOf("Artist","Year","Album","Album artist")
        assertEquals(fields,TagApplyPolicy.allowedFields(fields,emptySet()))
        assertEquals(setOf("Artist"),TagApplyPolicy.allowedFields(fields,setOf("Year","Album artist")))
        assertEquals(setOf("Artist","Year"),TagApplyPolicy.allowedFields(fields,setOf("Album")))
        assertTrue(TagApplyPolicy.allowedFields(setOf("Year"),setOf("Year")).isEmpty())
        rejected { TagApplyPolicy.allowedFields(fields,setOf("Title")) }
        rejected { TagApplyPolicy.allowedFields(setOf("Path"),emptySet()) }
    }
    @Test fun recoveryRequiresIsolatedArtistConflict() {
        val actual=baseline.toMutableList().apply { set(1,"Other") }
        assertTrue(TagApplyPolicy.artistOnly(actual,baseline))
        assertFalse(TagApplyPolicy.artistOnly(baseline,baseline))
        assertFalse(TagApplyPolicy.artistOnly(actual.dropLast(1),baseline))
        for(i in baseline.indices.filter { it!=1 }) {
            assertFalse(TagApplyPolicy.artistOnly(actual.toMutableList().apply { set(i,"Unrelated") },baseline))
        }
        assertTrue(TagApplyPolicy.sameArtistNames("One; Two","two; ONE; One"))
        assertFalse(TagApplyPolicy.sameArtistNames("One; Two","One"))
        assertFalse(TagApplyPolicy.sameArtistNames("One",""))
        assertEquals("different expected=2 actual=1",TagApplyPolicy.artistDifference("One; Two","One"))
        assertEquals("duplicates expected=2 actual=1",TagApplyPolicy.artistDifference("One; One","One"))
    }
    @Test fun recentPreviewsExpireAndOnlyMatchExactPlans() {
        val cache=TagApplyPolicy.PreviewCache<TagApplyPolicy.Edit,String>()
        cache.remember(edit(),"first",1)
        assertNull(cache.lookup(edit(values=mapOf("Title" to "Another")),2))
        assertEquals("first",cache.lookup(edit(),300001))
        assertNull(cache.lookup(edit(),300002))
        for(i in 1L..33L) cache.remember(edit(i),"new",4)
        assertNull(cache.lookup(edit(),5))
        assertEquals("new",cache.lookup(edit(2),5))
        cache.forget(edit(2))
        assertNull(cache.lookup(edit(2),5))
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
