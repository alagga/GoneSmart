package io.github.alagga.gonesmart

import android.graphics.Bitmap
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

    // Cache the fixed paper texture once rather than issuing 900 individual
    // circle draws per animation frame. Alpha is animated on the whole layer.
    private val paperGrain: Bitmap by lazy {
        Bitmap.createBitmap(N.toInt(), N.toInt(), Bitmap.Config.ARGB_8888).apply {
            val surface = Canvas(this)
            val brush = Paint(Paint.ANTI_ALIAS_FLAG)
            val rng = java.util.Random(618L)
            repeat(900) { i ->
                brush.color = if (i % 2 == 0) Color.BLACK else Color.WHITE
                brush.alpha = 56
                surface.drawCircle(rng.nextFloat() * N, rng.nextFloat() * N,
                    0.6f + rng.nextFloat() * 1.8f, brush)
            }
        }
    }

    fun draw(canvas: Canvas, left: Float, top: Float, size: Float, state: Float,
             opacity: Float, style: WrappedVisualStyle) {
        val q = state.coerceIn(0f, 1f)
        val old = WrappedCoverMotion.vintage(q)
        val gloss = WrappedCoverMotion.glossy(q)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun shade(vintage: Int, neutral: Int, modern: Int): Int =
            WrappedCoverMotion.palette(vintage, neutral, modern, q)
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
        val printInk = 0xFF292929.toInt()
        val radius = 4f + 16f * gloss

        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / N, size / N)
        // Layer alpha affects the complete artwork without changing its
        // internal contrast; export uses precisely the same final state.
        if (opacity < 0.999f) {
            canvas.saveLayerAlpha(-20f, -20f, N + 20f, N + 28f,
                (opacity.coerceIn(0f, 1f) * 255f).toInt())
        } else canvas.save()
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
        p.shader = LinearGradient(130f, 65f, 480f, 440f,
            shade(0xFFB7B7B7.toInt(), 0xFFBAC2DC.toInt(), 0xFFFD86E9.toInt()),
            shade(0xFFF2F2F2.toInt(), 0xFFF0E3EF.toInt(), 0xFF45DFFF.toInt()),
            Shader.TileMode.CLAMP)
        canvas.drawCircle(300f, 255f, 185f, p)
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
        ridge(floatArrayOf(365f, 291f, 343f, 281f, 362f, 313f, 385f),
            shade(0xFF8F8F8F.toInt(), 0xFF8D9DBE.toInt(), 0xFF5146AB.toInt()))
        ridge(floatArrayOf(410f, 347f, 415f, 328f, 404f, 360f, 427f),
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
            fill(Color.WHITE, old)
            p.isFilterBitmap = true
            canvas.drawBitmap(paperGrain, null, android.graphics.RectF(0f, 0f, N, N), p)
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

        // No duplicate story title or subtitle on the sleeve itself.
        // Only small period-appropriate print marks remain at the corners.
        if (old > 0f) {
            fill(printInk, old * 0.8f)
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
