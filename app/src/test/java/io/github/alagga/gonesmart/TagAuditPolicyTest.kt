package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAuditPolicyTest {
    private fun track(title: String = "Song", artist: String = "Artist", album: String = "Album",
        genre: String = "house", filename: String = "Artist - Song.mp3") =
        TagAuditTrack("key", filename, title, artist, album, genre)

    @Test fun quotedMixUsesKnownArtistAndPreservesFeature() {
        val catalog=listOf("Avicii","Negin","Another Artist","Second Artist").mapIndexed { i,name ->
            track(artist=name).copy(key="catalog-$i")
        }
        val song=track("Derezzed (feat. Negin) [Avicii 'So Amazing' Mix]","Daft Punk")
        val findings=TagAuditPolicy.inspect(song,TagAuditArtistEvidence(catalog+song))
        assertEquals("Avicii",findings.single { it.field=="Remixer" }.proposed)
        assertEquals(setOf("Daft Punk","Negin","Avicii"),
            findings.single { it.field=="Artist" }.proposed!!.split("; ").toSet())
        val known=catalog.map { it.artist }.toSet()
        for((version,owner) in listOf("Avicii’s ‘Tour’ Mix" to "Avicii",
            "Avicii 'Another Version' Mix" to "Avicii","Second Artist “New Edition” Mix" to "Second Artist",
            "Another Artist & Avicii 'New Edition' Mix" to "Another Artist & Avicii")) {
            assertEquals(owner,TagAuditRemixRules.fromTitle("Track ($version)",known::contains)?.name)
        }
        for(label in listOf("Original Mix","Extended Mix","Unknown 'Sun' Mix",
            "Avicii & Unknown 'Sun' Mix","Avicii 'Sun' Mix] [Second Artist 'Moon' Mix")) {
            assertNull(TagAuditRemixRules.fromTitle("Track [$label]",known::contains))
        }
    }

    @Test fun explicitFeatureDoesNotAppendDuplicateToAnAggregate() {
        val t = track(title = "Collide (feat. Nino Lucarelli)", artist = "Helix, Nino Lucarelli")
        val evidence = TagAuditArtistEvidence(listOf(t, t.copy(key = "peer")))
        val finding = TagAuditPolicy.inspect(t, evidence).single { it.field == "Artist" }
        assertEquals("Helix; Nino Lucarelli", finding.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, finding.confidence)
        val ambiguous = track(title = "Always on my mind (feat. Thandi)", artist = "Avaion & Thandi")
        val ambiguousEvidence = TagAuditArtistEvidence(listOf(ambiguous, ambiguous.copy(key = "peer")))
        val review = TagAuditPolicy.inspect(ambiguous, ambiguousEvidence).single { it.field == "Artist" }
        assertNull(review.proposed)
        assertEquals(TagAuditConfidence.REVIEW, review.confidence)
    }

    @Test fun genericOfficialIsNotRemixerEvenWhenInCatalogue() {
        val t = track(title = "Kiss Me Again (Official Remix)")
        val findings = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(listOf(t, track(artist = "Official").copy(key = "peer"))))
        assertNull(findings.single { it.field == "Remixer" }.proposed)
        assertFalse(findings.any { it.field == "Artist" && it.proposed?.contains("Official") == true })
    }

    @Test fun reportedVersionSuffixesAndFilenameEvidence() {
        val known = listOf("Deadmau5", "Far out", "Don Diablo", "Skrillex", "Kygo")
            .mapIndexed { i, name -> track(artist = name).copy(key = "cat$i") }
        val cases = mapOf("Song (Deadmau5 Remix Version 1)" to "Deadmau5",
            "Song (Far out Remix Edit 2010)" to "Far out",
            "Song (Don Diablo Remix Audio)" to "Don Diablo",
            "Song (Extended Skrillex Bootleg)" to "Skrillex",
            "Wait - Kygo Remix (2024 Edit)" to "Kygo",
            "Song (Tiesto and Ken Loi Re-Remix)" to "Tiesto and Ken Loi")
        for ((title, name) in cases) {
            val row = track(title = title)
            assertEquals(title, name, TagAuditPolicy.inspect(row, TagAuditArtistEvidence(known + row))
                .single { it.field == "Remixer" }.proposed)
        }
        val row = track(title = "Good Morning", artist = "Grouplove",
            filename = "Grouplove - Good Morning (Madison Mars Remix).mp3")
        val result = TagAuditPolicy.inspect(row)
        assertEquals("Madison Mars", result.single { it.field == "Remixer" }.proposed)
        assertEquals(TagAuditConfidence.REVIEW, result.single { it.field == "Remixer" }.confidence)
        assertFalse(result.any { it.field == "Artist" && it.proposed?.contains("Madison Mars") == true })
        assertNull(TagAuditPolicy.inspect(row.copy(title = "Good Morning (Radio Edit)"))
            .single { it.field == "Remixer" }.proposed)
        assertFalse(TagAuditPolicy.inspect(track(title = "Riddle auf zwei Beinen", artist = "Mashup-Germany",
            filename = "Mashup-Germany - Riddle auf zwei Beinen.mp3")).any { it.field == "Remixer" })
    }

    @Test fun combineExistingReviewArtistWithExplicitRemixerWithoutPromotingUncertainty() {
        val t = track(title = "DJ Snake - Here Comes The Night (Antoine Delvig Remix).mp3",
            artist = "Various Artists", filename = "DJ Snake - Here Comes The Night (Antoine Delvig Remix).mp3")
        val result = TagAuditPolicy.inspect(t)
        assertEquals("Antoine Delvig", result.single { it.field == "Remixer" }.proposed)
        val artist = result.single { it.field == "Artist" }
        assertEquals("DJ Snake; Antoine Delvig", artist.proposed)
        assertEquals(TagAuditConfidence.REVIEW, artist.confidence)
        val peer = track(artist = "DJ Snake").copy(key = "peer")
        val corroborated = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(listOf(t,peer)))
        assertEquals(TagAuditConfidence.CLEAR_TEXT, corroborated.single { it.field == "Title" }.confidence)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, corroborated.single { it.field == "Artist" }.confidence)
    }

    @Test fun repeatedArtistCreditsDoNotHideMissingRemixer() {
        val t = track(title = "Fall In Line (ft. Nino Lucarelli) (Teamworx Remix)",
            artist = "Maximals; Maximals; Bout; Sovth; Bout; Sovth; Nino Lucarelli")
        val f = TagAuditPolicy.inspect(t).single { it.field == "Artist" }
        assertEquals("Maximals; Bout; Sovth; Nino Lucarelli; Teamworx",f.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT,f.confidence)
    }

    @Test fun cleanTrackHasNoFindings() {
        assertTrue(TagAuditPolicy.inspect(track()).isEmpty())
    }

    @Test fun explicitPromoSuffixKeepsVersion() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (DubVision Remix) [Free Download]"))
        val clean = findings.single { it.field == "Title" }
        assertEquals("Song (DubVision Remix)", clean.proposed)
        assertTrue(findings.any { it.field == "Remixer" && it.proposed == "DubVision" })
    }

    @Test fun explicitRemixerIsAppendedToArtistAsSafeProposal() {
        val findings = TagAuditPolicy.inspect(track(title = "Song (DubVision Remix)", artist = "Original; Featured"))
        val artist = findings.single { it.field == "Artist" }
        assertEquals("Original; Featured; DubVision", artist.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, artist.confidence)
        assertEquals("DubVision", findings.single { it.field == "Remixer" }.proposed)
    }

    @Test fun exportedVersionLabelsDoNotBecomeInventedArtistNames() {
        val known = listOf("Avicii", "EDX", "Albin Myers", "Lane 8", "Commercial Club Crew", "Daddy's Groove")
            .mapIndexed { i, artist -> track(artist = artist).copy(key = "catalog-" + i) }
        val cases = mapOf("Avicii's Replacer Remix" to "Avicii",
            "Avicii’s Parade Bootleg" to "Avicii", "Avicii Club Remix" to "Avicii",
            "Avicii Extended Remix" to "Avicii", "Avicii Remix Radio Edit" to "Avicii",
            "EDX's Miami Sunset Remix" to "EDX", "Albin Myers Radio Remix" to "Albin Myers",
            "Lane 8 Extended Remix" to "Lane 8", "Commercial Club Crew Remix" to "Commercial Club Crew",
            "Daddy's Groove Remix" to "Daddy's Groove")
        for ((label, expected) in cases) {
            val t = track(title = "Song (" + label + ")")
            val findings = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(known + t))
            assertEquals(label, expected, findings.single { it.field == "Remixer" }.proposed)
            assertEquals(label, TagAuditConfidence.CLEAR_TEXT, findings.single { it.field == "Remixer" }.confidence)
            assertEquals("Artist; " + expected, findings.single { it.field == "Artist" }.proposed)
        }
    }

    @Test fun unfamiliarEditionSuffixIsNotAutomaticallyGreen() {
        val t = track(title = "Song (Avicii Unfamiliar Edition Remix)")
        val known = track(artist = "Avicii").copy(key = "catalog")
        val finding = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(listOf(t, known))).single { it.field == "Remixer" }
        assertEquals("Avicii Unfamiliar Edition", finding.proposed)
        assertEquals(TagAuditConfidence.REVIEW, finding.confidence)
    }

    @Test fun completeCollaboratorsAndMultiwordNamesNeverTruncated() {
        val names = listOf("Avicii", "Philgood", "Alex Gaudino", "Jason Rooney", "Tom Geiss",
            "Mikael Weermets", "Johan Wedel", "Prince", "Oliver")
        val catalog = names.mapIndexed { i, name -> track(artist = name).copy(key = "cat" + i) }
        for ((label, expected) in mapOf("Avicii vs. Philgood" to "Avicii; Philgood",
            "Alex Gaudino & Jason Rooney" to "Alex Gaudino; Jason Rooney",
            "Tom Geiss vs. Mikael Weermets & Johan Wedel" to "Tom Geiss; Mikael Weermets; Johan Wedel")) {
            val t = track(title = "Song (" + label + " Remix)")
            val findings = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(catalog + t))
            assertEquals(expected, findings.single { it.field == "Remixer" }.proposed)
            assertEquals(TagAuditConfidence.CLEAR_TEXT, findings.single { it.field == "Remixer" }.confidence)
            assertEquals("Artist; " + expected, findings.single { it.field == "Artist" }.proposed)
        }
        for (name in listOf("Prince Fatty", "Oliver Huntemann", "Avicii & Unknown Collaborator")) {
            val t = track(title = "Song (" + name + " Remix)")
            assertEquals(name, TagAuditPolicy.inspect(t, TagAuditArtistEvidence(catalog + t))
                .single { it.field == "Remixer" }.proposed)
        }
    }

    @Test fun explicitMultiwordNameAndFilenameExtensionAreClear() {
        val t = track(title = "Song (M. Shinoda Remix)")
        assertEquals(TagAuditConfidence.CLEAR_TEXT, TagAuditPolicy.inspect(t).single { it.field == "Remixer" }.confidence)
        val f = track(title = "Waves.wav", filename = "Waves.wav")
        assertEquals("Waves", TagAuditPolicy.inspect(f).single { it.field == "Title" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, TagAuditPolicy.inspect(f).single { it.field == "Title" }.confidence)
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

    @Test fun youtubeChannelAndCombinedTitleAreReviewOnly() {
        val t = track(title = "Actual Artist – Song (DubVision Remix) [Official Music Video]",
            artist = "Upload Channel - Topic", filename = "Actual Artist - Song (DubVision Remix).mp3")
        val findings = TagAuditPolicy.inspect(t)
        assertEquals("Actual Artist; DubVision", findings.single { it.field == "Artist" }.proposed)
        assertEquals("Song (DubVision Remix)", findings.single { it.field == "Title" }.proposed)
        assertTrue(findings.filter { it.field == "Artist" || it.field == "Title" }.all { it.confidence == TagAuditConfidence.REVIEW })
        assertFalse(TagAuditPolicy.canLookup(t))
    }

    @Test fun filenameFallbackPreservesRemixAndDoesNotGuessMultipleDashes() {
        val good = TagAuditPolicy.inspect(track(title = "Unbekannt", artist = "None",
            filename = "Actual Artist – Song (Extended Mix).mp3"))
        assertEquals("Song (Extended Mix)", good.single { it.field == "Title" }.proposed)
        assertEquals("Actual Artist", good.single { it.field == "Artist" }.proposed)
        val ambiguous = TagAuditPolicy.inspect(track(title = "", artist = "",
            filename = "Artist - Song - Version.mp3"))
        assertTrue(ambiguous.filter { it.field in setOf("Artist", "Title") }.all { it.proposed == null })
    }

    @Test fun taskerDownloadMarkersPreserveVersionAndLegitimateNames() {
        for (marker in listOf("Offizielles Video", "HQ Audio", "Full Song", "Lyrics Video", "Official", "Audio", "Free", "Out Now!")) {
            val finding = TagAuditPolicy.inspect(track(title = "Song (Extended Mix) [$marker]"))
                .single { it.field == "Title" }
            assertEquals("Song (Extended Mix)", finding.proposed)
        }
        assertFalse(TagAuditPolicy.inspect(track(artist = "Above & Beyond",
            filename = "Above & Beyond - Song.mp3")).any { it.field == "Artist" })
        assertFalse(TagAuditPolicy.inspect(track(artist = "Earth, Wind & Fire",
            filename = "Earth, Wind & Fire - Song.mp3")).any { it.field == "Artist" })
        assertEquals("Artist; Guest", TagAuditPolicy.inspect(track(artist = "Artist feat. Guest",
            filename = "Artist feat. Guest - Song.mp3")).single { it.field == "Artist" }.proposed)
    }

    @Test fun liveArtistEvidenceProtectsCompoundNamesAndSuggestsKnownCollaborators() {
        val duo = track(artist = "A & B", filename = "A & B - Song.mp3")
        val soloA = track(artist = "A", filename = "A - Song.mp3")
        val soloB = track(artist = "B", filename = "B - Song.mp3")
        val separate = TagAuditArtistEvidence(listOf(duo, soloA, soloB))
        val finding = TagAuditPolicy.inspect(duo, separate).single { it.field == "Artist" }
        assertEquals("A; B", finding.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, finding.confidence)
        val whole = TagAuditArtistEvidence(listOf(duo, duo.copy(key = "other"), soloA, soloB))
        assertFalse(TagAuditPolicy.inspect(duo, whole).any { it.field == "Artist" })
        assertFalse(TagAuditPolicy.canLookup(duo, separate))
    }

    @Test fun knownCompoundRemixerStaysOneCredit() {
        val remix = track(title = "Song (Matisse & Sadko Remix)", artist = "Original")
        val known = track(artist = "Matisse & Sadko")
        val evidence = TagAuditArtistEvidence(listOf(remix, known))
        assertEquals("Original; Matisse & Sadko",
            TagAuditPolicy.inspect(remix, evidence).single { it.field == "Artist" }.proposed)
    }

    @Test fun expandedVideoMarkersAndVersionProtection() {
        for (marker in listOf("Offizielles Musikvideo", "Official Visualizer", "Official Musicvideo",
            "Download Now", "Stream/Download", "1080p", "4K")) {
            val finding = TagAuditPolicy.inspect(track(title = "Song (Extended Mix) [$marker]"))
                .single { it.field == "Title" }
            assertEquals("Song (Extended Mix)", finding.proposed)
        }
        for (title in listOf("Song (Radio Edit)", "Song (Original Mix)", "Song (Extended Mix)",
            "Song (Live)", "Song (VIP)")) {
            assertFalse(TagAuditPolicy.inspect(track(title = title)).any { it.field == "Title" })
        }
        assertEquals(TagAuditConfidence.REVIEW,
            TagAuditPolicy.inspect(track(title = "Song (Audio)")).single { it.field == "Title" }.confidence)
    }

    @Test fun matchingUsesSharedDownloadMarkersAndRejectsGenericRemixers() {
        val normalizer = TrackMetadataNormalizer()
        val result = normalizer.normalize("Artist", "Song (DubVision Remix) [Official Visualizer]")
        assertEquals("Song (DubVision Remix)", result.searchTitle)
        assertEquals(listOf("DubVision"), result.remixArtists)
        for (label in listOf("Remix", "Club Remix", "Extended Remix", "2025 Remix")) {
            val generic = normalizer.normalize("Artist", "Song ($label)")
            assertEquals("Song ($label)", generic.searchTitle)
            assertTrue(generic.remixArtists.isEmpty())
        }
    }

    @Test fun matchingAndAuditShareFeaturedArtistSyntaxButAuditPreservesTitle() {
        val t = track(title = "Song (feat. Guest) (Extended Mix)")
        val normalized = TrackMetadataNormalizer().normalize(t.artist, t.title)
        assertEquals(listOf("Guest"), normalized.featuredArtists)
        val findings = TagAuditPolicy.inspect(t)
        assertEquals("Artist; Guest", findings.single { it.field == "Artist" }.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, findings.single { it.field == "Artist" }.confidence)
        assertFalse(findings.any { it.field == "Title" })
    }

    @Test fun commaCreditsNormalizeWhenCorroboratedAndAmbiguousNamesStayReview() {
        val t = track(artist = "Artist, Guest", title = "Song (feat. Guest)", filename = "Artist, Guest - Song (feat. Guest).mp3")
        val finding = TagAuditPolicy.inspect(t).single { it.field == "Artist" }
        assertEquals("Artist; Guest", finding.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, finding.confidence)
        val ambiguous = track(artist = "Tyler, The Creator", filename = "Tyler, The Creator - Song.mp3")
        assertEquals(TagAuditConfidence.REVIEW, TagAuditPolicy.inspect(ambiguous).single { it.field == "Artist" }.confidence)
    }

    @Test fun featureCreditsExcludeVersionTextAndRetainRemixer() {
        val t = track(title = "When Love Takes Over (feat. Kelly Rowland - Extended Version)",
            artist = "David Guetta")
        val finding = TagAuditPolicy.inspect(t).single { it.field == "Artist" }
        assertEquals("David Guetta; Kelly Rowland", finding.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, finding.confidence)
        val n = TrackMetadataNormalizer().normalize(t.artist, t.title)
        assertEquals(listOf("Kelly Rowland"), n.featuredArtists)
        assertEquals("Extended Version", n.versionLabel)
        val r = track(title = "Song (Vice Remix feat. Pusha T)")
        val findings = TagAuditPolicy.inspect(r)
        assertEquals("Vice", findings.single { it.field == "Remixer" }.proposed)
        assertEquals("Artist; Vice; Pusha T", findings.single { it.field == "Artist" }.proposed)
    }

    @Test fun dashBeforeRemixIsNotEmbeddedArtist() {
        val t = track(title = "Midnight Dream - Kygo Remix.mp3", artist = "Kygo",
            filename = "Midnight Dream - Kygo Remix.mp3")
        val findings = TagAuditPolicy.inspect(t)
        assertFalse(findings.any { it.field == "Artist" && it.proposed == "Midnight Dream" })
        assertEquals("Midnight Dream - Kygo Remix", findings.single { it.field == "Title" }.proposed)
    }

    @Test fun explicitFeatureInArtistPreservesKnownCompound() {
        val t = track(artist = "Matisse & Sadko x Florentin feat. Sam Martin")
        val catalog = listOf("Matisse & Sadko", "Florentin", "Sam Martin").mapIndexed { i, name ->
            track(artist = name).copy(key = "known" + i)
        }
        val result = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(catalog + t)).single { it.field == "Artist" }
        assertEquals("Matisse & Sadko; Florentin; Sam Martin", result.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, result.confidence)
    }

    @Test fun whitespaceCleanupDoesNotRemoveLegitimateUnderscores() {
        assertEquals("Some Say", TagAuditPolicy.inspect(track(title = "Some  Say"))
            .single { it.field == "Title" }.proposed)
        assertFalse(TagAuditPolicy.inspect(track(artist = "i_o")).any { it.proposed == "i o" })
    }

    @Test fun matchingRecognizesMissingPlaceholderAndPreservesKnownCompound() {
        val normalizer = TrackMetadataNormalizer { setOf("Earth, Wind & Fire") }
        assertEquals(listOf("Earth, Wind & Fire"), normalizer.normalize("Earth, Wind & Fire", "Song").artists)
        assertEquals("Actual Artist", normalizer.normalize("Unknown Artist", "Actual Artist - Song").searchArtist)
    }

    @Test fun suspiciousAlbumIsNotAutomaticallyDeleted() {
        val finding = TagAuditPolicy.inspect(track(album = "Speedy EDM 2026")).single()
        assertEquals(TagAuditConfidence.REVIEW, finding.confidence)
        assertEquals("", finding.proposed)
        assertTrue(finding.remove)
    }

    @Test fun onlyWholePromotionalAlbumsCanBeRemoved() {
        for (album in listOf("Speedy EDM", "Free Download", "Official Audio", "https://example.com/album")) {
            val finding = TagAuditPolicy.inspect(track(album = album)).single { it.field == "Album" }
            assertTrue(finding.remove)
        }
        for (album in listOf("Speedy EDM Classics", "Free Download Stories", "Live", "Official")) {
            assertFalse(TagAuditPolicy.inspect(track(album = album)).any { it.remove })
        }
    }

    @Test fun commaWithKnownCompoundAndExplicitRemixerIsSafe() {
        val t = track(artist = "Original, Matisse & Sadko", title = "Song (Matisse & Sadko Remix)")
        val catalog = listOf("Original", "Matisse & Sadko").mapIndexed { i, name ->
            track(artist = name).copy(key = "cat$i")
        }
        val result = TagAuditPolicy.inspect(t, TagAuditArtistEvidence(catalog + t)).single { it.field == "Artist" }
        assertEquals("Original; Matisse & Sadko", result.proposed)
        assertEquals(TagAuditConfidence.CLEAR_TEXT, result.confidence)
        val whole = track(artist = "Earth, Wind & Fire")
        val evidence = TagAuditArtistEvidence(listOf(whole, whole.copy(key = "other"),
            track(artist = "Earth").copy(key = "a"), track(artist = "Wind & Fire").copy(key = "b")))
        assertFalse(TagAuditPolicy.inspect(whole, evidence).any { it.field == "Artist" })
    }

    @Test fun missingMetadataNeverPromotedToClear() {
        val findings = TagAuditPolicy.inspect(track(title = "", artist = "", genre = ""))
        assertTrue(findings.map { it.field }.containsAll(listOf("Title", "Artist", "Genre")))
        assertTrue(findings.all { it.confidence == TagAuditConfidence.REVIEW })
        assertFalse(TagAuditPolicy.canLookup(track(title = "")))
    }

    @Test fun unrecognizedGenreIsOnlyReview() {
        val finding = TagAuditPolicy.inspect(track(genre = "Unverified genre")).single()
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
