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

    @Test fun manualValuesMustBeNonemptyAndYearValid() {
        assertNull(TagReviewPolicy.manualValue("Year", "unknown"))
        assertNull(TagReviewPolicy.manualValue("Year", "9999"))
        assertNull(TagReviewPolicy.manualValue("Artist", "  "))
        assertEquals("Artist; Remixer", TagReviewPolicy.manualValue("Artist", " Artist; Remixer "))
    }
}
