package io.github.alagga.gonesmart

/** Shared, deterministic cover geometry and continuous animation state. */
internal object WrappedCoverMotion {
    const val SIZE = 540f
    const val LEFT = 270f
    const val TOP = 650f
    const val BEGIN = 0.14f
    const val END = 0.72f

    // Travel from the opposite end, never page through or replace covers.
    // The middle resolves to a softly coloured, lightly textured sleeve.
    fun state(freshness: Float, progress: Float): Float {
        val target = freshness.coerceIn(0f, 1f)
        val start = if (target >= 0.5f) 0f else 1f
        val t = ((progress - BEGIN) / (END - BEGIN)).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        return start + (target - start) * eased
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // Zero slope at the finish/texture crossover: no visible midpoint kink.
    fun vintage(state: Float): Float = smooth(1f - state * 2f)
    fun glossy(state: Float): Float = smooth(state * 2f - 1f)

    // One continuous quadratic colour curve, with the neutral palette as
    // control point. No abrupt switch between two linear palette segments.
    fun palette(vintage: Int, neutral: Int, modern: Int, state: Float): Int {
        val q = state.coerceIn(0f, 1f)
        val a = (1f - q) * (1f - q)
        val b = 2f * q * (1f - q)
        val c = q * q
        fun channel(shift: Int): Int =
            (a * ((vintage ushr shift) and 255) +
                b * ((neutral ushr shift) and 255) +
                c * ((modern ushr shift) and 255) + 0.5f).toInt().coerceIn(0, 255)
        return (channel(24) shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }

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
