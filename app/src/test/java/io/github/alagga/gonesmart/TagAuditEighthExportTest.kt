package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditEighthExportTest {
    private fun row(artist:String,title:String,filename:String="$artist - $title.mp3",key:String="1") =
        TagAuditTrack(key,filename,title,artist,"Album","House")

    @Test fun legitimateNumberedTitleAndNamedDashRemixStayIntact() {
        val song=row("Bryan Adams","Hey Honey - I'm Packin' You In!","02 - Hey Honey - I'm Packin' You In!.mp3")
        assertFalse(TagAuditPolicy.inspect(song).any { it.field in setOf("Title","Artist") })
        val remix=row("Kygo","Wait - Kygo Remix (2024 Edit)","16 - Wait - Kygo Remix (2024 Edit).mp3")
        val f=TagAuditPolicy.inspect(remix)
        assertFalse(f.any { it.field in setOf("Artist","Title") })
        assertEquals("Kygo",f.single { it.field=="Remixer" }.proposed)
    }

    @Test fun exactPrimaryPrefixAndExplicitFeatureCanBeSafe() {
        val title="BUNT. ft. Sarah Miles - Pictures.mp3"
        val r=row("Bunt.",title,title)
        val f=TagAuditPolicy.inspect(r)
        assertEquals("Pictures",f.single { it.field=="Title" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Title" }.confidence)
        val artist=f.single { it.field=="Artist" }
        assertEquals("BUNT.; Sarah Miles",artist.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,artist.confidence)
    }

    @Test fun attachedDownloadSitesAndPlatformIdsNeverRemainInSafeTitle() {
        for (raw in listOf("Song (Extended Mix)Cmp3.eu.mp3",
            "Song (Extended Mix)(mp3strefa.pl).mp3","Song (Extended Mix)[Clubowe.pl].mp3",
            "Song (Extended Mix) [FREE DOWNLOAD]_259802605_soundcloud.mp3",
            "Song (Extended Mix) [OUT NOW!] [2_4].mp3")) {
            val r=row("Artist",raw,raw)
            val f=TagAuditPolicy.inspect(r).single { it.field=="Title" }
            assertEquals(raw,"Song (Extended Mix)",f.proposed)
            assertEquals(raw,TagAuditConfidence.CLEAR_TEXT,f.confidence)
        }
        assertEquals("Song (Extended Mix)Example.fm",TagAuditTextCleanup.title("Song (Extended Mix)Example.fm"))
    }

    @Test fun repeatedExplicitCreditsSupportNamesButNotBlindAmpersandSplits() {
        val first=row("Original","First (Chutneystylez Vs. Wakesun Bootleg)",key="a")
        val second=row("Other","Second (Chutneystylez vs Wakesun Bootleg Mix)",key="b")
        val evidence=TagAuditArtistEvidence(listOf(first,second))
        val f=TagAuditPolicy.inspect(first,evidence)
        assertEquals("Chutneystylez; Wakesun",f.single { it.field=="Remixer" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.single { it.field=="Remixer" }.confidence)
        assertEquals("Original; Chutneystylez; Wakesun",f.single { it.field=="Artist" }.proposed)
        val sameSong=TagAuditArtistEvidence(listOf(first,first.copy(key="copy")))
        assertEquals(TagAuditConfidence.REVIEW,TagAuditPolicy.inspect(first,sameSong).single { it.field=="Remixer" }.confidence)
        val a=row("Original","First (Unlisted A & Unlisted B Remix)",key="a")
        val b=row("Other","Second (Unlisted A & Unlisted B Remix)",key="b")
        val unknownDuo=TagAuditPolicy.inspect(a,TagAuditArtistEvidence(listOf(a,b))).single { it.field=="Remixer" }
        assertEquals("Unlisted A & Unlisted B",unknownDuo.proposed)
        assertEquals(TagAuditConfidence.REVIEW,unknownDuo.confidence)
    }

    @Test fun repeatedExplicitPrimaryAndFeatureNamesCorroborateLiteralImport() {
        val a=row("Various Artists","Vanze - First.mp3","Vanze - First.mp3","a")
        val b=row("Original","Second (Vanze Remix)",key="b")
        val evidence=TagAuditArtistEvidence(listOf(a,b))
        val f=TagAuditPolicy.inspect(a,evidence).single { it.field=="Artist" }
        assertEquals("Vanze",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
        val duplicate=TagAuditArtistEvidence(listOf(a,a.copy(key="copy")))
        assertEquals(TagAuditConfidence.REVIEW,TagAuditPolicy.inspect(a,duplicate).single { it.field=="Artist" }.confidence)
    }

    @Test fun sameTrackDiacriticVariantDoesNotAppendDuplicateRemixer() {
        val r=row("Fusion Groove Orchestra; Steve Lucas; Liêm","If Only I Could (feat. Steve Lucas) - Liem Remix")
        val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r)))
        assertEquals("Liêm",f.single { it.field=="Remixer" }.proposed)
        assertFalse(f.any { it.field=="Artist" })
        val distinct=row("Liem","Other recording",key="b")
        assertEquals("Liem",TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,distinct))).single { it.field=="Remixer" }.proposed)
    }

    @Test fun quotedAndPluralPossessiveEditionNamesAreNotArtists() {
        val known=row("Dzeko & Torres","Other recording",key="b")
        for (label in listOf("Dzeko & Torres 'Sunset' Remix","Dzeko And Torres’ Digital Dreamin Remix")) {
            val r=row("Original","Song ($label)")
            val f=TagAuditPolicy.inspect(r,TagAuditArtistEvidence(listOf(r,known))).single { it.field=="Remixer" }
            assertEquals("Dzeko & Torres",f.proposed)
        }
    }
}
