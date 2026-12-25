package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedStoryViewportTest {
    @Test fun exportIsUnchangedIdentityGeometry() {
        val v = WrappedStoryViewport.export()
        assertEquals(1080f, v.width, 0.01f)
        assertEquals(1920f, v.height, 0.01f)
        assertEquals(0f, v.left, 0.01f)
        assertEquals(0f, v.top, 0.01f)
        assertEquals(1f, v.scale, 0.0001f)
    }

    @Test fun tallAndShortScreensFillBackgroundAndKeepTextInSafeArea() {
        for ((w, h) in listOf(1080f to 2400f, 1080f to 1920f, 720f to 1280f, 360f to 800f)) {
            val top = h * .04f
            val bottom = h * .12f
            val v = WrappedStoryViewport.fit(w, h, top, bottom)
            assertEquals(w, v.width, 0.01f)
            assertEquals(h, v.height, 0.01f)
            assertTrue(v.left >= -0.01f)
            assertTrue(v.top >= top - 0.01f)
            assertTrue(v.left + 1080f * v.scale <= w + 0.01f)
            assertTrue(v.top + 1920f * v.scale <= h - bottom + 0.01f)
            assertTrue(v.isGenreHit(v.left + 400f * v.scale, v.top + 1700f * v.scale))
            assertFalse(v.isGenreHit(v.left + 400f * v.scale, v.top + 1400f * v.scale))
        }
    }
}
