package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedOfflineEstimateTest {
    @Test fun decimalDataAndFictionalTreeScaleAreConsistent() {
        val estimate = WrappedOfflineEstimate.fromMinutes(10000L)
        assertEquals(19200.0, estimate.megabytes, 0.001)
        assertEquals(19.2, estimate.gigabytes, 0.001)
        assertEquals(872L, estimate.happyTrees)
        assertEquals("19.2 GB", estimate.dataLabel())
        assertEquals("0.0 GB", estimate.dataLabel(0f))
        assertEquals("1.9 MB", WrappedOfflineEstimate.fromMinutes(1L).dataLabel())
        assertEquals(0L, WrappedOfflineEstimate.fromMinutes(-1L).happyTrees)
        assertEquals(0L, WrappedOfflineEstimate.fromMinutes(0L).happyTrees)
        assertEquals(1L, WrappedOfflineEstimate.fromMinutes(12L).happyTrees)
        assertEquals(1085L, WrappedOfflineEstimate.fromMinutes(12438L).happyTrees)
        assertTrue(WrappedOfflineEstimate.fromMinutes(Long.MAX_VALUE).happyTrees > 0L)
    }

    @Test fun parodyPunchlinesHaveCorrectStyleAndPluralization() {
        assertEquals("trees probably happy about it",
            WrappedOfflineEstimate.treePunchline(WrappedVisualStyle.NOT_SPOTIFY, 42L))
        assertEquals("trees probably dancing about it",
            WrappedOfflineEstimate.treePunchline(WrappedVisualStyle.NOT_DEEZER, 42L))
        assertEquals("trees probably smiling about it",
            WrappedOfflineEstimate.treePunchline(WrappedVisualStyle.NOT_APPLE_MUSIC, 42L))
        assertEquals("tree probably smiling about it",
            WrappedOfflineEstimate.treePunchline(WrappedVisualStyle.NOT_APPLE_MUSIC, 1L))
    }

    @Test fun countdownIsMonotonicAndEndsAtZero() {
        for (total in listOf(0L, 1L, 12345L, Long.MAX_VALUE)) {
            val values = (0..100).map { WrappedOfflineEstimate.countdown(total, it / 100f) }
            assertEquals(total, values.first())
            assertEquals(0L, values.last())
            assertTrue(values.zipWithNext().all { (a, b) -> a >= b && b >= 0L })
        }
    }

    @Test fun offlineCardFollowsMinutesAndPreservesSummaryAndOutro() {
        for (style in WrappedVisualStyle.entries) {
            val pages = WrappedStoryRenderer.visiblePages(style)
            val parody = style.category == WrappedVisualStyle.Category.PARODY
            assertEquals(if (parody) 13 else 12, pages.size)
            assertEquals(parody, WrappedStoryRenderer.OFFLINE_PAGE in pages)
            if (parody) {
                assertEquals(WrappedStoryRenderer.OFFLINE_PAGE, pages[pages.indexOf(6) + 1])
            } else {
                assertEquals(WrappedStoryRenderer.FAVORITES_CHAPTER_PAGE, pages[pages.indexOf(6) + 1])
            }
            assertEquals(WrappedStoryRenderer.SUMMARY_PAGE, pages[pages.lastIndex - 1])
            assertEquals(WrappedStoryRenderer.OUTRO_PAGE, pages.last())
        }
    }
}
