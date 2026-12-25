package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AudioFeaturesTest {
    @Test fun onlyConfirmedUnindexedLiveSeedsMayStartInference() {
        for (mask in 0..15) {
            assertEquals(mask == 5, AudioScanPolicy.priorityAllowed(mask and 1 != 0,
                mask and 2 != 0, mask and 4 != 0, mask and 8 != 0))
        }
    }

    @Test fun changedCatalogCanRefreshPromptly() {
        assertFalse(AudioScanPolicy.refreshDue(0, 10, 99_000_000))
        assertFalse(AudioScanPolicy.refreshDue(11, 10, 29_999))
        assertTrue(AudioScanPolicy.refreshDue(11, 10, 30_000))
        assertFalse(AudioScanPolicy.refreshDue(10, 10, 30_000))
        assertTrue(AudioScanPolicy.refreshDue(10, 10, 86_400_000))
    }

    @Test fun displayProgressNormalizesLegacySpacingAndPreservesLineBreaks() {
        val expected = "123 / 123 • 100%\n5 analyzed • 117 reused • 1 skipped"
        assertEquals(expected, AudioScanPolicy.displayProgress("123 / 123  •  100%\n5 analyzed   • 117 reused •  1 skipped"))
        assertEquals(expected, AudioScanPolicy.displayProgress(expected))
    }

    @Test fun mp3FallbackRequiresThreeCompatibleFramesAndAllowsVbr() {
        val bytes = ByteArray(2400)
        fun frame(start: Int, bitrate: Int) {
            bytes[start] = 0xff.toByte()
            bytes[start + 1] = 0xfb.toByte()
            bytes[start + 2] = bitrate.toByte()
        }
        assertNull(Mp3ExcerptWindow.firstFrame(byteArrayOf()))
        frame(13, 0x90)
        frame(13 + 417, 0xa2)
        assertNull(Mp3ExcerptWindow.firstFrame(bytes))
        frame(13 + 417 + 523, 0x90)
        assertEquals(13, Mp3ExcerptWindow.firstFrame(bytes))
        bytes[13 + 417 + 523 + 2] = 0x94.toByte()
        assertNull(Mp3ExcerptWindow.firstFrame(bytes))
    }

    @Test fun cleanupRequiresCompleteNonemptyCatalogAndMountedVolume() {
        val missing = "/storage/AB12-3456/Music/gone.mp3"
        val keep = "/storage/AB12-3456/Music/keep.mp3"
        val known = setOf(missing, keep, "/unknown/file", "/sdcard/Music/a.mp3")
        val mounted = setOf("ab12-3456")
        assertTrue(AudioScanPolicy.stale(known, emptySet(), mounted).isEmpty())
        assertTrue(AudioScanPolicy.stale(known, setOf(keep), emptySet()).isEmpty())
        assertEquals(listOf(missing), AudioScanPolicy.stale(known, setOf(keep), mounted))
    }

    @Test fun onlyCriticalHeatPausesScanning() {
        for (level in 0..3) assertNull(AudioScanPolicy.pauseReason(level))
        for (level in 4..6) assertNotNull(AudioScanPolicy.pauseReason(level))
    }

    @Test fun unchangedDecodedAudioReusesFingerprint() {
        val clips = listOf(floatArrayOf(.2f, .4f), floatArrayOf(.1f))
        val digest = AudioScanPolicy.fingerprint(clips)
        assertArrayEquals(digest, AudioScanPolicy.fingerprint(clips.map { it.clone() }))
        assertFalse(digest.contentEquals(AudioScanPolicy.fingerprint(clips.reversed())))
    }

    @Test fun folderHintsRespectVolumeAndDownloadRestrictions() {
        assertEquals("BCCF-3397:Download/Musik", AudioTreePath.suggest("/storage/BCCF-3397/Download/Musik/A/b.mp3"))
        assertEquals("primary:Music", AudioTreePath.suggest("/storage/emulated/0/Music/A/b.mp3"))
        assertNull(AudioTreePath.suggest("/sdcard/Download/song.mp3"))
        assertNull(AudioTreePath.suggest("/storage/BCCF-3397/../x.mp3"))
    }

    @Test fun reducedSpeedIsBoundedAndRecoversAfterCooling() {
        assertEquals(2, AudioScanPolicy.threadCount(2))
        assertEquals(1, AudioScanPolicy.threadCount(3))
        assertEquals(100L, AudioScanPolicy.restMs(3, 10))
        assertEquals(430L, AudioScanPolicy.restMs(3, 430))
        assertEquals(2000L, AudioScanPolicy.restMs(3, 8000))
        assertEquals(0L, AudioScanPolicy.restMs(2, 430))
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
