package io.github.alagga.gonesmart

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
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
                     scanId: String = java.util.UUID.randomUUID().toString()) {
            val request = OneTimeWorkRequest.Builder(AudioScanWorker::class.java)
                .setInputData(workDataOf("full" to full, "clear" to clear, "after" to after, "scanId" to scanId))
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
    private val scanId = inputData.getString("scanId") ?: id.toString()
    private val snapshot = File(app.noBackupFilesDir, "audio-scan-paths")
    private val source = "GMMP"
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
                "GMMP unavailable. Open GMMP, finish any tag scan and retry."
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

    private data class Song(val id: Long, val path: String)
    private val files by lazy { AudioFileAccess(app) }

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

    private fun scan(): Result {
        val start = SystemClock.elapsedRealtime()
        val audio = app.getSystemService(AudioManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        fun thermalLevel() = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
        fun pauseReason(level: Int = thermalLevel()) =
            AudioScanPolicy.pauseReason(full, audio?.isMusicActive == true, level)
        fun pause(reason: String, progress: String = ""): Result {
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | paused=$reason | full=$full")
            status("$source • $reason. Retrying automatically. $progress")
            return Result.retry()
        }
        Log.i("GoneSmart", "LOCAL AUDIO SCAN | playback=${audio?.isMusicActive} | thermal=" +
            if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus.toString() else "unknown")
        pauseReason()?.let { return pause(it) }
        stage = "Reading music"
        val all = gmmpSongs()
        stage = "Reading audio files"
        if (isStopped) return Result.failure()
        if (all.isEmpty()) { status("No local music found in $source"); return Result.failure() }
        val selection = if (full || all.size <= 200) all else List(200) { all[it * all.size / 200] }
        status("$source • Checking ${selection.size} songs")
        pauseReason()?.let { return pause(it) }
        state.edit().remove("example").apply()
        obtainModel()
        stage = "Opening audio index"
        AudioIndex(app).use { db ->
            val known = db.stamps()
            // Only reuse a continuation cursor from a GMMP scan, including pre-upgrade jobs.
            val after = if (inputData.getBoolean("gmmp", true))
                inputData.getLong("after", -1L) else -1L
            val pending = ArrayList<Song>()
            var skipped = 0
            for (song in selection) {
                if (isStopped) return Result.failure()
                val saved = known[song.path]
                if (saved != null && saved == files.stamp(song.path)) continue
                if (song.id <= after) skipped++ else pending.add(song)
            }
            var unreadable = 0
            var decodeFailures = 0
            var encoded = 0
            var elapsed = 0L
            val ready = selection.size - pending.size - skipped
            fun progress(): String {
                val time = if (encoded > 0) " • ${elapsed / encoded} ms/song" else ""
                val access = if (unreadable > 0) "\n$unreadable unreadable • allow the music folder" else ""
                return "$source • ${ready + encoded} of ${selection.size} indexed • $skipped skipped$time$access"
            }
            stage = "Loading Discogs-EffNet"
            val initialLevel = thermalLevel()
            pauseReason(initialLevel)?.let { return pause(it, progress()) }
            val threads = AudioScanPolicy.threadCount(initialLevel)
            var previousLevel = -1
            var slowSongs = 0
            if (pending.isNotEmpty()) AudioEncoder(model.absolutePath, threads).use { encoder ->
                stage = "Audio analysis"
                for ((i, song) in pending.withIndex()) {
                    if (isStopped) return Result.failure()
                    val level = thermalLevel()
                    pauseReason(level)?.let { return pause(it, progress()) }
                    val slow = AudioScanPolicy.restMs(level, 0) > 0
                    if (level != previousLevel) {
                        Log.i("GoneSmart", "LOCAL AUDIO SCAN | thermal=$level | reduced=$slow | threads=$threads")
                    }
                    if (i > 0 && SystemClock.elapsedRealtime() - start > 360_000L) {
                        status("Continuing • ${progress()}")
                        schedule(app, full, continuation = true, after = pending[i - 1].id, scanId = scanId)
                        return Result.success()
                    }
                    if (i % 5 == 0 || level != previousLevel) {
                        val label = if (slow) "Scanning at reduced speed" else "Scanning"
                        status("$label • ${progress()}")
                    }
                    previousLevel = level
                    val stamp = files.stamp(song.path)
                    val descriptor = if (stamp != null) files.open(song.path) else null
                    if (descriptor == null || stamp == null) {
                        descriptor?.close()
                        unreadable++
                        if (unreadable == 1) Log.w("GoneSmart", "LOCAL AUDIO SCAN | file access unavailable")
                        skipped++
                        continue
                    }
                    val before = SystemClock.elapsedRealtime()
                    val clips = try {
                        descriptor.use { AudioExcerpt.read(it.fileDescriptor) }
                    } catch (e: Exception) {
                        if (decodeFailures < 3) Log.w("GoneSmart", "LOCAL AUDIO SCAN | decode=${e.javaClass.simpleName}")
                        emptyList()
                    }
                    if (clips.isEmpty()) decodeFailures++
                    if (clips.isEmpty() || stamp != files.stamp(song.path)) {
                        if (clips.isNotEmpty()) Log.i("GoneSmart", "LOCAL AUDIO SCAN | skipped changing file")
                        skipped++
                        continue
                    }
                    if (isStopped) return Result.failure()
                    pauseReason()?.let { return pause(it, progress()) }
                    val vector = encoder.encode(clips)
                    if (stamp != files.stamp(song.path)) {
                        skipped++
                        continue
                    }
                    if (isStopped) return Result.failure()
                    db.save(song.path, stamp, vector)
                    encoded++
                    val rest = AudioScanPolicy.restMs(thermalLevel(), SystemClock.elapsedRealtime() - before)
                    if (rest > 0) {
                        slowSongs++
                        if (i < pending.lastIndex) Thread.sleep(rest)
                    }
                    elapsed += SystemClock.elapsedRealtime() - before
                    if (encoded % 50 == 0) Log.i("GoneSmart", "LOCAL AUDIO SCAN | ${progress()}")
                }
            }
            stage = "Checking neighbors"
            // Avoid pruning good vectors when syncing, storage is unavailable or the catalogue differs.
            val current = all.mapTo(hashSetOf()) { it.path }
            if (full && skipped == 0) {
                known.keys.filterNot { it in current || File(it).exists() }.forEach { db.remove(it) }
            }
            snapshot.delete()
            val available = db.stamps().filterKeys { it in current }
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | direct=${files.directReads} | folder=${files.folderReads} | " +
                "unreadable=$unreadable | decodeFailures=$decodeFailures | skipped=$skipped | indexed=${ready + encoded}")
            if (ready + encoded == 0) {
                status(if (unreadable > 0)
                    "Cannot read $unreadable files. Choose Allow music folder for each location, then retry."
                    else "No audio decoded. Check file formats and export a diagnostic log.")
                return Result.failure()
            }
            val sample = selection.firstOrNull { it.path in available && available[it.path] == files.stamp(it.path) }
            val searchStart = System.nanoTime()
            val top = if (sample == null) emptyList() else db.neighbors(listOf(sample.path), 5, current)[sample.path].orEmpty()
            val ms = (System.nanoTime() - searchStart) / 1_000_000
            val speed = if (slowSongs > 0) " • $slowSongs at reduced speed" else ""
            val summary = "Finished • ${progress()}$speed\n${available.size} saved • example search ${ms} ms"
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | $summary")
            state.edit().putString("example", if (sample == null) "" else
                "Similar to " + File(sample.path).nameWithoutExtension + "\n" +
                    top.joinToString("\n") { "%.2f  ".format(it.score) + File(it.path).nameWithoutExtension }).apply()
            status(summary)
        }
        return Result.success()
    }
}
