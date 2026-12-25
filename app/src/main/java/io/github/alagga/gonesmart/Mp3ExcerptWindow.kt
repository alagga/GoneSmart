package io.github.alagga.gonesmart

/** Require three consecutive, compatible Layer III frames before bypassing a container header. */
internal object Mp3ExcerptWindow {
    private val high = intArrayOf(0,32,40,48,56,64,80,96,112,128,160,192,224,256,320)
    private val low = intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160)
    private val rates = intArrayOf(44100,48000,32000)

    private fun length(bytes: ByteArray, offset: Int, signature: Int): Int {
        if (offset + 4 > bytes.size || bytes[offset].toInt() != -1) return 0
        val b = bytes[offset + 1].toInt() and 255
        val c = bytes[offset + 2].toInt() and 255
        val version = (b shr 3) and 3
        val rateIndex = (c shr 2) and 3
        val bitIndex = c shr 4
        if ((b and 0xe6) != 0xe2 || version == 1 || rateIndex == 3 || bitIndex !in 1..14 ||
            signature != version * 4 + rateIndex) return 0
        val rate = rates[rateIndex] shr (if (version == 3) 0 else if (version == 2) 1 else 2)
        val factor = if (version == 3) 144000 * high[bitIndex] else 72000 * low[bitIndex]
        return factor / rate + ((c shr 1) and 1)
    }

    fun firstFrame(bytes: ByteArray): Int? {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i].toInt() != -1) continue
            val sig = ((bytes[i + 1].toInt() shr 3) and 3) * 4 + ((bytes[i + 2].toInt() shr 2) and 3)
            val a = length(bytes, i, sig)
            if (a == 0) continue
            val b = length(bytes, i + a, sig)
            if (b > 0 && length(bytes, i + a + b, sig) > 0) return i
        }
        return null
    }
}
