package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagPlaybackPolicy.Change
import io.github.alagga.gonesmart.TagPlaybackPolicy.Role
import io.github.alagga.gonesmart.TagPlaybackPolicy.Row
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class TagPlaybackPolicyTest {
    private fun queue(vararg ids: Long, at: Int = 0): QueueContext {
        val items = ids.mapIndexed { i, id ->
            val state = when {
                i < at -> QueueItemState.PAST
                i == at -> QueueItemState.CURRENT
                else -> QueueItemState.UPCOMING
            }
            QueueItemInfo(i, i + 1, i + 1, 100L + i,
                TrackInfo(id, "Track $id", null, null, "/Tests/$id.mp3"), state)
        }
        return QueueContext(at + 1, items)
    }
    private fun read(q: QueueContext, id: Long = 1) = TagPlaybackPolicy.snapshot(id, "/Tests/$id.mp3", q)

    @Test fun rolesAreIndependentOfTagTextAndKeepDuplicateEntries() {
        val original = queue(8, 1, 2, 1, 3, at = 1)
        val before = read(original)
        assertEquals(Role.CURRENT, before.role)
        assertEquals(2, before.target.size)
        assertEquals(Role.NEXT, read(original, 2).role)
        assertEquals(Role.QUEUED, read(original, 3).role)
        assertEquals(Role.PAST, read(original, 8).role)
        assertEquals(Role.OUTSIDE, read(original, 4).role)
        val renamed = original.copy(items = original.items.map {
            it.copy(track = it.track.copy(title = "Changed", artist = "Edited"))
        })
        assertEquals(Change.STABLE, TagPlaybackPolicy.compare(before, read(renamed)))
        assertEquals(Change.TARGET_CHANGED, TagPlaybackPolicy.compare(before, read(queue(8, 1, 2, 3, at = 1))))
    }

    @Test fun compareSeparatesPlaybackMovementFromQueueChanges() {
        val q = queue(1, 2)
        val before = read(q)
        val later = queue(1, 2, at = 1)
        assertEquals(Change.MOVED, TagPlaybackPolicy.compare(before, read(later)))
        assertEquals(Change.MOVED, TagPlaybackPolicy.compare(read(q, 2), read(later, 2)))
        assertEquals(Change.QUEUE_CHANGED, TagPlaybackPolicy.compare(before, read(queue(1, 2, 3))))
        val changed = q.items.first()
        for (replacement in listOf(changed.copy(shufflePosition = 3), changed.copy(queuePosition = 5),
            changed.copy(queueEntryId = 999))) {
            val after = read(q.copy(items = listOf(replacement, q.items.last())))
            assertEquals(Change.TARGET_CHANGED, TagPlaybackPolicy.compare(before, after))
        }
    }

    @Test fun mismatchingSongOrPathAndReusedEntryAreConflicts() {
        val q = queue(1, 2)
        assertEquals(Role.CONFLICT, TagPlaybackPolicy.snapshot(1, "/Other/1.mp3", q).role)
        assertEquals(Role.CONFLICT, TagPlaybackPolicy.snapshot(4, "/Tests/1.mp3", q).role)
        val duplicate = q.copy(items = q.items + q.items.first())
        assertEquals(Change.CONFLICT, TagPlaybackPolicy.compare(read(q), read(duplicate)))
    }

    @Test fun unresolvedCurrentNeverProvesStablePlayback() {
        val unknown = TagPlaybackPolicy.snapshot(1, "/Tests/1.mp3", null)
        assertEquals(Role.UNKNOWN, unknown.role)
        assertEquals(Change.UNKNOWN, TagPlaybackPolicy.compare(unknown, unknown))
        val row = Row(100, 1, "/Tests/1.mp3", 1, 1)
        val member = TagPlaybackPolicy.snapshot(1, "/Tests/1.mp3", null, listOf(row))
        assertEquals(Role.QUEUED, member.role)
        assertEquals(Change.UNKNOWN, TagPlaybackPolicy.compare(member, member))
        val empty = TagPlaybackPolicy.snapshot(1, "/Tests/1.mp3", null, emptyList())
        assertEquals(Role.OUTSIDE, empty.role)
        assertEquals(Change.STABLE, TagPlaybackPolicy.compare(empty, empty))
    }

    @Test fun playSkipAndLastPlayedAdvanceAcrossRestartButCannotRollBack() {
        val dir = Files.createTempDirectory("gs-stats").toFile()
        try {
            val original = listOf(4L, 10L, 1L, 100L, 200L, 5L, 1L, 240000L)
            val updated = listOf(4L, 11L, 2L, 100L, 250L, 5L, 1L, 240000L)
            assertTrue(TagPlaybackPolicy.observeStats(dir, original, original).isEmpty())
            assertEquals(listOf("playcount", "skipcount", "track_last_played"),
                TagPlaybackPolicy.observeStats(dir, original, updated))
            for (i in original.indices) {
                val conflict = updated.toMutableList()
                conflict[i] = if (original[i] == updated[i]) original[i] + 1 else original[i]
                assertThrows(IllegalStateException::class.java) {
                    TagPlaybackPolicy.observeStats(dir, original, conflict)
                }
            }
            assertTrue(TagPlaybackPolicy.observeStats(dir, original, updated).isEmpty())
            assertThrows(IllegalStateException::class.java) {
                TagPlaybackPolicy.observeStats(dir, original, updated.dropLast(1))
            }
            val advanced = updated.toMutableList().apply { set(1, 12L) }
            assertEquals(listOf("playcount"), TagPlaybackPolicy.observeStats(dir, original, advanced))
            assertThrows(IllegalStateException::class.java) {
                TagPlaybackPolicy.observeStats(dir, original, updated)
            }
        } finally { dir.deleteRecursively() }
    }
}
