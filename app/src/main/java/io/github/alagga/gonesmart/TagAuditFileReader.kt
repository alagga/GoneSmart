package io.github.alagga.gonesmart

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract

/** Explicit SAF grant, read only; does not mutate the GMMP index or the media files. */
internal object TagAuditFileReader {
    data class Result(val tracks: List<TagAuditTrack>, val unreadable: Int, val limited: Boolean)
    private val extensions = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "aiff", "aif", "ape", "alac")

    fun scan(context: Context, tree: Uri, progress: (Int) -> Unit): Result {
        val pending = ArrayDeque<String>()
        val seen = HashSet<String>()
        val tracks = ArrayList<TagAuditTrack>()
        var unreadable = 0
        var documents = 0
        var limited = false
        val resolver = context.contentResolver
        pending.add(DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        while (pending.isNotEmpty() && !limited && !Thread.currentThread().isInterrupted) {
            val parent = pending.removeFirst()
            if (!seen.add(parent)) continue
            try {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                val cursor = resolver.query(children, columns, null, null, null)
                if (cursor == null) { unreadable++; continue }
                cursor.use {
                    while (it.moveToNext() && !Thread.currentThread().isInterrupted) {
                        if (++documents > 200_000 || tracks.size >= 100_000) {
                            limited = true
                            break
                        }
                        val id = it.getString(0)
                        val name = it.getString(1).orEmpty()
                        val mime = it.getString(2).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pending.addLast(id)
                        } else if (mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in extensions) {
                            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                            val item = runCatching { read(context, uri, name) }.getOrNull()
                            if (item == null) unreadable++ else tracks.add(item)
                            if ((tracks.size + unreadable) % 50 == 0) progress(tracks.size)
                        }
                    }
                }
            } catch (_: Exception) {
                unreadable++
            }
        }
        return Result(tracks.distinctBy { it.key }, unreadable, limited)
    }

    private fun read(context: Context, uri: Uri, name: String): TagAuditTrack {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            fun field(key: Int) = reader.extractMetadata(key).orEmpty()
            return TagAuditTrack(uri.toString(), name,
                field(MediaMetadataRetriever.METADATA_KEY_TITLE),
                field(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                field(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                field(MediaMetadataRetriever.METADATA_KEY_GENRE),
                field(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                field(MediaMetadataRetriever.METADATA_KEY_COMPOSER))
        } finally {
            reader.release()
        }
    }
}
