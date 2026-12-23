package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AudioFeaturesTest {
    @Test fun testCanRunWithPlaybackButHeatStillPausesBothModes() {
        for (thermal in 0..2) {
            assertNull(AudioScanPolicy.pauseReason(false, true, thermal))
            assertNull(AudioScanPolicy.pauseReason(true, false, thermal))
            assertNotNull(AudioScanPolicy.pauseReason(true, true, thermal))
        }
        for (full in listOf(false, true)) assertNotNull(AudioScanPolicy.pauseReason(full, false, 3))
    }

    @Test fun silenceHasNoEnergy() {
        val feature = AudioFeatures().patch(FloatArray(AudioFeatures.SAMPLES))
        assertEquals(128 * 96, feature.size)
        assertTrue(feature.all { it == 0f })
    }

    @Test fun melMatchesReferenceFrame() {
        val signal = FloatArray(AudioFeatures.SAMPLES) {
            (0.35 * sin(it * .15) + 0.4 * cos(it * .61) + 0.1 * sin(it * .005 * it)).toFloat()
        }
        // Essentia TensorflowInputMusiCNN on the same mono float samples.
        val expected = floatArrayOf(.00113579f,.00323783f,.00814022f,.01951525f,.04778533f)
        assertArrayEquals(expected, AudioFeatures().patch(signal).copyOf(5), 1e-4f)
    }

    @Test fun compactSimilarityKeepsDirectionAndRejectsBadData() {
        val signal = FloatArray(AudioFeatures.DIM) { sin(it.toDouble()).toFloat() }
        val a = AudioFeatures.pack(signal)
        val b = AudioFeatures.pack(FloatArray(signal.size) { -signal[it] })
        assertEquals(-1.0, AudioFeatures.dot(a,b) / (AudioFeatures.norm(a) * AudioFeatures.norm(b)), 1e-6)
        assertTrue(runCatching { AudioFeatures.pack(FloatArray(AudioFeatures.DIM)) }.isFailure)
        signal[1] = Float.NaN
        assertTrue(runCatching { AudioFeatures.pack(signal) }.isFailure)
    }
}
