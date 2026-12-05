package io.github.alagga.gonesmart

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** One era-appropriate medium, independent of the count-up and animation time.
 * The midpoint of the actual release era (not the current calendar year) keeps
 * historical recaps semantically consistent. These are illustrative era buckets. */
internal object WrappedMusicAgeIllustration {
    enum class Medium { VINYL, CASSETTE, CD, MP3, WAVEFORM }

    const val TEXT_LEFT = 80f
    const val AGE_TEXT_WIDTH = 550f
    const val ICON_CENTER_X = 835f
    const val ICON_CENTER_Y = 890f
    const val ICON_SIZE = 240f

    fun medium(startYear: Int): Medium = when (startYear.toLong() + 2L) {
        in Long.MIN_VALUE..1979L -> Medium.VINYL
        in 1980L..1989L -> Medium.CASSETTE
        in 1990L..1999L -> Medium.CD
        in 2000L..2014L -> Medium.MP3
        else -> Medium.WAVEFORM
    }

    /** Opacity only: no position, scale, morph or icon changes during reveal. */
    fun opacity(progress: Float): Float {
        val t = ((progress - .24f) / .20f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** Small standalone original vector illustrations, no common tile or frame.
 * Device outlines depict the medium itself. All share the story's contrast. */
internal object WrappedMusicAgeIcon {
    fun draw(canvas: Canvas, medium: WrappedMusicAgeIllustration.Medium,
             cx: Float, cy: Float, size: Float, opacity: Float, style: WrappedVisualStyle) {
        val alpha = opacity.coerceIn(0f, 1f)
        val accent = when (style) {
            WrappedVisualStyle.NOT_SPOTIFY -> 0xFFB4FA45.toInt()
            WrappedVisualStyle.NOT_DEEZER -> 0xFFD8B8FF.toInt()
            WrappedVisualStyle.NEON -> 0xFF93EFFF.toInt()
            WrappedVisualStyle.SUNSET -> 0xFFFFE6C7.toInt()
            WrappedVisualStyle.NOT_APPLE_MUSIC -> 0xFFFFD1DB.toInt()
            else -> Color.WHITE
        }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        fun stroke(color: Int = Color.WHITE, width: Float = 2.8f, strength: Float = .88f) {
            ink.style = Paint.Style.STROKE
            ink.color = color
            ink.strokeWidth = width
            ink.alpha = (alpha * strength * 255f).toInt()
        }
        fun fill(color: Int, strength: Float) {
            ink.style = Paint.Style.FILL
            ink.color = color
            ink.alpha = (alpha * strength * 255f).toInt()
        }
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(size / 100f, size / 100f)
        when (medium) {
            WrappedMusicAgeIllustration.Medium.VINYL -> {
                fill(Color.WHITE, .08f)
                canvas.drawCircle(0f, 0f, 43f, ink)
                stroke()
                canvas.drawCircle(0f, 0f, 43f, ink)
                stroke(accent, 1.5f, .65f)
                for (radius in listOf(36f, 29f, 22f)) canvas.drawCircle(0f, 0f, radius, ink)
                fill(accent, .85f)
                canvas.drawCircle(0f, 0f, 15f, ink)
                stroke(Color.WHITE, 2f)
                canvas.drawCircle(0f, 0f, 3f, ink)
            }
            WrappedMusicAgeIllustration.Medium.CASSETTE -> {
                fill(Color.WHITE, .08f)
                canvas.drawRoundRect(-46f, -30f, 46f, 30f, 7f, 7f, ink)
                stroke()
                canvas.drawRoundRect(-46f, -30f, 46f, 30f, 7f, 7f, ink)
                stroke(accent, 2.2f)
                canvas.drawRoundRect(-33f, -17f, 33f, 6f, 4f, 4f, ink)
                canvas.drawCircle(-20f, -5f, 7f, ink)
                canvas.drawCircle(20f, -5f, 7f, ink)
                canvas.drawLine(-13f, -5f, 13f, -5f, ink)
                stroke()
                canvas.drawLine(-21f, 30f, -14f, 16f, ink)
                canvas.drawLine(-14f, 16f, 14f, 16f, ink)
                canvas.drawLine(14f, 16f, 21f, 30f, ink)
            }
            WrappedMusicAgeIllustration.Medium.CD -> {
                fill(accent, .10f)
                canvas.drawCircle(0f, 0f, 43f, ink)
                stroke()
                canvas.drawCircle(0f, 0f, 43f, ink)
                canvas.drawCircle(0f, 0f, 12f, ink)
                stroke(accent, 2.4f, .8f)
                canvas.drawCircle(0f, 0f, 18f, ink)
                canvas.drawArc(-35f, -35f, 35f, 35f, 205f, 55f, false, ink)
                canvas.drawArc(-35f, -35f, 35f, 35f, 25f, 55f, false, ink)
                stroke(accent, 1.7f, .6f)
                canvas.drawLine(-14f, -14f, -28f, -28f, ink)
                canvas.drawLine(14f, 14f, 28f, 28f, ink)
            }
            WrappedMusicAgeIllustration.Medium.MP3 -> {
                fill(Color.WHITE, .08f)
                canvas.drawRoundRect(-27f, -45f, 27f, 45f, 8f, 8f, ink)
                stroke()
                canvas.drawRoundRect(-27f, -45f, 27f, 45f, 8f, 8f, ink)
                stroke(accent, 2.2f)
                canvas.drawRoundRect(-19f, -34f, 19f, -6f, 3f, 3f, ink)
                canvas.drawLine(-11f, -17f, -5f, -23f, ink)
                canvas.drawLine(-5f, -23f, 2f, -15f, ink)
                canvas.drawLine(2f, -15f, 11f, -25f, ink)
                stroke()
                canvas.drawCircle(0f, 20f, 16f, ink)
                canvas.drawCircle(0f, 20f, 5f, ink)
            }
            WrappedMusicAgeIllustration.Medium.WAVEFORM -> {
                // A local digital-audio waveform, not a streaming-service logo.
                val heights = floatArrayOf(9f, 20f, 31f, 42f, 26f, 15f, 8f)
                for (i in heights.indices) {
                    stroke(if (i % 2 == 0) accent else Color.WHITE, 5f)
                    val x = (i - 3) * 13f
                    canvas.drawLine(x, -heights[i], x, heights[i], ink)
                }
            }
        }
        canvas.restore()
    }
}
