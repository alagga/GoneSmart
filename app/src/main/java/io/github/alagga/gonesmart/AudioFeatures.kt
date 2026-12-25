package io.github.alagga.gonesmart

import kotlin.math.*

/** Discogs-EffNet frontend. One 128-frame patch at 16 kHz. */
internal class AudioFeatures {
    companion object {
        const val SAMPLES = 512 + 127 * 256
        const val DIM = 1280
        fun pack(vector: FloatArray): ByteArray {
            require(vector.size == DIM && vector.all { it.isFinite() })
            val peak = vector.maxOf { abs(it) }
            require(peak > 0f)
            return ByteArray(DIM) { (vector[it] / peak * 127).roundToInt().toByte() }
        }
        fun norm(v: ByteArray) = sqrt(v.sumOf { it * it }.toDouble())
        fun dot(a: ByteArray, b: ByteArray): Int {
            var sum = 0
            for (i in a.indices) sum += a[i] * b[i]
            return sum
        }
    }

    private val window = DoubleArray(512) { 0.5 - 0.5 * cos(2 * PI * it / 511) }
    private val real = DoubleArray(512)
    private val imag = DoubleArray(512)
    private val c = DoubleArray(256) { cos(2 * PI * it / 512) }
    private val s = DoubleArray(256) { -sin(2 * PI * it / 512) }
    private val bands = Array(96) { band ->
        fun hz(i: Int): Double {
            val mel = (15 + ln(8.0) * 27 / ln(6.4)) * i / 97
            return if (mel < 15) mel * 200 / 3 else 1000 * exp((mel - 15) * ln(6.4) / 27)
        }
        val lo = hz(band)
        val mid = hz(band + 1)
        val hi = hz(band + 2)
        (0..256).mapNotNull { bin ->
            val f = bin * 31.25
            val w = min((f - lo) / (mid - lo), (hi - f) / (hi - mid))
            if (w > 0) bin to (w * 2 / (hi - lo)) else null
        }
    }

    fun patch(samples: FloatArray): FloatArray {
        require(samples.size >= SAMPLES)
        val out = FloatArray(128 * 96)
        for (frame in 0 until 128) {
            for (i in 0..511) real[Integer.reverse(i) ushr 23] = window[i] * samples[frame * 256 + i]
            imag.fill(0.0)
            var half = 1
            while (half < 512) {
                for (start in 0..511 step (2 * half)) for (j in 0 until half) {
                    val a = start + j
                    val b = a + half
                    val k = j * 256 / half
                    val re = real[b] * c[k] - imag[b] * s[k]
                    val im = real[b] * s[k] + imag[b] * c[k]
                    real[b] = real[a] - re
                    imag[b] = imag[a] - im
                    real[a] += re
                    imag[a] += im
                }
                half *= 2
            }
            bands.forEachIndexed { index, weights ->
                val power = weights.sumOf { (i, w) -> w * (real[i] * real[i] + imag[i] * imag[i]) }
                out[frame * 96 + index] = log10(1 + 10000 * power).toFloat()
            }
        }
        return out
    }
}
