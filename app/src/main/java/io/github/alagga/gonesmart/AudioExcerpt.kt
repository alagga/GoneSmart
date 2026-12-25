package io.github.alagga.gonesmart

import android.media.*
import java.io.FileDescriptor
import java.nio.ByteOrder
import kotlin.math.*

/** Decode only short excerpts. Never opens an audio sink or changes GMMP. */
internal object AudioExcerpt {
    fun read(descriptor: FileDescriptor, mp3: Boolean): List<FloatArray> {
        val standard = try { extract(descriptor) } catch (e: Exception) {
            if (!mp3) throw e
            emptyList()
        }
        if (!mp3 || standard.isNotEmpty()) return standard

        // Some VBR files have broken seek tables, large tags or long silent sections.
        // Start fresh at verified frame boundaries, without seeking or flushing the codec.
        val size = android.system.Os.fstat(descriptor).st_size
        val probe = ByteArray(32768)
        val clips = mutableListOf<FloatArray>()
        val deadline = System.nanoTime() + 16_000_000_000L
        var framesFound = false
        for (percent in intArrayOf(10, 86, 35, 5, 65)) {
            if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted) break
            val offset = size / 100 * percent
            if (size - offset < probe.size) continue
            val n = android.system.Os.pread(descriptor, probe, 0, probe.size, offset)
            if (n <= 0) continue
            val start = offset + (Mp3ExcerptWindow.firstFrame(if (n == probe.size) probe else probe.copyOf(n)) ?: continue)
            framesFound = true
            try {
                clips.addAll(extract(descriptor, start, minOf(size - start, 512L * 1024)))
            } catch (_: Exception) { continue }
            if (clips.size >= 2) break
        }
        if (clips.isEmpty()) throw IllegalArgumentException(if (framesFound)
            "No playable MP3 excerpt found" else "No valid MP3 frames found in samples")
        return clips
    }

    private fun extract(descriptor: FileDescriptor, offset: Long = -1, length: Long = 0): List<FloatArray> {
        val extractor = MediaExtractor()
        try {
            if (offset < 0) extractor.setDataSource(descriptor)
            else extractor.setDataSource(descriptor, offset, length)
            val index = (0 until extractor.trackCount).first { extractor.getTrackFormat(it)
                .getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val format = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            val duration = if (offset < 0) format.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            if (duration < 2_500_000L) return emptyList()
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                if (offset >= 0) {
                    val clip = decode(extractor, codec, format)
                    return listOfNotNull(clip?.takeIf { pcm -> pcm.any { abs(it) > 0.002f } })
                }
                val positions = if (duration < 12_000_000) listOf(50) else listOf(25, 50, 75)
                return positions.mapNotNull { percent ->
                    extractor.seekTo(duration * percent / 100 - 1_050_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    codec.flush()
                    decode(extractor, codec, format)?.takeIf { pcm -> pcm.any { abs(it) > 0.002f } }
                }
            } finally { codec.release() }
        } finally { extractor.release() }
    }

    private fun decode(source: MediaExtractor, codec: MediaCodec, format: MediaFormat): FloatArray? {
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var pcm = FloatArray(0)
        var size = 0
        var eos = false
        val info = MediaCodec.BufferInfo()
        val limit = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < limit) {
            if (!eos) {
                val slot = codec.dequeueInputBuffer(2000)
                if (slot >= 0) {
                    val buffer = requireNotNull(codec.getInputBuffer(slot))
                    val bytes = source.readSampleData(buffer, 0)
                    eos = bytes < 0
                    codec.queueInputBuffer(slot, 0, bytes.coerceAtLeast(0), if (eos) 0L else source.sampleTime,
                        if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!eos) source.advance()
                }
            }
            val slot = codec.dequeueOutputBuffer(info, 2000)
            if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val output = codec.outputFormat
                rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                size = 0
                pcm = FloatArray(0)
            }
            if (slot < 0) continue
            try {
                require(rate in 8000..384000 && channels in 1..16)
                if (pcm.isEmpty()) pcm = FloatArray(ceil(AudioFeatures.SAMPLES * rate / 16000.0).toInt() + 32)
                val floats = encoding == AudioFormat.ENCODING_PCM_FLOAT
                require(floats || encoding == AudioFormat.ENCODING_PCM_16BIT)
                val buf = requireNotNull(codec.getOutputBuffer(slot)).order(ByteOrder.nativeOrder())
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val frameBytes = channels * (if (floats) 4 else 2)
                while (buf.remaining() >= frameBytes && size < pcm.size) {
                    var sum = 0f
                    repeat(channels) { sum += if (floats) buf.float else buf.short / 32768f }
                    pcm[size++] = sum / channels
                }
                if (size == pcm.size) return resample(pcm, rate)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } finally { codec.releaseOutputBuffer(slot, false) }
        }
        return null
    }

    // Windowed sinc with 128 fractional phases and a low-pass before decimation.
    private fun resample(pcm: FloatArray, rate: Int): FloatArray {
        val cutoff = min(1.0, 16000.0 / rate)
        val table = Array(128) { phase ->
            val kernel = DoubleArray(32) {
                val t = (it - 15 - phase / 128.0) * PI
                (if (t == 0.0) cutoff else sin(cutoff * t) / t) * (0.5 + 0.5 * cos(t / 16))
            }
            val gain = kernel.sum()
            FloatArray(32) { (kernel[it] / gain).toFloat() }
        }
        return FloatArray(AudioFeatures.SAMPLES) { i ->
            val pos = i * (rate / 16000.0)
            val start = pos.toInt()
            val weights = table[((pos - start) * 128).toInt()]
            var v = 0f
            for (j in weights.indices) v += weights[j] * pcm[start + j]
            v
        }
    }
}
