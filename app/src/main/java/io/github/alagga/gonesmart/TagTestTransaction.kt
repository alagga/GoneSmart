package io.github.alagga.gonesmart

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** Durable, exact-file recovery for explicitly selected disposable test copies.
 * A third-party edit is never overwritten, including during recovery. */
internal object TagTestTransaction {
    private const val HEX = "0123456789abcdef"
    fun hash(bytes: ByteArray): String = buildString(64) {
        for (byte in MessageDigest.getInstance("SHA-256").digest(bytes)) {
            append(HEX[(byte.toInt() ushr 4) and 15])
            append(HEX[byte.toInt() and 15])
        }
    }

    fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }

    fun replace(file: File, expected: String, data: ByteArray, timestamp: Long? = null) {
        check(TagDiagnosticId3.eligible(file.path) == file) { "Test copy no longer eligible" }
        atomicReplace(file,expected,data,timestamp)
    }

    fun replaceLibrary(file: File, expected: String, data: ByteArray, timestamp: Long?) {
        check(TagDiagnosticId3.libraryFile(file.path) == file) { "Library file no longer eligible" }
        atomicReplace(file,expected,data,timestamp)
    }

    private fun atomicReplace(file: File, expected: String, data: ByteArray, timestamp: Long?) {
        check(hash(file.readBytes()) == expected) { "File changed since staging" }
        val temp = File.createTempFile(".gonesmart-tag-", ".tmp", file.parentFile)
        try {
            writeSynced(temp,data)
            if (timestamp != null) check(temp.setLastModified(timestamp)) { "Cannot restore timestamp" }
            check(hash(file.readBytes()) == expected) { "File changed before commit" }
            // No fallback to truncate/copy: the removable volume might not support this.
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            check(hash(file.readBytes()) == hash(data)) { "Post-commit verification failed" }
        } finally { temp.delete() }
    }

    data class Journal(val dir: File, val target: File, val id: Long, val originalHash: String,
                       val candidateHash: String, val timestamp: Long) {
        val backup get() = File(dir,"original.mp3")
        fun restore(): Boolean {
            val original = backup.readBytes()
            check(hash(original) == originalHash) { "Backup does not match" }
            val current = hash(target.readBytes())
            if (current == originalHash) return false
            check(current == candidateHash) { "Undo conflict: file edited outside GoneSmart" }
            replace(target,candidateHash,original,timestamp)
            check(target.lastModified() == timestamp) { "Timestamp not restored" }
            return true
        }
        fun applied():Boolean = File(dir,"applied").isFile && !File(dir,"restored").exists()
        fun markApplied() { check(!File(dir,"restored").exists()); writeSynced(File(dir,"applied"),byteArrayOf(1)) }
        fun complete() { writeSynced(File(dir,"restored"),byteArrayOf(1)) }
    }

    fun prepare(root: File, target: File, id: Long, before: ByteArray, after: ByteArray): Journal {
        check(TagDiagnosticId3.eligible(target.path) == target)
        check(root.isDirectory || root.mkdirs())
        val dir = File(root,UUID.randomUUID().toString())
        check(dir.mkdir())
        val journal = Journal(dir,target,id,hash(before),hash(after),target.lastModified())
        writeSynced(journal.backup,before)
        check(hash(journal.backup.readBytes()) == journal.originalHash)
        // The metadata is written last. No mutation may start until both records are durable.
        val metadata = listOf(target.path,id.toString(),journal.originalHash,journal.candidateHash,journal.timestamp.toString())
        check(metadata.all { '\n' !in it && '\r' !in it })
        writeSynced(File(dir,"manifest"),metadata.joinToString("\n").toByteArray(Charsets.UTF_8))
        return journal
    }

    fun pending(root: File): List<Journal> = root.listFiles().orEmpty().filter {
        it.isDirectory && File(it,"manifest").isFile && !File(it,"restored").exists()
    }.map { dir ->
        val v = File(dir,"manifest").readLines()
        check(v.size == 5 && v[2].matches(Regex("[a-f0-9]{64}")) && v[3].matches(Regex("[a-f0-9]{64}")))
        val target = TagDiagnosticId3.eligible(v[0]) ?: error("Backup target unavailable")
        Journal(dir,target,v[1].toLong(),v[2],v[3],v[4].toLong())
    }
}
