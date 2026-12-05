package io.github.alagga.gonesmart

/** Shared, deterministic cover geometry and continuous animation state. */
internal object WrappedCoverMotion {
    const val SIZE = 540f
    const val LEFT = 270f
    const val TOP = 650f
    const val BEGIN = 0.18f
    const val END = 0.64f

    // Travel from the opposite end, never page through or replace covers.
    // The middle resolves to a softly coloured, lightly textured sleeve.
    fun state(freshness: Float, progress: Float): Float {
        val target = freshness.coerceIn(0f, 1f)
        val start = if (target >= 0.5f) 0f else 1f
        val t = ((progress - BEGIN) / (END - BEGIN)).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        return start + (target - start) * eased
    }

    fun vintage(state: Float): Float = (1f - state * 2f).coerceIn(0f, 1f)
    fun glossy(state: Float): Float = (state * 2f - 1f).coerceIn(0f, 1f)

    fun mix(a: Int, b: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val x = (a ushr shift) and 255
            val y = (b ushr shift) and 255
            return (x + (y - x) * t + 0.5f).toInt()
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }
}
