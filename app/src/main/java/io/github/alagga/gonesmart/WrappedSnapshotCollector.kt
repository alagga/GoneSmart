package io.github.alagga.gonesmart

import android.content.Context
import android.os.Bundle
import android.util.Log
import org.json.JSONArray
import java.util.UUID

/**
 * Low-frequency snapshot collector. Runs in GMMP's process, off the main
 * thread, using the existing proven read-only Room bridge.
 *
 * Capture is opportunistic when GMMP is running, NOT a wall-clock guarantee.
 * No media-session observer, background service, or playback hook is added.
 */
internal object WrappedSnapshotCollector {
    private const val TAG = "GoneSmartWrapped"
    private const val QUERY = """
        SELECT t.song_id, t.track_uri, t.track_name, t.playcount,
               t.track_duration, a.album, RELEASE_YEAR_EXPRESSION AS release_year,
               COALESCE((SELECT GROUP_CONCAT(ar.artist, ',')
                         FROM artist_tracks at
                         INNER JOIN artists ar ON ar.artist_id=at.artist_id
                         WHERE at.song_id=t.song_id), '') AS artist,
               COALESCE((SELECT GROUP_CONCAT(g.genre, ',')
                         FROM genre_tracks gt
                         INNER JOIN genres g ON g.genre_id=gt.genre_id
                         WHERE gt.song_id=t.song_id), '') AS genre
        FROM tracks t
        LEFT JOIN albums a ON a.album_id=t.album_id
        WHERE t.track_placeholder=0
    """

    fun collect(context: Context, autoDj: Any): Boolean {
        val status = WrappedTransfer.call(context, WrappedTransfer.STATUS)
        if (status?.getBoolean(WrappedTransfer.KEY_OK) != true) {
            Log.w(TAG, "Wrapped companion unavailable (both transports)")
            return false
        }

        val capturedAt = System.currentTimeMillis()
        val previous = status.getLong(WrappedTransfer.KEY_CAPTURED, 0L)
        if (previous > 0L &&
            WrappedSnapshotPolicy.monthKey(previous) ==
                WrappedSnapshotPolicy.monthKey(capturedAt) &&
            status.getInt(WrappedTransfer.KEY_RELEASE_YEAR_VERSION) >= WrappedMusicAge.CAPTURE_VERSION
        ) {
            // One snapshot per month is intentional. Do not repeatedly scan
            // the library just because the Auto-DJ hook is active.
            return true
        }

        // Query the verified track_year directly, as the library reader does.
        // PRAGMA may be rejected by some Room wrappers. A schema fallback
        // preserves all other Wrapped data if the optional column is absent.
        fun readTracks(expression: String): List<WrappedTrack> =
            GmmpReadOnlySql.query(autoDj, QUERY.trimIndent().replace(
                "RELEASE_YEAR_EXPRESSION", expression)) { cursor ->
                val id = cursor.getColumnIndexOrThrow("song_id")
                val path = cursor.getColumnIndexOrThrow("track_uri")
                val title = cursor.getColumnIndexOrThrow("track_name")
                val artist = cursor.getColumnIndexOrThrow("artist")
                val album = cursor.getColumnIndexOrThrow("album")
                val genre = cursor.getColumnIndexOrThrow("genre")
                val plays = cursor.getColumnIndexOrThrow("playcount")
                val duration = cursor.getColumnIndexOrThrow("track_duration")
                val year = cursor.getColumnIndexOrThrow("release_year")
                buildList {
                    while (cursor.moveToNext()) {
                        val rawDuration = cursor.getLong(duration).coerceAtLeast(0L)
                        add(WrappedTrack(
                            id = cursor.getLong(id),
                            path = cursor.getString(path).orEmpty(),
                            title = cursor.getString(title).orEmpty(),
                            artist = cursor.getString(artist).orEmpty(),
                            album = cursor.getString(album).orEmpty(),
                            genre = cursor.getString(genre).orEmpty(),
                            // GMMP versions may expose duration in seconds or ms.
                            durationMs = if (rawDuration in 1L..10_000L)
                                rawDuration * 1_000L else rawDuration,
                            playCount = cursor.getInt(plays).coerceAtLeast(0),
                            releaseYear = cursor.getInt(year)
                        ))
                    }
                }
            }
        val dated = runCatching { readTracks("t.track_year") }
        val tracks = dated.getOrElse {
            Log.w(TAG, "Wrapped release-year query failed; retrying base snapshot", it)
            runCatching { readTracks("NULL") }.onFailure { error ->
                Log.w(TAG, "Wrapped read-only library snapshot unavailable", error)
            }.getOrNull() ?: return false
        }
        Log.i(TAG, "Wrapped release-year coverage | valid=" +
            tracks.count { it.releaseYear in 1901..java.time.Year.now().value } +
            " | total=" + tracks.size + " | yearQuery=" + dated.isSuccess)

        if (tracks.isEmpty() || tracks.size > 100_000) return false
        val session = UUID.randomUUID().toString()
        fun send(method: String, extras: Bundle): Boolean =
            WrappedTransfer.call(context, method, extras)
                ?.getBoolean(WrappedTransfer.KEY_OK, false) == true

        val begin = Bundle().apply {
            putString(WrappedTransfer.KEY_SESSION, session)
            putLong(WrappedTransfer.KEY_CAPTURED, capturedAt)
            putInt(WrappedTransfer.KEY_EXPECTED, tracks.size)
            putBoolean(WrappedTransfer.KEY_RELEASE_YEARS, dated.isSuccess)
            putInt(WrappedTransfer.KEY_RELEASE_YEAR_VERSION, WrappedMusicAge.CAPTURE_VERSION)
        }
        if (!send(WrappedTransfer.BEGIN, begin)) return false
        tracks.chunked(40).forEachIndexed { index, chunk ->
            val array = JSONArray()
            chunk.forEach { array.put(WrappedTransfer.encodeTrack(it)) }
            val batch = Bundle().apply {
                putString(WrappedTransfer.KEY_SESSION, session)
                putInt(WrappedTransfer.KEY_SEQUENCE, index)
                putString(WrappedTransfer.KEY_BATCH, array.toString())
            }
            if (!send(WrappedTransfer.APPEND, batch)) {
                Log.w(TAG, "Wrapped snapshot batch rejected at $index")
                return false
            }
        }
        val saved = send(WrappedTransfer.FINISH, Bundle().apply {
            putString(WrappedTransfer.KEY_SESSION, session)
        })
        if (saved) Log.i(TAG, "Wrapped snapshot stored | tracks=${tracks.size} | month=${WrappedSnapshotPolicy.monthKey(capturedAt)}")
        return saved
    }
}
