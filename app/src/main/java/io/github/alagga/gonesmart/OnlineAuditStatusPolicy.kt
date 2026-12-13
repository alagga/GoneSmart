package io.github.alagga.gonesmart

/** Persisted state is history until active or deliberately resumed. */
internal object OnlineAuditStatusPolicy {
    fun showInline(status: String?) = status == "RUNNING"
    fun showBar(status: String?, total: Int) = status == "RUNNING" && total > 0
    fun canDiscard(status: String?) = status in setOf("PAUSED","FAILED","COMPLETE")
}
