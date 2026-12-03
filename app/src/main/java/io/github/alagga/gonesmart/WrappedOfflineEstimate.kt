package io.github.alagga.gonesmart

import java.util.Locale

/** Counterfactual comparison only, not measured network traffic or emissions. */
internal data class WrappedOfflineEstimate(val megabytes: Double) {
    val gigabytes: Double get() = megabytes / 1000.0
    val illustrativeKwh: Double get() = gigabytes * 0.1
    val phoneCharges: Double get() = illustrativeKwh / 0.015

    fun dataLabel(progress: Float = 1f): String {
        val fraction = progress.coerceIn(0f, 1f)
        // Keep units stable during the count-up.
        return if (gigabytes >= 1.0) String.format(Locale.US, "%,.1f GB", gigabytes * fraction)
        else String.format(Locale.US, "%,.1f MB", megabytes * fraction)
    }

    companion object {
        // Decimal MB, 256,000 bits/s × 60 s / 8 / 1,000,000.
        fun fromMinutes(minutes: Long) = WrappedOfflineEstimate(minutes.coerceAtLeast(0L) * 1.92)

        fun countdown(minutes: Long, progress: Float): Long {
            val total = minutes.coerceAtLeast(0L)
            val fraction = ((progress - 0.15f) / 0.19f).coerceIn(0f, 1f)
            return if (fraction == 0f) total else if (fraction == 1f) 0L
            else (total.toDouble() * (1.0 - fraction)).toLong().coerceIn(0L, total)
        }
    }
}
