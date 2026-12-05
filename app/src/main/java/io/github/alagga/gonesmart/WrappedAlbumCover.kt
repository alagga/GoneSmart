package io.github.alagga.gonesmart

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface

/** Original procedural sleeve art. No external art, bitmap morph or network. */
internal object WrappedAlbumCover {
    private const val N = 600f

    // Fixed grain positions keep paper texture stationary during animation.
    private val grain = FloatArray(900 * 3).also { points ->
        val rng = java.util.Random(618L)
        for (i in points.indices step 3) {
            points[i] = rng.nextFloat() * N
            points[i + 1] = rng.nextFloat() * N
            points[i + 2] = 0.6f + rng.nextFloat() * 1.8f
        }
    }

    fun draw(canvas: Canvas, left: Float, top: Float, size: Float, state: Float,
             opacity: Float, style: WrappedVisualStyle) {
        val q = state.coerceIn(0f, 1f)
        val old = WrappedCoverMotion.vintage(q)
        val gloss = WrappedCoverMotion.glossy(q)
        val mix = WrappedCoverMotion::mix
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun shade(vintage: Int, neutral: Int, modern: Int): Int =
            if (q <= 0.5f) mix(vintage, neutral, q * 2f)
            else mix(neutral, modern, (q - 0.5f) * 2f)
        fun fill(color: Int, alpha: Float = 1f) {
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = color
            p.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        }

        val accent = when (style) {
            WrappedVisualStyle.NOT_APPLE_MUSIC -> 0xFFFF397C.toInt()
            WrappedVisualStyle.NOT_SPOTIFY -> 0xFF31EA8B.toInt()
            WrappedVisualStyle.NOT_DEEZER -> 0xFFCB57FF.toInt()
            WrappedVisualStyle.SUNSET -> 0xFFFF8E52.toInt()
            WrappedVisualStyle.NEON -> 0xFF32E9D7.toInt()
            else -> 0xFFE843D9.toInt()
        }
        val skyTop = shade(0xFFF4F4F4.toInt(), 0xFFE1E2ED.toInt(), 0xFF101A46.toInt())
        val skyBottom = shade(0xFFAAAAAA.toInt(), 0xFFA8B2D3.toInt(), accent)
        val light = shade(0xFF292929.toInt(), 0xFF28314D.toInt(), Color.WHITE)
        val radius = 4f + 16f * gloss

        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / N, size / N)
        // Layer alpha affects the complete artwork without changing its
        // internal contrast; export uses precisely the same final state.
        canvas.saveLayerAlpha(-20f, -20f, N + 20f, N + 28f,
            (opacity.coerceIn(0f, 1f) * 255f).toInt())
        fill(Color.BLACK, 0.23f)
        canvas.drawRoundRect(-7f, 9f, 607f, 615f, radius + 8f, radius + 8f, p)
        val mask = Path().apply {
            addRoundRect(0f, 0f, N, N, radius, radius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(mask)
        fill(Color.WHITE)
        p.shader = LinearGradient(0f, 0f, 600f, 600f, skyTop, skyBottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, N, N, p)
        p.shader = null

        // The motif is the same at every age: sun, mountains, rising record.
        // Geometry stays fixed while colour, print texture and finish change.
        fill(Color.WHITE)
        p.shader = LinearGradient(150f, 205f, 480f, 440f,
            shade(0xFFB7B7B7.toInt(), 0xFFBAC2DC.toInt(), 0xFFFD86E9.toInt()),
            shade(0xFFF2F2F2.toInt(), 0xFFF0E3EF.toInt(), 0xFF45DFFF.toInt()),
            Shader.TileMode.CLAMP)
        canvas.drawCircle(300f, 335f, 141f, p)
        p.shader = null
        fun ridge(points: FloatArray, color: Int) {
            fill(color)
            val path = Path().apply {
                moveTo(0f, points[0])
                for (i in 1 until points.size) lineTo(N * i / (points.size - 1), points[i])
                lineTo(N, N); lineTo(0f, N); close()
            }
            canvas.drawPath(path, p)
        }
        ridge(floatArrayOf(390f, 316f, 368f, 306f, 387f, 338f, 410f),
            shade(0xFF8F8F8F.toInt(), 0xFF8D9DBE.toInt(), 0xFF5146AB.toInt()))
        ridge(floatArrayOf(430f, 367f, 435f, 348f, 424f, 380f, 447f),
            shade(0xFF585858.toInt(), 0xFF59688C.toInt(), 0xFF182A67.toInt()))
        fill(Color.WHITE)
        p.shader = RadialGradient(300f, 710f, 380f,
            intArrayOf(shade(0xFF181818.toInt(), 0xFF242C40.toInt(), 0xFF0C1242.toInt()),
                shade(0xFF525252.toInt(), 0xFF7686A8.toInt(), 0xFF5779F7.toInt()),
                shade(0xFF222222.toInt(), 0xFF303A65.toInt(), 0xFF17154F.toInt())),
            null, Shader.TileMode.CLAMP)
        canvas.drawCircle(300f, 740f, 330f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.2f
        for (n in 0..12) {
            val radiusGroove = 320f - n * 13f
            p.color = shade(0xFFDDDDDD.toInt(), 0xFFC5CADF.toInt(), 0xFF82DFFF.toInt())
            p.alpha = (45 + 75 * gloss + 35 * old).toInt()
            canvas.drawCircle(300f, 740f, radiusGroove, p)
        }

        // Stable paper grain, sleeve rub and fine diagonal creases.
        if (old > 0f) {
            for (i in grain.indices step 3) {
                fill(if (i % 2 == 0) Color.BLACK else Color.WHITE, old * 0.22f)
                canvas.drawCircle(grain[i], grain[i + 1], grain[i + 2], p)
            }
            fill(Color.WHITE, old * 0.23f)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 8f
            canvas.drawRoundRect(7f, 7f, 593f, 593f, 5f, 5f, p)
            p.strokeWidth = 2f
            for (i in 0..6) {
                val x = i * 87f
                canvas.drawLine(x, 6f, x + 23f, 26f + (i % 3) * 9f, p)
            }
            canvas.drawLine(18f, 92f, 57f, 36f, p)
            canvas.drawLine(57f, 36f, 88f, 9f, p)
            canvas.drawLine(545f, 594f, 578f, 556f, p)
            canvas.drawLine(578f, 556f, 597f, 542f, p)
        }

        // Gloss and a restrained diagonal reflection grow continuously.
        if (gloss > 0f) {
            fill(Color.WHITE)
            p.shader = LinearGradient(110f, 0f, 470f, 600f,
                intArrayOf(0x00FFFFFF, 0x55FFFFFF, 0x00FFFFFF),
                floatArrayOf(0.22f, 0.5f, 0.68f), Shader.TileMode.CLAMP)
            p.alpha = (gloss * 220f).toInt()
            val reflection = Path().apply {
                moveTo(415f, 0f); lineTo(600f, 0f); lineTo(600f, 190f)
                lineTo(210f, 600f); lineTo(50f, 600f); close()
            }
            canvas.drawPath(reflection, p)
            p.shader = null
        }

        // The title remains in the same position; typefaces dissolve
        // into one another rather than swapping abruptly.
        fun label(text: String, y: Float, sizePx: Float, font: Typeface, weight: Float) {
            fill(light, weight)
            p.textAlign = Paint.Align.CENTER
            p.typeface = font
            p.textSize = sizePx
            canvas.drawText(text, 300f, y, p)
        }
        val serif = Typeface.create("serif", Typeface.BOLD)
        val modern = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label("YOUR", 108f, 42f, modern, 1f - old)
        label("MUSIC AGE", 164f, 52f, modern, 1f - old)
        label("YOUR", 108f, 42f, serif, old)
        label("MUSIC AGE", 164f, 52f, serif, old)
        label("EVERY ERA HAS A SOUND.", 207f, 19f,
            Typeface.create("sans-serif", Typeface.NORMAL), 0.88f)
        if (old > 0f) {
            fill(light, old * 0.8f)
            p.textAlign = Paint.Align.LEFT
            p.typeface = Typeface.create("serif", Typeface.NORMAL)
            p.textSize = 17f
            canvas.drawText("STEREO", 22f, 32f, p)
            p.textAlign = Paint.Align.RIGHT
            canvas.drawText("LP", 578f, 32f, p)
        }
        canvas.restore()
        fill(shade(0xFF353535.toInt(), 0xFFB9BDCC.toInt(), 0xFFC3DFFF.toInt()),
            0.75f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.5f
        canvas.drawRoundRect(1.5f, 1.5f, 598.5f, 598.5f, radius, radius, p)
        canvas.restore()
        canvas.restore()
    }
}
