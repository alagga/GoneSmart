package io.github.alagga.gonesmart

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import io.github.alagga.gonesmart.TagPlaybackPolicy.Change
import io.github.alagga.gonesmart.TagPlaybackPolicy.Role
import io.github.alagga.gonesmart.TagPlaybackPolicy.Row
import io.github.alagga.gonesmart.TagPlaybackPolicy.Snapshot

/** Short-lived, read-only observation inside GMMP during one explicit debug operation. */
internal class TagPlaybackProbe(
    private val context: Context, private val owner: Any, private val queue: () -> QueueContext?,
    private val id: Long, private val path: String, private val log: (String) -> Unit
) : AutoCloseable {
    private var initial: Snapshot? = null
    private val roles = mutableListOf<Role>()
    private val changes = linkedSetOf<Change>()
    private val states = mutableListOf<String>()
    private var controller: MediaController? = null
    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = record(stateName(state))
        override fun onSessionDestroyed() = record("ENDED")
    }

    @Synchronized private fun record(value: String) {
        if (states.lastOrNull() != value && states.size < 12) states.add(value)
    }

    private fun stateName(state: PlaybackState?) = when (state?.state) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_ERROR -> "ERROR"
        PlaybackState.STATE_SKIPPING_TO_NEXT -> "SKIPPING"
        else -> "UNKNOWN"
    }

    // Only the host's own notification, no notification-listener access or transport commands.
    @Suppress("DEPRECATION")
    private fun session(): MediaController? = runCatching {
        val token = context.getSystemService(NotificationManager::class.java)?.activeNotifications
            ?.filter { it.packageName == "gonemad.gmmp" }
            ?.mapNotNull { it.notification.extras?.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) }
            ?.distinct()?.singleOrNull() ?: return@runCatching null
        MediaController(context, token).takeIf { it.packageName == "gonemad.gmmp" }
    }.getOrNull()

    // With no resolved Current, still check queue membership and order. Do not invent a Current.
    private fun rawRows(): List<Row>? = runCatching {
        GmmpReadOnlySql.query(owner, """
            SELECT q.queue_id, q.queue_track_id, t.track_uri, q.queue_position, q.queue_shuffle_position
            FROM queue_table q LEFT JOIN tracks t ON t.song_id = q.queue_track_id
            ORDER BY q.queue_position
        """.trimIndent()) { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Row(cursor.getLong(0), cursor.getLong(1),
                    cursor.getString(2), cursor.getInt(3), if (cursor.isNull(4)) -1 else cursor.getInt(4)))
            }
        }
    }.getOrNull()

    fun sample(stage: String, beforeWrite: Boolean = false) {
        // Allow asynchronous player state and notification updates to arrive on the main looper.
        // This runs only on the dedicated test executor, never on a playback or UI thread.
        if (stage == "after-write" || stage == "after-undo") android.os.SystemClock.sleep(500)
        val q = runCatching { queue() }.getOrNull()
        val view = TagPlaybackPolicy.snapshot(id, path, q, if (q == null) rawRows() else null)
        val first = initial ?: view.also { initial = it }
        val change = TagPlaybackPolicy.compare(first, view)
        if (roles.lastOrNull() != view.role) roles.add(view.role)
        if (change != Change.STABLE) changes.add(change)

        val active = session()
        if (active != null && active.sessionToken != controller?.sessionToken) {
            if (controller != null) {
                record("SESSION_CHANGED")
                close()
            }
            controller = active
            runCatching { active.registerCallback(callback, Handler(Looper.getMainLooper())) }
        }
        val player = active ?: controller
        val playback = runCatching { player?.playbackState }.getOrNull()
        val state = stateName(playback)
        record(state)
        val titleMatches = runCatching {
            val current = q?.currentItem?.track?.title ?: return@runCatching null
            player?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.let { it == current }
        }.getOrNull()
        val audio = runCatching { context.getSystemService(AudioManager::class.java)?.isMusicActive }.getOrNull()
        log("stage=$stage | role=${view.role} | occurrences=${view.target.size} | rows=${view.rows.size}" +
            " | queue=$change | currentKnown=${view.current != null} | resolver=${q?.currentResolutionSource}" +
            " | GMMP=$state | positionMs=${playback?.position} | currentTitleMatches=$titleMatches | systemMusic=$audio")
        // Recovery never depends on a working observer. File, index and journal guards remain mandatory.
        if (beforeWrite) {
            check(view.role != Role.UNKNOWN) { "Cannot read the GMMP queue" }
            check(view.role != Role.CONFLICT) { "Conflicting GMMP queue identity. Rescan the test copies." }
        }
    }

    @Synchronized fun summary(): String {
        val queueStatus = changes.ifEmpty { setOf(Change.STABLE) }.joinToString(", ") { it.label }
        return roles.joinToString(" → ") + " · " + queueStatus + " · GMMP " + states.joinToString(" → ")
    }

    override fun close() {
        val observed = controller
        controller = null
        runCatching { observed?.unregisterCallback(callback) }
    }
}
