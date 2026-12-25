package io.github.alagga.gonesmart

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.work.*
import kotlin.concurrent.withLock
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
        fun checkForNew(app: Context, size: Int) {
            val p = prefs(app)
            if (size <= 0 || p.getInt("available", 1) == 0 && !p.getBoolean("auto", false)) return
            val now = System.currentTimeMillis()
            if (!AudioScanPolicy.refreshDue(size, p.getInt("seen", 0), now - p.getLong("checked", 0))) return
            if (now - p.getLong("attempted", 0) in 0L until 30_000L) return
            p.edit().putLong("attempted", now).apply()
            val update = p.getBoolean("auto", false) && File(app.noBackupFilesDir, MODEL).exists()
            schedule(app, missing = true, automatic = true, catalogOnly = !update)
        }

        fun schedule(app: Context, continuation: Boolean = false, clear: Boolean = false, missing: Boolean = false,
                     automatic: Boolean = false, catalogOnly: Boolean = false, modelOnly: Boolean = false,
                     scanId: String = java.util.UUID.randomUUID().toString()) {
            val request = OneTimeWorkRequest.Builder(AudioScanWorker::class.java)
                .setInputData(workDataOf("full" to true, "clear" to clear, "missing" to missing, "automatic" to automatic,
                    "catalog" to catalogOnly, "modelOnly" to modelOnly, "scanId" to scanId))
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(!clear).build())
                .build()
            if (!continuation && !automatic) prefs(app).edit().remove("progress").putString("status", when {
                modelOnly -> "Preparing model…"
                clear -> "Removing index and model…"
                catalogOnly -> "Reading GMMP folders…"
                missing -> "Checking missing songs…"
                else -> "Full scan scheduled"
            }).apply()
            WorkManager.getInstance(app).enqueueUniqueWork(JOB, if (continuation)
                ExistingWorkPolicy.APPEND_OR_REPLACE else if (automatic || catalogOnly) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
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

        private val lock = java.util.concurrent.locks.ReentrantLock()
        private val quick = java.util.concurrent.Executors.newSingleThreadExecutor()
        @Volatile private var analyzing: String? = null

        private fun thermal(app: Context) = if (Build.VERSION.SDK_INT >= 29)
            app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0 else 0

        fun enabled(app: Context) = prefs(app).getBoolean("auto", false) && File(app.noBackupFilesDir, MODEL).isFile

        // Never hold the ordered broadcast open during inference.
        @Synchronized fun prioritize(app: Context, path: String, polling: Boolean): Boolean {
            if (analyzing != null) return analyzing == path
            if (!enabled(app) || AudioScanPolicy.pauseReason(thermal(app)) != null) return false
            if (lock.isLocked) return true
            if (polling) return false
            analyzing = path
            quick.execute {
                try {
                    if (!lock.tryLock()) return@execute
                    try {
                        val model = File(app.noBackupFilesDir, MODEL)
                        if (!enabled(app) || !valid(model)) return@execute
                        AudioIndex(app).use { db ->
                            if (db.contains(path)) return@execute
                            val files = AudioFileAccess(app)
                            val stamp = files.stamp(path) ?: return@execute
                            val clips = files.open(path)?.use {
                                AudioExcerpt.read(it.fileDescriptor, path.endsWith(".mp3", true))
                            } ?: return@execute
                            val level = thermal(app)
                            if (clips.isEmpty() || AudioScanPolicy.pauseReason(level) != null) return@execute
                            val vector = AudioEncoder(model.absolutePath, AudioScanPolicy.threadCount(level)).use { it.encode(clips) }
                            if (!enabled(app) || stamp != files.stamp(path)) return@execute
                            db.save(path, stamp, vector, AudioScanPolicy.fingerprint(clips))
                            db.writableDatabase.delete("failures", "path=?", arrayOf(path))
                            val count = android.database.DatabaseUtils.queryNumEntries(db.readableDatabase, "vectors")
                            prefs(app).edit().putInt("available", count.toInt()).apply()
                            Log.i("GoneSmart", "LOCAL AUDIO | priority song indexed | total=$count")
                        }
                    } finally { lock.unlock() }
                } catch (e: Exception) {
                    Log.w("GoneSmart", "LOCAL AUDIO | priority failed | ${e.javaClass.simpleName}")
                } catch (_: LinkageError) {
                    Log.w("GoneSmart", "LOCAL AUDIO | runtime unavailable")
                } finally { analyzing = null }
            }
            return true
        }
    }

    private val app = applicationContext
    private val state = prefs(app)
    private val model = File(app.noBackupFilesDir, MODEL)
    private val temp = File(app.noBackupFilesDir, "$MODEL.part")
    private val scanId = inputData.getString("scanId") ?: id.toString()
    private val missing = inputData.getBoolean("missing", false)
    private val automatic = inputData.getBoolean("automatic", false)
    private val source = "GMMP"
    private var stage = "Starting"
    private fun status(text: String) {
        if (!isStopped) state.edit().putString("status", text).apply()
    }

    override fun doWork(): Result = lock.withLock {
        try {
            if (isStopped) return@withLock Result.failure()
            if (inputData.getBoolean("clear", false)) {
                stage = "Removing audio analysis"
                AudioIndex(app).use { it.writableDatabase.execSQL("DELETE FROM vectors")
                    it.writableDatabase.execSQL("DELETE FROM failures")
                    it.writableDatabase.execSQL("VACUUM") }
                check(!model.exists() || model.delete())
                temp.delete()
                AudioCatalog.clear(app)
                File(app.noBackupFilesDir, "audio-scan-paths").delete()
                AudioMaintenance.configure(app, false)
                state.edit().clear().apply()
                return@withLock Result.success()
            }
            if (inputData.getBoolean("modelOnly", false)) {
                obtainModel()
                status("Discogs-EffNet ready")
                return@withLock Result.success()
            }
            // A queued sample job from a previous build must never become a full scan.
            if (!inputData.getBoolean("full", false) && !inputData.getBoolean("catalog", false)) {
                status("Sample scan retired • saved songs kept")
                return@withLock Result.success()
            }
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | source=$source | automatic=$automatic | missingOnly=$missing | attempt=$runAttemptCount")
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

    private val files by lazy { AudioFileAccess(app) }

    private fun gmmpSongs(): List<AudioSong> {
        stage = "Reading GMMP"
        val cached = AudioCatalog.read(app, scanId)
        if (cached.isNotEmpty()) return cached
        status("Connecting to GMMP…")
        val rows = TagAuditLiveLibrary.request(app, audioPaths = true) { message, _, _ -> status(message) }
        val songs = rows.mapNotNull { track ->
            val path = AudioLookup.normalize(track.folder + "/" + track.filename)
            val songId = track.key.toLongOrNull() ?: return@mapNotNull null
            if (track.folder.isBlank() || !path.startsWith('/') || track.filename.isBlank()) return@mapNotNull null
            AudioSong(songId, path, track.title, track.artist)
        }.distinctBy { it.path }.sortedBy { it.id }
        Log.i("GoneSmart", "LOCAL AUDIO SCAN | GMMP rows=${rows.size} | local paths=${songs.size}")
        if (songs.isNotEmpty() && !isStopped) {
            if (songs.size == rows.size) AudioMaintenance.reconcile(app, songs)
            else Log.i("GoneSmart", "LOCAL AUDIO | incomplete catalog, cleanup deferred")
            AudioCatalog.save(app, scanId, songs)
            state.edit().putString("catalog", scanId).putInt("seen", rows.size)
                .putLong("checked", System.currentTimeMillis()).apply()
        }
        return songs
    }

    private fun scan(): Result {
        if (automatic && !inputData.getBoolean("catalog", false) && !state.getBoolean("auto", false)) return Result.success()
        val start = SystemClock.elapsedRealtime()
        val audio = app.getSystemService(AudioManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        fun thermalLevel() = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
        fun pauseReason(level: Int = thermalLevel()) =
            AudioScanPolicy.pauseReason(level)
        fun pause(reason: String, progress: String = ""): Result {
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | paused=$reason | missingOnly=$missing")
            status("$source • $reason. Retrying automatically. $progress")
            return Result.retry()
        }
        Log.i("GoneSmart", "LOCAL AUDIO SCAN | playback=${audio?.isMusicActive} | thermal=" +
            if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus.toString() else "unknown")
        pauseReason()?.let { return pause(it) }
        stage = "Reading music"
        val catalog = gmmpSongs()
        val all = if (automatic && missing) catalog.asReversed() else catalog
        stage = "Reading audio files"
        if (isStopped) return Result.failure()
        if (all.isEmpty()) { status("No local music found in $source"); return Result.failure() }
        if (inputData.getBoolean("catalog", false)) {
            status("GMMP • ${all.size} songs • catalog updated")
            return Result.success()
        }
        stage = "Opening audio index"
        AudioIndex(app).use { db ->
            val known = db.stamps()
            val errors = db.failures()
            val currentPaths = all.mapTo(hashSetOf()) { it.path }
            val initialCount = known.keys.count { it in currentPaths }
            var newlySaved = 0
            val resume = state.getString("cursorId", "") == scanId
            fun count(key: String) = if (resume) state.getInt(key, 0) else 0
            var done = count("done").coerceIn(0, all.size)
            var encoded = count("encoded")
            var skipped = count("skipped")
            var elapsed = if (resume) state.getLong("duration", 0) else 0L
            val pending = all.drop(done).count { it.path !in known || it.path in errors }
            var left = pending
            fun report(label: String) {
                if (isStopped) return
                val reused = done - encoded - skipped
                val avg = elapsed / encoded.coerceAtLeast(1)
                val eta = if (encoded > 0 && left > 0) " • ~${(avg * left + 59999) / 60000} min left for missing songs" else ""
                val progress = "$done / ${all.size} • ${done * 100 / all.size}%\n" +
                    "$encoded analyzed • $reused reused • $skipped skipped" +
                    if (encoded > 0) "\n$avg ms/song$eta" else ""
                val update = state.edit()
                update.putInt("available", initialCount + newlySaved)
                update.putString("cursorId", scanId).putInt("done", done).putInt("encoded", encoded)
                    .putInt("skipped", skipped).putLong("duration", elapsed).putInt("total", all.size)
                    .putString("progress", progress).putString("status", label).apply()
            }
            fun fail(song: AudioSong, reason: String) {
                if (skipped < 10) Log.w("GoneSmart", "LOCAL AUDIO SCAN | id=${song.id} | $reason")
                db.failed(song.path, reason)
                skipped++
            }
            var encoder: AudioEncoder? = null
            val first = done
            report("Checking GMMP songs")
            try {
                while (done < all.size) {
                    if (isStopped) return Result.failure()
                    if (automatic && !state.getBoolean("auto", false)) {
                        status("Automatic scan stopped")
                        return Result.success()
                    }
                    val level = thermalLevel()
                    pauseReason(level)?.let { report("Cooling down"); return pause(it) }
                    if (done > first && SystemClock.elapsedRealtime() - start > 360_000L) {
                        report("Continuing scan")
                        schedule(app, continuation = true, missing = missing, automatic = automatic, scanId = scanId)
                        return Result.success()
                    }
                    val song = all[done]
                    val path = song.path
                    val saved = known[path]
                    val needsAudio = saved == null || path in errors
                    if (needsAudio || done % 100 == 0) report(if (level >= 3) "Scanning at reduced speed" else "Scanning")
                    if (missing && !needsAudio) { done++; continue }
                    val stamp = files.stamp(path)
                    if (saved != null && stamp == saved) {
                        if (path in errors) db.writableDatabase.delete("failures", "path=?", arrayOf(path))
                        if (needsAudio) left--
                        done++
                        continue
                    }
                    val before = SystemClock.elapsedRealtime()
                    val descriptor = if (stamp != null) files.open(path) else null
                    if (descriptor == null || stamp == null) {
                        descriptor?.close()
                        val folder = AudioTreePath.suggest(path)?.replaceFirst("primary:", "Phone:")?.replaceFirst(":", " / ")
                        fail(song, "Cannot open file • check " + (folder ?: "music folder") + " and refresh GMMP")
                    } else {
                        var problem = "Could not decode audio"
                        val clips = try {
                            descriptor.use { AudioExcerpt.read(it.fileDescriptor, path.endsWith(".mp3", true)) }
                        } catch (e: Exception) {
                            problem = e.message?.takeIf { it == "No playable MP3 excerpt found" ||
                                it == "No valid MP3 frames found in samples" } ?: "Could not decode audio • ${e.javaClass.simpleName}"
                            if (skipped < 3) Log.w("GoneSmart", "LOCAL AUDIO SCAN | decode=${e.javaClass.simpleName}")
                            emptyList()
                        }
                        if (isStopped) return Result.failure()
                        if (clips.isEmpty()) fail(song, problem)
                        else if (stamp != files.stamp(path)) fail(song, "File changed during scan")
                        else {
                            val previousFailures = skipped
                            val digest = AudioScanPolicy.fingerprint(clips)
                            if (saved != null && db.unchanged(path, digest)) {
                                db.writableDatabase.execSQL("UPDATE vectors SET stamp=? WHERE path=?", arrayOf(stamp, path))
                            } else {
                                if (encoder == null) {
                                    obtainModel()
                                    stage = "Loading Discogs-EffNet"
                                    encoder = AudioEncoder(model.absolutePath, AudioScanPolicy.threadCount(thermalLevel()))
                                }
                                stage = "Audio analysis"
                                pauseReason()?.let { report("Cooling down"); return pause(it) }
                                if (isStopped) return Result.failure()
                                val vector = try { encoder.encode(clips) } catch (_: IllegalArgumentException) { null }
                                if (vector == null) fail(song, "No usable audio signal")
                                else if (stamp != files.stamp(path)) fail(song, "File changed during analysis")
                                else {
                                    db.save(path, stamp, vector, digest)
                                    if (saved == null) newlySaved++
                                    encoded++
                                    val rest = AudioScanPolicy.restMs(thermalLevel(), SystemClock.elapsedRealtime() - before)
                                    if (rest > 0) Thread.sleep(rest)
                                    elapsed += SystemClock.elapsedRealtime() - before
                                }
                            }
                            if (path in errors && skipped == previousFailures)
                                db.writableDatabase.delete("failures", "path=?", arrayOf(path))
                        }
                    }
                    if (needsAudio) left--
                    done++
                    if (done % 100 == 0) Log.i("GoneSmart", "LOCAL AUDIO SCAN | done=$done analyzed=$encoded skipped=$skipped")
                }
            } finally { encoder?.close() }
            if (isStopped) return Result.failure()
            val current = all.mapTo(hashSetOf()) { it.path }
            val saved = db.stamps().keys.count { it in current }
            Log.i("GoneSmart", "LOCAL AUDIO SCAN | indexed=$saved | skipped=$skipped | analyzed=$encoded | total=${all.size}")
            state.edit().putInt("available", saved).apply()
            report("Finished • $saved of ${all.size} indexed")
        }
        return Result.success()
    }
}
