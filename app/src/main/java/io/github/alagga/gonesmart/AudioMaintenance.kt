package io.github.alagga.gonesmart

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import androidx.work.*
import java.util.concurrent.TimeUnit

/** Periodic work only enqueues a normal serialized scan, never opens a second writer. */
class AudioMaintenance(context: Context, params: WorkerParameters) : Worker(context, params) {
    companion object {
        private const val NAME = "audio-daily-update"

        fun configure(app: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(app)
            if (!enabled) manager.cancelUniqueWork(NAME)
            else manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequest.Builder(AudioMaintenance::class.java, 24, TimeUnit.HOURS)
                    .setInitialDelay(24, TimeUnit.HOURS).build())
        }

        internal fun reconcile(app: Context, songs: List<AudioSong>) {
            if (songs.isEmpty()) return
            val mounted = app.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty()
                .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
                .mapNotNull { if (it.isPrimary) "primary" else it.uuid }.toSet()
            val paths = songs.mapTo(hashSetOf()) { it.path }
            AudioIndex(app).use { index ->
                val saved = index.stamps().keys
                val stale = AudioScanPolicy.stale(saved + index.failures().keys, paths, mounted)
                if (stale.isNotEmpty()) {
                    val db = index.writableDatabase
                    db.beginTransaction()
                    try {
                        for (path in stale) {
                            index.remove(path)
                            db.delete("failures", "path=?", arrayOf(path))
                        }
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
                AudioScanWorker.prefs(app).edit().putInt("available", saved.count { it in paths })
                    .putInt("catalogCount", paths.size).putInt("removed", stale.count { it in saved }).apply()
            }
        }
    }

    override fun doWork(): Result {
        if (AudioScanWorker.prefs(applicationContext).getBoolean("auto", false) &&
            java.io.File(applicationContext.noBackupFilesDir, AudioScanWorker.MODEL).exists()) {
            AudioScanWorker.schedule(applicationContext, true, missing = true, automatic = true)
        }
        return Result.success()
    }
}
