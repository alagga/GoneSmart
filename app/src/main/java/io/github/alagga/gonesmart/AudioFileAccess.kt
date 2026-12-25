package io.github.alagga.gonesmart

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/** Folder grants provide read access only. GMMP still supplies every candidate path. */
internal class AudioFileAccess(context: Context) {
    companion object {
        private const val AUTHORITY = "com.android.externalstorage.documents"
        private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION

        fun folders(context: Context): List<Pair<Uri, String>> =
            context.contentResolver.persistedUriPermissions.mapNotNull { grant ->
                val uri = grant.uri
                if (!grant.isReadPermission || uri.authority != AUTHORITY || !DocumentsContract.isTreeUri(uri)) null
                else uri to DocumentsContract.getTreeDocumentId(uri)
            }.sortedByDescending { it.second.length }

        fun grant(context: Context, uri: Uri): Boolean = runCatching {
            require(uri.authority == AUTHORITY && DocumentsContract.isTreeUri(uri))
            val id = DocumentsContract.getTreeDocumentId(uri)
            require(id.substringAfter(':', "").isNotBlank())
            context.contentResolver.takePersistableUriPermission(uri, READ)
            folders(context).any { it.first == uri }
        }.getOrDefault(false)

        fun revoke(context: Context, uri: Uri) =
            context.contentResolver.releasePersistableUriPermission(uri, READ)
    }

    private val resolver = context.contentResolver
    private val grants = folders(context)
    var folderReads = 0
        private set
    var directReads = 0
        private set

    private fun document(path: String): Uri? {
        for ((tree, root) in grants) {
            val id = AudioTreePath.documentId(root, path) ?: continue
            return DocumentsContract.buildDocumentUriUsingTree(tree, id)
        }
        return null
    }

    fun hasTreeAccess(path: String): Boolean {
        val uri = document(path) ?: return false
        return runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } == true }.getOrDefault(false)
    }

    fun stamp(path: String): String? {
        val file = File(path)
        val size = file.length()
        val modified = file.lastModified()
        if (size > 0 && modified > 0) return "$size/$modified"
        val uri = document(path) ?: return null
        val columns = arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        return runCatching {
            resolver.query(uri, columns, null, null, null)?.use {
                if (!it.moveToFirst() || it.getLong(0) <= 0 || it.getLong(1) <= 0) null
                else "${it.getLong(0)}/${it.getLong(1)}"
            }
        }.getOrNull()
    }

    fun open(path: String): ParcelFileDescriptor? {
        val uri = document(path)
        if (uri != null) {
            try {
                resolver.openFileDescriptor(uri, "r")?.let {
                    folderReads++
                    return it
                }
            } catch (_: IOException) {
                // A moved file or a revoked grant may still be accessible directly.
            } catch (_: SecurityException) { }
        }
        return try {
            ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).also { directReads++ }
        } catch (_: IOException) { null } catch (_: SecurityException) { null }
    }
}
