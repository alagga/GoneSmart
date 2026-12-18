package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagReviewPolicyTest {
    private val t = TagAuditTrack("1", "Song.mp3", "Song (Official Video)", "Artist", "", "Dance")
    private fun f(field: String, old: String, new: String?, confidence: TagAuditConfidence) =
        TagAuditFinding(field, old, new, "evidence", confidence)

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
