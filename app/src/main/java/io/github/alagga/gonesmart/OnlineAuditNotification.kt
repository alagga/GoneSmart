package io.github.alagga.gonesmart

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

/** Independent ordinary progress notifications for persisted WorkManager jobs.
 * Notifications do not keep a process alive; the existing queue owns execution. */
internal object OnlineAuditNotification {
    private const val CHANNEL = "gonesmart_online_audit"
    fun permitted(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    fun clear(context: Context, metadata: Boolean) {
        context.getSystemService(NotificationManager::class.java).cancel(if (metadata) 2411 else 2412)
    }
    fun update(context: Context, metadata: Boolean, activeOnly: Boolean = false) {
        try {
            val state = GenreAuditStore.get(context,metadata).state() ?: return
            if (activeOnly && state.status != "RUNNING") return
            val manager = context.getSystemService(NotificationManager::class.java)
            val id = if (metadata) 2411 else 2412
            if (!permitted(context)) return
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Library online checks",
                NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress, retry status and results of user-started online library checks."
            })
            val intent = Intent(context,TagAuditActivity::class.java)
                .putExtra("genres_only",!metadata)
                .putExtra("open_online_status",true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val open = PendingIntent.getActivity(context,id,intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val provider = if (metadata) "MusicBrainz" else "Last.fm"
            val status = when (state.status) {
                "RUNNING" -> if (state.error.isBlank()) "Checking / scheduled" else "Waiting to retry"
                "PAUSED" -> "Paused"
                "FAILED" -> "Action required"
                "COMPLETE" -> "Complete"
                else -> state.status
            }
            val short = state.done.toString()+" / "+state.total+" · "+status
            val notification = Notification.Builder(context,CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(provider+" "+if (metadata) "metadata check" else "genre check")
                .setContentText(short)
                .setStyle(Notification.BigTextStyle().bigText(short+
                    if (state.error.isNotBlank()) "\n"+state.error else ""))
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(state.status=="RUNNING")
                .setAutoCancel(state.status=="COMPLETE" || state.status=="FAILED")
                .apply { if (state.status=="RUNNING" && state.total>0) setProgress(state.total,state.done,false) }
                .build()
            manager.notify(id,notification)
        } catch (e: Exception) {
            // Notification denial/system failure is not provider or queue failure.
            Log.w("GoneSmart","OnlineAudit | notification unavailable ("+e.javaClass.simpleName+")")
        }
    }
}
