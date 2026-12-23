package io.github.alagga.gonesmart

import android.content.ContentUris
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.work.*
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

class AudioScanWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    companion object {
        const val JOB = "audio-effnet-v1"
        const val MODEL = "discogs-effnet-bsdynamic-1.onnx"
        private const val SHA = "a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c"
        fun prefs(app: Context) = app.getSharedPreferences(JOB, Context.MODE_PRIVATE)
        fun schedule(app: Context, full: Boolean, continuation: Boolean = false, clear: Boolean = false, after: Long = -1L) {
            val request = OneTimeWorkRequest.Builder(AudioScanWorker::class.java)
                .setInputData(workDataOf("full" to full, "clear" to clear, "after" to after))
                .setConstraints(Constraints.Builder().setRequiresCharging(full).setRequiresStorageNotLow(!clear).build())
                .build()
            if (!continuation) prefs(app).edit().putString("status", when {
                clear -> "Removing index and model…"
                full -> "Full scan scheduled • connect charger"
                else -> "Test scheduled"
            }).apply()
            WorkManager.getInstance(app).enqueueUniqueWork(JOB, if (continuation)
                ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
        }
        private val lock = Any()
    }

    private val app = applicationContext
    private val state = prefs(app)
    private val model = File(app.noBackupFilesDir, MODEL)
    private val temp = File(app.noBackupFilesDir, "$MODEL.part")
    private val full = inputData.getBoolean("full", false)
    private var stage = "Starting"
    private fun status(text: String) {
        if (!isStopped) state.edit().putString("status", text).apply()
    }

    override fun doWork(): Result = synchronized(lock) {
        try {
            if (isStopped) return@synchronized Result.failure()
            if (inputData.getBoolean("clear", false)) {
                stage = "Removing audio analysis"
                AudioIndex(app).use { it.writableDatabase.execSQL("DELETE FROM vectors")
                    it.writableDatabase.execSQL("VACUUM") }
                check(!model.exists() || model.delete())
                temp.delete()
                state.edit().clear().apply()
                return@synchronized Result.success()
            }
            scan()
        } catch (e: Exception) {
            Log.w("GoneSmart", "LOCAL AUDIO | $stage | ${e.javaClass.simpleName}")
            status("$stage failed • ${e.javaClass.simpleName}. Check access and retry.")
            Result.failure()
        } catch (_: LinkageError) {
            status("Audio runtime unavailable on this device")
            Result.failure()
        }
    }

    private fun valid(file: File): Boolean {
        if (file.length() != 18027718L) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == SHA
    }

    private fun obtainModel() {
        if (valid(model)) return
        stage = "Model download"
        status("Downloading Discogs-EffNet • 18 MB")
        val conn = URL("https://essentia.upf.edu/models/feature-extractors/discogs-effnet/$MODEL")
            .openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            check(conn.responseCode == 200)
            conn.inputStream.use { input -> temp.outputStream().use { out ->
                val bytes = ByteArray(65536)
                var total = 0
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    total += n
                    check(total <= 18027718 && !isStopped)
                    out.write(bytes, 0, n)
                }
            } }
            check(valid(temp) && temp.renameTo(model))
        } finally { conn.disconnect(); temp.delete() }
    }

    private data class Song(val id: Long, val path: String, val stamp: String)
    @Suppress("DEPRECATION")
    private fun songs(): List<Song> = buildList {
        val fields = arrayOf("_id", "_data", "_size", "date_modified")
        val cursor = requireNotNull(app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            fields, "is_music != 0", null, "_id ASC"))
        cursor.use {
            while (it.moveToNext()) {
                val path = it.getString(1) ?: continue
                add(Song(it.getLong(0), path, "${it.getLong(2)}/${it.getLong(3)}"))
            }
        }
    }

    private fun scan(): Result {
        val start = SystemClock.elapsedRealtime()
        stage = "Reading music"
        val all = songs()
        if (all.isEmpty()) { status("No music found in Android media storage"); return Result.failure() }
        val selection = if (full || all.size <= 200) all else List(200) { all[it * all.size / 200] }
        val audio = app.getSystemService(AudioManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        fun busy() = audio?.isMusicActive == true ||
            (Build.VERSION.SDK_INT >= 29 && (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE)
        if (busy()) { status("Waiting for playback to stop or phone to cool"); return Result.retry() }
        obtainModel()
        stage = "Opening audio index"
        AudioIndex(app).use { db ->
            val known = db.stamps()
            if (full) {
                val paths = all.mapTo(hashSetOf()) { it.path }
                known.keys.filterNot { it in paths }.forEach { db.remove(it) }
            }
            val after = inputData.getLong("after", -1L)
            var skipped = selection.count { it.id <= after && known[it.path] != it.stamp }
            var encoded = 0
            var elapsed = 0L
            val pending = selection.filter { it.id > after && known[it.path] != it.stamp }
            val ready = selection.size - pending.size - skipped
            fun progress(): String {
                val time = if (encoded > 0) " • ${elapsed / encoded} ms/song" else ""
                return "${ready + encoded} of ${selection.size} indexed • $skipped skipped$time"
            }
            stage = "Loading Discogs-EffNet"
            if (pending.isNotEmpty()) AudioEncoder(model.absolutePath).use { encoder ->
                stage = "Audio analysis"
                for ((i, song) in pending.withIndex()) {
                    if (isStopped) return Result.failure()
                    if (busy()) {
                        status("Paused • ${progress()}\nWaiting for playback to stop and normal temperature")
                        return Result.retry()
                    }
                    if (i > 0 && SystemClock.elapsedRealtime() - start > 360_000L) {
                        status("Continuing • ${progress()}")
                        schedule(app, full, continuation = true, after = pending[i - 1].id)
                        return Result.success()
                    }
                    if (i % 5 == 0) status("Scanning • ${progress()}")
                    if (song.path in known) db.remove(song.path)
                    val before = SystemClock.elapsedRealtime()
                    val clips = try {
                        AudioExcerpt.read(app, ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, song.id))
                    } catch (_: Exception) { emptyList() }
                    if (clips.isEmpty()) {
                        skipped++
                        continue
                    }
                    val vector = encoder.encode(clips)
                    db.save(song.path, song.stamp, vector)
                    encoded++
                    elapsed += SystemClock.elapsedRealtime() - before
                    if (encoded % 50 == 0) Log.i("GoneSmart", "LOCAL AUDIO SCAN | ${progress()}")
                }
            }
            stage = "Checking neighbors"
            val available = db.stamps()
            if (available.isEmpty()) {
                status("No songs decoded. Check media access and formats.")
                return Result.failure()
            }
            val sample = selection.firstOrNull { it.path in available }
            val searchStart = System.nanoTime()
            val top = if (sample == null) emptyList() else db.neighbors(listOf(sample.path), 5)[sample.path].orEmpty()
            val ms = (System.nanoTime() - searchStart) / 1_000_000
            val summary = "Finished • ${progress()}\n${available.size} saved • example search ${ms} ms"
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | $summary")
            state.edit().putString("example", if (sample == null) "" else
                "Similar to " + File(sample.path).nameWithoutExtension + "\n" +
                    top.joinToString("\n") { "%.2f  ".format(it.score) + File(it.path).nameWithoutExtension }).apply()
            status(summary)
        }
        return Result.success()
    }
}
