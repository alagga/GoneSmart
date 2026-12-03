package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedStoryPlaybackTest {
    @Test fun hintOnlyOnFirstEntryAndNotWhenRevisiting() {
        val playback = WrappedStoryPlayback(false)
        assertTrue(playback.startPage(0))
        assertFalse(playback.controlsVisible)
        assertFalse(playback.startPage(1))
        assertFalse(playback.startPage(0))
        assertTrue(WrappedStoryPlayback(false).startPage(0))
    }

    @Test fun directSummarySkipsHintEvenWhenLaterReturningToIntro() {
        val playback = WrappedStoryPlayback(true)
        assertFalse(playback.startPage(10))
        assertFalse(playback.startPage(0))
    }

    @Test fun controlsUnlockOnlyAtRevealEndAndResetOnEveryNavigation() {
        val playback = WrappedStoryPlayback(false)
        for (page in listOf(0, 1, 2, 1, 10, 10, 11)) {
            playback.startPage(page)
            assertFalse(playback.controlsVisible)
            playback.finishReveal()
            assertTrue(playback.controlsVisible)
        }
    }

    @Test fun swipeDirectionsMatchHintAndStayWithinPageBounds() {
        assertEquals(1, WrappedStoryPlayback.swipeOffset(120f))
        assertEquals(-1, WrappedStoryPlayback.swipeOffset(-120f))
        assertEquals(0, WrappedStoryPlayback.swipeOffset(0f))
        for (genre in listOf(true, false)) {
            val pages = WrappedStoryRenderer.visiblePages()
            assertEquals(1, WrappedStoryRenderer.navigateIndex(0, pages,
                WrappedStoryPlayback.swipeOffset(120f)))
            assertEquals(0, WrappedStoryRenderer.navigateIndex(0, pages,
                WrappedStoryPlayback.swipeOffset(-120f)))
            assertEquals(pages.lastIndex, WrappedStoryRenderer.navigateIndex(pages.lastIndex, pages,
                WrappedStoryPlayback.swipeOffset(120f)))
        }
    }

    @Test fun previewIsDesignIntroNotTopFiveStatistics() {
        assertEquals(0, WrappedStoryPlayback.PREVIEW_PAGE)
        assertTrue(WrappedStoryPlayback.PREVIEW_PAGE != WrappedStoryRenderer.SUMMARY_PAGE)
    }

    @Test fun genreCanOnlyToggleOnCompletedSummaryAndHintOnlyWhenHidden() {
        val playback = WrappedStoryPlayback(false)
        val summary = WrappedStoryRenderer.SUMMARY_PAGE
        playback.startPage(10)
        assertFalse(playback.canToggleGenre(summary))
        assertFalse(playback.showGenreHint(summary, false))
        playback.finishReveal()
        assertTrue(playback.canToggleGenre(summary))
        assertFalse(playback.showGenreHint(summary, true))
        assertTrue(playback.showGenreHint(summary, false))
        assertFalse(playback.showGenreHint(WrappedStoryRenderer.OUTRO_PAGE, false))
        // Repeated visibility flips keep the current reveal complete and all 12 cards.
        val pages = WrappedStoryRenderer.visiblePages()
        repeat(5) {
            assertEquals(pages, WrappedStoryRenderer.visiblePages())
            assertTrue(5 in pages)
            assertTrue(playback.showGenreHint(summary, false))
            assertFalse(playback.showGenreHint(summary, true))
            assertTrue(playback.controlsVisible)
        }
        playback.startPage(11)
        assertFalse(playback.canToggleGenre(summary))
        assertFalse(playback.showGenreHint(summary, false))
    }
}
