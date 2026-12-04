package com.pureplay.player.data.filesystem

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.pureplay.player.domain.playlist.FileNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A Storage Access Framework document under a persisted tree grant. Children are queried
 * directly with DocumentsContract (much faster than DocumentFile for large libraries).
 */
class SafFileNode(
    private val resolver: ContentResolver,
    val treeUri: Uri,
    val documentId: String,
    override val name: String,
    override val isDirectory: Boolean,
    override val sizeBytes: Long?,
) : FileNode {

    override val uri: String
        get() = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId).toString()

    override suspend fun children(): List<FileNode> = withContext(Dispatchers.IO) {
        if (!isDirectory) return@withContext emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val out = ArrayList<FileNode>()
        resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                val size = if (c.isNull(3)) null else c.getLong(3)
                out += SafFileNode(resolver, treeUri, id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR, size)
            }
        }
        out
    }

    companion object {
        private val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        fun root(resolver: ContentResolver, treeUri: Uri): SafFileNode? = runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            resolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                val name = if (c.moveToFirst()) c.getString(0) else null
                SafFileNode(resolver, treeUri, docId, name ?: docId.substringAfterLast(':').ifBlank { docId }, true, null)
            }
        }.getOrNull()
    }
}
