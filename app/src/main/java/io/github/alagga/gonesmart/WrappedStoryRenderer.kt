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
        "Not Spotify", 0xFF101610.toInt(), 0xFF167A3C.toInt(),
        Category.PARODY
    ),
    NOT_DEEZER(
        "Not Deezer", 0xFF170F34.toInt(), 0xFF512886.toInt(),
        Category.PARODY
    ),
    NOT_APPLE_MUSIC(
        "Not Apple Music", 0xFF35223F.toInt(), 0xFFC24E77.toInt(),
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
        intArrayOf(0xFF3B266C.toInt(), 0xFFAF4AA3.toInt())
    )

    const val SUMMARY_PAGE = 7
    const val OUTRO_PAGE = 8
    const val PLAY_CHAPTER_PAGE = 9
    const val FAVORITES_CHAPTER_PAGE = 10
    const val REVIEW_CHAPTER_PAGE = 11
    const val PAGE_COUNT = 12

    init {
        check(palettes.size == PAGE_COUNT) {
            "Every Wrapped story page must have a Vibrant palette"
        }
    }

    /** Narrative beats are interleaved without changing the saved image page IDs. */
    fun visiblePages(): List<Int> =
        listOf(0, PLAY_CHAPTER_PAGE, 1, 6, FAVORITES_CHAPTER_PAGE,
            3, 2, 4, 5, REVIEW_CHAPTER_PAGE, SUMMARY_PAGE, OUTRO_PAGE)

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
        // Fill the complete viewport with this page's actual gradient and art.
        canvas.save()
        canvas.scale(viewport.width / WIDTH, viewport.height / HEIGHT)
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
                // Bold black/green geometric shapes: original parody art,
                // not a copied streaming-service layout or logo.
                val rings = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF76FF93.toInt()
                    alpha = 125
                    this.style = Paint.Style.STROKE
                    strokeWidth = 30f
                }
                for (i in 0..4) {
                    canvas.drawCircle(880f, 610f, 200f + 83f * i, rings)
                }
                val slabs = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFAAFF82.toInt()
                    alpha = 55
                }
                canvas.save()
                canvas.rotate(-17f, 510f, 1500f)
                for (i in 0..4) {
                    canvas.drawRoundRect(
                        -100f, 1400f + 95f * i, 1200f, 1440f + 95f * i,
                        24f, 24f, slabs
                    )
                }
                canvas.restore()
            }
            WrappedVisualStyle.NOT_DEEZER -> {
                // Original colorful sound-bar composition.
                val bars = intArrayOf(
                    0xFFFFB053.toInt(), 0xFFE968D9.toInt(),
                    0xFF8E8AFF.toInt(), 0xFF45BFEF.toInt()
                )
                for (i in 0 until 24) {
                    val x = 64f + 41f * i
                    val height = 130f + ((i * 71 + i * i * 13) % 330).toFloat()
                    val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = bars[i % bars.size]
                        alpha = 170
                    }
                    canvas.drawRoundRect(
                        x, 1490f - height, x + 24f, 1490f, 12f, 12f, barPaint
                    )
                }
                decoration.alpha = 27
                canvas.drawCircle(890f, 430f, 400f, decoration)
            }
            WrappedVisualStyle.NOT_APPLE_MUSIC -> {
                // Airy, soft translucent ribbons with no logos or copied UI.
                val band = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFFFD8E8.toInt()
                    alpha = 65
                    this.style = Paint.Style.STROKE
                    strokeWidth = 60f
                    strokeCap = Paint.Cap.ROUND
                }
                for (i in 0..5) {
                    val left = -280f + 63f * i
                    canvas.drawArc(
                        left, 970f + i * 75f, 1260f + i * 38f,
                        1880f + i * 36f, 205f, 130f, false, band
                    )
                }
                decoration.alpha = 45
                canvas.drawCircle(930f, 420f, 330f, decoration)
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
                typeface = if (bold) Typeface.create("sans-serif-black", Typeface.BOLD)
                    else Typeface.create("sans-serif", Typeface.NORMAL)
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

        line("GMMP", 80f, 135f, 63f, true)
        line("WRAPPED", 80f, 205f, 72f, true)
        line("by GoneSmart", 80f, 255f, 31f, opacity = 220)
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
            SUMMARY_PAGE -> {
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
