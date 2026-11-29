package io.github.alagga.gonesmart

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One renderer for both the full-screen story and the shared 1080x1920 PNG. */
internal object WrappedStoryRenderer {
    private const val WIDTH = 1080
    private const val HEIGHT = 1920
    private val palettes = listOf(
        intArrayOf(0xFF391BA1.toInt(), 0xFFE843A9.toInt()),
        intArrayOf(0xFF064D8E.toInt(), 0xFF22CDAF.toInt()),
        intArrayOf(0xFF730F5E.toInt(), 0xFFFF7544.toInt()),
        intArrayOf(0xFF132D67.toInt(), 0xFF8E46F5.toInt()),
        intArrayOf(0xFF36580E.toInt(), 0xFFDAEF65.toInt()),
        intArrayOf(0xFF63204B.toInt(), 0xFFFFA34B.toInt()),
        intArrayOf(0xFF174857.toInt(), 0xFF7BAFFF.toInt()),
        intArrayOf(0xFF35207B.toInt(), 0xFF9C68FB.toInt())
    )

    const val PAGE_COUNT = 8

    fun render(period: WrappedPeriod, summary: WrappedSummary, page: Int): Bitmap {
        val index = page.coerceIn(0, PAGE_COUNT - 1)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        val palette = palettes[index]
        bg.shader = LinearGradient(
            0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
            palette[0], palette[1], Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bg)
        val decoration = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 22
        }
        canvas.drawCircle(960f, 450f, 420f, decoration)
        canvas.drawCircle(80f, 1610f, 350f, decoration)
        canvas.save()
        canvas.rotate(-22f, 540f, 960f)
        for (i in 0..6) {
            canvas.drawRoundRect(
                70f, 1180f + i * 64f, 1010f, 1199f + i * 64f,
                12f, 12f, decoration
            )
        }
        canvas.restore()

        fun paint(size: Float, bold: Boolean = false, opacity: Int = 255) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                alpha = opacity
                textSize = size
                typeface = if (bold) Typeface.create("sans-serif-black", Typeface.BOLD)
                    else Typeface.create("sans-serif", Typeface.NORMAL)
            }
        fun line(text: String, x: Float, y: Float, size: Float, bold: Boolean = false,
                 opacity: Int = 255) {
            val p = paint(size, bold, opacity)
            val limited = if (p.measureText(text) > WIDTH - x - 75) {
                val room = WIDTH - x - 105f
                val count = p.breakText(text, true, room, null)
                text.take(count.coerceAtLeast(0)) + "…"
            } else text
            canvas.drawText(limited, x, y, p)
        }
        fun multiline(text: String, y: Float, size: Float, maxLines: Int = 3): Float {
            val p = paint(size, true)
            val words = text.trim().split(Regex("\\s+"))
            var row = ""
            var baseline = y
            var used = 0
            for (word in words) {
                val next = if (row.isEmpty()) word else "$row $word"
                if (p.measureText(next) > 905f && row.isNotEmpty()) {
                    line(row, 80f, baseline, size, true)
                    baseline += size * 1.2f
                    used++
                    if (used >= maxLines - 1) {
                        row = word
                        break
                    }
                    row = word
                } else row = next
            }
            if (row.isNotEmpty()) {
                line(row, 80f, baseline, size, true)
                baseline += size * 1.2f
            }
            return baseline
        }
        fun rankList(items: List<Pair<String, Long>>, y: Float, max: Int = 5) {
            items.take(max).forEachIndexed { rank, (name, plays) ->
                line("${rank + 1}.", 80f, y + 122f * rank, 42f, true)
                line(name, 160f, y + 122f * rank, 43f, true)
                line("$plays plays", 160f, y + 122f * rank + 47f, 30f, opacity = 205)
            }
        }

        line("GMMP", 80f, 135f, 63f, true)
        line("WRAPPED", 80f, 205f, 72f, true)
        line("by GoneSmart", 80f, 255f, 31f, opacity = 220)
        line(period.label, 80f, 348f, 37f, bold = true)

        when (index) {
            0 -> {
                line("YOUR MUSIC.", 80f, 760f, 100f, true)
                line("YOUR STORY.", 80f, 885f, 100f, true)
                line("A look back at what you played.", 80f, 1050f, 41f)
                line("Powered by local GMMP listening statistics.", 80f, 1130f, 32f)
            }
            1 -> {
                line("TOTAL PLAYS", 80f, 700f, 68f, true)
                line("${summary.plays}", 80f, 900f, 175f, true)
                line("Tracks played in this snapshot range.", 80f, 1040f, 40f)
            }
            2 -> {
                line("YOUR #1 SONG", 80f, 660f, 68f, true)
                val first = summary.songs.firstOrNull()
                multiline(first?.title ?: "No plays available", 850f, 92f)
                line(first?.artist.orEmpty(), 80f, 1120f, 51f)
                line("${first?.count ?: 0} plays", 80f, 1210f, 46f, true)
            }
            3 -> {
                line("TOP ARTISTS", 80f, 580f, 69f, true)
                rankList(summary.artists.map { it.name to it.count }, 760f)
            }
            4 -> {
                line("TOP ALBUMS", 80f, 580f, 69f, true)
                rankList(summary.albums.map { it.name to it.count }, 760f)
            }
            5 -> {
                line("YOUR GENRES", 80f, 610f, 69f, true)
                rankList(summary.genres.map { it.name to it.count }, 780f)
            }
            6 -> {
                line("ESTIMATED", 80f, 650f, 68f, true)
                line("TRACK MINUTES", 80f, 735f, 68f, true)
                line("${summary.estimatedMinutes}", 80f, 960f, 155f, true)
                line("Based on plays × track duration.", 80f, 1070f, 38f)
                line("Not measured listening time.", 80f, 1130f, 34f)
            }
            7 -> {
                line("THAT'S A WRAP.", 80f, 705f, 95f, true)
                line("${summary.plays} plays", 80f, 880f, 70f, true)
                multiline(summary.songs.firstOrNull()?.title ?: "Your music", 1020f, 68f)
                line("Share your GMMP Wrapped story!", 80f, 1300f, 40f)
            }
        }

        val dt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val end = Instant.ofEpochMilli(period.end.capturedAt).atZone(ZoneId.systemDefault())
        line("Snapshot: ${end.format(dt)}", 80f, 1670f, 27f, opacity = 210)
        if (period.start != null) {
            val start = Instant.ofEpochMilli(period.start.capturedAt)
                .atZone(ZoneId.systemDefault())
            line("Since ${start.format(dt)}", 80f, 1710f, 27f, opacity = 210)
        } else {
            line("All-time GMMP play counters", 80f, 1710f, 27f, opacity = 210)
        }
        if (!period.calendarExact && period.start != null) {
            line("Snapshot interval — not an exact calendar period", 80f, 1750f, 25f)
        }
        line("Independent project · Not affiliated with GoneMAD Software", 80f, 1845f,
            23f, opacity = 205)
        return bitmap
    }
}
