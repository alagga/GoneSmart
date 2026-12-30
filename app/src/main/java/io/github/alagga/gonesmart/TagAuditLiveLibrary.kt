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
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    private class Session(val nonce: String, val progress: (String, Int, Int) -> Unit, val command: String? = null, val payloadHash:String? = null, val compactAllowed:Boolean=false) {
        val acknowledged = CountDownLatch(1)
        var reportedRows = 0
        var announcedRows: Int? = null
        var claimed = false
        val done = CountDownLatch(1)
        @Volatile var lastContact = android.os.SystemClock.elapsedRealtime()
        val batches = sortedMapOf<Int, List<TagAuditTrack>>()
        var rows = 0
        var expectedChunks: Int? = null
        var expectedRows: Int? = null
        var error: String? = null
        var writeReport: String? = null
        var writeSummary: String? = null
    }

    private var active: Session? = null
    private val hostBusy = AtomicBoolean(false)

    fun request(context: Context, chronology: Boolean = false, testOnly:Boolean = false, audioPaths: Boolean = false,
                progress: (String, Int, Int) -> Unit = { _, _, _ -> }): List<TagAuditTrack> {
        val app = context.applicationContext
        val session = Session(UUID.randomUUID().toString(), progress, compactAllowed=!chronology && !testOnly)
        synchronized(this) {
            check(active == null) { "Another library scan is active" }
            active = session
        }
        try {
            Log.i("GoneSmart", "TagAudit | request sent | revision=" + BuildConfig.GIT_REVISION + " | chronology=" + chronology)
            progress("Waiting for GMMP…", 0, 0)
            app.sendBroadcast(Intent(REQUEST).setPackage(GMMP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("compactTracks",session.compactAllowed)
                .putExtra("audioPaths", audioPaths)
                .putExtra("nonce", session.nonce).putExtra("chronology", chronology)
                .putExtra("countProgress", true).putExtra("testOnly",testOnly))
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

    /** An explicit separate session, never an implicit side effect of a read. */
    fun requestWrite(context: Context, command:String,
                     summary:(String)->Unit = {}, progress:(String,Int,Int)->Unit = {_,_,_->}): String {
        check(BuildConfig.DEBUG && command in setOf("recover-test","undo-test","test-history"))
        val raw=""
        return exchange(context,command,raw,summary,progress)
    }

    private val keepAlive by lazy {
        java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
            Thread(task,"GoneSmart-TagProgress").apply { isDaemon=true }
        }.apply { removeOnCancelPolicy=true }
    }
    private val libraryCommands=setOf("library-inspect","library-remixer","library-apply","library-undo","library-recover","library-sync")
    fun library(context:Context,command:String,request:JSONObject):String {
        require(command in libraryCommands)
        val raw=request.toString()
        require(raw.length<=TagApplyPolicy.MAX_PAYLOAD)
        if(command=="library-inspect") {
            var attempts=0
            return TagAuditTransferPolicy.inspectWithReconnect {
                if(++attempts>1) Log.i("GoneSmart","TagAudit | reconnecting read-only inspection")
                exchange(context,command,raw,{},{_,_,_->})
            }
        }
        return exchange(context,command,raw,{},{_,_,_->})
    }

    private fun exchange(context:Context,command:String,raw:String,summary:(String)->Unit,
                         progress:(String,Int,Int)->Unit):String {
        val hash=TagTestTransaction.hash(raw.toByteArray(Charsets.UTF_8))
        val session = Session(UUID.randomUUID().toString(), progress, command,hash)
        synchronized(this) { check(active == null) { "Another library operation is active" }; active = session }
        try {
            val started=android.os.SystemClock.elapsedRealtime()
            context.applicationContext.sendBroadcast(Intent(REQUEST).setPackage(GMMP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("nonce",session.nonce).putExtra("command",command).putExtra("writePayload",raw))
            val inspect=command=="library-inspect"
            if(!session.acknowledged.await(if(inspect) 12L else 25L,TimeUnit.SECONDS)) {
                if(inspect) throw TagAuditTransferPolicy.InspectionLost()
                error("No GMMP response. Restart GMMP and retry.")
            }
            val ackMs=android.os.SystemClock.elapsedRealtime()-started
            if(ackMs>=250) Log.i("GoneSmart","TagAudit | $command ack ms=$ackMs")
            while(!session.done.await(if(inspect) 4L else 30L,TimeUnit.SECONDS)) {
                if(inspect && android.os.SystemClock.elapsedRealtime()-session.lastContact>=24000L)
                    throw TagAuditTransferPolicy.InspectionLost()
                check(android.os.SystemClock.elapsedRealtime()-session.lastContact<180000L) {
                    "GMMP stopped responding. Check Undo history before retrying."
                }
            }
            val report = synchronized(this) { session.error?.let { error(it) }; session.writeReport ?: error("No test result") }
            session.writeSummary?.let(summary)
            return report
        } finally { synchronized(this) { if(active===session) active=null } }
    }

    @Synchronized
    fun receive(context: Context, intent: Intent): Boolean {
        val session = active ?: return false
        if (intent.action != RESULT || !TagAuditTransferPolicy.matches(session.nonce, intent.getStringExtra("nonce"))
            || session.done.count == 0L) return false
        try {
            if (intent.getBooleanExtra("ack", false)) {
                if (session.claimed || intent.getStringExtra("command") != session.command ||
                    intent.getStringExtra("payloadHash") != session.payloadHash) return false
                if(session.command in libraryCommands &&
                    !TagAuditTransferPolicy.compatible(BuildConfig.GIT_REVISION,intent.getStringExtra("moduleRevision"))) {
                    session.error="GMMP is using a different GoneSmart version. Force-stop GMMP, reopen it and retry."
                    session.acknowledged.countDown()
                    session.done.countDown()
                    return false
                }
                session.lastContact=android.os.SystemClock.elapsedRealtime()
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
            if (session.command != null) {
                session.lastContact=android.os.SystemClock.elapsedRealtime()
                if(intent.getBooleanExtra("libraryActive",false)) return session.command in libraryCommands
                if(intent.hasExtra("ledger")) {
                    check(session.command in libraryCommands && session.command!="library-remixer" && session.command!="library-inspect")
                    TagLedger.save(TagLedger.root(context),checkNotNull(intent.getByteArrayExtra("ledger")))
                    return true
                }
                if(intent.hasExtra("writeProgressDone")) {
                    val done=intent.getIntExtra("writeProgressDone",-1)
                    val total=intent.getIntExtra("writeProgressTotal",-1)
                    check(total in 1..TagApplyPolicy.MAX_TRACKS && done in 0..total)
                    session.progress("Test copies · $done / $total",done,total)
                    return true
                }
                val report = intent.getStringExtra("writeReport") ?: return false
                check(report.length <= if(session.command=="library-inspect") MAX_CHARS else 4096)
                session.writeReport = report
                session.writeSummary = intent.getStringExtra("writeSummary")?.takeIf { it.length in 1..1024 }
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
                check(!compact || session.compactAllowed)
                val batchLimit=if(compact) PACKED_LIMIT else 100
                check(array.length() in 1..batchLimit)
                val batch = (0 until array.length()).map { i ->
                    if(compact) return@map TagScanWire.decode(array.getJSONArray(i))
                    val row = array.getJSONObject(i)
                    val path = row.getString("path")
                    TagAuditTrack(row.getString("id"), path.substringAfterLast('/'),
                        row.getString("title"), row.getString("artist"), row.getString("album"),
                        row.getString("genre"), row.getString("albumArtist"), row.getString("composer"),
                        row.optInt("year"), row.optLong("added").takeIf { it > 0 },
                        path.substringBeforeLast('/', ""),
                        row.optLong("modified").takeIf { it > 0 }, row.has("year"),
                        if(row.has("rawRemixer")) row.getString("rawRemixer") else null,
                        row.optString("testWriteProof").takeIf { it.isNotBlank() })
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
        // Interactive operations use the foreground broadcast queue. Ledger
        // receipts still require durable save and ordered acknowledgement.
        if(data.hasExtra("rows") || data.hasExtra("total") || data.hasExtra("expectedRows") || data.getBooleanExtra("ack",false) ||
            data.hasExtra("ledger") || data.hasExtra("writeReport") || data.hasExtra("error")) {
            data.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        }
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

    fun dispatch(context: Context, intent: Intent, owner: Any?, executor: java.util.concurrent.Executor, queue: () -> QueueContext? = { null }) {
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
        if (!hostBusy.compareAndSet(false, true)) {
            Log.i("GoneSmart", "TagAudit | scan already running")
            return
        }
        val command = intent.getStringExtra("command")
        if (command != null && command !in libraryCommands && (!BuildConfig.DEBUG || command !in setOf("recover-test","undo-test","test-history"))) {
            hostBusy.set(false); return
        }
        val chronology = intent.getBooleanExtra("chronology", false)
        val testOnly=BuildConfig.DEBUG && !chronology && intent.getBooleanExtra("testOnly",false)
        val raw=intent.getStringExtra("writePayload").orEmpty()
        if(raw.length>TagApplyPolicy.MAX_PAYLOAD || (command==null && raw.isNotEmpty())) { hostBusy.set(false); return }
        val app = context.applicationContext ?: context
        if(command==null) Log.i("GoneSmart", "TagAudit | request received | revision=" + BuildConfig.GIT_REVISION + " | owner=" + (owner != null))
        fun send(data: Intent) = send(app, nonce, data)
        fun fail(message: String) { runCatching { send(Intent().putExtra("error", message)) } }
        executor.execute {
            var released=false
            try {
                send(Intent().putExtra("ack", true).putExtra("moduleRevision",BuildConfig.GIT_REVISION).apply { if (command != null) {
                    putExtra("command",command)
                    putExtra("payloadHash",TagTestTransaction.hash(raw.toByteArray(Charsets.UTF_8)))
                } })
                if(command==null) Log.i("GoneSmart", "TagAudit | companion acknowledged scan")
                if (owner == null) {
                    fail("GMMP library is not ready. Open GMMP and retry.")
                    return@execute
                }
                if (command != null) {
                    if(command in libraryCommands) {
                        val interval=if(command=="library-inspect") 6L else 45L
                        val pulse=keepAlive.scheduleWithFixedDelay({
                            runCatching { send(Intent().putExtra("libraryActive",true)) }
                        },interval,interval,TimeUnit.SECONDS)
                        val outcome=try {
                            runCatching {
                                TagLibraryHost(app,owner,queue) { bytes -> send(Intent().putExtra("ledger",bytes)) }.run(command,raw)
                            }
                        } finally { pulse.cancel(false) }
                        hostBusy.set(false)
                        released=true
                        outcome.fold({ send(Intent().putExtra("writeReport",it)) }, { error ->
                            Log.w("GoneSmart","TagLibrary | $command stopped · "+error.javaClass.simpleName)
                            fail(if(error is IllegalStateException) error.message?.take(240) ?: "Verification failed"
                                else "Unsupported file or unavailable storage. Check Undo history.")
                        })
                        return@execute
                    }
                    // Separate bounded diagnostics from the UI report, which may contain history filenames.
                    val observations = mutableListOf<String>()
                    val report = try {
                        check(raw.isEmpty())
                        val edits=emptyList<TagApplyPolicy.Edit>()
                        TagWriteTestHost.run(app,owner,queue,command,edits, { observations.add(it) }) { done,total ->
                            // Host recovery cannot depend on the activity remaining alive.
                            runCatching { send(Intent().putExtra("writeProgressDone",done).putExtra("writeProgressTotal",total)) }
                        }
                    }
                    catch (e: Exception) {
                        observations.add("Stopped · "+e.javaClass.simpleName)
                        Log.w("GoneSmart","TagWriteTest | stopped: "+e.javaClass.simpleName)
                        "Test stopped: "+(e.message?.takeIf { e is IllegalStateException || e is IllegalArgumentException } ?: e.javaClass.simpleName)
                    }
                    send(Intent().putExtra("writeReport",report)
                        .putExtra("writeSummary", observations.joinToString(" / ").take(1024)))
                    return@execute
                }
                var count = 0
                var index = 0
                val compact=!testOnly && !chronology && intent.getBooleanExtra("compactTracks",false)
                val batchLimit=if(compact) PACKED_LIMIT else 100
                val batch=StringBuilder("[")
                var batchCount=0
                fun now()=android.os.SystemClock.elapsedRealtime()
                val started=now()
                var queryMs=0L
                var sendMs=0L
                var slowestMs=0L
                var cursorNs=0L
                fun transfer(data:Intent) {
                    val start=now()
                    send(data)
                    val elapsed=now()-start
                    sendMs+=elapsed
                    slowestMs=maxOf(slowestMs,elapsed)
                }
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
                // Reuse the read-only, nonce-bound compact transport with display labels but no ID3 reads.
                val pathsOnly = compact && intent.getBooleanExtra("audioPaths", false)
                val sql = if (pathsOnly) """
                    SELECT t.song_id, t.track_uri, t.track_name,
                           (SELECT GROUP_CONCAT(a.artist, '; ') FROM artist_tracks l
                            JOIN artists a ON a.artist_id=l.artist_id WHERE l.song_id=t.song_id) AS artist,
                           '' AS album,
                           '' AS genre, '' AS albumartist, '' AS composer, 0 AS track_year
                    FROM tracks t WHERE track_placeholder = 0 AND track_uri IS NOT NULL
                    ORDER BY song_id
                """.trimIndent() else GmmpLibraryReader.TAG_AUDIT_LIBRARY_QUERY.trimIndent() +
                    if(testOnly) " AND t.track_uri LIKE '%/Tests/%.mp3'" else ""
                GmmpReadOnlySql.query(owner, sql) { cursor ->
                    // Same cursor, no additional SQL round trip. Send its exact
                    // filtered count before any per-file timestamp work.
                    val totalRows = cursor.count
                    queryMs=now()-started
                    check(totalRows in 0..MAX_ROWS)
                    if(testOnly) check(totalRows in 1..TagApplyPolicy.MAX_TRACKS) { "Keep one or two indexed MP3 copies in Tests" }
                    if (intent.getBooleanExtra("countProgress", false)) {
                        transfer(Intent().putExtra("expectedRows", totalRows))
                    }
                    val fields = listOf("song_id", "track_uri", "track_name", "artist", "album",
                        "genre", "albumartist", "composer").map(cursor::getColumnIndexOrThrow)
                    val year = cursor.getColumnIndexOrThrow("track_year")
                    val added = if (chronology) cursor.getColumnIndexOrThrow("track_date_added") else -1
                    while (true) {
                        val beforeMove=System.nanoTime()
                        if(!cursor.moveToNext()) break
                        cursorNs+=System.nanoTime()-beforeMove
                        check(++count <= MAX_ROWS)
                        if(compact) {
                            val values=JSONArray()
                            for(column in fields) values.put(cursor.getString(column).orEmpty())
                            append(values.put(cursor.getInt(year)).toString())
                            continue
                        }
                        val row = JSONObject()
                        listOf("id", "path", "title", "artist", "album", "genre", "albumArtist", "composer")
                            .forEachIndexed { i, name -> row.put(name, cursor.getString(fields[i]).orEmpty()) }
                        row.put("year", cursor.getInt(year))
                        if(!chronology && !testOnly && row.getString("path").endsWith(".mp3",true)) {
                            row.put("testWriteProof",TagTestTransaction.hash(row.getString("path").toByteArray()))
                        }
                        // Raw getter is initially limited to the explicit, bounded test-copy scope.
                        if (BuildConfig.DEBUG && !chronology) {
                            val file = TagDiagnosticId3.eligible(row.getString("path"))
                            if (file != null) runCatching {
                                val snapshot=TagDiagnosticId3.read(file)
                                TagDiagnosticId3.remixer(snapshot)?.joinToString("; ")?.let {
                                    row.put("rawRemixer",it)
                                    if(testOnly && snapshot.version==4) row.put("testWriteProof",TagApplyPolicy.proof(file.path,snapshot.bytes))
                                }
                            }
                        }
                        if (chronology) {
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
                        append(row.toString())
                    }
                }
                flush()
                transfer(Intent().putExtra("total", count).putExtra("chunks", index))
                Log.i("GoneSmart", "TagAudit | revision=" + BuildConfig.GIT_REVISION +
                    " | live GMMP read tracks=" + count+" compact="+compact+" batches="+index+
                    " queryCountMs="+queryMs+" moveMs="+cursorNs/1000000+
                    " prepareMs="+(now()-started-queryMs-sendMs-cursorNs/1000000)+
                    " transferMs="+sendMs+" maxAckMs="+slowestMs)
            } catch (_: TransferClosed) {
                Log.i("GoneSmart", "TagAudit | companion rejected, cancelled or timed out transfer")
            } catch (error: Exception) {
                Log.w("GoneSmart", "TagAudit | live library read failed: " + error.javaClass.simpleName, error)
                fail("GMMP library read failed or exceeded the safe scan limit.")
            } finally {
                if(!released) hostBusy.set(false)
            }
        }
    }
}

/** Fixed columns for the regular metadata scan only. Path is already part of the
 * authenticated row. Derive its exact binding here instead of sending it twice. */
internal object TagScanWire {
    fun decode(row:JSONArray):TagAuditTrack {
        require(row.length()==9)
        val path=row.getString(1)
        return TagAuditTrack(row.getString(0),path.substringAfterLast('/'),row.getString(2),
            row.getString(3),row.getString(4),row.getString(5),row.getString(6),row.getString(7),
            row.getInt(8),folder=path.substringBeforeLast('/',""),yearIndexed=true,
            testWriteProof=if(path.endsWith(".mp3",true)) TagTestTransaction.hash(path.toByteArray()) else null)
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
