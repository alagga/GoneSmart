package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditGenrePolicyTest {
    private fun track(genre: String) = TagAuditTrack("1", "Song.mp3", "Song", "Artist", "Album", genre)

    @Test fun fourthExportSpellingAndRecognizedStyles() {
        for ((old, expected) in mapOf("Progessive House" to "Progressive House",
            "Prgoressive House" to "Progressive House", "Melbourne Boumce" to "Melbourne Bounce",
            "Handup" to "Hands Up", "Electrónica" to "Electronic")) {
            val finding = TagAuditGenrePolicy.inspect(track(old))!!
            assertEquals(expected, finding.proposed)
            assertEquals(TagAuditConfidence.CLEAR_TEXT, finding.confidence)
        }
        for (genre in listOf("Tribal House", "Eurodance", "Psychedelic Trance", "Brazilian Bass",
            "Melodic Dubstep", "Funky / Groove / Jackin' House", "Hard Dance/uk Hardcore")) {
            val finding = TagAuditGenrePolicy.inspect(track(genre))
            assertTrue(genre, finding == null || finding.proposed != null)
        }
        assertNull(TagAuditGenrePolicy.inspect(track("House, Progressive, Electronic, Dance"))!!.proposed)
    }

    @Test fun existingLegitimateGenresAreNotMissing() {
        for (genre in listOf("Dance", "Classic Rock", "German Hip-hop", "Rap Metal",
            "Soundtrack", "Melodic House & Techno", "Singer/Songwriter", "R&B")) {
            val finding = TagAuditGenrePolicy.inspect(track(genre))
            assertTrue(genre, finding == null || finding.proposed != null)
        }
    }

    @Test fun multilingualAndMultiValueGenresNormalizeWithoutLosingInformation() {
        val cases = mapOf("Танцевальная Музыка" to "Dance", "Рок" to "Rock",
            "Танцевальная Музыка, Поп" to "Dance; Pop", "Electro & Dance" to "Electro; Dance",
            "Dance, Trance" to "Dance; Trance", "House / Progressive House" to "House; Progressive House",
            "Dance; Dance" to "Dance", "Melodic House & Techno; Melodic House & Techno" to "Melodic House & Techno")
        for ((old, expected) in cases) {
            val f = TagAuditGenrePolicy.inspect(track(old))!!
            assertEquals(old, expected, f.proposed)
            assertEquals(old, TagAuditConfidence.CLEAR_TEXT, f.confidence)
        }
    }

    @Test fun reportedSpellingAndMixedPromoPatterns() {
        for ((old, expected) in mapOf("Progresive House" to "Progressive House",
            "Рrogressive House" to "Progressive House", "Future Bass / Trap / Dusbtep" to "Future Bass; Trap; Dubstep",
            "Pop/rock/musicfire.in" to "Pop; rock", "Dance, Music, Pop" to "Dance; Pop",
            "Electrohouse" to "Electro House", "ポップ" to "Pop")) {
            val f = TagAuditGenrePolicy.inspect(track(old))!!
            assertEquals(old, expected, f.proposed)
            assertEquals(TagAuditConfidence.CLEAR_TEXT, f.confidence)
        }
        assertNull(TagAuditGenrePolicy.inspect(track("Clapcrate.com"))!!.proposed)
    }

    @Test fun unknownAndPromoGenreNeverSilentlyDiscarded() {
        for (value in listOf("Speeeedy Edm", "Other", "House; Unverified genre", "Music", "Dabstep.ru")) {
            val f = TagAuditGenrePolicy.inspect(track(value))!!
            assertNull(value, f.proposed)
            assertEquals(TagAuditConfidence.REVIEW, f.confidence)
        }
    }

    @Test fun providerAllowsKnownStylesWithoutChangingAutoDjPolicy() {
        assertEquals(listOf("future bass", "classic rock"), TagAuditGenrePolicy.providerGenres(listOf(
            LastFmGenreTag("Future Bass", 99), LastFmGenreTag("Classic Rock", 50),
            LastFmGenreTag("seen live", 100), LastFmGenreTag("Other", 100))))
    }
}
