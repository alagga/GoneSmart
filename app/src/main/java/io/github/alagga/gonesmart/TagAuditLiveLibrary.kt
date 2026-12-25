package io.github.alagga.gonesmart

import android.app.Activity
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.os.Build
import java.util.concurrent.Executors
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.json.JSONArray
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class AudioRow(val key: String, val filename: String, val title: String, val artist: String, val folder: String)

/**
 * Fresh, request-scoped GMMP library read. Explicit ordered broadcasts
 * to the fixed companion endpoint reuse the device-proven Wrapped transport.
 * A random session capability gates every batch. No caller-supplied destination,
 * reusable snapshot, filesystem grant, or library data in acknowledgment replies.
 */
internal object TagAuditLiveLibrary {
    const val REQUEST = "io.github.alagga.gonesmart.action.REQUEST_TAG_AUDIT"
    internal const val RESULT = "io.github.alagga.gonesmart.action.TAG_AUDIT_RESULT"
    internal const val COMPANION = "io.github.alagga.gonesmart"
    private const val GMMP = "gonemad.gmmp"
    private const val MAX_ROWS = 100_000
    private const val MAX_CHUNKS = 10_000
    private const val MAX_CHARS = 100_000
    private const val PACKED_LIMIT = 384

    private class Session(val nonce: String, val progress: (String, Int, Int) -> Unit) {
        val acknowledged = CountDownLatch(1)
        var reportedRows = 0
        var announcedRows: Int? = null
        var claimed = false
        val done = CountDownLatch(1)
        val batches = sortedMapOf<Int, List<AudioRow>>()
        var rows = 0
        var expectedChunks: Int? = null
        var expectedRows: Int? = null
        var error: String? = null
    }

    private var active: Session? = null
    private val hostBusy = AtomicBoolean(false)

    fun request(context: Context, audioPaths: Boolean,
                progress: (String, Int, Int) -> Unit = { _, _, _ -> }): List<AudioRow> {
        val app = context.applicationContext
        val session = Session(UUID.randomUUID().toString(), progress)
        synchronized(this) {
            check(active == null) { "Another library scan is active" }
            active = session
        }
        try {
            Log.i("GoneSmart", "TagAudit | request sent | revision=" + BuildConfig.GIT_REVISION)
            progress("Waiting for GMMP…", 0, 0)
            app.sendBroadcast(Intent(REQUEST).setPackage(GMMP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("compactTracks",true)
                .putExtra("audioPaths", audioPaths)
                .putExtra("nonce", session.nonce)
                .putExtra("countProgress", true))
            check(session.acknowledged.await(12, TimeUnit.SECONDS)) {
                "No response from GMMP. Open GMMP from the toolbar menu, restart it after a module update, then retry."
            }
            check(session.done.await(300, TimeUnit.SECONDS)) {
                "GMMP started but did not complete the scan. Retry or export a diagnostic log."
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
            Log.i("GoneSmart", "TagAudit | request closed | received=" + session.rows)
            synchronized(this) { if (active === session) active = null }
        }
    }

    @Synchronized
    fun receive(context: Context, intent: Intent): Boolean {
        val session = active ?: return false
        if (intent.action != RESULT || !TagAuditTransferPolicy.matches(session.nonce, intent.getStringExtra("nonce"))
            || session.done.count == 0L) return false
        try {
            if (intent.getBooleanExtra("ack", false)) {
                if (session.claimed || intent.hasExtra("command") ||
                    intent.hasExtra("payloadHash")) return false
                session.claimed = true
                session.acknowledged.countDown()
                session.progress("Connected to GMMP · reading library…", 0, 0)
                return true
            }
            if (!session.claimed) return false
            val error = intent.getStringExtra("error")
            if (error != null) {
                session.error = error
                session.done.countDown()
                return true
            }
            if (intent.hasExtra("expectedRows")) {
                val total = intent.getIntExtra("expectedRows", -1)
                check(total in 0..MAX_ROWS && session.announcedRows == null && session.rows == 0)
                session.announcedRows = total
                session.progress("Reading GMMP library · 0 / " + total, 0, total)
                return true
            }
            if (intent.hasExtra("total")) {
                val count = intent.getIntExtra("total", -1)
                val chunks = intent.getIntExtra("chunks", -1)
                check(count in 0..MAX_ROWS && chunks in 0..MAX_CHUNKS)
                check(session.expectedRows == null && chunks == session.batches.size && count == session.rows)
                check(session.announcedRows == null || session.announcedRows == count)
                session.expectedRows = count
                session.expectedChunks = chunks
            } else {
                val index = intent.getIntExtra("index", -1)
                val raw = intent.getStringExtra("rows") ?: error("Missing library batch")
                check(index in 0 until MAX_CHUNKS && index == session.batches.size && raw.length <= MAX_CHARS)
                val array = JSONArray(raw)
                val compact=intent.getBooleanExtra("compactTracks",false)
                check(compact && array.length() in 1..PACKED_LIMIT)
                val batch = (0 until array.length()).map { i ->
                    val row = array.getJSONArray(i)
                    check(row.length() == 9)
                    val path = row.getString(1)
                    AudioRow(row.getString(0), path.substringAfterLast('/'), row.getString(2),
                        row.getString(3), path.substringBeforeLast('/', ""))
                }
                session.rows += batch.size
                check(session.rows <= MAX_ROWS && session.rows <= (session.announcedRows ?: MAX_ROWS))
                session.batches[index] = batch
                if (session.rows - session.reportedRows >= 500 || session.reportedRows == 0) {
                    session.reportedRows = session.rows
                    val total = session.announcedRows ?: 0
                    session.progress("Reading GMMP library · " + session.rows +
                        if (total > 0) " / " + total else " tracks", session.rows, total)
                }
            }
            val expected = session.expectedChunks
            if (expected != null) {
                check(session.batches.keys.all { it < expected })
                check(session.rows <= (session.expectedRows ?: 0))
                if (session.batches.size == expected) {
                    check(session.rows == session.expectedRows)
                    session.progress("Library received · " + session.rows + " tracks", session.rows, session.rows)
                    session.done.countDown()
                }
            }
            return true
        } catch (_: Exception) {
            session.error = "Invalid or incomplete GMMP library response"
            session.done.countDown()
            return false
        }
    }

    private class TransferClosed : Exception()

    // Same explicit ordered broadcast/acknowledgment pattern as Wrapped.
    // Never block GMMP main thread. The endpoint must accept the live random
    // session before any DB access; an arbitrary broadcast cannot start a scan.
    private fun send(context: Context, nonce: String, data: Intent) {
        check(Looper.myLooper() != Looper.getMainLooper())
        val done = CountDownLatch(1)
        var accepted = false
        val end = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                accepted = resultCode == Activity.RESULT_OK
                done.countDown()
            }
        }
        data.action = RESULT
        data.component = ComponentName(COMPANION, COMPANION + ".TagAuditResultReceiver")
        data.putExtra("nonce", nonce)
        data.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        context.sendOrderedBroadcast(data, null, end, Handler(Looper.getMainLooper()),
            Activity.RESULT_CANCELED, null, null)
        if (!done.await(20, TimeUnit.SECONDS)) {
            Log.w("GoneSmart","TagAudit | ordered result timed out")
            throw TransferClosed()
        }
        if(!accepted) {
            Log.w("GoneSmart","TagAudit | ordered result rejected")
            throw TransferClosed()
        }
    }

    fun dispatch(context: Context, intent: Intent, owner: Any?, executor: java.util.concurrent.Executor) {
        val nonce = intent.getStringExtra("nonce")?.takeIf(TagAuditTransferPolicy::validNonce) ?: return
        // A status request never claims the library worker or touches the queue or database.
        if (intent.getBooleanExtra(ModuleRevisionCheck.ONLY, false)) {
            val reply = Intent(RESULT).setComponent(ComponentName(COMPANION, COMPANION + ".TagAuditResultReceiver"))
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("nonce",nonce).putExtra("ack",true)
                .putExtra(ModuleRevisionCheck.ONLY,true)
                .putExtra("moduleRevision",BuildConfig.GIT_REVISION)
            try {
                context.sendOrderedBroadcast(reply,null)
            } catch (_: RuntimeException) {
                Log.w("GoneSmart","Home status reply unavailable")
            }
            return
        }
        if (intent.hasExtra("command") || !intent.getBooleanExtra("audioPaths", false) ||
            !intent.getBooleanExtra("compactTracks", false) || !hostBusy.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        fun send(data: Intent) = send(app, nonce, data)
        fun fail(message: String) { runCatching { send(Intent().putExtra("error", message)) } }
        executor.execute {
            try {
                send(Intent().putExtra("ack", true).putExtra("moduleRevision", BuildConfig.GIT_REVISION))
                if (owner == null) {
                    fail("GMMP library is not ready. Open GMMP and retry.")
                    return@execute
                }
                var count = 0
                var index = 0
                val compact = true
                val batchLimit = PACKED_LIMIT
                val batch = StringBuilder("[")
                var batchCount = 0
                fun transfer(data: Intent) = send(data)
                fun flush() {
                    if(batchCount==0) return
                    check(index<MAX_CHUNKS)
                    transfer(Intent().putExtra("index",index++).putExtra("compactTracks",compact)
                        .putExtra("rows",batch.append(']').toString()))
                    batch.setLength(1)
                    batchCount=0
                }
                fun append(row:String) {
                    check(row.length+2<=MAX_CHARS)
                    if(batchCount>=batchLimit || batch.length+row.length+2>MAX_CHARS) flush()
                    if(batchCount++>0) batch.append(',')
                    batch.append(row)
                }
                val sql = """
                    SELECT t.song_id, t.track_uri, t.track_name,
                           (SELECT GROUP_CONCAT(a.artist, '; ') FROM artist_tracks l
                            JOIN artists a ON a.artist_id=l.artist_id WHERE l.song_id=t.song_id) AS artist,
                           '' AS album,
                           '' AS genre, '' AS albumartist, '' AS composer, 0 AS track_year
                    FROM tracks t WHERE track_placeholder = 0 AND track_uri IS NOT NULL
                """.trimIndent()
                GmmpReadOnlySql.query(owner, sql) { cursor ->
                    val total = cursor.count
                    check(total in 0..MAX_ROWS)
                    transfer(Intent().putExtra("expectedRows", total))
                    while (cursor.moveToNext()) {
                        check(++count <= total)
                        val row = JSONArray()
                        for (i in 0..7) row.put(cursor.getString(i).orEmpty())
                        append(row.put(0).toString())
                    }
                    check(count == total)
                }
                flush()
                transfer(Intent().putExtra("total", count).putExtra("chunks", index))
            } catch (_: TransferClosed) {
                Log.i("GoneSmart", "TagAudit | companion rejected, cancelled or timed out transfer")
            } catch (error: Exception) {
                Log.w("GoneSmart", "TagAudit | live library read failed: " + error.javaClass.simpleName, error)
                fail("GMMP library read failed or exceeded the safe scan limit.")
            } finally {
                hostBusy.set(false)
            }
        }
    }
}
class TagAuditResultReceiver : BroadcastReceiver() {
    companion object {
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "GoneSmart-TagAudit-Receiver").apply { isDaemon = true }
        }
    }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TagAuditLiveLibrary.RESULT || !isOrderedBroadcast) return
        // Android 13 has no reliable sender UID for this broadcast.
        // The unlogged, package-targeted session capability is required even
        // when Android also supplies sender identity. No reply carries data.
        if (Build.VERSION.SDK_INT >= 34) {
            val uid = sentFromUid
            if (uid >= 0 && !context.packageManager.getPackagesForUid(uid).orEmpty().contains("gonemad.gmmp")) {
                resultCode = Activity.RESULT_CANCELED
                return
            }
        }
        // A status nonce can never authorize a library operation, including on an older host.
        if (ModuleRevisionCheck.consume(intent)) {
            resultCode = Activity.RESULT_CANCELED
            return
        }
        val async = goAsync()
        executor.execute {
            try {
                async.resultCode = if (TagAuditLiveLibrary.receive(context,intent)) Activity.RESULT_OK
                    else Activity.RESULT_CANCELED
            } catch (error: Exception) {
                async.resultCode = Activity.RESULT_CANCELED
                Log.w("GoneSmart", "TagAudit | result receiver failed", error)
            } finally { async.finish() }
        }
    }
}
