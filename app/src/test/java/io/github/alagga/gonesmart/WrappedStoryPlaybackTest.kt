package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedStoryPlaybackTest {
    @Test fun introWaitsForExplicitAcknowledgementAndNeverReappearsOnRevisit() {
        val playback = WrappedStoryPlayback(false)
        assertTrue(playback.startPage(0))
        assertTrue(playback.awaitingIntro)
        playback.finishReveal()
        assertFalse(playback.controlsVisible)
        assertTrue(playback.acknowledgeIntro())
        assertFalse(playback.acknowledgeIntro())
        assertFalse(playback.awaitingIntro)
        playback.finishReveal()
        assertTrue(playback.controlsVisible)
        assertFalse(playback.startPage(1))
        assertFalse(playback.startPage(0))
        assertTrue(WrappedStoryPlayback(false).startPage(0))
    }

    @Test fun introAcceptsTapsButNotDragsInAnyDirection() {
        assertTrue(WrappedStoryPlayback.isIntroTap(0f, 0f, 8f))
        assertTrue(WrappedStoryPlayback.isIntroTap(3f, 4f, 8f))
        assertFalse(WrappedStoryPlayback.isIntroTap(-54f, 0f, 8f))
        assertFalse(WrappedStoryPlayback.isIntroTap(54f, 0f, 8f))
        assertFalse(WrappedStoryPlayback.isIntroTap(0f, 54f, 8f))
        assertFalse(WrappedStoryPlayback.isIntroTap(7f, 7f, 8f))
    }

    @Test fun directSummarySkipsHintEvenWhenLaterReturningToIntro() {
        val playback = WrappedStoryPlayback(true)
        assertFalse(playback.startPage(10))
        assertFalse(playback.awaitingIntro)
        assertFalse(playback.startPage(0))
    }

    @Test fun controlsUnlockOnlyAtRevealEndAndResetOnEveryNavigation() {
        val playback = WrappedStoryPlayback(false)
        for (page in listOf(0, 1, 2, 1, 10, 10, 11)) {
            if (playback.startPage(page)) assertTrue(playback.acknowledgeIntro())
            assertFalse(playback.controlsVisible)
            playback.finishReveal()
            assertTrue(playback.controlsVisible)
        }
    }

    @Test fun onlyHorizontalSwipesNavigateAndLeftwardFingerMovementAdvances() {
        assertEquals(1, WrappedStoryPlayback.swipeOffset(-120f))
        assertEquals(-1, WrappedStoryPlayback.swipeOffset(120f))
        assertEquals(0, WrappedStoryPlayback.swipeOffset(0f))
        assertEquals(0, WrappedStoryPlayback.navigationOffset(0f, 0f, 54f))
        assertEquals(0, WrappedStoryPlayback.navigationOffset(12f, 3f, 54f))
        assertEquals(0, WrappedStoryPlayback.navigationOffset(-120f, 150f, 54f))
        assertEquals(1, WrappedStoryPlayback.navigationOffset(-120f, 5f, 54f))
        assertEquals(-1, WrappedStoryPlayback.navigationOffset(120f, 5f, 54f))
        val pages = WrappedStoryRenderer.visiblePages(WrappedVisualStyle.VIBRANT)
        assertEquals(1, WrappedStoryRenderer.navigateIndex(0, pages, 1))
        assertEquals(0, WrappedStoryRenderer.navigateIndex(0, pages, -1))
        assertEquals(pages.lastIndex, WrappedStoryRenderer.navigateIndex(pages.lastIndex, pages, 1))
    }

    @Test fun previewIsDesignIntroNotTopFiveStatistics() {
        assertEquals(0, WrappedStoryPlayback.PREVIEW_PAGE)
        assertTrue(WrappedStoryPlayback.PREVIEW_PAGE != WrappedStoryRenderer.SUMMARY_PAGE)
    }

    @Test fun genreCanOnlyToggleOnCompletedSummaryAndHintMatchesVisibility() {
        val playback = WrappedStoryPlayback(false)
        val summary = WrappedStoryRenderer.SUMMARY_PAGE
        playback.startPage(10)
        assertFalse(playback.canToggleGenre(summary))
        playback.finishReveal()
        assertTrue(playback.canToggleGenre(summary))
        assertFalse(playback.canToggleGenre(WrappedStoryRenderer.OUTRO_PAGE))
        val pages = WrappedStoryRenderer.visiblePages(WrappedVisualStyle.VIBRANT)
        repeat(5) {
            assertEquals("Tap to hide genre", playback.genreHintText(true))
            assertEquals("Tap to show genre", playback.genreHintText(false))
            assertEquals(pages, WrappedStoryRenderer.visiblePages(WrappedVisualStyle.VIBRANT))
            assertTrue(5 in pages)
            assertTrue(playback.controlsVisible)
        }
        playback.startPage(11)
        assertFalse(playback.canToggleGenre(summary))
    }
}
