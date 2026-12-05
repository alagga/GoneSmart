package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedCoverMotionTest {
    @Test fun coverTravelsContinuouslyFromOppositeEndAndStopsAtExactResult() {
        for (target in listOf(0f, .15f, .35f, .5f, .65f, .85f, 1f)) {
            val values = (0..100).map { WrappedCoverMotion.state(target, it / 100f) }
            assertEquals(if (target >= .5f) 0f else 1f, values.first(), 0.0001f)
            assertEquals(target, values.last(), 0.0001f)
            assertTrue(values.all { it in 0f..1f })
            assertTrue(values.zipWithNext().all { (a, b) ->
                if (target >= .5f) b >= a else b <= a
            })
            assertTrue(values.zipWithNext().all { (a, b) -> kotlin.math.abs(b - a) < .04f })
        }
    }

    @Test fun oldestIsMonochromeNewestGlossyAndMiddleBalanced() {
        assertEquals(1f, WrappedCoverMotion.vintage(0f), 0f)
        assertEquals(0f, WrappedCoverMotion.glossy(0f), 0f)
        assertEquals(0f, WrappedCoverMotion.vintage(.5f), 0f)
        assertEquals(0f, WrappedCoverMotion.glossy(.5f), 0f)
        assertEquals(1f, WrappedCoverMotion.glossy(1f), 0f)
        assertEquals(0xFF808080.toInt(), WrappedCoverMotion.mix(
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(), .5f))
    }

    @Test fun paletteAndFinishRemainSmoothAcrossTheFormerMidpoint() {
        val old = 0xFFEEEEEE.toInt()
        val mid = 0xFFAAAAEE.toInt()
        val fresh = 0xFF102080.toInt()
        assertEquals(old, WrappedCoverMotion.palette(old, mid, fresh, 0f))
        assertEquals(fresh, WrappedCoverMotion.palette(old, mid, fresh, 1f))
        val values = (0..1000).map { WrappedCoverMotion.palette(old, mid, fresh, it / 1000f) }
        for (shift in listOf(0, 8, 16, 24)) {
            assertTrue(values.zipWithNext().all { (x, y) ->
                kotlin.math.abs(((x ushr shift) and 255) - ((y ushr shift) and 255)) <= 1
            })
        }
        assertTrue(WrappedCoverMotion.vintage(.49f) < .002f)
        assertTrue(WrappedCoverMotion.glossy(.51f) < .002f)
        assertTrue(WrappedCoverMotion.END - WrappedCoverMotion.BEGIN > .55f)
    }

    @Test fun coverFitsAllThemesAndStoryViewportSizes() {
        assertEquals(540f, WrappedCoverMotion.LEFT + WrappedCoverMotion.SIZE / 2f, 0f)
        assertTrue(WrappedCoverMotion.TOP > 580f)
        assertTrue(WrappedCoverMotion.TOP + WrappedCoverMotion.SIZE < 1395f - 164f)
        for (style in WrappedVisualStyle.entries) {
            assertTrue(WrappedStoryRenderer.MUSIC_AGE_PAGE in WrappedStoryRenderer.visiblePages(style, true))
            assertFalse(WrappedStoryRenderer.MUSIC_AGE_PAGE in WrappedStoryRenderer.visiblePages(style, false))
            for ((w, h) in listOf(1080f to 1920f, 1080f to 2400f, 720f to 1280f, 1920f to 1080f)) {
                val v = WrappedStoryViewport.fit(w, h, 0f, h * .08f)
                assertTrue(v.left + WrappedCoverMotion.LEFT * v.scale >= 0f)
                assertTrue(v.left + (WrappedCoverMotion.LEFT + WrappedCoverMotion.SIZE) * v.scale <= w)
                assertTrue(v.top + (WrappedCoverMotion.TOP + WrappedCoverMotion.SIZE) * v.scale < h)
            }
        }
    }
}
