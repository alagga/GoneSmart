package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditPolicyTest {
    private fun track(title: String = "Song", artist: String = "Artist", album: String = "Album",
        genre: String = "house", filename: String = "Artist - Song.mp3") =
        TagAuditTrack("key", filename, title, artist, album, genre)

    @Test fun cleanTrackHasNoFindings() {
        assertTrue(TagAuditPolicy.inspect(track()).isEmpty())
    }

    @Test fun explicitPromoSuffixKeepsVersion() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (DubVision Remix) [Free Download]"))
        val clean = findings.single { it.confidence == TagAuditConfidence.CLEAR_TEXT }
        assertEquals("Song (DubVision Remix)", clean.proposed)
        assertTrue(findings.any { it.field == "Remixer" && it.confidence == TagAuditConfidence.REVIEW })
    }

    @Test fun missingRemixerIsAppendedToArtistForReviewOnly() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (DubVision Remix)", artist = "Original; Featured"))
        val artist = findings.single { it.field == "Artist" }
        assertEquals("Original; Featured; DubVision", artist.proposed)
        assertEquals(TagAuditConfidence.REVIEW, artist.confidence)
        assertEquals("DubVision", findings.single { it.field == "Remixer" }.proposed)
    }

    @Test fun existingRemixerIsNotDuplicated() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (DubVision Remix)", artist = "Original; dubvision"))
        assertFalse(findings.any { it.field == "Artist" })
    }

    @Test fun compoundRemixerIsNotSplitOrAppendedWithoutReview() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (Matisse & Sadko Remix)", artist = "Original"))
        assertNull(findings.single { it.field == "Artist" }.proposed)
        assertEquals("Matisse & Sadko", findings.single { it.field == "Remixer" }.proposed)
        assertFalse(TagAuditPolicy.inspect(track(title = "Song (Matisse & Sadko Remix)",
            artist = "Original; Matisse & Sadko")).any { it.field == "Artist" })
    }

    @Test fun genericRemixHasNoInventedArtist() {
        for (title in listOf("Song (Remix)", "Song (Club Remix)", "Song (2025 Remix)")) {
            val findings = TagAuditPolicy.inspect(track(title = title))
            assertFalse(findings.any { it.field == "Artist" })
            assertNull(findings.single { it.field == "Remixer" }.proposed)
        }
    }

    @Test fun suspiciousAlbumIsNotAutomaticallyDeleted() {
        val finding = TagAuditPolicy.inspect(track(album = "Speedy EDM 2026")).single()
        assertEquals(TagAuditConfidence.REVIEW, finding.confidence)
        assertNull(finding.proposed)
    }

    @Test fun missingMetadataNeverPromotedToClear() {
        val findings = TagAuditPolicy.inspect(track(title = "", artist = "", genre = ""))
        assertTrue(findings.map { it.field }.containsAll(listOf("Title", "Artist", "Genre")))
        assertTrue(findings.all { it.confidence == TagAuditConfidence.REVIEW })
        assertFalse(TagAuditPolicy.canLookup(track(title = "")))
    }

    @Test fun unrecognizedGenreIsOnlyReview() {
        val finding = TagAuditPolicy.inspect(track(genre = "Big Room")).single()
        assertEquals(TagAuditConfidence.REVIEW, finding.confidence)
        assertNull(finding.proposed)
    }

    @Test fun communityGenreFiltersNonMusicAndNeverClaimsCertainty() {
        val finding = TagAuditPolicy.genreSuggestion(track(genre = ""), listOf(
            LastFmGenreTag("seen live", 100), LastFmGenreTag("progressive house", 75),
            LastFmGenreTag("techno", 0)))
        assertEquals("progressive house", finding?.proposed)
        assertEquals(TagAuditConfidence.REVIEW, finding?.confidence)
        assertNull(TagAuditPolicy.genreSuggestion(track(), listOf(LastFmGenreTag("house", 90))))
    }
}
