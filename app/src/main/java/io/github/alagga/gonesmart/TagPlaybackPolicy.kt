package io.github.alagga.gonesmart

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only the explicit test-copy writer uses these observations. No playback control. */
internal object TagPlaybackPolicy {
    // The order is part of the on-disk index-baseline.json format, including older journals.
    val columns = listOf("song_rating", "playcount", "skipcount", "track_date_added",
        "track_last_played", "track_no", "disc_no", "track_duration")
    private val counters = setOf("playcount", "skipcount", "track_last_played")

    /** Persist the latest verified observations separately from the immutable undo baseline.
     * A native worker resetting a newly observed play to the baseline must fail verification. */
    fun observeStats(dir: File, original: List<Long>, current: List<Long>): List<String> {
        val floor = File(dir, "playback-stats")
        val previous = if (floor.exists()) floor.readLines().map { it.toLong() } else original
        check(original.size == columns.size && previous.size == columns.size && current.size == columns.size) {
            "Incomplete test statistics"
        }
        val advanced = mutableListOf<String>()
        columns.forEachIndexed { i, name ->
            if (name in counters) {
                check(previous[i] >= original[i] && current[i] >= previous[i]) { "Playback statistic decreased: $name" }
                if (current[i] > previous[i]) advanced.add(name)
            } else {
                check(previous[i] == original[i] && current[i] == original[i]) { "Protected field changed: $name" }
            }
        }
        if (advanced.isNotEmpty()) {
            val tmp = File.createTempFile("stats-", ".tmp", dir)
            try {
                TagTestTransaction.writeSynced(tmp, current.joinToString("\n").toByteArray())
                Files.move(tmp.toPath(), floor.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { tmp.delete() }
        }
        return advanced
    }

    // Ignore mutable tag text. Compare every occurrence, even if a song appears more than once.
    data class Row(val entry: Long, val song: Long, val path: String?, val position: Int, val shuffle: Int)
    enum class Role { CURRENT, NEXT, QUEUED, PAST, OUTSIDE, UNKNOWN, CONFLICT }
    data class Snapshot(val rows: List<Row>, val target: List<Row>, val role: Role,
                        val current: Long?, val next: Long?)
    enum class Change(val label: String) {
        STABLE("queue unchanged"), MOVED("current changed"), TARGET_CHANGED("test entries changed"),
        QUEUE_CHANGED("queue changed"), CONFLICT("queue identity conflict"), UNKNOWN("queue unverified")
    }

    fun snapshot(id: Long, path: String, context: QueueContext?, fallback: List<Row>? = null): Snapshot {
        val items = context?.items
        val rows = items?.map {
            Row(it.queueEntryId, it.track.id, it.track.path, it.queuePosition, it.shufflePosition)
        } ?: fallback ?: return Snapshot(emptyList(), emptyList(), Role.UNKNOWN, null, null)
        val sorted = rows.sortedWith(compareBy<Row> { it.position }.thenBy { it.entry })
        val target = sorted.filter { it.song == id || it.path == path }
        val current = items?.singleOrNull { it.state == QueueItemState.CURRENT }?.queueEntryId
        val next = items?.firstOrNull { it.state == QueueItemState.UPCOMING }?.queueEntryId
        val role = when {
            target.any { it.song != id || it.path != path } ||
                rows.map { it.entry }.toSet().size != rows.size -> Role.CONFLICT
            target.isEmpty() -> Role.OUTSIDE
            current == null -> Role.QUEUED
            target.any { it.entry == current } -> Role.CURRENT
            target.any { it.entry == next } -> Role.NEXT
            items.orEmpty().any { it.track.id == id && it.state == QueueItemState.UPCOMING } -> Role.QUEUED
            else -> Role.PAST
        }
        return Snapshot(sorted, target, role, current, next)
    }

    fun compare(before: Snapshot, after: Snapshot): Change = when {
        before.role == Role.CONFLICT || after.role == Role.CONFLICT -> Change.CONFLICT
        before.role == Role.UNKNOWN || after.role == Role.UNKNOWN -> Change.UNKNOWN
        before.target != after.target -> Change.TARGET_CHANGED
        before.rows != after.rows -> Change.QUEUE_CHANGED
        before.current != after.current && before.current != null && after.current != null -> Change.MOVED
        before.rows.isNotEmpty() && (before.current == null || after.current == null) -> Change.UNKNOWN
        before.next != after.next || before.role != after.role -> Change.QUEUE_CHANGED
        else -> Change.STABLE
    }
}
