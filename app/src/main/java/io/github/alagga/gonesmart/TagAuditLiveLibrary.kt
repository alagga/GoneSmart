package io.github.alagga.gonesmart

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fresh, request-scoped GMMP library read. A companion-created explicit
 * PendingIntent is the only return channel; no exported result receiver,
 * reusable snapshot, filesystem grant, or caller-provided destination.
 */
internal object TagAuditLiveLibrary {
    const val REQUEST = "io.github.alagga.gonesmart.action.REQUEST_TAG_AUDIT"
    private const val RESULT = "io.github.alagga.gonesmart.action.TAG_AUDIT_RESULT"
    private const val COMPANION = "io.github.alagga.gonesmart"
    private const val GMMP = "gonemad.gmmp"
    private const val MAX_ROWS = 100_000
    private const val MAX_CHUNKS = 10_000
    private const val MAX_CHARS = 100_000

    private class Session(val nonce: String) {
        val done = CountDownLatch(1)
        val batches = sortedMapOf<Int, List<TagAuditTrack>>()
        var rows = 0
        var expectedChunks: Int? = null
        var expectedRows: Int? = null
        var error: String? = null
    }

    private var active: Session? = null
    private val hostBusy = AtomicBoolean(false)

    fun request(context: Context, chronology: Boolean = false): List<TagAuditTrack> {
        val app = context.applicationContext
        val session = Session(UUID.randomUUID().toString())
        synchronized(this) {
            check(active == null) { "Another library scan is active" }
            active = session
        }
        var reply: PendingIntent? = null
        try {
            val flags = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(app, 0,
                Intent(app, TagAuditResultReceiver::class.java).setAction(RESULT)
                    .setData(android.net.Uri.parse("gonesmart://tag-audit/" + session.nonce)),
                flags or PendingIntent.FLAG_CANCEL_CURRENT)
            reply = callback
            app.sendBroadcast(Intent(REQUEST).setPackage(GMMP).putExtra("reply", callback)
                .putExtra("chronology", chronology))
            check(session.done.await(120, TimeUnit.SECONDS)) {
                "GMMP did not complete the scan. Open GMMP, then retry."
            }
            synchronized(this) {
                session.error?.let { error(it) }
                val tracks = session.batches.values.flatten()
                check(tracks.size == session.expectedRows && tracks.distinctBy { it.key }.size == tracks.size) {
                    "Incomplete or ambiguous GMMP library response"
                }
                return tracks
            }
        } finally {
            reply?.cancel()
            synchronized(this) { if (active === session) active = null }
        }
    }

    @Synchronized
    fun receive(intent: Intent) {
        val session = active ?: return
        if (intent.action != RESULT || intent.data?.lastPathSegment != session.nonce || session.done.count == 0L) return
        try {
            val error = intent.getStringExtra("error")
            if (error != null) {
                session.error = error
                session.done.countDown()
                return
            }
            if (intent.hasExtra("total")) {
                val count = intent.getIntExtra("total", -1)
                val chunks = intent.getIntExtra("chunks", -1)
                check(count in 0..MAX_ROWS && chunks in 0..MAX_CHUNKS)
                check(session.expectedRows == null)
                session.expectedRows = count
                session.expectedChunks = chunks
            } else {
                val index = intent.getIntExtra("index", -1)
                val raw = intent.getStringExtra("rows") ?: error("Missing library batch")
                check(index in 0 until MAX_CHUNKS && index !in session.batches && raw.length <= MAX_CHARS)
                val array = JSONArray(raw)
                check(array.length() in 1..100)
                val batch = (0 until array.length()).map { i ->
                    val row = array.getJSONObject(i)
                    val path = row.getString("path")
                    TagAuditTrack(row.getString("id"), path.substringAfterLast('/'),
                        row.getString("title"), row.getString("artist"), row.getString("album"),
                        row.getString("genre"), row.getString("albumArtist"), row.getString("composer"),
                        row.optInt("year"), row.optLong("added").takeIf { it > 0 },
                        if (row.has("added")) path.substringBeforeLast('/', "") else "",
                        row.optLong("modified").takeIf { it > 0 })
                }
                session.rows += batch.size
                check(session.rows <= MAX_ROWS)
                session.batches[index] = batch
            }
            val expected = session.expectedChunks
            if (expected != null) {
                check(session.batches.keys.all { it < expected })
                check(session.rows <= (session.expectedRows ?: 0))
                if (session.batches.size == expected) {
                    check(session.rows == session.expectedRows)
                    session.done.countDown()
                }
            }
        } catch (_: Exception) {
            session.error = "Invalid or incomplete GMMP library response"
            session.done.countDown()
        }
    }

    @Suppress("DEPRECATION")
    fun dispatch(context: Context, intent: Intent, owner: Any?, executor: java.util.concurrent.Executor) {
        val reply = intent.getParcelableExtra<PendingIntent>("reply") ?: return
        if (reply.creatorPackage != COMPANION ||
            !context.packageManager.getPackagesForUid(reply.creatorUid).orEmpty().contains(COMPANION)) return
        fun send(data: Intent) = reply.send(context, 0, data)
        fun fail(message: String) { runCatching { send(Intent().putExtra("error", message)) } }
        if (owner == null) {
            fail("GMMP library is not ready. Open GMMP and retry.")
            return
        }
        if (!hostBusy.compareAndSet(false, true)) {
            fail("A GMMP library scan is already running. Retry later.")
            return
        }
        val chronology = intent.getBooleanExtra("chronology", false)
        executor.execute {
            try {
                var count = 0
                var index = 0
                var batch = JSONArray()
                var chars = 2
                fun flush() {
                    if (batch.length() == 0) return
                    check(index < MAX_CHUNKS)
                    send(Intent().putExtra("index", index++).putExtra("rows", batch.toString()))
                    batch = JSONArray()
                    chars = 2
                }
                GmmpReadOnlySql.query(owner, GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent()) { cursor ->
                    val fields = listOf("song_id", "track_uri", "track_name", "artist", "album",
                        "genre", "albumartist", "composer").map(cursor::getColumnIndexOrThrow)
                    val year = if (chronology) cursor.getColumnIndexOrThrow("track_year") else -1
                    val added = if (chronology) cursor.getColumnIndexOrThrow("track_date_added") else -1
                    while (cursor.moveToNext()) {
                        check(++count <= MAX_ROWS)
                        val row = JSONObject()
                        listOf("id", "path", "title", "artist", "album", "genre", "albumArtist", "composer")
                            .forEachIndexed { i, name -> row.put(name, cursor.getString(fields[i]).orEmpty()) }
                        if (chronology) {
                            row.put("year", cursor.getInt(year))
                            row.put("added", cursor.getLong(added))
                            // Optional, read-only timestamp from an accessible local file.
                            // Never resolve content-provider paths or modify file times.
                            val path = row.getString("path")
                            val local = if (path.startsWith("/")) path else
                                if (path.startsWith("file://")) android.net.Uri.parse(path).path else null
                            val modified = local?.let { name ->
                                runCatching {
                                    java.io.File(name).takeIf { it.isFile }?.lastModified()
                                }.getOrNull()
                            }
                            row.put("modified", modified ?: 0L)
                        }
                        val size = row.toString().length + 1
                        check(size + 2 <= MAX_CHARS)
                        if (batch.length() >= 100 || chars + size > MAX_CHARS) flush()
                        batch.put(row)
                        chars += size
                    }
                }
                flush()
                send(Intent().putExtra("total", count).putExtra("chunks", index))
                Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION +
                    " | live GMMP read tracks=" + count)
            } catch (_: PendingIntent.CanceledException) {
                Log.i("GoneSmart", "TagAudit | live request cancelled")
            } catch (error: Exception) {
                Log.w("GoneSmart", "TagAudit | live library read failed: " + error.javaClass.simpleName)
                fail("GMMP library read failed or exceeded the safe scan limit.")
            } finally {
                hostBusy.set(false)
            }
        }
    }
}

class TagAuditResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TagAuditLiveLibrary.receive(intent)
    }
}
