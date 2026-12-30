package io.github.alagga.gonesmart

/** Persisted state is history until active or deliberately resumed. */
internal object OnlineAuditStatusPolicy {
    fun showInline(status: String?) = status == "RUNNING"
    fun showBar(status: String?, total: Int) = status == "RUNNING" && total > 0
    fun controls(status:String?)=when(status) {
        "RUNNING" -> listOf("Pause","Cancel")
        "PAUSED","FAILED" -> listOf("Resume","Cancel")
        else -> emptyList()
    }
    fun canDiscard(status: String?) = status in setOf("PAUSED","FAILED","COMPLETE")
    data class Actions(val pause:Boolean,val resume:Boolean,val start:Boolean,val load:Boolean)
    fun actions(status:String?,done:Int,scanned:Boolean)=Actions(
        pause=status=="RUNNING", resume=status=="PAUSED" || status=="FAILED",
        start=scanned && status!="RUNNING", load=done>0
    )
}
