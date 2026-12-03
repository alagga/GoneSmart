package io.github.alagga.gonesmart

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.YearMonth
import java.util.Locale

/** One choice changes the on-screen story, its preview, shared and saved PNG. */
internal enum class WrappedVisualStyle(
    val label: String,
    val first: Int,
    val second: Int,
    val category: Category = Category.STANDARD
) {
    VIBRANT("Vibrant", 0xFF391BA1.toInt(), 0xFFE843A9.toInt()),
    NEON("Neon", 0xFF081D33.toInt(), 0xFF007E8C.toInt()),
    SUNSET("Sunset", 0xFF963C54.toInt(), 0xFFFFA45F.toInt()),
    MIDNIGHT("Midnight", 0xFF0C1029.toInt(), 0xFF393F86.toInt()),
    NOT_SPOTIFY(
        "Not Spotify", 0xFF101510.toInt(), 0xFF173824.toInt(),
        Category.PARODY
    ),
    NOT_DEEZER(
        "Not Deezer", 0xFF100B24.toInt(), 0xFF321464.toInt(),
        Category.PARODY
    ),
    NOT_APPLE_MUSIC(
        "Not Apple Music", 0xFF481324.toInt(), 0xFFA32750.toInt(),
        Category.PARODY
    );

    enum class Category { STANDARD, PARODY }

    companion object {
        val parodyTaglines = listOf(
            "No subscription needed",
            "No streaming, still winning",
            "Owned not rented"
        )

        fun inCategory(category: Category): List<WrappedVisualStyle> =
            entries.filter { it.category == category }

        fun chooseTagline(index: Int): String =
            parodyTaglines[index.coerceIn(0, parodyTaglines.lastIndex)]
    }
}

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
        intArrayOf(0xFF35207B.toInt(), 0xFF9C68FB.toInt()),
        intArrayOf(0xFF1E124E.toInt(), 0xFFAA63E7.toInt()),
        intArrayOf(0xFF3A165A.toInt(), 0xFFAC438A.toInt()),
        intArrayOf(0xFF093C53.toInt(), 0xFF35AEB5.toInt()),
        intArrayOf(0xFF3B266C.toInt(), 0xFFAF4AA3.toInt()),
        intArrayOf(0xFF103B45.toInt(), 0xFF227B57.toInt()),
        intArrayOf(0xFF292060.toInt(), 0xFFBC5275.toInt())
    )

    const val SUMMARY_PAGE = 7
    const val OUTRO_PAGE = 8
    const val PLAY_CHAPTER_PAGE = 9
    const val FAVORITES_CHAPTER_PAGE = 10
    const val REVIEW_CHAPTER_PAGE = 11
    const val OFFLINE_PAGE = 12
    const val MUSIC_AGE_PAGE = 13
    const val PAGE_COUNT = 14

    init {
        check(palettes.size == PAGE_COUNT) {
            "Every Wrapped story page must have a Vibrant palette"
        }
    }

    /** Narrative beats are interleaved without changing the saved image page IDs. */
    fun visiblePages(style: WrappedVisualStyle, hasMusicAge: Boolean = false): List<Int> =
        listOf(0, PLAY_CHAPTER_PAGE, 1, 6, OFFLINE_PAGE, FAVORITES_CHAPTER_PAGE,
            3, 2, 4, 5, MUSIC_AGE_PAGE, REVIEW_CHAPTER_PAGE, SUMMARY_PAGE, OUTRO_PAGE)
            .filter { it != OFFLINE_PAGE || style.category == WrappedVisualStyle.Category.PARODY }
            .filter { it != MUSIC_AGE_PAGE || hasMusicAge }

    /** A swipe or explicit Next/Back action is required after each reveal. */
    fun navigateIndex(currentIndex: Int, visiblePages: List<Int>, offset: Int): Int =
        (currentIndex + offset).coerceIn(0, visiblePages.lastIndex.coerceAtLeast(0))

    /** Tight two-column Top 5 card: consistent 98px rank rhythm. */
    fun summaryRankBaseline(rank: Int): Float =
        650f + 98f * rank.coerceIn(0, 4)

    /** Eased count-up that stays exact at the end and never fabricates counts. */
    fun animatedCount(target: Long, progress: Float, begin: Float = 0.16f,
                      end: Float = 0.78f): Long {
        if (target <= 0L) return 0L
        val t = ((progress - begin) / (end - begin)).coerceIn(0f, 1f)
        val eased = 1.0 - (1.0 - t.toDouble()) * (1.0 - t.toDouble()) *
            (1.0 - t.toDouble())
        return (target.toDouble() * eased).toLong().coerceIn(0L, target)
    }

    /** Intro and bridge pages are shorter than the statistics reveals. */
    fun pageDurationMs(page: Int): Long = when (page) {
        PLAY_CHAPTER_PAGE, FAVORITES_CHAPTER_PAGE, REVIEW_CHAPTER_PAGE -> 5500L
        SUMMARY_PAGE -> 16500L
        OFFLINE_PAGE -> 15000L
        MUSIC_AGE_PAGE -> 12500L
        3, 4, 5 -> 11500L
        else -> 10000L
    }

    fun render(
        period: WrappedPeriod,
        summary: WrappedSummary,
        page: Int,
        style: WrappedVisualStyle = WrappedVisualStyle.VIBRANT,
        tagline: String? = null,
        showGenre: Boolean = true
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), period, summary, page, style, tagline, showGenre)
        return bitmap
    }

    /** Shared full-bleed theme artwork; content is laid out separately. */
    private fun drawBackground(canvas: Canvas, width: Float, height: Float,
                               index: Int, style: WrappedVisualStyle) {
        // Fill the complete viewport with this page's actual gradient and art.
        canvas.save()
        canvas.scale(width / WIDTH, height / HEIGHT)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        val palette = if (style == WrappedVisualStyle.VIBRANT) {
            palettes[index]
        } else {
            intArrayOf(style.first, style.second)
        }
        bg.shader = LinearGradient(
            0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
            palette[0], palette[1], Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bg)
        val decoration = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 22
        }
        when (style) {
            WrappedVisualStyle.VIBRANT -> {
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
            }
            WrappedVisualStyle.NEON -> {
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF72FFEB.toInt()
                    this.style = Paint.Style.STROKE
                    strokeWidth = 6f
                    alpha = 135
                }
                for (i in 0..5) {
                    val radius = 175f + i * 78f
                    canvas.drawCircle(880f, 430f, radius, glow)
                }
                val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF93EFFF.toInt()
                    alpha = 85
                    strokeWidth = 5f
                }
                for (i in 0..10) {
                    canvas.drawLine(65f, 1320f + 45f * i, 1005f,
                        1150f + 45f * i, line)
                }
            }
            WrappedVisualStyle.SUNSET -> {
                decoration.alpha = 42
                canvas.drawCircle(925f, 605f, 355f, decoration)
                decoration.alpha = 23
                for (i in 0..8) {
                    val y = 1230f + i * 67f
                    canvas.drawRoundRect(0f, y, 1080f, y + 29f, 15f, 15f, decoration)
                }
            }
            WrappedVisualStyle.NOT_SPOTIFY -> {
                // Original visual mixtape: high-contrast cut-paper blocks,
                // offset type panels, halftone and concentric record grooves.
                val ink = Paint(Paint.ANTI_ALIAS_FLAG)
                val accent = intArrayOf(0xFFB4FA45.toInt(), 0xFFFF9ECA.toInt(),
                    0xFFC1A7FF.toInt(), 0xFF35E877.toInt())[index % 4]
                ink.color = accent
                val cut = android.graphics.Path().apply {
                    moveTo(660f, 0f); lineTo(1080f, 0f); lineTo(1080f, 525f)
                    lineTo(870f, 420f); lineTo(740f, 105f); close()
                }
                canvas.drawPath(cut, ink)
                ink.color = accent
                ink.alpha = 185
                canvas.save()
                canvas.rotate(-13f, 540f, 1420f)
                canvas.drawRect(-170f, 1460f, 1250f, 1570f, ink)
                canvas.drawRect(-170f, 1600f, 1250f, 1635f, ink)
                canvas.restore()
                ink.color = accent
                ink.alpha = 38
                for (row in 0..15) for (col in 0..9) {
                    canvas.drawCircle(730f + col * 37f, 480f + row * 37f, 6f, ink)
                }
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 12f
                ink.alpha = 85
                for (n in 0..6) canvas.drawCircle(1020f, 1140f, 130f + n * 68f, ink)
            }
            WrappedVisualStyle.NOT_DEEZER -> {
                // Deep purple editorial layout with asymmetric, vivid
                // rounded equalizer columns and stacked audio tiles.
                val colors = intArrayOf(0xFFA66AFF.toInt(), 0xFFFF55B5.toInt(),
                    0xFFFFA74D.toInt(), 0xFF55DDF7.toInt())
                for (n in 0..8) {
                    val h = 100f + ((n * 137 + index * 71) % 310)
                    val x = 660f + n * 51f
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = colors[n % colors.size]; alpha = 220
                    }
                    canvas.drawRoundRect(x, 350f - h / 2f, x + 36f,
                        350f + h / 2f, 18f, 18f, ink)
                }
                for (n in 0..3) {
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = colors[(n + index) % colors.size]; alpha = 36
                    }
                    canvas.drawRoundRect(45f + n * 24f, 480f + n * 35f,
                        1035f - n * 24f, 1420f - n * 35f, 68f, 68f, ink)
                }
                for (n in 0..15) {
                    val h = 60f + ((n * 97 + index * 53) % 210)
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = colors[n % colors.size]; alpha = 110
                    }
                    canvas.drawRoundRect(n * 69f, 1920f - h,
                        n * 69f + 48f, 1950f, 24f, 24f, ink)
                }
            }
            WrappedVisualStyle.NOT_APPLE_MUSIC -> {
                // Replay-inspired restrained type, glossy luminous red
                // gradient and large translucent, rounded editorial surfaces.
                val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = android.graphics.RadialGradient(950f, 150f, 680f,
                        intArrayOf(0xBFFF788D.toInt(), 0x00FF788D),
                        null, Shader.TileMode.CLAMP)
                }
                canvas.drawRect(0f, 0f, 1080f, 1100f, glow)
                // Summary uses content-aligned panels in the text viewport,
                // not stretched background geometry.
                if (index != SUMMARY_PAGE) {
                    val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0x18FFFFFF
                    }
                    canvas.drawRoundRect(40f, 450f, 1040f, 1390f, 82f, 82f, glass)
                    canvas.drawRoundRect(40f, 1420f, 1040f, 1795f, 82f, 82f, glass)
                    glass.style = Paint.Style.STROKE
                    glass.strokeWidth = 2f
                    glass.color = 0x30FFFFFF
                    canvas.drawRoundRect(40f, 450f, 1040f, 1390f, 82f, 82f, glass)
                    canvas.drawRoundRect(40f, 1420f, 1040f, 1795f, 82f, 82f, glass)
                }
                val ribbon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x35FFD1DB
                    this.style = Paint.Style.STROKE
                    strokeWidth = 26f
                }
                if (index != SUMMARY_PAGE) {
                    for (n in 0..3) canvas.drawArc(660f + n * 35f, -250f,
                        1370f + n * 35f, 520f, 70f, 240f, false, ribbon)
                }
            }
            WrappedVisualStyle.MIDNIGHT -> {
                decoration.alpha = 35
                for (i in 0 until 35) {
                    val x = ((i * 379 + 41) % WIDTH).toFloat()
                    val y = ((i * 521 + 107) % HEIGHT).toFloat()
                    canvas.drawCircle(x, y, if (i % 4 == 0) 6f else 3f, decoration)
                }
                val orbit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFA4ACFF.toInt()
                    alpha = 55
                    strokeWidth = 5f
                    this.style = Paint.Style.STROKE
                }
                for (i in 0..3) {
                    canvas.drawCircle(900f, 1470f, 255f + i * 78f, orbit)
                }
            }
        }

        canvas.restore()
    }

    /** Preview-only four-row composition, centered as one block. */
    fun previewBaselines(height: Float, scale: Float): List<Float> =
        listOf(-89f, 4f, 78f, 124f).map { height / 2f + it * scale }

    fun drawPreview(canvas: Canvas, width: Float, height: Float,
                    style: WrappedVisualStyle, tagline: String?) {
        if (width <= 0f || height <= 0f) return
        drawBackground(canvas, width, height, 0, style)
        val scale = minOf(width / 780f, height / 420f)
        val baselines = previewBaselines(height, scale)
        val labels = listOf("YOUR MUSIC.", "YOUR STORY.",
            "A look back at what you played.",
            tagline?.takeIf { style.category == WrappedVisualStyle.Category.PARODY &&
                it in WrappedVisualStyle.parodyTaglines } ?: "Powered by GoneMAD Music Player.")
        val sizes = listOf(76f, 76f, 35f, 27f)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        labels.forEachIndexed { index, label ->
            val bold = index < 2
            val family = when (style) {
                WrappedVisualStyle.NOT_SPOTIFY -> if (bold) "sans-serif-black" else "sans-serif-medium"
                WrappedVisualStyle.NOT_DEEZER -> if (bold) "sans-serif-condensed" else "sans-serif"
                WrappedVisualStyle.NOT_APPLE_MUSIC -> if (bold) "sans-serif-medium" else "sans-serif-light"
                else -> if (bold) "sans-serif-black" else "sans-serif"
            }
            ink.typeface = Typeface.create(family, if (bold &&
                style != WrappedVisualStyle.NOT_APPLE_MUSIC) Typeface.BOLD else Typeface.NORMAL)
            ink.textSize = sizes[index] * scale
            val maxWidth = width * 0.88f
            val measured = ink.measureText(label)
            if (measured > maxWidth) ink.textSize *= maxWidth / measured
            canvas.drawText(label, width / 2f, baselines[index], ink)
        }
    }

    /** GPU canvas path for the live story. Image export always uses progress 1. */
    fun draw(
        canvas: Canvas,
        period: WrappedPeriod,
        summary: WrappedSummary,
        page: Int,
        style: WrappedVisualStyle = WrappedVisualStyle.VIBRANT,
        tagline: String? = null,
        showGenre: Boolean = true,
        progress: Float = 1f,
        viewport: WrappedStoryViewport = WrappedStoryViewport.export()
    ) {
        val index = page.coerceIn(0, PAGE_COUNT - 1)
        val motion = progress.coerceIn(0f, 1f)
        fun fade(at: Float): Float = ((motion - at) / 0.16f).coerceIn(0f, 1f)
        fun count(value: Long, at: Float = 0.16f): String =
            animatedCount(value, motion, at, (at + 0.55f).coerceAtMost(0.95f))
                .toString()
        drawBackground(canvas, viewport.width, viewport.height, index, style)
        // Independently fit text without stretching its glyphs or clipping
        // the footer. For a PNG these transforms are exactly the identity.
        canvas.save()
        canvas.translate(viewport.left, viewport.top)
        canvas.scale(viewport.scale, viewport.scale)
        fun paint(size: Float, bold: Boolean = false, opacity: Int = 255) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                alpha = opacity
                textSize = size
                val family = when (style) {
                    WrappedVisualStyle.NOT_SPOTIFY -> if (bold) "sans-serif-black" else "sans-serif-medium"
                    WrappedVisualStyle.NOT_DEEZER -> if (bold) "sans-serif-condensed" else "sans-serif"
                    WrappedVisualStyle.NOT_APPLE_MUSIC -> if (bold) "sans-serif-medium" else "sans-serif-light"
                    else -> if (bold) "sans-serif-black" else "sans-serif"
                }
                typeface = Typeface.create(family, if (bold &&
                    style != WrappedVisualStyle.NOT_APPLE_MUSIC) Typeface.BOLD else Typeface.NORMAL)
            }
        fun line(text: String, x: Float, y: Float, size: Float, bold: Boolean = false,
                 opacity: Int = 255, revealAt: Float = 0f) {
            val visibility = fade(revealAt)
            if (visibility <= 0f) return
            val p = paint(size, bold, (opacity * visibility).toInt().coerceIn(0, 255))
            val limited = if (p.measureText(text) > WIDTH - x - 75) {
                val room = WIDTH - x - 105f
                val count = p.breakText(text, true, room, null)
                text.take(count.coerceAtLeast(0)) + "…"
            } else text
            canvas.drawText(limited, x, y + (1f - visibility) * 45f, p)
        }
        fun multiline(text: String, y: Float, size: Float, maxLines: Int = 3,
                      revealAt: Float = 0.15f): Float {
            val p = paint(size, true)
            val words = text.trim().split(Regex("\\s+"))
            var row = ""
            var baseline = y
            var used = 0
            for (word in words) {
                val next = if (row.isEmpty()) word else "$row $word"
                if (p.measureText(next) > 905f && row.isNotEmpty()) {
                    line(row, 80f, baseline, size, true, revealAt = revealAt)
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
                line(row, 80f, baseline, size, true, revealAt = revealAt)
                baseline += size * 1.2f
            }
            return baseline
        }
        fun rankList(items: List<Pair<String, Long>>, y: Float, max: Int = 5) {
            items.take(max).forEachIndexed { rank, (name, plays) ->
                val whenVisible = 0.14f + rank * 0.125f
                line("${rank + 1}.", 80f, y + 122f * rank, 42f, true,
                    revealAt = whenVisible)
                line(name, 160f, y + 122f * rank, 43f, true,
                    revealAt = whenVisible)
                line("${count(plays, whenVisible)} plays",
                    160f, y + 122f * rank + 47f, 30f, opacity = 205,
                    revealAt = whenVisible + 0.04f)
            }
        }

        when (style) {
            WrappedVisualStyle.NOT_SPOTIFY -> {
                line("GMMP WRAPPED", 80f, 140f, 64f, true)
                line("NOT SPOTIFY  /  LOCAL MIXTAPE", 80f, 220f, 29f, true)
                line("by GoneSmart", 80f, 270f, 31f, opacity = 220)
            }
            WrappedVisualStyle.NOT_DEEZER -> {
                line("GMMP", 80f, 135f, 65f, true)
                line("MY LOCAL YEAR", 80f, 205f, 65f, true)
                line("Not Deezer · by GoneSmart", 80f, 265f, 31f, opacity = 220)
            }
            WrappedVisualStyle.NOT_APPLE_MUSIC -> {
                line("GMMP Replay", 80f, 160f, 70f, true)
                line("Not Apple Music · by GoneSmart", 80f, 245f, 31f, opacity = 220)
            }
            else -> {
                line("GMMP", 80f, 135f, 63f, true)
                line("WRAPPED", 80f, 205f, 72f, true)
                line("by GoneSmart", 80f, 255f, 31f, opacity = 220)
            }
        }
        line(displayPeriod(period), 80f, 348f, 37f, bold = true)

        val parodyTagline = tagline?.takeIf {
            style.category == WrappedVisualStyle.Category.PARODY &&
                it in WrappedVisualStyle.parodyTaglines
        }

        when (index) {
            0 -> {
                line("YOUR MUSIC.", 80f, 760f, 100f, true, revealAt = 0.10f)
                line("YOUR STORY.", 80f, 885f, 100f, true, revealAt = 0.30f)
                line("A look back at what you played.", 80f, 1050f, 41f,
                    revealAt = 0.55f)
                line(
                    parodyTagline ?: "Powered by GoneMAD Music Player.",
                    80f, 1130f, if (parodyTagline != null) 46f else 32f,
                    bold = parodyTagline != null, revealAt = 0.66f
                )
            }
            1 -> {
                line("TOTAL PLAYS", 80f, 700f, 68f, true, revealAt = 0.07f)
                line(count(summary.plays), 80f, 900f, 175f, true, revealAt = 0.18f)
                line(if (period.start == null) "Your all-time listens." else
                    "Your plays in ${displayPeriod(period)}.", 80f, 1040f, 40f,
                    revealAt = 0.64f)
            }
            2 -> {
                line("YOUR #1 SONG", 80f, 660f, 68f, true, revealAt = 0.08f)
                val first = summary.songs.firstOrNull()
                multiline(first?.title ?: "No plays available", 850f, 92f,
                    revealAt = 0.25f)
                line(first?.artist.orEmpty(), 80f, 1120f, 51f,
                    revealAt = 0.46f)
                line("${count(first?.count ?: 0L, 0.44f)} plays",
                    80f, 1210f, 46f, true, revealAt = 0.50f)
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
                line("ESTIMATED", 80f, 650f, 68f, true, revealAt = 0.09f)
                line("TRACK MINUTES", 80f, 735f, 68f, true, revealAt = 0.22f)
                line(count(summary.estimatedMinutes), 80f, 960f, 155f, true,
                    revealAt = 0.27f)
                line("Based on track lengths and play counts.",
                    80f, 1070f, 38f, revealAt = 0.68f)
            }
            OFFLINE_PAGE -> {
                val minutes = summary.estimatedMinutes.coerceAtLeast(0L)
                val remaining = WrappedOfflineEstimate.countdown(minutes, motion)
                val data = WrappedOfflineEstimate.fromMinutes(minutes)
                line("MINUTES STREAMED", 80f, 525f, 65f, true, revealAt = 0.02f)
                line(String.format(Locale.US, "%,d", remaining),
                    80f, 735f, 155f, true, revealAt = 0.02f)
                line("You didn't stream any of them.", 80f, 840f, 43f,
                    revealAt = 0.34f)
                line("Your local library did the work.", 80f, 900f, 35f,
                    revealAt = 0.38f)
                line("ESTIMATED DATA NOT STREAMED", 80f, 1015f, 37f, true,
                    revealAt = 0.42f)
                val dataProgress = ((motion - 0.43f) / 0.22f).coerceIn(0f, 1f)
                line(data.dataLabel(dataProgress), 80f, 1140f, 94f, true,
                    revealAt = 0.44f)
                line("Compared with 256 kbps streaming", 80f, 1200f, 33f,
                    revealAt = 0.56f)
                val treeProgress = ((motion - 0.62f) / 0.20f).coerceIn(0f, 1f)
                val trees = animatedCount(data.happyTrees, treeProgress, 0f, 1f)
                line(String.format(Locale.US, "%,d", trees), 80f, 1345f, 100f, true,
                    revealAt = 0.62f)
                line(WrappedOfflineEstimate.treePunchline(style, data.happyTrees),
                    80f, 1410f, 41f, true, revealAt = 0.65f)

                // A tiny original forest, staggered fade/slide entrance.
                // All shapes live on the shared Canvas, including final PNGs.
                val foliage = when (style) {
                    WrappedVisualStyle.NOT_SPOTIFY -> intArrayOf(
                        0xFFB4FA45.toInt(), 0xFF35E877.toInt(), 0xFF78D945.toInt())
                    WrappedVisualStyle.NOT_DEEZER -> intArrayOf(
                        0xFF55DDF7.toInt(), 0xFFA66AFF.toInt(), 0xFF7DF0AC.toInt())
                    else -> intArrayOf(
                        0xFFB8F2B1.toInt(), 0xFF79D4A2.toInt(), 0xFFE0F8C0.toInt())
                }
                val treePaint = Paint(Paint.ANTI_ALIAS_FLAG)
                val trunkColor = 0xFFB98665.toInt()
                if (data.happyTrees > 0L) for (n in 0 until 5) {
                    val opacity = fade(0.69f + n * 0.035f)
                    if (opacity <= 0f) continue
                    val x = 170f + n * 185f
                    val base = 1650f + (1f - opacity) * 55f
                    val size = if (n % 2 == 0) 1f else 0.78f
                    canvas.save()
                    canvas.translate(x, base)
                    canvas.scale(size, size)
                    treePaint.color = trunkColor
                    treePaint.alpha = (opacity * 255).toInt()
                    canvas.drawRoundRect(-13f, -72f, 13f, 0f, 6f, 6f, treePaint)
                    treePaint.color = foliage[n % foliage.size]
                    treePaint.alpha = (opacity * 255).toInt()
                    val crown = android.graphics.Path().apply {
                        moveTo(0f, -190f)
                        lineTo(53f, -113f)
                        lineTo(28f, -113f)
                        lineTo(72f, -48f)
                        lineTo(-72f, -48f)
                        lineTo(-28f, -113f)
                        lineTo(-53f, -113f)
                        close()
                    }
                    canvas.drawPath(crown, treePaint)
                    canvas.restore()
                }
            }
            MUSIC_AGE_PAGE -> {
                val age = summary.musicAge
                if (age != null) {
                    line("YOUR MUSIC AGE", 80f, 505f, 68f, true, revealAt = 0.02f)
                    line("Every era has a sound.", 80f, 575f, 40f, revealAt = 0.06f)
                    val travel = ((motion - 0.18f) / 0.43f).coerceIn(0f, 1f)
                    val eased = travel * travel * (3f - 2f * travel)
                    val position = 0.5f + (age.freshness - 0.5f) * eased
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG)
                    val icons = listOf("Vinyl", "Tape", "CD", "MP3", "Digital")
                    val accent = 0xFF8BF7E4.toInt()
                    fun color(value: Int, alpha: Float) {
                        ink.color = value
                        ink.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                    }
                    val nearest = (age.freshness * 4f + 0.5f).toInt().coerceIn(0, 4)
                    // Original monochrome media illustrations, individually
                    // revealed, then highlight the nearest era.
                    for (i in icons.indices) {
                        val appear = fade(0.10f + i * 0.065f)
                        val selected = if (i == nearest) fade(0.61f) else 0f
                        val x = 145f + i * 197.5f
                        canvas.save()
                        canvas.translate(x, 825f + (1f - appear) * 35f)
                        ink.style = Paint.Style.FILL
                        color(Color.WHITE, appear * 0.10f)
                        canvas.drawRoundRect(-79f, -105f, 79f, 105f, 28f, 28f, ink)
                        ink.style = Paint.Style.STROKE
                        ink.strokeWidth = 5f
                        color(accent, selected)
                        canvas.drawRoundRect(-79f, -105f, 79f, 105f, 28f, 28f, ink)
                        ink.strokeWidth = 5f
                        ink.strokeCap = Paint.Cap.ROUND
                        color(if (i == nearest && motion >= 0.61f) accent else Color.WHITE, appear)
                        when (i) {
                            0 -> {
                                canvas.drawCircle(0f, 0f, 60f, ink)
                                canvas.drawCircle(0f, 0f, 45f, ink)
                                canvas.drawCircle(0f, 0f, 20f, ink)
                                canvas.drawCircle(0f, 0f, 4f, ink)
                            }
                            1 -> {
                                canvas.drawRoundRect(-63f, -42f, 63f, 42f, 9f, 9f, ink)
                                canvas.drawRoundRect(-46f, -27f, 46f, 8f, 6f, 6f, ink)
                                canvas.drawCircle(-28f, -10f, 10f, ink)
                                canvas.drawCircle(28f, -10f, 10f, ink)
                                canvas.drawLine(-30f, 27f, 30f, 27f, ink)
                            }
                            2 -> {
                                canvas.drawCircle(0f, 0f, 60f, ink)
                                canvas.drawCircle(0f, 0f, 13f, ink)
                                canvas.drawArc(-45f, -45f, 45f, 45f, 208f, 58f, false, ink)
                                canvas.drawArc(-45f, -45f, 45f, 45f, 28f, 58f, false, ink)
                            }
                            3 -> {
                                canvas.drawRoundRect(-37f, -65f, 37f, 65f, 12f, 12f, ink)
                                canvas.drawRoundRect(-25f, -51f, 25f, -9f, 5f, 5f, ink)
                                canvas.drawCircle(0f, 30f, 22f, ink)
                                canvas.drawCircle(0f, 30f, 6f, ink)
                            }
                            else -> {
                                canvas.drawRoundRect(-42f, -65f, 42f, 65f, 13f, 13f, ink)
                                for (j in 0..4) {
                                    val bar = if (j % 2 == 0) 17f else 33f
                                    val bx = -24f + j * 12f
                                    canvas.drawLine(bx, -bar, bx, bar, ink)
                                }
                                canvas.drawLine(-13f, 49f, 13f, 49f, ink)
                            }
                        }
                        canvas.restore()
                        val labelPaint = paint(29f, bold = true, opacity = (appear * 255).toInt())
                        labelPaint.textAlign = Paint.Align.CENTER
                        canvas.drawText(icons[i], x, 978f, labelPaint)
                    }
                    ink.style = Paint.Style.FILL
                    color(Color.WHITE, fade(0.12f) * 0.32f)
                    canvas.drawRoundRect(145f, 1085f, 935f, 1099f, 7f, 7f, ink)
                    val marker = 145f + 790f * position
                    color(accent, fade(0.12f))
                    canvas.drawCircle(marker, 1092f, 24f, ink)
                    color(Color.WHITE, fade(0.12f))
                    canvas.drawCircle(marker, 1092f, 10f, ink)
                    line("Vintage", 80f, 1160f, 35f, true, revealAt = 0.10f)
                    line("Fresh", 860f, 1160f, 35f, true, revealAt = 0.10f)
                    line("${animatedCount(age.years.toLong(), motion, 0.53f, 0.79f)}",
                        80f, 1380f, 155f, true, revealAt = 0.53f)
                    line("years old", 80f, 1450f, 48f, true, revealAt = 0.64f)
                    line("Your core era: ${age.startYear}–${age.startYear + 4}",
                        80f, 1555f, 45f, true, revealAt = 0.72f)
                    line("${age.coveragePercent}% of plays had release years.",
                        80f, 1640f, 32f, revealAt = 0.78f)
                    line("A playful age, not your actual age.", 80f, 1690f, 30f,
                        revealAt = 0.82f)
                }
            }
            SUMMARY_PAGE -> {
                if (style == WrappedVisualStyle.NOT_APPLE_MUSIC) {
                    // Same coordinate space as text, both live and PNG.
                    val glass = Paint(Paint.ANTI_ALIAS_FLAG)
                    fun panel(top: Float, bottom: Float) {
                        glass.style = Paint.Style.FILL
                        glass.color = 0x14FFFFFF
                        canvas.drawRoundRect(40f, top, 1040f, bottom, 48f, 48f, glass)
                        glass.style = Paint.Style.STROKE
                        glass.strokeWidth = 2f
                        glass.color = 0x26FFFFFF
                        canvas.drawRoundRect(40f, top, 1040f, bottom, 48f, 48f, glass)
                    }
                    panel(505f, 1115f)
                    panel(1355f, 1800f)
                }
                // All seven designs share this clean export. The tappable
                // indication lives solely in WrappedActivity, not the PNG.
                line("YOUR MUSIC IN REVIEW", 80f, 458f, 64f, true,
                    revealAt = 0.05f)
                line("TOP 5 ARTISTS", 80f, 570f, 41f, true,
                    revealAt = 0.12f)
                line("TOP 5 SONGS", 555f, 570f, 41f, true,
                    revealAt = 0.12f)
                fun summaryColumn(names: List<String>, x: Float) {
                    names.take(5).forEachIndexed { rank, name ->
                        val visibility = fade(0.20f + rank * 0.11f)
                        if (visibility > 0f) {
                            val font = paint(37f, bold = true,
                                opacity = (255f * visibility).toInt())
                            val label = "${rank + 1}  $name"
                            val maxWidth = 440f
                            val safeText = if (font.measureText(label) <= maxWidth) {
                                label
                            } else {
                                val count = font.breakText(label, true,
                                    maxWidth - font.measureText("…"), null)
                                label.take(count.coerceAtLeast(0)) + "…"
                            }
                            canvas.drawText(safeText, x,
                                summaryRankBaseline(rank) + (1f - visibility) * 28f, font)
                        }
                    }
                }
                summaryColumn(summary.artists.map { it.name }, 80f)
                summaryColumn(summary.songs.map { it.title }, 555f)
                line("ESTIMATED TRACK MINUTES", 80f, 1440f, 36f, true,
                    revealAt = 0.58f)
                if (showGenre) {
                    line(count(summary.estimatedMinutes, 0.60f),
                        80f, 1560f, 95f, true, revealAt = 0.63f)
                    line("TOP GENRE", 80f, 1660f, 35f, true,
                        revealAt = 0.76f)
                    line(summary.genres.firstOrNull()?.name ?: "Unknown",
                        80f, 1750f, 60f, true, revealAt = 0.83f)
                } else {
                    line(count(summary.estimatedMinutes, 0.60f),
                        80f, 1640f, 132f, true, revealAt = 0.65f)
                }
            }
            OUTRO_PAGE -> {
                line("THAT'S A WRAP.", 80f, 705f, 95f, true,
                    revealAt = 0.09f)
                line("${count(summary.plays, 0.24f)} plays",
                    80f, 880f, 70f, true, revealAt = 0.29f)
                multiline(summary.songs.firstOrNull()?.title ?: "Your music",
                    1020f, 68f, revealAt = 0.48f)
                line("Your library. Your music. Your story.",
                    80f, 1300f, 40f, revealAt = 0.65f)
                parodyTagline?.let {
                    line(it, 80f, 1405f, 44f, bold = true, revealAt = 0.78f)
                }
            }
            PLAY_CHAPTER_PAGE -> {
                line("EVERY PLAY", 80f, 650f, 98f, true, revealAt = 0.10f)
                line("LEFT A MARK.", 80f, 790f, 98f, true, revealAt = 0.33f)
                line("Your library kept the count.", 80f, 1050f, 47f,
                    revealAt = 0.60f)
                line("Let's see what stands out.", 80f, 1140f, 39f,
                    revealAt = 0.76f)
            }
            FAVORITES_CHAPTER_PAGE -> {
                line("THE SOUNDTRACK", 80f, 610f, 85f, true,
                    revealAt = 0.09f)
                line("YOU CAME BACK TO.", 80f, 740f, 70f, true,
                    revealAt = 0.34f)
                val favorite = summary.artists.firstOrNull()?.name
                if (favorite != null) {
                    multiline(favorite, 1000f, 82f, revealAt = 0.61f)
                    line("Your most-played artist.", 80f, 1325f, 35f,
                        revealAt = 0.80f)
                }
            }
            REVIEW_CHAPTER_PAGE -> {
                line("THE ARTISTS.", 80f, 655f, 97f, true, revealAt = 0.12f)
                line("THE TRACKS.", 80f, 785f, 97f, true, revealAt = 0.32f)
                line("YOUR ROTATION.", 80f, 915f, 85f, true, revealAt = 0.53f)
                line("Here's what you played most.",
                    80f, 1100f, 43f, revealAt = 0.72f)
            }
        }

        if (period.start != null && !period.calendarExact) {
            val dt = DateTimeFormatter.ofPattern("dd MMM yyyy")
            val end = Instant.ofEpochMilli(period.end.capturedAt)
                .atZone(ZoneId.systemDefault())
            val start = Instant.ofEpochMilli(period.start.capturedAt)
                .atZone(ZoneId.systemDefault())
            line("Approx. ${start.format(dt)} — ${end.format(dt)}",
                80f, if (index == SUMMARY_PAGE) 397f else 1735f,
                28f, opacity = 215)
        }
        line("Your music · Your Wrapped", 80f, 1845f,
            30f, opacity = 215)
        canvas.restore()
    }

    fun displayPeriod(period: WrappedPeriod): String {
        return when {
            period.start == null -> "All time"
            period.key.startsWith("month:") -> {
                val title = runCatching {
                    YearMonth.parse(period.key.removePrefix("month:"))
                        .format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
                }.getOrDefault(period.label)
                if (period.incomplete) "$title (incomplete)" else title
            }
            period.key.startsWith("year:") -> {
                val title = period.key.removePrefix("year:")
                if (period.incomplete) "$title (incomplete)" else title
            }
            else -> period.label
        }
    }
}
