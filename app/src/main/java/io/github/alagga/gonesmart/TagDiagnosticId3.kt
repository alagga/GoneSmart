package io.github.alagga.gonesmart

import java.io.File
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Debug experiment only. Strict, plain ID3v2.3/v2.4; no guess at complex frames. */
internal object TagDiagnosticId3 {
    const val MARKER = "GoneSmart diagnostic"
    private const val MAX_FILE = 32 * 1024 * 1024
    private const val MAX_TAG = 16 * 1024 * 1024
    private val idPattern = Regex("[A-Z0-9]{4}")

    data class Frame(val id: String, val raw: ByteArray) {
        fun text(): String? {
            if (raw.size < 11 || raw[8] != 0.toByte() || raw[9] != 0.toByte()) return null
            val charset = when (raw[10].toInt()) {
                0 -> Charsets.ISO_8859_1
                1 -> Charsets.UTF_16
                2 -> Charsets.UTF_16BE
                3 -> Charsets.UTF_8
                else -> return null
            }
            return runCatching { charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(raw, 11, raw.size - 11)).toString().trimEnd('\u0000') }.getOrNull()
        }
    }
    data class Snapshot(val bytes: ByteArray, val version: Int, val frames: List<Frame>, val end: Int) {
        fun text(id: String): String? = frames.filter { it.id == id }.singleOrNull()?.text()
        fun count(id: String): Int = frames.count { it.id == id }
        fun unchangedTail(other: Snapshot): Boolean = digest(bytes, end) == digest(other.bytes, other.end)
        fun changedFrames(other: Snapshot): Set<String> = (frames.map { it.id } + other.frames.map { it.id }).toSet().filterTo(sortedSetOf()) { id ->
            frames.filter { it.id == id }.map { digest(it.raw) } != other.frames.filter { it.id == id }.map { digest(it.raw) }
        }
    }
    fun eligible(path: String?): File? = runCatching {
        if (path == null) return null
        val file = File(path)
        if (!file.isAbsolute || file.parentFile?.name != "Tests" || !file.name.endsWith(".mp3", true) ||
            file.canonicalFile != file.absoluteFile || !file.isFile || file.length() !in 10L..MAX_FILE.toLong()) null else file
    }.getOrNull()

    fun read(file: File): Snapshot {
        require(file.length() in 10L..MAX_FILE.toLong())
        return parse(file.readBytes())
    }
    fun parse(bytes: ByteArray): Snapshot {
        require(bytes.size in 10..MAX_FILE && bytes.copyOfRange(0, 3).contentEquals("ID3".toByteArray()))
        val v = bytes[3].toInt()
        require(v in 3..4 && bytes[4] == 0.toByte() && bytes[5] == 0.toByte()) { "Unsupported ID3 header" }
        val length = size(bytes, 6, true)
        require(length <= MAX_TAG && length <= bytes.size - 10)
        val end = 10 + length
        val frames = mutableListOf<Frame>()
        var pos = 10
        while (pos < end && bytes[pos] != 0.toByte()) {
            require(end - pos >= 10 && frames.size < 4096)
            val id = bytes.copyOfRange(pos, pos + 4).toString(Charsets.US_ASCII)
            require(idPattern.matches(id))
            val n = size(bytes, pos + 4, v == 4)
            require(n > 0 && n <= end - pos - 10)
            frames.add(Frame(id, bytes.copyOfRange(pos, pos + 10 + n)))
            pos += 10 + n
        }
        require((pos until end).all { bytes[it] == 0.toByte() })
        return Snapshot(bytes, v, frames, end)
    }
    /** TPE4-only candidate writer. Returned data is written solely to an isolated cache file. */
    fun setRemixer(source: Snapshot, values: List<String>): ByteArray {
        require(source.count("TPE4") <= 1)
        require(source.frames.filter { it.id == "TPE4" }.all { it.raw[8] == 0.toByte() && it.raw[9] == 0.toByte() && it.text() != null })
        require(values.size <= 16 && values.all { it.isNotBlank() && it.length <= 512 && '\u0000' !in it && (source.version == 4 || '/' !in it) })
        val frames = source.frames.map { it.raw }.toMutableList()
        val old = source.frames.indexOfFirst { it.id == "TPE4" }
        if (old >= 0) frames.removeAt(old)
        if (values.isNotEmpty()) {
            val value = values.joinToString(if (source.version == 3) "/" else "\u0000")
            val charset = if (source.version == 3) Charsets.UTF_16 else Charsets.UTF_8
            val data = byteArrayOf(if (source.version == 3) 1 else 3) + value.toByteArray(charset)
            val frame = "TPE4".toByteArray() + encodeSize(data.size, source.version == 4) + byteArrayOf(0, 0) + data
            frames.add(if (old >= 0) old else frames.size, frame)
        }
        val frameSize = frames.sumOf { it.size }
        val tagSize = maxOf(source.end - 10, frameSize)
        require(tagSize <= MAX_TAG && tagSize + 10L + source.bytes.size - source.end <= MAX_FILE)
        val result = ByteArray(tagSize + 10 + source.bytes.size - source.end)
        source.bytes.copyInto(result, 0, 0, 6)
        encodeSize(tagSize, true).copyInto(result, 6)
        var pos = 10
        for (frame in frames) { frame.copyInto(result, pos); pos += frame.size }
        source.bytes.copyInto(result, tagSize + 10, source.end)
        return result
    }
    private fun size(data: ByteArray, offset: Int, sync: Boolean): Int {
        var value = 0L
        for (i in 0..3) {
            val b = data[offset + i].toInt() and 255
            require(!sync || b < 128)
            value = (value shl (if (sync) 7 else 8)) or b.toLong()
        }
        require(value <= Int.MAX_VALUE)
        return value.toInt()
    }
    private fun encodeSize(n: Int, sync: Boolean): ByteArray {
        val bits = if (sync) 7 else 8
        val mask = if (sync) 127 else 255
        return ByteArray(4) { i -> ((n shr ((3 - i) * bits)) and mask).toByte() }
    }
    private fun digest(bytes: ByteArray, offset: Int = 0): String = MessageDigest.getInstance("SHA-256").apply {
        update(bytes, offset, bytes.size - offset)
    }.digest().joinToString("") { "%02x".format(it) }
}
