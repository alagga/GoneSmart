package io.github.alagga.gonesmart

internal object AudioScanPolicy {
    // PowerManager status values, not temperatures. On older Android versions the caller uses 0.
    private const val SEVERE = 3
    private const val CRITICAL = 4

    fun threadCount(thermal: Int) = if (thermal >= SEVERE) 1 else 2

    fun restMs(thermal: Int, activeMs: Long): Long =
        if (thermal == SEVERE) activeMs.coerceIn(100L, 2000L) else 0L

    fun pauseReason(full: Boolean, playback: Boolean, thermal: Int): String? = when {
        thermal >= CRITICAL -> "Cooling down (level $thermal)"
        full && playback -> "Waiting for playback to stop"
        else -> null
    }
}
