package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditSeventhExportTest {
    private fun row(artist:String,title:String,filename:String="$artist - $title.mp3",key:String="1") =
        TagAuditTrack(key,filename,title,artist,"Album","House")
    @Test fun explicitTrailingLinksAndPromotionsAreRemovedWithoutLosingVersion() {
        for (suffix in listOf("[www.ZippyDownload.org]","(www.MusicDjsMp3.Com)","www.Klubowa-Muza.net",
            "@ WwW.Vitan-Club.Net","by www.RadioFLy.ws","DEEPDJ.ORG","DANCEDJ.CLUB",
            "[OUT NOW] by Spinnin' Records","[FREE DOWNLOAD!] by","[Premiere - Free]")) {
            val raw="Song (Extended Mix) $suffix"
            val r=row("Artist",raw)
            val finding=TagAuditPolicy.inspect(r).single { it.field=="Title" }
            assertEquals(suffix,"Song (Extended Mix)",finding.proposed)
            assertEquals(suffix,TagAuditConfidence.CLEAR_TEXT,finding.confidence)
        }
        val legitimate=row("Artist","The Website (Live)")
        assertFalse(TagAuditPolicy.inspect(legitimate).any { it.field=="Title" })
        val middle=row("Artist","www.example.com Is A Song")
        assertFalse(TagAuditPolicy.inspect(middle).any { it.field=="Title" && it.confidence==TagAuditConfidence.CLEAR_TEXT })
    }
    @Test fun compilationLinkIsRemovedFromBothTitleAndArtistEvidence() {
        val file="Julian Calor - Freedom [www.ZippyDownload.org].mp3"
        val r=row("Various Artists",file,file)
        val catalogue=TagAuditArtistEvidence(listOf(r,row("Julian Calor","Other",key="2")))
        val f=TagAuditPolicy.inspect(r,catalogue)
        assertEquals("Freedom",f.single { it.field=="Title" }.proposed)
        assertEquals("Julian Calor",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Artist" }.confidence)
    }
    @Test fun uniqueSpacingAliasDoesNotSplitTheGroup() {
        val r=row("Original","Song (W & W Remix)")
        val catalogue=TagAuditArtistEvidence(listOf(r,row("W&W","Other",key="2")))
        val f=TagAuditPolicy.inspect(r,catalogue)
        assertEquals("W&W",f.single { it.field=="Remixer" }.proposed)
        assertEquals("Original; W&W",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Remixer" }.confidence)
    }
    @Test fun bareAmpOnlyResolvedWhenSupportedByCatalogue() {
        val file="Florian Picasso amp Raiden - Hanabi.mp3"
        val r=row("Various Artists",file,file)
        val catalogue=TagAuditArtistEvidence(listOf(r,row("Florian Picasso","Other",key="2"),row("Raiden","Other",key="3")))
        assertEquals("Florian Picasso; Raiden",TagAuditPolicy.inspect(r,catalogue).single { it.field=="Artist" }.proposed)
        assertNull(TagAuditPolicy.inspect(r).single { it.field=="Artist" }.proposed)
    }
    @Test fun numberedLiteralFilenameAndAmbiguousReverseAreProtected() {
        val f="1. Y.O.N.A.S..mp3"
        val r=row("Yonas",f,f)
        val title=TagAuditPolicy.inspect(r).single { it.field=="Title" }
        assertEquals("Y.O.N.A.S.",title.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,title.confidence)
        val reversed="Sentido (Original Mix) - Steve Angello.mp3"
        val x=row("Various Artists",reversed,reversed,key="4")
        val evidence=TagAuditArtistEvidence(listOf(x,row("Steve Angello","Other",key="5")))
        val findings=TagAuditPolicy.inspect(x,evidence)
        assertEquals("Sentido (Original Mix)",findings.single { it.field=="Title" }.proposed)
        assertEquals("Steve Angello",findings.single { it.field=="Artist" }.proposed)
    }
    @Test fun pollutedEmbeddedArtistDoesNotSurviveConfirmedRecovery() {
        val r=row("Mesto - Step Up Your Game Dancedj.club","Mesto - Step Up Your Game DANCEDJ.CLUB",
            "Mesto - Step Up Your Game DANCEDJ.CLUB.mp3")
        val evidence=TagAuditArtistEvidence(listOf(r,row("Mesto","Other",key="2")))
        val f=TagAuditPolicy.inspect(r,evidence)
        assertEquals("Step Up Your Game",f.single { it.field=="Title" }.proposed)
        assertEquals("Mesto",f.single { it.field=="Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Artist" }.confidence)
    }
    @Test fun ordinarySpacesAreNeverEnoughToInferCollaboration() {
        val r=row("Original","Song (Prince Unlisted Remix)")
        val evidence=TagAuditArtistEvidence(listOf(r,row("Prince","Other",key="2"),row("Unlisted","Other",key="3")))
        val f=TagAuditPolicy.inspect(r,evidence).single { it.field=="Remixer" }
        assertEquals("Prince Unlisted",f.proposed)
        assertEquals(TagAuditConfidence.REVIEW,f.confidence)
    }
    @Test fun doubledWhitespaceCanRestoreOnlyProvenComponents() {
        val r=row("Original","Song (Erick Morillo   Eddie Thoneick Bootleg Mix)")
        val evidence=TagAuditArtistEvidence(listOf(r,row("Erick Morillo","Other",key="2"),row("Eddie Thoneick","Other",key="3")))
        val f=TagAuditPolicy.inspect(r,evidence).single { it.field=="Remixer" }
        assertEquals("Erick Morillo; Eddie Thoneick",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
    }
    @Test fun repeatedSingleNameCreditsAreNotTruncatedOrBlindlySplit() {
        val r=row("Artist","Song (Beau Collins Remix)")
        val other=row("Other","Different (Beau Collins Remix)",key="2")
        val catalogue=TagAuditArtistEvidence(listOf(r,other,row("Beau","Other",key="3")))
        val f=TagAuditPolicy.inspect(r,catalogue).single { it.field=="Remixer" }
        assertEquals("Beau Collins",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
        val compound=row("Original","Song (Unlisted A & Unlisted B Remix)")
        val c=TagAuditPolicy.inspect(compound).single { it.field=="Remixer" }
        assertEquals("Unlisted A & Unlisted B",c.proposed)
        assertEquals(TagAuditConfidence.REVIEW,c.confidence)
    }
}
