package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class WrappedMusicAgeIllustrationTest {
    @Test fun historicalEraBoundariesSelectOneMeaningfulMedium() {
        val model = WrappedMusicAgeIllustration
        val expected = listOf(1901 to WrappedMusicAgeIllustration.Medium.VINYL,
            1977 to WrappedMusicAgeIllustration.Medium.VINYL, 1978 to WrappedMusicAgeIllustration.Medium.CASSETTE,
            1987 to WrappedMusicAgeIllustration.Medium.CASSETTE, 1988 to WrappedMusicAgeIllustration.Medium.CD,
            1997 to WrappedMusicAgeIllustration.Medium.CD, 1998 to WrappedMusicAgeIllustration.Medium.MP3,
            2012 to WrappedMusicAgeIllustration.Medium.MP3, 2013 to WrappedMusicAgeIllustration.Medium.WAVEFORM,
            2022 to WrappedMusicAgeIllustration.Medium.WAVEFORM)
        for ((start, medium) in expected) assertEquals(medium, model.medium(start))
    }

    @Test fun revealOnlyChangesOpacityAndExportIsFullyVisible() {
        val m = WrappedMusicAgeIllustration
        val values = (0..100).map { m.opacity(it / 100f) }
        assertEquals(0f, values.first(), 0f)
        assertEquals(1f, values.last(), 0f)
        assertTrue(values.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(values.all { it in 0f..1f })
        assertEquals(.5f, m.opacity(.34f), .0001f)
    }

    @Test fun sideIllustrationDoesNotOverlapAgeColumnOrDetailsInAnyTheme() {
        val m = WrappedMusicAgeIllustration
        val left = m.ICON_CENTER_X - m.ICON_SIZE / 2f
        val right = m.ICON_CENTER_X + m.ICON_SIZE / 2f
        val top = m.ICON_CENTER_Y - m.ICON_SIZE / 2f
        val bottom = m.ICON_CENTER_Y + m.ICON_SIZE / 2f
        assertTrue(left > m.TEXT_LEFT + m.AGE_TEXT_WIDTH + 60f)
        assertTrue(right <= 1000f)
        assertTrue(top > 690f + 45f)
        assertTrue(bottom < 1160f - 45f)
        for (style in WrappedVisualStyle.entries) {
            assertTrue(WrappedStoryRenderer.MUSIC_AGE_PAGE in WrappedStoryRenderer.visiblePages(style, true))
            assertFalse(WrappedStoryRenderer.MUSIC_AGE_PAGE in WrappedStoryRenderer.visiblePages(style, false))
            for ((w, h) in listOf(1080f to 1920f, 1080f to 2400f, 720f to 1280f, 1920f to 1080f)) {
                val v = WrappedStoryViewport.fit(w, h, 0f, h * .08f)
                assertTrue(v.left + left * v.scale >= 0f)
                assertTrue(v.left + right * v.scale <= w)
                assertTrue(v.top + bottom * v.scale < h)
            }
        }
    }
}
