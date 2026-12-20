package io.github.alagga.gonesmart

/** Cooperative control only. Never interrupt a running file transaction or IPC receiver. */
internal class LibraryGate {
    private val lock=java.lang.Object()
    @Volatile var paused=false
        private set
    @Volatile var cancelled=false
        private set
    private var since=0L
    private var excluded=0L

    fun command(action:String,now:Long)=synchronized(lock) {
        if(cancelled) return@synchronized
        when(action) {
            "Pause" -> if(!paused) { paused=true; since=now }
            "Resume","Cancel" -> {
                if(paused) excluded+=now-since
                paused=false
                cancelled=action=="Cancel"
                lock.notifyAll()
            }
        }
    }
    fun active(now:Long)=synchronized(lock) { (if(paused) since else now)-excluded }
    fun proceed()=synchronized(lock) {
        while(paused && !cancelled) lock.wait()
        !cancelled
    }
    companion object {
        fun stats(done:Int,total:Int,elapsed:Long):String {
            if(total<=0) return ""
            val count="${done.coerceIn(0,total)} / $total"
            if(done<=0 || done>=total || elapsed<1500) return count
            val left=(total-done).toLong()*elapsed/done/1000
            return count+" · "+String.format(java.util.Locale.ROOT,"%.1f/s · ~%d:%02d",done*1000.0/elapsed,left/60,left%60)
        }
    }
}
