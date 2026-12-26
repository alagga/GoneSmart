package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditGenrePolicyTest {
    private fun track(genre: String) = TagAuditTrack("1", "Song.mp3", "Song", "Artist", "Album", genre)

    @Test fun plausibleUnlistedNamesStayQuietEvenInMixedLists() {
        for(value in listOf("Glacial Wave","House; Glacial Wave","Neo-Folktronica; 2-Step",
            "夜の電子音楽","Glacial Wave (Live)","Post-Club & Wave","Dream/Cloud")) {
            assertNull(value,TagAuditGenrePolicy.inspect(track(value)))
        }
        for(value in listOf("", "Unknown", "Unverified genre", "???", "12345",
            "House; Other text www.site.com", "Glacial Wave; Free Download", "320 kbps", "House Speedy EDM")) {
            val result=checkNotNull(TagAuditGenrePolicy.inspect(track(value)))
            assertNull(value,result.proposed)
            assertFalse(result.remove)
        }
    }

    @Test fun preserveCustomStylesDuringDeterministicCleanup() {
        val raw="Glacial Wave; Progresive House; Glacial Wave"
        val finding=checkNotNull(TagAuditGenrePolicy.inspect(track(raw)))
        assertEquals("Glacial Wave; Progressive House",finding.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,finding.confidence)
        assertNull(TagAuditGenrePolicy.inspect(track(checkNotNull(finding.proposed))))
    }

    @Test fun independentLibraryStylesOnlySupportManualSplits() {
        val compound=track("Glacial Wave/Cloudstep")
        val own=TagAuditGenrePolicy.libraryStyles(listOf(compound))
        assertNull(TagAuditGenrePolicy.inspect(compound,own))
        val styles=TagAuditGenrePolicy.libraryStyles(listOf(compound,
            track("Glacial Wave; House").copy(key="2"),track("Cloudstep").copy(key="3")))
        val finding=checkNotNull(TagAuditGenrePolicy.inspect(compound,styles))
        assertEquals("Glacial Wave; Cloudstep",finding.proposed)
        assertEquals(TagAuditConfidence.REVIEW,finding.confidence)
        assertNull(TagAuditGenrePolicy.inspect(track("Glacial Wave; Cloudstep"),styles))
        assertTrue(TagAuditGenrePolicy.inspect(track("Free Download"),styles)!!.remove)
    }

    @Test fun fifthExportGenreAliasesAndUploaderMarkers() {
        for ((old,expected) in mapOf("Alternative & Rock & Indie Rock/rock Pop" to "Alternative; Rock; Indie Rock; Pop Rock",
            "Dancecore - Hands Up" to "Dancecore; Hands Up","Dance & Dj" to "Dance",
            "Club House/future House" to "Club House; future House",
            "Hip-hop / R'n'b" to "Hip Hop; R&B", "ドラムンベース" to "Drum and Bass",
            "Alternative& Electro" to "Alternative; Electro", "Dance - Indie Dance" to "Dance; Indie Dance")) {
            assertEquals(old,expected,TagAuditGenrePolicy.inspect(track(old))!!.proposed)
        }
        assertTrue(TagAuditGenrePolicy.inspect(track("Sharingdb.biz"))!!.remove)
        assertTrue(TagAuditGenrePolicy.inspect(track("Upload By - Dj Micheal (www.vn88.com)"))!!.remove)
        assertNull(TagAuditGenrePolicy.inspect(track("House, Progressive, Electronic, Dance"))!!.proposed)
    }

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
        assertTrue(TagAuditGenrePolicy.inspect(track("Clapcrate.com"))!!.remove)
    }

    @Test fun unknownAndPromoGenreNeverSilentlyDiscarded() {
        for (value in listOf("Other", "House; Unverified genre", "Music", "House Speedy EDM")) {
            val f = TagAuditGenrePolicy.inspect(track(value))!!
            assertNull(value, f.proposed)
            assertEquals(TagAuditConfidence.REVIEW, f.confidence)
        }
    }

    @Test fun explicitPromotionalOnlyGenreIsRemovableNotSafe() {
        for (raw in listOf("Speedy EDM","Speeeedy Edm","Dabstep.ru","Free Download","https://example.com/music/track","Speedy EDM; Other")) {
            val row = track(raw)
            val finding = TagAuditGenrePolicy.inspect(row)!!
            assertTrue(raw,finding.remove)
            assertEquals("",finding.proposed)
            assertEquals(TagReviewPolicy.Category.REMOVABLE,TagReviewPolicy.items(row,listOf(finding),setOf("Genre")).single { it.key.field == "Genre" }.category)
        }
        for (raw in listOf("Progressive House; Speedy EDM","House; https://example.com/music/track","House; Clapcrate.com")) {
            val finding = TagAuditGenrePolicy.inspect(track(raw))!!
            assertEquals(raw.substringBefore(';'),finding.proposed)
            assertFalse(finding.remove)
            assertEquals(TagAuditConfidence.CLEAR_TEXT,finding.confidence)
        }
        assertNull(TagAuditGenrePolicy.inspect(track("House; Speedy EDM; Unknown style"))!!.proposed)
    }

    @Test fun providerAllowsKnownStylesWithoutChangingAutoDjPolicy() {
        assertEquals(listOf("future bass", "classic rock"), TagAuditGenrePolicy.providerGenres(listOf(
            LastFmGenreTag("Future Bass", 99), LastFmGenreTag("Classic Rock", 50),
            LastFmGenreTag("seen live", 100), LastFmGenreTag("Other", 100))))
    }
}
