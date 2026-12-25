package io.github.alagga.gonesmart

import android.content.Context
import android.util.AtomicFile
import java.io.*

internal data class AudioSong(val id: Long, val path: String, val title: String, val artist: String) {
    val label get() = listOf(artist, title.ifBlank { File(path).nameWithoutExtension })
        .filter { it.isNotBlank() }.joinToString(" • ")
}

internal object AudioCatalog {
    private fun file(app: Context) = AtomicFile(File(app.noBackupFilesDir, "audio-catalog-v2"))

    @Synchronized fun clear(app: Context) = file(app).delete()

    @Synchronized fun read(app: Context, scan: String? = null): List<AudioSong> = runCatching {
        DataInputStream(file(app).openRead().buffered()).use { input ->
            val owner = input.readUTF()
            check(scan == null || scan == owner)
            val size = input.readInt()
            require(size in 1..100000)
            List(size) { AudioSong(input.readLong(), input.readUTF(), input.readUTF(), input.readUTF()) }
        }
    }.getOrDefault(emptyList())

    @Synchronized fun save(app: Context, scan: String, songs: List<AudioSong>) {
        val target = file(app)
        val stream = target.startWrite()
        try {
            val out = DataOutputStream(stream.buffered())
            out.writeUTF(scan)
            out.writeInt(songs.size)
            for (song in songs) {
                out.writeLong(song.id)
                out.writeUTF(song.path)
                out.writeUTF(song.title.take(1024))
                out.writeUTF(song.artist.take(1024))
            }
            out.flush()
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
    }
}
