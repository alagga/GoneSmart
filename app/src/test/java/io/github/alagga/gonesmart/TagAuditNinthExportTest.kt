package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditNinthExportTest {
    private fun row(artist:String,title:String,file:String="$artist - $title.mp3",album:String="Album",key:String="1") =
        TagAuditTrack(key,file,title,artist,album,"House")
    @Test fun compilationFormatRecoversNewLiteralArtistButNotUnprovenCompound() {
        val album="Collection Vol. 9"
        fun imported(name:String,title:String,key:String)=row("Various Artists","$name - $title.mp3","$name - $title.mp3",album,key)
        val known=(1..4).flatMap { n -> listOf(imported("Artist $n","Track $n","i$n"),row("Artist $n","Other $n",key="k$n")) }
        val fresh=imported("Fresh Name","Fresh song","new")
        val evidence=TagAuditArtistEvidence(known+fresh)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,TagAuditPolicy.inspect(fresh,evidence).single { it.field=="Artist" }.confidence)
        assertEquals(TagAuditConfidence.REVIEW,TagAuditPolicy.inspect(fresh).single { it.field=="Artist" }.confidence)
        val unknown=imported("Unknown A & Unknown B","New song","compound")
        assertFalse(TagAuditPolicy.inspect(unknown,TagAuditArtistEvidence(known+fresh+unknown)).any {
            it.field=="Artist" && it.confidence==TagAuditConfidence.CLEAR_TEXT
        })
    }
    @Test fun distinctRolePartnersCanSupportParticipantWithoutSplittingKnownGroups() {
        val r=row("Original","Song (Fresh Name & Partner C Remix)",key="c")
        val a=row("Other","One (Fresh Name & Partner A Remix)",key="a")
        val b=row("Other","Two (Fresh Name & Partner B Remix)",key="b")
        val c=row("Partner C","Independent",key="pc")
        // Unverified ampersand fragments alone do not establish identity.
        val ambiguous=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,a,b,c))).single { it.field=="Remixer" }
        assertEquals("Fresh Name & Partner C",ambiguous.proposed)
        assertEquals(TagAuditConfidence.REVIEW,ambiguous.confidence)
        val evidence=TagAuditArtistEvidence(listOf(r,a,b,c,row("Partner A","Independent A",key="pa"),row("Partner B","Independent B",key="pb")))
        val f=TagAuditPolicy.inspect(r,evidence).single { it.field=="Remixer" }
        assertEquals("Fresh Name; Partner C",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
    }
    @Test fun explicitCollaborationWithOneKnownNameAndCorroboratedFilename() {
        val r=row("Original","Song (Known Artist vs. New Artist Remix)")
        val known=row("Known Artist","Other",key="k")
        val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,known))).single { it.field=="Remixer" }
        assertEquals("Known Artist; New Artist",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
        val ambiguous=row("Original","Song (Known Artist & New Artist Remix)")
        assertEquals(TagAuditConfidence.REVIEW,TagAuditPolicy.inspect(ambiguous,TagAuditArtistEvidence(listOf(ambiguous,known))).single { it.field=="Remixer" }.confidence)
    }
    @Test fun catalogueDuoNamesStayWholeEvenWithOtherPartners() {
        val a=row("Original","Song (Fiction A & Fiction B Remix)",key="a")
        val b=row("Another","Other (Fiction A & Fiction B, Third Artist Remix)",key="b")
        val c=row("Third Artist","Different recording",key="c")
        val unindexed=TagAuditPolicy.inspect(a,TagAuditArtistEvidence(listOf(a,b,c))).single { it.field=="Remixer" }
        assertEquals("Fiction A & Fiction B",unindexed.proposed)
        assertEquals(TagAuditConfidence.REVIEW,unindexed.confidence)
        val indexed=row("Fiction A & Fiction B","Independent recording",key="d")
        val f=TagAuditPolicy.inspect(a,TagAuditArtistEvidence(listOf(a,b,c,indexed))).single { it.field=="Remixer" }
        assertEquals("Fiction A & Fiction B",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
    }
    @Test fun literalEditorDoesNotGetDiscarded() {
        val file="Known Performer - Track (Editor Edit).mp3"
        val r=row("Editor",file,file,key="a")
        val known=row("Known Performer","Other track",key="b")
        val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,known)))
        assertEquals("Track (Editor Edit)",f.single { it.field=="Title" }.proposed)
        assertEquals("Known Performer; Editor",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Artist" }.confidence)
    }
    @Test fun ambiguousReversedImportNeverSuggestsSongAsArtist() {
        val r=row("Uploader123","Song Name - Known Performer - [HQ]","Song Name - Known Performer.mp3")
        val evidence=TagAuditArtistEvidence(listOf(r,row("Known Performer","Other track",key="b")))
        val f=TagAuditPolicy.inspect(r,evidence)
        assertEquals("Song Name",f.single { it.field=="Title" }.proposed)
        assertEquals(TagAuditConfidence.REVIEW,f.single { it.field=="Title" }.confidence)
        assertEquals("Known Performer; Uploader123",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.REVIEW,f.single { it.field=="Artist" }.confidence)
    }
    @Test fun genericDashMixIsNotAnArtistTitlePair() {
        val r=row("Original","Hurricane (feat. Guest) - 4AM Drive Mix","Hurricane (feat. Guest) - 4AM Drive Mix.mp3")
        assertFalse(TagAuditPolicy.inspect(r).any { it.field=="Title" })
    }
    @Test fun additionalKnownDownloadArtifactsAreStripped() {
        for (domain in listOf("4clubbers.com.pl","djwitek.prv.pl","drunkenbeat.net","music-team.net","online-audio-converter.com","facebook.com/djrobsonmichel")) {
            val raw="Song (Extended Mix) ($domain).mp3"
            assertEquals("Song (Extended Mix)",TagAuditTextCleanup.title(raw))
        }
        assertEquals("Song (Extended Mix)",TagAuditTextCleanup.title("Song (Extended Mix) Up for Miasto-muzyki.com"))
    }
}
