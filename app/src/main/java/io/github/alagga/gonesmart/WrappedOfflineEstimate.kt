package io.github.alagga.gonesmart

import java.util.Locale

/** Hypothetical data comparison and deliberately fictional parody punchline. */
internal data class WrappedOfflineEstimate(val megabytes: Double) {
    val gigabytes: Double get() = megabytes / 1000.0
    // Deliberately silly scale: one imaginary happy tree per 22 MB.
    // This is not a carbon or environmental conversion.
    val happyTrees: Long get() = (megabytes / 22.0).toLong().coerceAtLeast(0L)

    fun dataLabel(progress: Float = 1f): String {
        val fraction = progress.coerceIn(0f, 1f)
        // Keep units stable during the count-up.
        return if (gigabytes >= 1.0) String.format(Locale.US, "%,.1f GB", gigabytes * fraction)
        else String.format(Locale.US, "%,.1f MB", megabytes * fraction)
    }

    companion object {
        // Decimal MB, 256,000 bits/s × 60 s / 8 / 1,000,000.
        fun fromMinutes(minutes: Long) = WrappedOfflineEstimate(minutes.coerceAtLeast(0L) * 1.92)

        fun treePunchline(style: WrappedVisualStyle, trees: Long): String {
            val subject = if (trees == 1L) "tree" else "trees"
            val reaction = when (style) {
                WrappedVisualStyle.NOT_DEEZER -> "probably dancing about it"
                WrappedVisualStyle.NOT_APPLE_MUSIC -> "probably smiling about it"
                else -> "probably happy about it"
            }
            return "$subject $reaction"
        }

        fun countdown(minutes: Long, progress: Float): Long {
            val total = minutes.coerceAtLeast(0L)
            val fraction = ((progress - 0.15f) / 0.19f).coerceIn(0f, 1f)
            return if (fraction == 0f) total else if (fraction == 1f) 0L
            else (total.toDouble() * (1.0 - fraction)).toLong().coerceIn(0L, total)
        }
    }
}
