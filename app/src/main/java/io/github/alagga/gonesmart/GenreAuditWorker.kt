package io.github.alagga.gonesmart

import android.app.NotificationManager
import android.content.Context
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Drain requests persisted by earlier builds without contacting a provider. */
class GenreAuditWorker(context:Context,params:WorkerParameters):Worker(context,params) {
    override fun doWork():Result {
        clear(applicationContext)
        return Result.success()
    }
    companion object {
        private fun clear(context:Context) {
            val notifications=context.getSystemService(NotificationManager::class.java)
            notifications.cancel(2411)
            notifications.cancel(2412)
        }
        fun retire(context:Context) {
            clear(context)
            val work=WorkManager.getInstance(context)
            work.cancelUniqueWork("gonesmart_genre_audit")
            work.cancelUniqueWork("gonesmart_metadata_audit")
        }
    }
}
