package io.github.alagga.gonesmart

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Lossless inverse of a selected-frame merge. Artwork and music stay in the
 * hash-bound file. No duplicate copy of the audio is needed in history. */
internal object TagUndoPatch {
    val frames = TagApplyPolicy.fields.zip(listOf("TIT2","TPE1","TALB","TPE2","TCOM","TCON","TDRC","TPE4")).toMap()
    private const val LIMIT = 60000

    fun capture(old: TagDiagnosticId3.Snapshot, ids: Set<String>): ByteArray {
        require(old.version == 4 && ids.isNotEmpty() && frames.values.containsAll(ids))
        val kept = old.frames.withIndex().filter { it.value.id in ids }
        require(kept.size == kept.distinctBy { it.value.id }.size && kept.sumOf { it.value.raw.size } <= LIMIT)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { sink ->
            sink.writeInt(1)
            sink.writeInt(old.end)
            val n = old.bytes.size
            val legacy = n >= old.end + 128 && old.bytes.copyOfRange(n-128,n-125).contentEquals("TAG".toByteArray())
            sink.writeBoolean(legacy)
            if (legacy) sink.write(old.bytes,n-128,128)
            sink.writeInt(kept.size)
            kept.forEach { (position, frame) ->
                sink.writeInt(position)
                sink.writeInt(frame.raw.size)
                sink.write(frame.raw)
            }
        }
        return out.toByteArray()
    }

    fun restore(now: TagDiagnosticId3.Snapshot, ids: Set<String>, patch: ByteArray, hash: String): ByteArray {
        require(now.version == 4 && ids.isNotEmpty() && frames.values.containsAll(ids))
        val parts = now.frames.filterNot { it.id in ids }.map { it.raw }.toMutableList()
        return DataInputStream(patch.inputStream()).use { input ->
            require(input.readInt() == 1)
            val end = input.readInt()
            require(end in 10..(16*1024*1024+10))
            val legacy = if (input.readBoolean()) ByteArray(128).also { input.readFully(it) } else byteArrayOf()
            val count = input.readInt()
            require(count in 0..ids.size)
            repeat(count) {
                val pos = input.readInt()
                val size = input.readInt()
                require(pos in 0..parts.size && size in 11..LIMIT)
                parts.add(pos, ByteArray(size).also { input.readFully(it) })
            }
            require(input.available() == 0 && parts.sumOf { it.size } <= end-10)
            val length = end + now.bytes.size - now.end
            require(length in (end+legacy.size)..(32*1024*1024))
            val bytes = ByteArray(length)
            now.bytes.copyInto(bytes,0,0,6)
            for (i in 0..3) bytes[9-i] = (((end-10) ushr (7*i)) and 127).toByte()
            var pos=10
            for (part in parts) { part.copyInto(bytes,pos); pos+=part.size }
            now.bytes.copyInto(bytes,end,now.end)
            legacy.copyInto(bytes,length-legacy.size)
            check(TagTestTransaction.hash(bytes)==hash) { "Original bytes cannot be reconstructed" }
            bytes
        }
    }
}
