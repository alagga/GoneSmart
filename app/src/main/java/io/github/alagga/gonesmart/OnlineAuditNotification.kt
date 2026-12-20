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
    private data class Rate(val token:String,val first:Int,val start:Long)
    private val rates=mutableMapOf<Boolean,Rate>()
    @Synchronized fun clear(context: Context, metadata: Boolean) {
        rates.remove(metadata)
        context.getSystemService(NotificationManager::class.java).cancel(if (metadata) 2411 else 2412)
    }
    @Synchronized fun update(context: Context, metadata: Boolean, activeOnly: Boolean = false) {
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
            val now=android.os.SystemClock.elapsedRealtime()
            if(state.status!="RUNNING" || state.error.isNotBlank()) rates.remove(metadata)
            val rate=rates[metadata]?.takeIf { it.token==state.token && it.first<=state.done }
                ?: Rate(state.token,state.done,now).also { if(state.status=="RUNNING") rates[metadata]=it }
            val speed=LibraryGate.stats(state.done-rate.first,state.total-rate.first,now-rate.start)
                .substringAfter(" · ","")
            val short = state.done.toString()+" / "+state.total+" · "+status+
                if(speed.isEmpty()) "" else " · "+speed
            fun control(label:String):Notification.Action {
                val command=Intent(context,OnlineCheckControl::class.java)
                    .setAction(label)
                    .setData(android.net.Uri.parse("gonesmart://check/$id/${state.token}"))
                    .putExtra("metadata",metadata)
                val pending=PendingIntent.getBroadcast(context,id,command,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val icon=when(label) {
                    "Resume" -> android.R.drawable.ic_media_play
                    "Pause" -> android.R.drawable.ic_media_pause
                    else -> android.R.drawable.ic_menu_close_clear_cancel
                }
                return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context,icon),label,pending).build()
            }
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
                .apply {
                    for(label in OnlineAuditStatusPolicy.controls(state.status)) addAction(control(label))
                }.build()
            manager.notify(id,notification)
        } catch (e: Exception) {
            // Notification denial/system failure is not provider or queue failure.
            Log.w("GoneSmart","OnlineAudit | notification unavailable ("+e.javaClass.simpleName+")")
        }
    }
}

/** Immutable actions target a specific provider and queue generation. */
class OnlineCheckControl:android.content.BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val token=intent.data?.lastPathSegment ?: return
        val command=intent.action ?: return
        val metadata=intent.getBooleanExtra("metadata",false)
        val pending=goAsync()
        Thread({
            try { GenreAuditWorker.control(context.applicationContext,metadata,token,command) }
            finally { pending.finish() }
        },"OnlineCheckControl").start()
    }
}
