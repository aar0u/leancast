package io.leancast.phone

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

internal fun isReadableDocument(mime: String, size: Long, flags: Int) =
    isVisualMedia(mime, size) && (flags and Document.FLAG_VIRTUAL_DOCUMENT) == 0

class DocumentCatalog(private val resolver: ContentResolver) {
    fun read(tree: Uri, cancellation: CancellationSignal): Pair<String, List<LocalMedia>> {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "请选择有效的文件夹" }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val name = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
            null, null, null, cancellation)?.use {
            check(it.moveToFirst() && it.getString(1) == Document.MIME_TYPE_DIR) { "所选位置不是文件夹" }
            it.getString(0)?.takeIf { value -> value.isNotBlank() } ?: "文件夹"
        } ?: error("无法读取文件夹，请重新选择")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        val items = mutableListOf<Pair<Long, LocalMedia>>()
        val cursor = resolver.query(children, projection, null, null, null, cancellation)
            ?: error("无法读取文件夹内容，请重试")
        cursor.use {
            while (it.moveToNext()) {
                cancellation.throwIfCanceled()
                val mime = it.getString(2).orEmpty()
                val size = if (it.isNull(3)) -1 else it.getLong(3)
                if (!isReadableDocument(mime, size, it.getInt(5))) continue
                val documentId = it.getString(0) ?: continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
                items.add(it.getLong(4) to LocalMedia(uri, it.getString(1) ?: "未命名媒体", mime, size))
            }
        }
        val sorted = items.sortedWith(compareByDescending<Pair<Long, LocalMedia>> { it.first }
            .thenBy { it.second.title }.thenBy { it.second.uri.toString() })
        return name to sorted.map { it.second }
    }
}
