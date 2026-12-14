package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditCatalogueEvidenceTest {
    private fun row(artist:String,title:String,filename:String="$artist - $title.mp3",album:String="Album",key:String="1") =
        TagAuditTrack(key,filename,title,artist,album,"House")

    @Test fun albumArtistEvidenceUsesWholeIndexedNameNotInferredFragments() {
        val remix=row("Primary","Track (Duo A & Duo B Remix)")
        val other=row("Guest","Independent",key="2").copy(albumArtist="Duo A & Duo B")
        val e=TagAuditArtistEvidence(listOf(remix,other))
        val f=TagAuditPolicy.inspect(remix,e).single { it.field=="Remixer" }
        assertEquals("Duo A & Duo B",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
        assertNull(e.canonicalName("Duo A",remix))
        assertNull(e.canonicalName("Duo B",remix))
    }

    @Test fun punctuationAliasIsUniqueAndCatalogueBacked() {
        val r=row("Primary","Track (Mr Name & Partner Remix)")
        val known=row("Mr. Name & Partner","Independent",key="2")
        val e=TagAuditArtistEvidence(listOf(r,known))
        assertEquals("Mr. Name & Partner",e.canonicalName("Mr Name & Partner",r))
        val conflicting=row("Mr Name & Partner","Other",key="3")
        val conflicts=TagAuditArtistEvidence(listOf(r,known,conflicting))
        assertEquals("Mr Name & Partner",conflicts.canonicalName("Mr Name & Partner",r))
    }

    @Test fun compilationFamilyRequiresEvidenceInTargetVolume() {
        fun imported(name:String,title:String,album:String,key:String)=row("Various Artists","$name - $title.mp3","$name - $title.mp3",album,key)
        val established=(1..2).flatMap { v ->
            (1..5).flatMap { i ->
                listOf(imported("Artist $v $i","Song $v $i","Collection Vol. $v","i$v-$i"),
                    row("Artist $v $i","Independent $v $i",key="k$v-$i"))
            }
        }
        val a=imported("Artist 1 1","New Song","Collection Vol. 3","a")
        val b=imported("Fresh Performer","Fresh Song","Collection Vol. 3","b")
        val c=imported("Fresh Unknown","Other Song","Collection Vol. 4","c")
        val e=TagAuditArtistEvidence(established+listOf(a,b,c))
        assertTrue(e.trustedLiteralImport(b))
        assertFalse(e.trustedLiteralImport(c))
        assertEquals(TagAuditConfidence.CLEAR_TEXT,TagAuditPolicy.inspect(b,e).single { it.field=="Artist" }.confidence)
    }

    @Test fun exactRecordingPeerCorrectsTitleButDoesNotAuthorizeArtistReplacement() {
        val r=row("Uploader","Performer feat. Guest - Song (Extended Mix)",
            "Performer feat. Guest - Song (Extended Mix).mp3",key="a")
        val peer=row("Performer; Guest","Song (Extended Mix)",key="b")
        val e=TagAuditArtistEvidence(listOf(r,peer))
        val f=TagAuditPolicy.inspect(r,e)
        assertEquals("Song (Extended Mix)",f.single { it.field=="Title" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Title" }.confidence)
        assertEquals("Performer; Guest",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.REVIEW,f.single { it.field=="Artist" }.confidence)
        assertFalse(e.matchesIndexedRecording(r,"Song (Radio Edit)",listOf("Performer","Guest")))
    }

    @Test fun truncatedRoleImportKeepsFullPrimaryAndRecordingVersion() {
        val r=row("Editor","Performer - Complete Recording Title (Editor and Partner Remix)",
            "01 Performer - Complete Recording.mp3",key="a")
        val known=row("Performer","Independent",key="b")
        val editor=row("Editor","Independent",key="c")
        val partner=row("Partner","Independent",key="d")
        val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,known,editor,partner)))
        assertEquals("Complete Recording Title (Editor and Partner Remix)",f.single { it.field=="Title" }.proposed)
        assertEquals("Performer; Editor; Partner",f.single { it.field=="Artist" }.proposed)
    }

    @Test fun numberInArtistNameIsNotStripped() {
        val r=row("2 Unlimited","2 Unlimited - Track (Extended Mix)","2 Unlimited - Track (Extended Mix).mp3")
        val f=TagAuditPolicy.inspect(r)
        assertEquals("Track (Extended Mix)",f.single { it.field=="Title" }.proposed)
        assertFalse(f.any { it.field=="Artist" })
    }

    @Test fun numberedAlbumTitleWithInternalDashIsNotAnArtistPair() {
        val r=row("Band","First Song - (Remix)","03 First Song - (Remix).mp3")
        assertFalse(TagAuditPolicy.inspect(r).any { it.field=="Artist" || it.field=="Title" })
    }

    @Test fun numberedCompilationUsesProvenImportStructure() {
        fun imported(name:String,title:String,key:String)=row("VA","$name - $title",
            "01 $name - $title.mp3","Collection Vol. 12",key)
        val established=(1..4).flatMap { i -> listOf(imported("Performer $i","Track $i","i$i"),
            row("Performer $i","Independent $i",key="k$i")) }
        val fresh=imported("Fresh Performer","Fresh Track","new")
        val e=TagAuditArtistEvidence(established+fresh)
        assertTrue(e.trustedLiteralImport(fresh))
        val f=TagAuditPolicy.inspect(fresh,e)
        assertEquals("Fresh Performer",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Artist" }.confidence)
        assertEquals("Fresh Track",f.single { it.field=="Title" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Title" }.confidence)
    }

    @Test fun genericStyleAndEditionNeverBecomeInferredArtistNames() {
        val r=row("Primary","Song (Known Artist 6AM Remix)")
        val known=row("Known Artist","Independent",key="2")
        val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,known))).single { it.field=="Remixer" }
        assertEquals("Known Artist",f.proposed)
        val style=row("Primary","Song (Extended Techno Remix)")
        val genreName=row("Techno","Independent",key="3")
        assertNull(TagAuditPolicy.inspect(style,TagAuditArtistEvidence(listOf(style,genreName))).single { it.field=="Remixer" }.proposed)
    }

    @Test fun independentRoleEvidenceDoesNotConfirmAnEditionSuffix() {
        val a=row("Primary","Track (Known Artist Paradise Garage Remix)",key="a")
        val b=row("Other","Other Track (Known Artist Paradise Garage Remix)",key="b")
        val known=row("Known Artist","Independent",key="c")
        val e=TagAuditArtistEvidence(listOf(a,b,known))
        assertFalse(e.independentRoleName("Known Artist Paradise Garage",a))
        assertEquals("Known Artist",TagAuditPolicy.inspect(a,e).single { it.field=="Remixer" }.proposed)
    }
}
