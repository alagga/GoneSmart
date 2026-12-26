package io.github.alagga.gonesmart

import android.app.*
import android.content.*
import android.os.*
import android.view.View
import android.widget.Button
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One user-started operation, shared by its in-app and notification controls. */
internal class LibraryOperation(activity:Activity,val title:String,genre:Boolean=false) {
    val gate=LibraryGate()
    val key=UUID.randomUUID().toString()
    private val app=activity.applicationContext
    val id=ids.incrementAndGet()
    private val start=SystemClock.elapsedRealtime()
    private val open=PendingIntent.getActivity(app,id,Intent(app,activity.javaClass)
        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra("genres_only",genre),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private var base=start
    private var last=0L
    private var stage=""
    private var previous=0
    @Volatile private var detail="Starting…"
    @Volatile private var total=0
    @Volatile private var done=0
    var cleanup:(()->Unit)?=null
    var listener:(()->Unit)?=null
    private val manager=app.getSystemService(NotificationManager::class.java)
    companion object {
        fun notificationsAllowed(context:Context):Boolean =
            (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) &&
                context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

        val jobs=ConcurrentHashMap<String,LibraryOperation>()
        private val ids=java.util.concurrent.atomic.AtomicInteger(4300)
        private const val CHANNEL="library_tasks_v1"
        val main by lazy { Handler(Looper.getMainLooper()) }
    }
    init {
        jobs[key]=this
        try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Library tasks",NotificationManager.IMPORTANCE_LOW))
            app.startForegroundService(Intent(app,LibraryTaskService::class.java))
        } catch(e:RuntimeException) {
            android.util.Log.w("GoneSmart","Library foreground service unavailable: "+e.javaClass.simpleName)
            android.widget.Toast.makeText(app,"Keep GoneSmart open for this task.",android.widget.Toast.LENGTH_LONG).show()
        }
    }
    fun command(action:String) {
        if(jobs[key]!==this) return
        gate.command(action,SystemClock.elapsedRealtime())
        listener?.invoke()
        if(jobs[key]===this) publish()
        LibraryTaskService.current?.power()
    }
    fun await() {
        if(!gate.proceed()) throw java.util.concurrent.CancellationException()
    }
    @Synchronized fun progress(label:String,n:Int,count:Int) {
        val now=SystemClock.elapsedRealtime()
        val active=gate.active(now)
        if(stage!=label || n<previous || count!=total) { stage=label; base=active }
        total=count
        previous=n
        done=n
        detail=listOf(label,LibraryGate.stats(n,count,active-base)).filter { it.isNotBlank() }.joinToString(" · ")
        if(now-start>=3500 && (now-last>=900 || n==count && count>0)) {
            last=now
            main.post { if(jobs[key]===this) publish() }
        }
    }
    private fun publish() {
        runCatching { manager.notify(id,notification()) }
    }
    fun notification(result:String?=null):Notification {
        val text=result ?: when {
            gate.cancelled -> "Stopping after current step…"
            gate.paused -> "Paused after current step · $detail"
            else -> detail
        }
        val builder=Notification.Builder(app,CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true).setOngoing(result==null).setAutoCancel(result!=null).setContentIntent(open)
        if(result==null) {
            builder.setProgress(total,done,total<=0)
            if(!gate.cancelled) for(label in listOf(if(gate.paused) "Resume" else "Pause","Cancel")) {
                val intent=Intent(app,LibraryTaskControl::class.java).setAction(label)
                    .setData(android.net.Uri.parse("gonesmart://local/$key"))
                val pending=PendingIntent.getBroadcast(app,id,intent,PendingIntent.FLAG_IMMUTABLE)
                val icon=when(label) {
                    "Resume" -> android.R.drawable.ic_media_play
                    "Pause" -> android.R.drawable.ic_media_pause
                    else -> android.R.drawable.ic_menu_close_clear_cancel
                }
                builder.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(app,icon),label,pending).build())
            }
        }
        return builder.build()
    }
    fun end(result:String="Complete") {
        if(Looper.myLooper()!=Looper.getMainLooper()) { main.post { end(result) }; return }
        if(!jobs.remove(key,this)) return
        listener=null
        cleanup?.invoke()
        cleanup=null
        LibraryTaskService.current?.refresh()
        manager.cancel(id)
        if(SystemClock.elapsedRealtime()-start>=4000 && notificationsAllowed(app))
            runCatching { manager.notify(id+100000,notification(if(gate.cancelled) "Stopped · $result" else result)) }
    }
}

class LibraryTaskControl:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val job=LibraryOperation.jobs[intent.data?.lastPathSegment ?: return] ?: return
        job.command(intent.action ?: return)
    }
}

class LibraryTaskService:Service() {
    companion object { internal var current:LibraryTaskService?=null }
    private var wake:PowerManager.WakeLock?=null
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        current=this
        refresh()
        return START_NOT_STICKY
    }
    internal fun refresh() {
        val job=LibraryOperation.jobs.values.minByOrNull { it.id }
        if(job==null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        startForeground(job.id,job.notification())
        power()
    }
    internal fun power() {
        if(LibraryOperation.jobs.values.none { !it.gate.paused }) {
            wake?.let { if(it.isHeld) it.release() }
            wake=null
        } else if(wake==null) {
            wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"GoneSmart:library")
            wake?.acquire(6*60*60*1000L)
        }
    }
    override fun onTimeout(startId:Int,fgsType:Int) {
        LibraryOperation.jobs.values.toList().forEach { it.command("Cancel") }
        stopSelf()
    }
    override fun onDestroy() {
        if(current===this) current=null
        wake?.let { if(it.isHeld) it.release() }
        super.onDestroy()
    }
}

internal class LibraryPanel(private val activity:Activity,private val pause:Button,private val cancel:Button) {
    var job:LibraryOperation?=null
        private set
    init {
        pause.visibility=View.GONE
        pause.setOnClickListener { job?.let { it.command(if(it.gate.paused) "Resume" else "Pause") } }
    }
    fun begin(title:String,genre:Boolean=false,onCancel:(()->Unit)?=null):LibraryOperation {
        check(job==null)
        val op=LibraryOperation(activity,title,genre)
        cancel.isEnabled=true
        job=op
        pause.visibility=View.VISIBLE
        cancel.visibility=View.VISIBLE
        op.listener={
            pause.text=if(op.gate.paused) "Resume" else "Pause"
            pause.isEnabled=!op.gate.cancelled
            if(op.gate.cancelled) { cancel.isEnabled=false; onCancel?.invoke() }
        }
        op.listener?.invoke()
        return op
    }
    fun end(result:String="Complete") {
        job?.end(result)
        job=null
        pause.visibility=View.GONE
    }
    fun close() {
        job?.listener=null
        job?.command("Cancel")
        end("Activity closed")
    }
}
