package io.github.alagga.gonesmart

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.IBinder
import android.os.Parcel
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
        val latestFile = File(folder, "latest.json")
        val previous = read(latestFile)
        val saved = if (previous != null &&
            WrappedSnapshotPolicy.monthKey(previous.capturedAt) == month &&
            snapshot.releaseYearCaptureVersion > previous.releaseYearCaptureVersion
        ) {
            // Metadata only: keep the original counters and timestamp.
            WrappedMusicAge.enrichSnapshot(previous, snapshot)
        } else snapshot
        write(latestFile, saved)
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
                },
                releaseYearsCaptured = json.optBoolean("releaseYearsCaptured", false),
                releaseYearCaptureVersion = json.optInt("releaseYearCaptureVersion", 0)
            )
        }.getOrNull()
    }

    private fun write(file: File, snapshot: WrappedSnapshot) {
        val json = JSONObject().put("schema", 3)
            .put("capturedAt", snapshot.capturedAt)
            .put("releaseYearsCaptured", snapshot.releaseYearsCaptured)
            .put("releaseYearCaptureVersion", snapshot.releaseYearCaptureVersion)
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
 * GMMP -> companion via authenticated provider or Binder transactions.
 * The ordered broadcast is only a rendezvous; no snapshot data travels in it.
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
    const val KEY_RELEASE_YEARS = "releaseYearsCaptured"
    const val KEY_RELEASE_YEAR_VERSION = "releaseYearCaptureVersion"
    const val KEY_SESSION = "session"
    const val KEY_BATCH = "batch"
    const val KEY_ROWS = "rows"
    const val KEY_EXPECTED = "expected"
    const val KEY_SEQUENCE = "sequence"
    const val ACTION = "io.github.alagga.gonesmart.action.WRAPPED_TRANSFER"
    const val EXTRA_METHOD = "wrapped_method"
    const val EXTRA_BUNDLE = "wrapped_bundle"

    const val CONNECT = "connect-binder-v1"
    const val KEY_BINDER = "wrapped_binder"
    const val DESCRIPTOR = "io.github.alagga.gonesmart.WrappedSnapshot.v1"
    const val TRANSACTION_CALL = IBinder.FIRST_CALL_TRANSACTION

    @Volatile private var providerReachable: Boolean? = null
    @Volatile private var fallbackBinder: IBinder? = null

    /**
     * ContentProvider remains first choice. The existing explicit ordered
     * broadcast resolves a companion Binder when provider discovery fails.
     * Binder authenticates the actual calling UID on every data transaction.
     * Never fall back to unauthenticated statistic broadcasts.
     */
    fun call(context: Context, method: String, values: Bundle? = null): Bundle? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w("GoneSmartWrapped", "Refusing synchronous transfer on main thread")
            return null
        }
        if (providerReachable != false) {
            val wasReachable = providerReachable == true
            val direct = runCatching {
                context.contentResolver.call(URI, method, null, values)
            }.getOrNull()
            if (direct != null) {
                providerReachable = true
                return direct
            }
            providerReachable = false
            Log.i("GoneSmartWrapped", "Companion provider unavailable; resolving authenticated Binder")
            // If an acknowledged provider session was interrupted, do not
            // replay a possibly committed mutation. The collector restarts.
            if (wasReachable && method != STATUS) return null
        }
        val binder = fallbackBinder?.takeIf { it.isBinderAlive }
            ?: connect(context)?.also { fallbackBinder = it }
            ?: return null
        val data = Parcel.obtain()
        val response = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(method)
            data.writeBundle(values)
            if (!binder.transact(TRANSACTION_CALL, data, response, 0)) {
                fallbackBinder = null
                null
            } else {
                response.readException()
                response.readBundle(WrappedTransfer::class.java.classLoader)
            }
        } catch (error: Exception) {
            // A dead companion or lost acknowledgment restarts the collector
            // at STATUS; never resend APPEND/FINISH blindly.
            fallbackBinder = null
            Log.w("GoneSmartWrapped", "Authenticated Binder transfer unavailable: $method",
                error)
            null
        } finally {
            response.recycle()
            data.recycle()
        }
    }

    private fun connect(context: Context): IBinder? {
        val done = CountDownLatch(1)
        var handle: IBinder? = null
        val endReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                try {
                    if (resultCode == Activity.RESULT_OK) {
                        handle = getResultExtras(false)?.getBinder(KEY_BINDER)
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        return runCatching {
            val intent = Intent(ACTION)
                .setComponent(ComponentName(
                    "io.github.alagga.gonesmart",
                    "io.github.alagga.gonesmart.WrappedSnapshotReceiver"
                ))
                .putExtra(EXTRA_METHOD, CONNECT)
            context.sendOrderedBroadcast(
                intent, null, endReceiver, Handler(Looper.getMainLooper()),
                Activity.RESULT_CANCELED, null, null
            )
            if (!done.await(8, TimeUnit.SECONDS)) {
                Log.w("GoneSmartWrapped", "Authenticated Binder rendezvous timed out")
                null
            } else handle?.also {
                Log.i("GoneSmartWrapped", "Authenticated Binder handle received")
            }
        }.onFailure {
            Log.w("GoneSmartWrapped", "Authenticated Binder rendezvous failed", it)
        }.getOrNull()
    }

    fun encodeTrack(track: WrappedTrack): JSONObject = JSONObject()
        .put("id", track.id)
        .put("path", track.path.take(2048))
        .put("title", track.title.take(300))
        .put("artist", track.artist.take(300))
        .put("album", track.album.take(300))
        .put("genre", track.genre.take(300))
        .put("duration", track.durationMs)
        .put("plays", track.playCount)
        .put("releaseYear", track.releaseYear)

    fun decodeTrack(json: JSONObject): WrappedTrack = WrappedTrack(
        id = json.getLong("id"),
        path = json.optString("path"),
        title = json.optString("title"),
        artist = json.optString("artist"),
        album = json.optString("album"),
        genre = json.optString("genre"),
        durationMs = json.optLong("duration"),
        playCount = json.getInt("plays"),
        releaseYear = json.optInt("releaseYear", 0)
    )

    fun reply(ok: Boolean, capturedAt: Long = 0L): Bundle = Bundle().apply {
        putBoolean(KEY_OK, ok)
        putLong(KEY_CAPTURED, capturedAt)
    }
}

/**
 * Single serialized receiver endpoint shared by ContentProvider and fallback
 * broadcast transport. Inputs are bounded and never become file paths.
 */
internal object WrappedSnapshotEndpoint {
    private data class Pending(
        val id: String,
        val caller: Int,
        val capturedAt: Long,
        val expected: Int,
        val startedAt: Long,
        val releaseYearsCaptured: Boolean,
        val releaseYearCaptureVersion: Int,
        val rows: MutableList<WrappedTrack> = ArrayList(),
        var sequence: Int = 0
    )
    private var pending: Pending? = null

    @Synchronized
    fun process(app: Context, method: String, b: Bundle?, caller: Int): Bundle {
        if (!WrappedTransportAuthorization.isDataMethod(method)) return WrappedTransfer.reply(false)
        val store = WrappedSnapshotStore(app)
        if (method == WrappedTransfer.STATUS) {
            val latest = store.latest()
            return WrappedTransfer.reply(true, latest?.capturedAt ?: 0L).apply {
                putBoolean(WrappedTransfer.KEY_RELEASE_YEARS, latest?.releaseYearsCaptured == true)
                putInt(WrappedTransfer.KEY_RELEASE_YEAR_VERSION, latest?.releaseYearCaptureVersion ?: 0)
            }
        }
        val payload = b ?: return WrappedTransfer.reply(false)
        return try {
            when (method) {
                WrappedTransfer.BEGIN -> {
                    val id = payload.getString(WrappedTransfer.KEY_SESSION).orEmpty()
                    val timestamp = payload.getLong(WrappedTransfer.KEY_CAPTURED)
                    val expected = payload.getInt(WrappedTransfer.KEY_EXPECTED)
                    if (id.length !in 16..80 ||
                        timestamp !in 1L..(System.currentTimeMillis() + 60_000L) ||
                        expected !in 1..100_000
                    ) return WrappedTransfer.reply(false)
                    pending = Pending(id, caller, timestamp, expected,
                        android.os.SystemClock.elapsedRealtime(),
                        payload.getBoolean(WrappedTransfer.KEY_RELEASE_YEARS),
                        payload.getInt(WrappedTransfer.KEY_RELEASE_YEAR_VERSION))
                    WrappedTransfer.reply(true)
                }
                WrappedTransfer.APPEND -> {
                    val p = validatedPending(payload, caller)
                        ?: return WrappedTransfer.reply(false)
                    val array = JSONArray(payload.getString(WrappedTransfer.KEY_BATCH).orEmpty())
                    if (array.length() !in 1..50 || p.rows.size + array.length() > p.expected ||
                        payload.getInt(WrappedTransfer.KEY_SEQUENCE, -1) != p.sequence
                    ) return WrappedTransfer.reply(false)
                    for (i in 0 until array.length()) {
                        p.rows += WrappedTransfer.decodeTrack(array.getJSONObject(i))
                    }
                    p.sequence++
                    WrappedTransfer.reply(true)
                }
                WrappedTransfer.FINISH -> {
                    val p = validatedPending(payload, caller)
                        ?: return WrappedTransfer.reply(false)
                    if (p.rows.size != p.expected) return WrappedTransfer.reply(false)
                    store.save(WrappedSnapshot(p.capturedAt, p.rows.toList(), p.releaseYearsCaptured,
                        p.releaseYearCaptureVersion))
                    runCatching {
                        WrappedNoticeStore.onSnapshotSaved(app, store)
                    }.onFailure {
                        Log.w("GoneSmartWrapped", "Wrapped notice update unavailable", it)
                    }
                    pending = null
                    GoneSmartEventStore.record(
                        app, GoneSmartRuntimeContract.MODE_NONE,
                        "Wrapped snapshot saved (${p.rows.size} library tracks).",
                        appendEvent = true, eventOnly = true, category = "Wrapped"
                    )
                    Log.i("GoneSmartWrapped", "Snapshot saved to companion | count=${p.rows.size}")
                    WrappedTransfer.reply(true, p.capturedAt)
                }
                else -> WrappedTransfer.reply(false)
            }
        } catch (error: Throwable) {
            Log.w("GoneSmartWrapped", "Wrapped transfer failed: $method", error)
            WrappedTransfer.reply(false)
        }
    }

    private fun validatedPending(b: Bundle, caller: Int): Pending? {
        val p = pending ?: return null
        if (android.os.SystemClock.elapsedRealtime() - p.startedAt > 10 * 60_000L) {
            pending = null
            return null
        }
        return p.takeIf {
            it.caller == caller && it.id == b.getString(WrappedTransfer.KEY_SESSION)
        }
    }
}

class WrappedBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = context?.applicationContext ?: return WrappedTransfer.reply(false)
        val uid = Binder.getCallingUid()
        if (!WrappedCaller.isAllowed(app, uid)) return WrappedTransfer.reply(false)
        val identity = Binder.clearCallingIdentity()
        return try {
            WrappedSnapshotEndpoint.process(app, method, extras, uid)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }
    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}

/** Same operating-system identity check for provider and fallback Binder. */
private object WrappedCaller {
    fun isAllowed(context: Context, uid: Int): Boolean =
        WrappedTransportAuthorization.isAllowed(uid, Process.myUid(),
            if (uid >= 0 && uid != Process.myUid())
                context.packageManager.getPackagesForUid(uid).orEmpty().asList()
            else emptyList())
}

/**
 * This Binder lives in the companion process. Its handle is not secret:
 * every incoming data transaction checks the kernel-supplied caller UID,
 * before parsing a payload or touching snapshot storage. API 26+ compatible.
 */
private class WrappedFallbackBinder(private val app: Context) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != WrappedTransfer.TRANSACTION_CALL) {
            return super.onTransact(code, data, reply, flags)
        }
        if (reply == null) return false
        val uid = Binder.getCallingUid()
        if (!WrappedCaller.isAllowed(app, uid)) {
            reply.writeNoException()
            reply.writeBundle(WrappedTransfer.reply(false))
            return true
        }
        data.enforceInterface(WrappedTransfer.DESCRIPTOR)
        val method = data.readString().orEmpty()
        if (!WrappedTransportAuthorization.isDataMethod(method)) {
            reply.writeNoException()
            reply.writeBundle(WrappedTransfer.reply(false))
            return true
        }
        val identity = Binder.clearCallingIdentity()
        val result = try {
            val values = data.readBundle(WrappedTransfer::class.java.classLoader)
            WrappedSnapshotEndpoint.process(app, method, values, uid)
        } catch (error: Exception) {
            Log.w("GoneSmartWrapped", "Authenticated Binder request rejected: $method", error)
            WrappedTransfer.reply(false)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
        if (method == WrappedTransfer.STATUS && result.getBoolean(WrappedTransfer.KEY_OK)) {
            Log.i("GoneSmartWrapped", "Authenticated Binder status accepted")
        }
        reply.writeNoException()
        reply.writeBundle(result)
        return true
    }
}

/**
 * Exported rendezvous only. No BEGIN, APPEND, FINISH or STATUS broadcast is
 * accepted, including on Android 13 and older. Android authenticates the
 * caller on the subsequent direct Binder transaction, not in onReceive().
 */
class WrappedSnapshotReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WrappedTransfer.ACTION || !isOrderedBroadcast ||
            intent.getStringExtra(WrappedTransfer.EXTRA_METHOD) != WrappedTransfer.CONNECT
        ) return
        setResult(Activity.RESULT_OK, null, Bundle().apply {
            putBinder(WrappedTransfer.KEY_BINDER,
                WrappedFallbackBinder(context.applicationContext))
        })
    }
}
