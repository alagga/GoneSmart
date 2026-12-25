package io.github.alagga.gonesmart

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import android.util.Log
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Explicitly enabled, local-only diagnostic history. No logcat permission,
 * service, polling, network requests or new GMMP hooks. Explicit ordered
 * broadcasts use a private capability distributed via framework preferences.
 * This avoids relying on provider visibility in the hooked host.
 */
internal object DetailedMatchHistory {
    const val EXTRA_TRACE = "match_trace"
    const val ACTION_APPEND = "io.github.alagga.gonesmart.action.APPEND_MATCH_HISTORY"
    const val TOKEN_KEY = "match_history_transport_token"
    const val MAX_BATCH_BYTES = 128 * 1024
    const val MAX_SEGMENT_BYTES = 8L * 1024 * 1024
    const val MAX_SEGMENTS = 8
    private const val TAG = "GoneSmart"

    private val failed = AtomicBoolean(false)
    private val queueFull = AtomicBoolean(false)
    private val publisher by lazy {
        ThreadPoolExecutor(
            0, 1, 20L, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(8),
            { runnable -> Thread(runnable, "GoneSmartMatchHistory").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy()
        )
    }

    fun publish(context: Context?, trace: String, token: String?) {
        val app = context?.applicationContext ?: return
        if (trace.isBlank() || trace.toByteArray(Charsets.UTF_8).size > MAX_BATCH_BYTES) return
        if (token.isNullOrBlank()) {
            if (failed.compareAndSet(false, true)) Log.w(TAG, "MATCH HISTORY | transport credential unavailable")
            return
        }
        try {
            publisher.execute {
                val ok = runCatching {
                    val completed = CountDownLatch(1)
                    val saved = AtomicBoolean(false)
                    val intent = Intent(ACTION_APPEND)
                        .setClassName(BuildConfig.APPLICATION_ID, GoneSmartEventReceiver::class.java.name)
                        .putExtra(EXTRA_TRACE, trace)
                        .putExtra(TOKEN_KEY, token)
                    app.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            saved.set(resultCode == Activity.RESULT_OK)
                            completed.countDown()
                        }
                    }, Handler(Looper.getMainLooper()), Activity.RESULT_CANCELED, null, null)
                    completed.await(5, TimeUnit.SECONDS) && saved.get()
                }.getOrDefault(false)
                if (!ok && failed.compareAndSet(false, true)) {
                    Log.w(TAG, "MATCH HISTORY | companion write not acknowledged")
                } else if (ok) {
                    if (failed.getAndSet(false)) Log.i(TAG, "MATCH HISTORY | companion write recovered")
                }
            }
            queueFull.set(false)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            if (queueFull.compareAndSet(false, true)) Log.w(TAG, "MATCH HISTORY | diagnostic backlog full; batch dropped")
        }
    }

    fun receive(context: Context, intent: Intent, pending: BroadcastReceiver.PendingResult) {
        val app = context.applicationContext
        val repository = GoneSmartSettingsRepository(app)
        val token = intent.getStringExtra(TOKEN_KEY)
        val trace = intent.getStringExtra(EXTRA_TRACE)
        if (!repository.canAcceptMatchHistory(token) || trace.isNullOrBlank() ||
            trace.toByteArray(Charsets.UTF_8).size > MAX_BATCH_BYTES) {
            pending.finish()
            return
        }
        try {
            publisher.execute {
                try {
                    if (repository.canAcceptMatchHistory(token) && append(app, trace)) {
                        pending.resultCode = Activity.RESULT_OK
                    }
                } catch (_: Exception) {
                    Log.w(TAG, "MATCH HISTORY | companion storage write failed")
                } finally {
                    pending.finish()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            pending.finish()
        }
    }

    private fun directory(context: Context) = File(context.noBackupFilesDir, "match-history")

    @Synchronized
    fun append(context: Context, trace: String): Boolean {
        // Check opt-in again inside the write lock, including queued batches.
        if (!GoneSmartSettingsRepository(context).isDetailedMatchHistoryEnabled()) return false
        return BoundedMatchHistory(directory(context), MAX_SEGMENT_BYTES, MAX_SEGMENTS, MAX_BATCH_BYTES)
            .append(trace)
    }

    @Synchronized
    fun clear(context: Context): Boolean =
        BoundedMatchHistory(directory(context), MAX_SEGMENT_BYTES, MAX_SEGMENTS, MAX_BATCH_BYTES).clear()

    @Synchronized
    fun bytes(context: Context): Long =
        BoundedMatchHistory(directory(context), MAX_SEGMENT_BYTES, MAX_SEGMENTS, MAX_BATCH_BYTES)
            .segments().sumOf { it.length() }

    @Synchronized
    fun writeToZip(context: Context, zip: ZipOutputStream) {
        val files = BoundedMatchHistory(directory(context), MAX_SEGMENT_BYTES, MAX_SEGMENTS, MAX_BATCH_BYTES).segments()
        require(files.isNotEmpty()) { "No match history yet. Enable it and listen with Smart DJ." }
        files.forEachIndexed { index, file ->
            zip.putNextEntry(ZipEntry("match-history-" + (index + 1) + ".tsv"))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

/** Pure bounded storage policy. Each batch is appended as a complete unit. */
internal class BoundedMatchHistory(
    private val dir: File,
    private val segmentLimit: Long,
    private val segmentCount: Int,
    private val batchLimit: Int
) {
    fun segments(): List<File> = dir.listFiles()
        ?.filter { it.isFile && it.name.matches(Regex("segment-[0-9]+[.]tsv")) && it.length() > 0 }
        ?.sortedBy { it.name.substringAfter("segment-").substringBefore(".").toLongOrNull() ?: 0L }
        .orEmpty()

    fun append(trace: String): Boolean {
        val bytes = (trace.trimEnd('\n') + "\n").toByteArray(Charsets.UTF_8)
        if (trace.isBlank() || bytes.size > batchLimit || bytes.size > segmentLimit) return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val files = segments()
        var current = files.lastOrNull()
        if (current == null || current.length() + bytes.size > segmentLimit) {
            val last = current?.name?.substringAfter("segment-")?.substringBefore(".")?.toLongOrNull() ?: 0L
            val next = maxOf(System.currentTimeMillis(), last + 1)
            for (old in files.take((files.size - segmentCount + 1).coerceAtLeast(0))) {
                if (!old.delete()) return false
            }
            current = File(dir, "segment-$next.tsv")
        }
        current.appendBytes(bytes)
        return true
    }

    fun clear(): Boolean = segments().map { it.delete() }.all { it }
}

/** TSV records have escaped control characters and an explicit truncation marker. */
internal class MatchHistoryTrace(private val batchId: String, private val byteLimit: Int = 112 * 1024) {
    private val buffer = StringBuilder()
    private var bytes = 0
    private var omitted = 0

    fun row(type: String, vararg fields: Any?) {
        val line = (listOf(type, batchId) + fields.toList()).joinToString("\t") {
            it?.toString()?.take(512)?.replace("\\", "\\\\")
                ?.replace("\r", "\\r")?.replace("\n", "\\n")?.replace("\t", "\\t") ?: ""
        } + "\n"
        val size = line.toByteArray(Charsets.UTF_8).size
        if (bytes + size > byteLimit - 128) {
            omitted++
            return
        }
        buffer.append(line)
        bytes += size
    }

    fun finish(): String = buffer.toString() +
        if (omitted == 0) "" else "TRUNCATED\t$batchId\t$omitted\n"
}


/** A private framework-distributed capability authenticates Android 13 broadcasts. */
internal object MatchHistoryTransportPolicy {
    fun accepts(enabled: Boolean, expected: String?, supplied: String?): Boolean {
        if (!enabled || expected == null || supplied == null ||
            expected.length != 36 || supplied.length != 36) return false
        return java.security.MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8)
        )
    }
}
