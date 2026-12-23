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
        fun schedule(app: Context, full: Boolean, continuation: Boolean = false, clear: Boolean = false, after: Long = -1L,
                     gmmp: Boolean = true, scanId: String = java.util.UUID.randomUUID().toString()) {
            val request = OneTimeWorkRequest.Builder(AudioScanWorker::class.java)
                .setInputData(workDataOf("full" to full, "clear" to clear, "after" to after, "gmmp" to gmmp, "scanId" to scanId))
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
    private val gmmp = inputData.getBoolean("gmmp", false)
    private val scanId = inputData.getString("scanId") ?: id.toString()
    private val snapshot = File(app.noBackupFilesDir, "audio-scan-paths")
    private val source = if (gmmp) "GMMP" else "Android"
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
                snapshot.delete()
                state.edit().clear().apply()
                return@synchronized Result.success()
            }
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | source=$source | full=$full | attempt=$runAttemptCount")
            scan()
        } catch (e: Exception) {
            Log.w("GoneSmart", "LOCAL AUDIO | $stage | ${e.javaClass.simpleName}")
            status(if (stage == "Reading GMMP")
                "GMMP unavailable. Open GMMP, finish any tag scan and retry, or select Android."
                else "$stage failed • ${e.javaClass.simpleName}. Check access and retry.")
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

    private data class Song(val id: Long, val path: String, val mediaStamp: String? = null) {
        fun stamp(): String? {
            val file = File(path)
            val bytes = file.length()
            val modified = file.lastModified()
            return if (bytes > 0 && modified > 0) "$bytes/$modified" else mediaStamp
        }
    }

    // One authenticated, read-only catalogue per scan. Later chunks can continue after GMMP closes.
    private fun gmmpSongs(): List<Song> {
        stage = "Reading GMMP"
        val cached = runCatching {
            java.io.DataInputStream(snapshot.inputStream().buffered()).use { input ->
                check(input.readUTF() == scanId)
                val count = input.readInt()
                require(count in 1..100000)
                List(count) { Song(input.readLong(), input.readUTF()) }
            }
        }.getOrNull()
        if (cached != null) return cached
        status("Connecting to GMMP…")
        val rows = TagAuditLiveLibrary.request(app, audioPaths = true) { message, _, _ -> status(message) }
        val songs = rows.mapNotNull { track ->
            val path = AudioLookup.normalize(track.folder + "/" + track.filename)
            val songId = track.key.toLongOrNull() ?: return@mapNotNull null
            if (track.folder.isBlank() || !path.startsWith('/') || track.filename.isBlank()) return@mapNotNull null
            Song(songId, path)
        }.distinctBy { it.path }.sortedBy { it.id }
        Log.i("GoneSmart", "LOCAL AUDIO SCAN | GMMP rows=${rows.size} | local paths=${songs.size}")
        if (songs.isNotEmpty()) {
            java.io.DataOutputStream(snapshot.outputStream().buffered()).use { output ->
                output.writeUTF(scanId)
                output.writeInt(songs.size)
                songs.forEach { output.writeLong(it.id); output.writeUTF(it.path) }
            }
        }
        return songs
    }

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
        val audio = app.getSystemService(AudioManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        fun pauseReason(): String? {
            val thermal = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
            return AudioScanPolicy.pauseReason(full, audio?.isMusicActive == true, thermal)
        }
        fun pause(reason: String, progress: String = ""): Result {
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | paused=$reason | full=$full")
            status("$source • $reason. Retrying automatically. $progress")
            return Result.retry()
        }
        Log.i("GoneSmart", "LOCAL AUDIO SCAN | playback=${audio?.isMusicActive} | thermal=" +
            if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus.toString() else "unknown")
        pauseReason()?.let { return pause(it) }
        stage = "Reading music"
        val all = if (gmmp) gmmpSongs() else songs()
        stage = "Reading audio files"
        if (isStopped) return Result.failure()
        if (all.isEmpty()) { status("No local music found in $source"); return Result.failure() }
        val selection = if (full || all.size <= 200) all else List(200) { all[it * all.size / 200] }
        status("$source • Checking ${selection.size} songs")
        obtainModel()
        stage = "Opening audio index"
        AudioIndex(app).use { db ->
            val known = db.stamps()
            val after = inputData.getLong("after", -1L)
            val pending = ArrayList<Song>()
            var skipped = 0
            for (song in selection) {
                if (isStopped) return Result.failure()
                val saved = known[song.path]
                if (saved != null && saved == song.stamp()) continue
                if (song.id <= after) skipped++ else pending.add(song)
            }
            var encoded = 0
            var elapsed = 0L
            val ready = selection.size - pending.size - skipped
            fun progress(): String {
                val time = if (encoded > 0) " • ${elapsed / encoded} ms/song" else ""
                return "$source • ${ready + encoded} of ${selection.size} indexed • $skipped skipped$time"
            }
            stage = "Loading Discogs-EffNet"
            if (pending.isNotEmpty()) AudioEncoder(model.absolutePath).use { encoder ->
                stage = "Audio analysis"
                for ((i, song) in pending.withIndex()) {
                    if (isStopped) return Result.failure()
                    pauseReason()?.let { return pause(it, progress()) }
                    if (i > 0 && SystemClock.elapsedRealtime() - start > 360_000L) {
                        status("Continuing • ${progress()}")
                        schedule(app, full, continuation = true, after = pending[i - 1].id, gmmp = gmmp, scanId = scanId)
                        return Result.success()
                    }
                    if (i % 5 == 0) status("Scanning • ${progress()}")
                    val stamp = song.stamp()
                    if (stamp == null) {
                        if (skipped < 3) Log.w("GoneSmart", "LOCAL AUDIO SCAN | inaccessible file")
                        skipped++
                        continue
                    }
                    val before = SystemClock.elapsedRealtime()
                    val clips = try {
                        val uri = if (gmmp) android.net.Uri.fromFile(File(song.path))
                            else ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, song.id)
                        AudioExcerpt.read(app, uri)
                    } catch (e: Exception) {
                        if (skipped < 3) Log.w("GoneSmart", "LOCAL AUDIO SCAN | decode=${e.javaClass.simpleName}")
                        emptyList()
                    }
                    if (clips.isEmpty() || stamp != song.stamp()) {
                        if (clips.isNotEmpty()) Log.i("GoneSmart", "LOCAL AUDIO SCAN | skipped changing file")
                        skipped++
                        continue
                    }
                    val vector = encoder.encode(clips)
                    if (stamp != song.stamp()) {
                        skipped++
                        continue
                    }
                    if (isStopped) return Result.failure()
                    db.save(song.path, stamp, vector)
                    encoded++
                    elapsed += SystemClock.elapsedRealtime() - before
                    if (encoded % 50 == 0) Log.i("GoneSmart", "LOCAL AUDIO SCAN | ${progress()}")
                }
            }
            stage = "Checking neighbors"
            // Avoid pruning good vectors when syncing, storage is unavailable or the catalogue differs.
            if (full && gmmp && skipped == 0) {
                val current = all.mapTo(hashSetOf()) { it.path }
                known.keys.filterNot { it in current || File(it).exists() }.forEach { db.remove(it) }
            }
            if (gmmp) snapshot.delete()
            val available = db.stamps()
            if (ready + encoded == 0) {
                status("No songs decoded. Check media access and formats.")
                return Result.failure()
            }
            val sample = selection.firstOrNull { it.path in available && available[it.path] == it.stamp() }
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
