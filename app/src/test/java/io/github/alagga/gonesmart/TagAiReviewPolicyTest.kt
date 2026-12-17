package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAiReviewPolicyTest {
    private val track = TagAuditTrack("native-id", "artist - song.mp3", "song", "artist", "album", "")
    private val item = TagReviewPolicy.Item(TagReviewPolicy.Key(track.key, "Artist"),
        TagAuditFinding("Artist", "artist", "Artist", "reason", TagAuditConfidence.REVIEW),
        TagReviewPolicy.Category.REVIEW)
    private val case = TagAiReviewPolicy.Case(track, item)

    @Test fun caseIdentityChangesWithScanEvidence() {
        assertEquals(case.id, TagAiReviewPolicy.Case(track.copy(), item.copy()).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track.copy(title = "Other version"), item).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track.copy(key = "different"), item).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track, item.copy(finding = item.finding.copy(proposed = "Other"))).id)
        assertEquals(64, case.id.length)
        assertFalse(case.id.contains("native-id"))
    }
    @Test fun acceptsOnlyValidReviewDraftsAndNotes() {
        val decisions = listOf(
            TagAiReviewPolicy.Decision(case.id, "replace", "Correct Artist", "Verified credits"),
            TagAiReviewPolicy.Decision("invented", "replace", "Unknown", "guess"))
        val result = TagAiReviewPolicy.resolve(listOf(case), decisions)
        assertEquals(1, result.rejected)
        assertEquals(item.key, result.drafts.single().key)
        assertEquals("Correct Artist", result.drafts.single().value)
        val keep = TagAiReviewPolicy.resolve(listOf(case),
            listOf(TagAiReviewPolicy.Decision(case.id, "keep", null, "Current is correct")))
        assertNull(keep.drafts.single().value)
        assertEquals(0, keep.rejected)
    }
    @Test fun solvedLeavesReviewAndUncertainCanBeRetried() {
        for (action in listOf("replace", "keep", "uncertain")) {
            val value = if (action == "replace") "New artist" else null
            val draft = TagAiReviewPolicy.resolve(listOf(case),
                listOf(TagAiReviewPolicy.Decision(case.id, action, value, "Evidence"))).drafts.single()
            assertEquals(action == "uncertain", TagAiReviewPolicy.eligible(item, draft))
            assertEquals(if (action == "uncertain") TagReviewPolicy.Category.REVIEW
                else TagReviewPolicy.Category.AI_SOLVED, draft.category)
            assertTrue(TagAiReviewPolicy.eligible(item, null))
        }
    }

    @Test fun selectionOnlyNarrowsNeedsReview() {
        val other = TagAiReviewPolicy.Case(track, item.copy(key = item.key.copy(field = "Title")))
        val missing = TagAiReviewPolicy.Case(track, item.copy(key = item.key.copy(field = "Album"),
            category = TagReviewPolicy.Category.MISSING))
        val cases = listOf(case, other, missing)
        assertEquals(listOf(case, other), TagAiReviewPolicy.exportCases(cases, setOf(missing.item.key)))
        assertEquals(listOf(other), TagAiReviewPolicy.exportCases(cases, setOf(other.item.key, missing.item.key)))
        assertTrue(TagAiReviewPolicy.exportCases(listOf(missing), emptySet()).isEmpty())
    }

    @Test fun rejectsDuplicateAndUnsafeResponses() {
        val decision = TagAiReviewPolicy.Decision(case.id, "replace", "A", "reason")
        assertThrows(IllegalArgumentException::class.java) {
            TagAiReviewPolicy.resolve(listOf(case), listOf(decision, decision))
        }
        for (invalid in listOf(decision.copy(value = ""), decision.copy(value = "artist"),
                decision.copy(value = "one\ntwo"), decision.copy(action = "delete"), decision.copy(reason = ""))) {
            assertEquals(1, TagAiReviewPolicy.resolve(listOf(case), listOf(invalid)).rejected)
        }
    }
}
