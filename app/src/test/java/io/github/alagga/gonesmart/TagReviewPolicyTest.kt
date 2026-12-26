package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagReviewPolicyTest {
    private val t = TagAuditTrack("1", "Song.mp3", "Song (Official Video)", "Artist", "", "Dance")
    private fun f(field: String, old: String, new: String?, confidence: TagAuditConfidence) =
        TagAuditFinding(field, old, new, "evidence", confidence)

    @Test fun cleanGenreOnlyCountsUnflaggedTracksWithoutOtherReviewState() {
        val key=TagReviewPolicy.Key(t.key,"Genre")
        // The album is missing but that is unrelated to the genre review.
        val clean=TagScanCheck.genreRow(t.copy(genre="Glacial Wave; House"))
        fun eligible(r:TagReviewSession.Row)=TagReviewPolicy.noGenreIssues(r,emptySet(),emptySet(),emptySet(),emptySet())
        assertTrue(eligible(clean))
        for(value in listOf("", "Unknown", "Free Download", "House; House", "Dusbtep"))
            assertFalse(value,eligible(TagScanCheck.genreRow(t.copy(genre=value))))
        assertFalse(eligible(clean.copy(track=t.copy(filename="file.m4a"))))
        assertFalse(eligible(clean.verified(mapOf("Genre" to "House"))))
        assertFalse(TagReviewPolicy.noGenreIssues(clean,setOf(key),emptySet(),emptySet(),emptySet()))
        assertFalse(TagReviewPolicy.noGenreIssues(clean,emptySet(),setOf(key),emptySet(),emptySet()))
        assertFalse(TagReviewPolicy.noGenreIssues(clean,emptySet(),emptySet(),setOf(key),emptySet()))
        assertFalse(TagReviewPolicy.noGenreIssues(clean,emptySet(),emptySet(),emptySet(),setOf(key)))
        assertFalse(TagReviewPolicy.canIgnore(TagReviewPolicy.Category.CLEAN))
    }

    @Test fun swipeOnlyIgnoresVisibleFieldsAndRestoresExactSelection() {
        fun item(name:String)=TagReviewPolicy.Item(TagReviewPolicy.Key("1",name),
            f(name,"Original",null,TagAuditConfidence.REVIEW),TagReviewPolicy.Category.REVIEW)
        val a=item("Artist")
        val keep=item("Title")
        val other=item("Album")
        val selected=mutableSetOf(a.key,other.key)
        val ignored=mutableSetOf(TagReviewPolicy.Key("2","Genre"))
        val before=ignored.toSet()
        val undo=TagReviewPolicy.ignoreCard(listOf(a,keep),selected,ignored)
        assertEquals(setOf(other.key),selected)
        assertEquals(before+setOf(a.key,keep.key),ignored)
        undo.undo(selected,ignored)
        assertEquals(before,ignored)
        assertEquals(setOf(a.key,other.key),selected)
        assertFalse(keep.key in selected)
    }

    @Test fun onlyDeliberateLeftGesturesOnReviewCards() {
        assertTrue(TagReviewPolicy.canIgnore(TagReviewPolicy.Category.AI_SOLVED))
        assertTrue(TagReviewPolicy.canIgnore(TagReviewPolicy.Category.SELECTED))
        assertFalse(TagReviewPolicy.canIgnore(TagReviewPolicy.Category.SOLVED))
        assertFalse(TagReviewPolicy.canIgnore(TagReviewPolicy.Category.IGNORED))
        assertFalse(TagReviewPolicy.leftDrag(25f,1f))
        assertFalse(TagReviewPolicy.leftDrag(-10f,40f))
        assertFalse(TagReviewPolicy.leftDrag(-30f,-28f))
        assertTrue(TagReviewPolicy.leftDrag(-40f,-5f))
        assertFalse(TagReviewPolicy.dismiss(-70f,300))
        assertTrue(TagReviewPolicy.dismiss(-120f,300))
        assertFalse(TagReviewPolicy.dismiss(200f,300))
    }

    @Test fun mixedTrackClassifiedPerFieldAndUnrequestedExcluded() {
        val items = TagReviewPolicy.items(t, listOf(
            f("Title", t.title, "Song", TagAuditConfidence.CLEAR_TEXT),
            f("Artist", t.artist, "Other artist", TagAuditConfidence.REVIEW),
            f("Year", "", null, TagAuditConfidence.REVIEW)
        ), setOf("Title", "Artist", "Year"))
        val categories = items.associate { it.key.field to it.category }
        assertEquals(TagReviewPolicy.Category.SAFE, categories["Title"])
        assertEquals(TagReviewPolicy.Category.REVIEW, categories["Artist"])
        assertEquals(TagReviewPolicy.Category.MISSING, categories["Year"])
        assertEquals(TagReviewPolicy.Category.OPTIONAL, categories["Album"])
        assertFalse(categories.containsKey("Remixer"))
    }

    @Test fun conflictingCandidatesAreNeverSafe() {
        val item = TagReviewPolicy.items(t, listOf(
            f("Title", t.title, "Song", TagAuditConfidence.CLEAR_TEXT),
            f("Title", t.title, "Other", TagAuditConfidence.REVIEW)
        ), setOf("Title")).first { it.key.field == "Title" }
        assertEquals(TagReviewPolicy.Category.MISSING, item.category)
        assertNull(item.finding.proposed)
    }

    @Test fun removalIsExplicitNotMissingOrSafeAndConflictsFailClosed() {
        val row = t.copy(album = "Speedy EDM")
        val remove = TagAuditPolicy.inspect(row).single { it.field == "Album" }
        fun album(findings: List<TagAuditFinding>, fields: Set<String>) =
            TagReviewPolicy.items(row, findings, fields).single { it.key.field == "Album" }
        assertEquals(TagReviewPolicy.Category.REMOVABLE, album(listOf(remove), setOf("Album")).category)
        assertEquals("", album(listOf(remove), setOf("Album")).finding.proposed)
        assertEquals(TagReviewPolicy.Category.OPTIONAL, album(listOf(remove), emptySet()).category)
        val conflict = album(listOf(remove, f("Album", row.album, "Real album", TagAuditConfidence.REVIEW)), setOf("Album"))
        assertFalse(conflict.finding.remove)
        assertEquals(TagReviewPolicy.Category.MISSING, conflict.category)
    }

    @Test fun manualValuesMustBeNonemptyAndYearValid() {
        assertNull(TagReviewPolicy.manualValue("Year", "unknown"))
        assertNull(TagReviewPolicy.manualValue("Year", "9999"))
        assertNull(TagReviewPolicy.manualValue("Artist", "  "))
        assertEquals("Artist; Remixer", TagReviewPolicy.manualValue("Artist", " Artist; Remixer "))
    }

    @Test fun countFilesOnceWithinEachCategory() {
        val keys=listOf(TagReviewPolicy.Key("1","Title"),TagReviewPolicy.Key("1","Artist"),TagReviewPolicy.Key("2","Title"))
        assertEquals(2,TagReviewPolicy.selectedFiles(keys))
        assertEquals(0,TagReviewPolicy.selectedFiles(emptySet()))
        val safe=TagReviewPolicy.Category.SAFE
        val review=TagReviewPolicy.Category.REVIEW
        val totals=TagReviewPolicy.fileCounts(listOf(listOf(safe,safe,review),listOf(review))) { it.toSet() }
        assertEquals(mapOf(safe to 1,review to 2),totals)
    }
}
