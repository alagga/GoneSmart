package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedVisualStyleTest {
    @Test
    fun standardAndParodyGroupsHaveExpectedMembership() {
        val standard = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.STANDARD)
        val parody = WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.PARODY)
        assertEquals(4, standard.size)
        assertEquals(3, parody.size)
        assertTrue(standard.all { it.category == WrappedVisualStyle.Category.STANDARD })
        assertEquals(
            listOf("Not Spotify", "Not Deezer", "Not Apple Music"),
            parody.map { it.label }
        )
    }

    @Test
    fun parodySlogansFormOneSharedPoolIndependentOfDesign() {
        assertEquals(
            listOf(
                "No subscription needed",
                "No streaming, still winning",
                "Owned not rented"
            ),
            WrappedVisualStyle.parodyTaglines
        )
        WrappedVisualStyle.inCategory(WrappedVisualStyle.Category.PARODY).forEach {
            assertEquals(WrappedVisualStyle.Category.PARODY, it.category)
        }
        assertEquals("No subscription needed", WrappedVisualStyle.chooseTagline(0))
        assertEquals("No streaming, still winning", WrappedVisualStyle.chooseTagline(1))
        assertEquals("Owned not rented", WrappedVisualStyle.chooseTagline(2))
    }

    @Test
    fun storyIncludesSummaryAndOutroForEveryDesign() {
        assertEquals(14, WrappedStoryRenderer.PAGE_COUNT)
        assertEquals(7, WrappedVisualStyle.entries.size)
        val standard = listOf(0, 9, 1, 6, 10, 3, 2, 4, 5, 11, 7, 8)
        val parody = listOf(0, 9, 1, 6, 12, 10, 3, 2, 4, 5, 11, 7, 8)
        for (style in WrappedVisualStyle.entries) {
            val pages = WrappedStoryRenderer.visiblePages(style)
            assertEquals(if (style.category == WrappedVisualStyle.Category.PARODY)
                parody else standard, pages)
            assertEquals(WrappedStoryRenderer.SUMMARY_PAGE, pages[pages.lastIndex - 1])
            assertEquals(WrappedStoryRenderer.OUTRO_PAGE, pages.last())
            val withAge = WrappedStoryRenderer.visiblePages(style, true)
            assertEquals(pages.size + 1, withAge.size)
            assertEquals(pages, withAge.filter { it != WrappedStoryRenderer.MUSIC_AGE_PAGE })
            assertEquals(WrappedStoryRenderer.MUSIC_AGE_PAGE, withAge[withAge.indexOf(5) + 1])
        }
    }

    @Test
    fun dedicatedGenreStoryAlwaysRemainsInFullSequence() {
        for (style in WrappedVisualStyle.entries) {
            val visible = WrappedStoryRenderer.visiblePages(style)
            assertTrue(5 in visible)
            assertTrue(WrappedStoryRenderer.SUMMARY_PAGE in visible)
            assertEquals(WrappedStoryRenderer.OUTRO_PAGE, visible.last())
            assertEquals(visible.lastIndex - 1, visible.indexOf(WrappedStoryRenderer.SUMMARY_PAGE))
        }
    }

    @Test
    fun countUpsAreMonotonicAndEndAtExactSnapshotTotals() {
        for (total in listOf(0L, 1L, 625L, 425644L, 993587125L)) {
            val values = (0..100).map {
                WrappedStoryRenderer.animatedCount(total, it / 100f)
            }
            assertEquals(0L, values.first())
            assertEquals(total, values.last())
            assertTrue(values.zipWithNext().all { (before, after) ->
                before <= after && after <= total
            })
        }
    }

    @Test
    fun allStoryPagesHavePositiveDurationsAndInterleavedNarrativeBeats() {
        val pages = WrappedStoryRenderer.visiblePages(WrappedVisualStyle.NOT_SPOTIFY)
        assertEquals(13, pages.distinct().size)
        assertTrue(pages.all { it in 0 until WrappedStoryRenderer.PAGE_COUNT })
        assertTrue(pages.all { WrappedStoryRenderer.pageDurationMs(it) >= 5000L })
        assertTrue(WrappedStoryRenderer.PLAY_CHAPTER_PAGE in pages)
        assertTrue(WrappedStoryRenderer.FAVORITES_CHAPTER_PAGE in pages)
        assertTrue(WrappedStoryRenderer.REVIEW_CHAPTER_PAGE in pages)
        assertTrue(pages.indexOf(WrappedStoryRenderer.REVIEW_CHAPTER_PAGE) <
            pages.indexOf(WrappedStoryRenderer.SUMMARY_PAGE))
        assertEquals(16500L, WrappedStoryRenderer.pageDurationMs(
            WrappedStoryRenderer.SUMMARY_PAGE))
    }

    @Test
    fun explicitNavigationStaysWithinVisibleStoryAndNeverSkipsAutomatically() {
        for (genre in listOf(true, false)) {
            val pages = WrappedStoryRenderer.visiblePages(WrappedVisualStyle.NOT_SPOTIFY)
            assertEquals(0, WrappedStoryRenderer.navigateIndex(0, pages, -1))
            assertEquals(1, WrappedStoryRenderer.navigateIndex(0, pages, 1))
            assertEquals(pages.lastIndex, WrappedStoryRenderer.navigateIndex(
                pages.lastIndex, pages, 1
            ))
            assertEquals(pages.lastIndex - 1, WrappedStoryRenderer.navigateIndex(
                pages.lastIndex, pages, -1
            ))
            assertEquals(pages.indexOf(WrappedStoryRenderer.SUMMARY_PAGE),
                WrappedStoryRenderer.navigateIndex(
                    pages.indexOf(WrappedStoryRenderer.REVIEW_CHAPTER_PAGE),
                    pages, 1
                ))
        }
    }

    @Test
    fun topFiveSummaryRowsAreCompactAndNeverCollideWithMinutes() {
        assertEquals(650f, WrappedStoryRenderer.summaryRankBaseline(0))
        assertEquals(1042f, WrappedStoryRenderer.summaryRankBaseline(4))
        for (rank in 0..3) {
            assertEquals(98f, WrappedStoryRenderer.summaryRankBaseline(rank + 1) -
                WrappedStoryRenderer.summaryRankBaseline(rank))
        }
        assertTrue(WrappedStoryRenderer.summaryRankBaseline(4) < 1270f)
    }

    @Test
    fun compactPreviewHasBalancedVerticalSpaceAtDifferentWidths() {
        for (height in listOf(170f, 510f, 1000f)) {
            for (width in listOf(height, height * 1.8f, height * 3f)) {
                val scale = minOf(width / 780f, height / 420f)
                val rows = WrappedStoryRenderer.previewBaselines(height, scale)
                assertEquals(4, rows.size)
                assertTrue(rows.zipWithNext().all { (a, b) -> a < b })
                assertTrue(rows.first() - 76f * scale > 0f)
                assertTrue(rows.last() + 10f * scale < height)
                val top = rows.first() - 58f * scale
                val bottom = rows.last() + 6f * scale
                assertTrue(kotlin.math.abs((top + bottom) / 2f - height / 2f) < 10f * scale)
            }
        }
    }

    @Test
    fun oldPersistedDesignNamesRemainStable() {
        for (name in listOf("VIBRANT", "NEON", "SUNSET", "MIDNIGHT")) {
            assertEquals(name, WrappedVisualStyle.valueOf(name).name)
        }
    }
}
