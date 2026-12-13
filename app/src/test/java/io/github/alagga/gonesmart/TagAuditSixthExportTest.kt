package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditSixthExportTest {
    private fun t(artist:String,title:String="Song",filename:String="$artist - $title.mp3",key:String="1") =
        TagAuditTrack(key,filename,title,artist,"Album","House")
    @Test fun corroboratedCommaListIsSafeButGenuineCommaNameIsNotSplit() {
        val row=t("Ezequiel Arias, Spencer Brown","SF to Cordoba (Extended Mix)")
        val evidence=TagAuditArtistEvidence(listOf(row,t("Spencer Brown",key="2")))
        val f=TagAuditPolicy.inspect(row,evidence).single { it.field=="Artist" }
        assertEquals("Ezequiel Arias; Spencer Brown",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
        val compound=t("Tyler, The Creator")
        assertEquals(TagAuditConfidence.REVIEW,TagAuditPolicy.inspect(compound).single { it.field=="Artist" }.confidence)
        val knownCompound=TagAuditArtistEvidence(listOf(compound,compound.copy(key="2")))
        assertFalse(TagAuditPolicy.inspect(compound,knownCompound).any { it.field=="Artist" })
    }
    @Test fun editionSuffixesRequireKnownFullArtistOrCompound() {
        for ((label,expected) in mapOf("Avicii's Encore Remix" to "Avicii","Avicii Encore Bootleg" to "Avicii","Avicii Killer Remix" to "Avicii",
            "Riva Starr Paradise Garage Remix" to "Riva Starr","MYNC Stadium Remix" to "MYNC",
            "Eric Prydz Private Remix" to "Eric Prydz","Twinsick Full Remix" to "Twinsick",
            "NEFFEX Festival Trap Remix" to "NEFFEX","Dash Berlin Ultra Miami Rework" to "Dash Berlin",
            "Sultan + Shepard Echoes Of Life Remix" to "Sultan + Shepard")) {
            val row=t("Original","Song ($label)")
            val evidence=TagAuditArtistEvidence(listOf(row,t(expected,key="2")))
            val result=TagAuditPolicy.inspect(row,evidence)
            assertEquals(label,expected,result.single { it.field=="Remixer" }.proposed)
            assertEquals(label,TagAuditConfidence.CLEAR_TEXT,result.single { it.field=="Remixer" }.confidence)
            assertEquals("Original; $expected",result.single { it.field=="Artist" }.proposed)
        }
        val row=t("Original","Song (Prince Fatty Remix)")
        val evidence=TagAuditArtistEvidence(listOf(row,t("Prince",key="2")))
        assertEquals("Prince Fatty",TagAuditPolicy.inspect(row,evidence).single { it.field=="Remixer" }.proposed)
    }
    @Test fun literalCompilationFilenameCanCleanTitleWithoutVerifyingArtist() {
        val row=t("Various Artists","Unlisted Artist - Track (Extended Mix).mp3",
            "Unlisted Artist - Track (Extended Mix).mp3")
        val findings=TagAuditPolicy.inspect(row)
        assertEquals("Track (Extended Mix)",findings.single { it.field=="Title" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,findings.single { it.field=="Title" }.confidence)
        assertEquals(TagAuditConfidence.REVIEW,findings.single { it.field=="Artist" }.confidence)
    }
    @Test fun knownSecondPerformerIsNotAnEditionModifier() {
        val row=t("Original","Song (Cheat Codes Goldhouse Remix)")
        val evidence=TagAuditArtistEvidence(listOf(row,t("Cheat Codes",key="2"),t("Goldhouse",key="3")))
        assertEquals("Cheat Codes Goldhouse",TagAuditPolicy.inspect(row,evidence).single { it.field=="Remixer" }.proposed)
    }
    @Test fun knownNumericArtistAndUnknownMarker() {
        val row=t("Original","Don’t You Feel It (Sub Focus & 1991 Remix)")
        val evidence=TagAuditArtistEvidence(listOf(row,t("Sub Focus",key="2"),t("1991",key="3")))
        assertEquals("Sub Focus; 1991",TagAuditPolicy.inspect(row,evidence).single { it.field=="Remixer" }.proposed)
        val unresolved=TagAuditPolicy.inspect(row,TagAuditArtistEvidence(listOf(row,t("Sub Focus",key="2"))))
            .single { it.field=="Remixer" }
        assertEquals("Sub Focus & 1991",unresolved.proposed)
        assertEquals(TagAuditConfidence.REVIEW,unresolved.confidence)
        val collaboration=t("Original","Song (Cc.K Meets Rocco Remix)")
        val known=TagAuditArtistEvidence(listOf(collaboration,t("Cc.K",key="2"),t("Rocco",key="3")))
        assertEquals("Cc.K; Rocco",TagAuditPolicy.inspect(collaboration,known).single { it.field=="Remixer" }.proposed)
        assertNull(TagAuditPolicy.inspect(t("Original","Song (?? Bootleg)")).single { it.field=="Remixer" }.proposed)
    }
}
