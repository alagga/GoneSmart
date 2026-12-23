package io.github.alagga.gonesmart

internal object AudioScanPolicy {
    // Android thermal severity 3 is SEVERE. Moderate warmth alone must not starve a scan.
    fun pauseReason(full: Boolean, playback: Boolean, thermal: Int): String? = when {
        thermal >= 3 -> "Phone too hot (level $thermal)"
        full && playback -> "Waiting for playback to stop"
        else -> null
    }
}
