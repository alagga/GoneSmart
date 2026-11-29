package io.github.alagga.gonesmart

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Private, atomic, companion-owned storage. No GMMP database writes. */
internal class WrappedSnapshotStore(private val context: Context) {
    private val folder = File(context.filesDir, "wrapped").apply { mkdirs() }

    fun latest(): WrappedSnapshot? = read(File(folder, "latest.json"))

    fun monthly(): List<WrappedSnapshot> = folder.listFiles().orEmpty()
        .filter { it.name.matches(Regex("""month-\d{4}-\d{2}\.json""")) }
        .mapNotNull(::read)
        .sortedBy { it.capturedAt }

    @Synchronized
    fun save(snapshot: WrappedSnapshot) {
        require(snapshot.tracks.isNotEmpty() && snapshot.tracks.size <= 100_000)
        val month = WrappedSnapshotPolicy.monthKey(snapshot.capturedAt)
        val monthly = File(folder, "month-$month.json")
        // Keep the earliest sample of each month as the baseline, never overwrite.
        if (!monthly.exists()) write(monthly, snapshot)
        write(File(folder, "latest.json"), snapshot)
    }

    private fun read(file: File): WrappedSnapshot? {
        if (!file.isFile || file.length() > 50_000_000L) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val entries = json.getJSONArray("tracks")
            require(entries.length() <= 100_000)
            WrappedSnapshot(
                capturedAt = json.getLong("capturedAt"),
                tracks = (0 until entries.length()).map { i ->
                    WrappedTransfer.decodeTrack(entries.getJSONObject(i))
                }
            )
        }.getOrNull()
    }

    private fun write(file: File, snapshot: WrappedSnapshot) {
        val json = JSONObject().put("schema", 1)
            .put("capturedAt", snapshot.capturedAt)
        val tracks = JSONArray()
        snapshot.tracks.forEach { tracks.put(WrappedTransfer.encodeTrack(it)) }
        json.put("tracks", tracks)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }
}

/**
 * In-process GMMP module -> GoneSmart companion via bounded ContentProvider
 * calls. The caller UID is verified on every transaction.
 */
internal object WrappedTransfer {
    const val AUTHORITY = "io.github.alagga.gonesmart.wrapped"
    val URI: Uri = Uri.parse("content://$AUTHORITY")
    const val STATUS = "status"
    const val BEGIN = "begin"
    const val APPEND = "append"
    const val FINISH = "finish"
    const val KEY_OK = "ok"
    const val KEY_CAPTURED = "captured"
    const val KEY_SESSION = "session"
    const val KEY_BATCH = "batch"
    const val KEY_ROWS = "rows"
    const val KEY_EXPECTED = "expected"
    const val KEY_SEQUENCE = "sequence"

    fun encodeTrack(track: WrappedTrack): JSONObject = JSONObject()
        .put("id", track.id)
        .put("path", track.path.take(2048))
        .put("title", track.title.take(300))
        .put("artist", track.artist.take(300))
        .put("album", track.album.take(300))
        .put("genre", track.genre.take(300))
        .put("duration", track.durationMs)
        .put("plays", track.playCount)

    fun decodeTrack(json: JSONObject): WrappedTrack = WrappedTrack(
        id = json.getLong("id"),
        path = json.optString("path"),
        title = json.optString("title"),
        artist = json.optString("artist"),
        album = json.optString("album"),
        genre = json.optString("genre"),
        durationMs = json.optLong("duration"),
        playCount = json.getInt("plays")
    )

    fun reply(ok: Boolean, capturedAt: Long = 0L): Bundle = Bundle().apply {
        putBoolean(KEY_OK, ok)
        putLong(KEY_CAPTURED, capturedAt)
    }
}

class WrappedBridgeProvider : ContentProvider() {
    private data class Pending(
        val id: String,
        val uid: Int,
        val capturedAt: Long,
        val expected: Int,
        val startedAt: Long,
        val rows: MutableList<WrappedTrack> = ArrayList(),
        var sequence: Int = 0
    )

    private var pending: Pending? = null
    override fun onCreate(): Boolean = true

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = context?.applicationContext ?: return WrappedTransfer.reply(false)
        if (!trusted(app)) return WrappedTransfer.reply(false)
        val store = WrappedSnapshotStore(app)
        if (method == WrappedTransfer.STATUS) {
            return WrappedTransfer.reply(true, store.latest()?.capturedAt ?: 0L)
        }
        val b = extras ?: return WrappedTransfer.reply(false)
        return try {
            when (method) {
                WrappedTransfer.BEGIN -> {
                    val id = b.getString(WrappedTransfer.KEY_SESSION).orEmpty()
                    val timestamp = b.getLong(WrappedTransfer.KEY_CAPTURED)
                    val expected = b.getInt(WrappedTransfer.KEY_EXPECTED)
                    if (id.length !in 16..80 ||
                        timestamp !in 1L..(System.currentTimeMillis() + 60_000L) ||
                        expected !in 1..100_000
                    ) return WrappedTransfer.reply(false)
                    pending = Pending(id, Binder.getCallingUid(), timestamp, expected,
                        android.os.SystemClock.elapsedRealtime())
                    WrappedTransfer.reply(true)
                }

                WrappedTransfer.APPEND -> {
                    val p = validatedPending(b) ?: return WrappedTransfer.reply(false)
                    val array = JSONArray(b.getString(WrappedTransfer.KEY_BATCH).orEmpty())
                    if (array.length() !in 1..50 || p.rows.size + array.length() > p.expected ||
                        b.getInt(WrappedTransfer.KEY_SEQUENCE, -1) != p.sequence
                    ) return WrappedTransfer.reply(false)
                    for (i in 0 until array.length()) {
                        p.rows += WrappedTransfer.decodeTrack(array.getJSONObject(i))
                    }
                    p.sequence++
                    WrappedTransfer.reply(true)
                }

                WrappedTransfer.FINISH -> {
                    val p = validatedPending(b) ?: return WrappedTransfer.reply(false)
                    if (p.rows.size != p.expected) return WrappedTransfer.reply(false)
                    store.save(WrappedSnapshot(p.capturedAt, p.rows.toList()))
                    pending = null
                    GoneSmartEventStore.record(
                        app, GoneSmartRuntimeContract.MODE_NONE,
                        "Wrapped snapshot saved (${p.rows.size} library tracks).",
                        appendEvent = true, eventOnly = true, category = "Wrapped"
                    )
                    WrappedTransfer.reply(true, p.capturedAt)
                }

                else -> WrappedTransfer.reply(false)
            }
        } catch (error: Throwable) {
            Log.w("GoneSmartWrapped", "Wrapped transfer failed: $method", error)
            WrappedTransfer.reply(false)
        }
    }

    private fun validatedPending(b: Bundle): Pending? {
        val p = pending ?: return null
        if (android.os.SystemClock.elapsedRealtime() - p.startedAt > 10 * 60_000L) {
            pending = null
            return null
        }
        return p.takeIf {
            it.uid == Binder.getCallingUid() &&
                it.id == b.getString(WrappedTransfer.KEY_SESSION)
        }
    }

    private fun trusted(context: Context): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return true
        return context.packageManager.getPackagesForUid(uid)
            .orEmpty().contains("gonemad.gmmp")
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?): Int = 0
}
