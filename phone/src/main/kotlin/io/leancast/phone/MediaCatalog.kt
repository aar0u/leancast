package io.leancast.phone

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore

data class MediaCursor(val added: Long, val id: Long)
data class MediaPage(val items: List<LocalMedia>, val next: MediaCursor?)
data class MediaAlbum(
    val id: String?,
    val name: String,
    val cover: LocalMedia?,
    val path: String = "",
    var count: Int = 0,
)
private val VISUAL_MIME = Regex("(image|video)/[a-zA-Z0-9.+-]+")

internal fun isVisualMedia(mime: String, size: Long) = size > 0 && VISUAL_MIME.matches(mime)

internal fun mediaSelection(
    access: MediaAccess,
    after: MediaCursor?,
    albumId: String? = null,
): Pair<String, Array<String>> {
    require(access.granted)
    val types = buildList {
        if (access.images) add(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
        if (access.videos) add(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
    }
    val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${types.joinToString(",")}) AND " +
        "${MediaStore.MediaColumns.SIZE} > 0" +
        (if (albumId != null) " AND ${MediaStore.Images.ImageColumns.BUCKET_ID} = ?" else "") +
        (if (after != null) " AND (${MediaStore.MediaColumns.DATE_ADDED} < ? OR " +
            "(${MediaStore.MediaColumns.DATE_ADDED} = ? AND ${MediaStore.MediaColumns._ID} < ?))" else "")
    val args = buildList {
        if (albumId != null) add(albumId)
        if (after != null) addAll(listOf(after.added.toString(), after.added.toString(), after.id.toString()))
    }
    return selection to args.toTypedArray()
}

class MediaCatalog(private val resolver: ContentResolver) {
    fun page(
        access: MediaAccess,
        after: MediaCursor?,
        cancellation: CancellationSignal,
        albumId: String? = null,
    ): MediaPage {
        val (selection, selectionArgs) = mediaSelection(access, after, albumId)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, PAGE_SIZE + 1)
        }
        val items = mutableListOf<LocalMedia>()
        var next: MediaCursor? = null
        val cursor = resolver.query(MediaStore.Files.getContentUri("external"), COLUMNS, args, cancellation)
            ?: error("无法读取系统媒体库，请重试")
        cursor.use {
            var read = 0
            while (it.moveToNext()) {
                cancellation.throwIfCanceled()
                if (read == PAGE_SIZE) break
                read++
                val id = it.getLong(0)
                next = MediaCursor(it.getLong(4), id)
                val mime = it.getString(2).orEmpty()
                if (!isVisualMedia(mime, it.getLong(3))) continue
                items.add(media(it))
            }
            if (it.isAfterLast) next = null
        }
        return MediaPage(items, next)
    }

    fun albums(access: MediaAccess, cancellation: CancellationSignal): List<MediaAlbum> {
        val (selection, args) = mediaSelection(access, null)
        val projection = COLUMNS + arrayOf(MediaStore.Images.ImageColumns.BUCKET_ID,
            MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME,
            if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA)
        val albums = linkedMapOf<String, MediaAlbum>()
        var total = 0
        var cover: LocalMedia? = null
        val cursor = resolver.query(MediaStore.Files.getContentUri("external"), projection, selection, args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC", cancellation)
            ?: error("无法读取相册，请重试")
        cursor.use {
            while (it.moveToNext()) {
                cancellation.throwIfCanceled()
                if (!isVisualMedia(it.getString(2).orEmpty(), it.getLong(3))) continue
                total++
                if (cover == null) cover = media(it)
                val id = it.getString(6) ?: continue
                albums.getOrPut(id) {
                    val rawPath = it.getString(8).orEmpty()
                    val path = if (Build.VERSION.SDK_INT >= 29) rawPath.trimEnd('/')
                        else java.io.File(rawPath).parent.orEmpty()
                    MediaAlbum(id, it.getString(7)?.takeIf(String::isNotBlank) ?: "未命名相册", media(it), path)
                }.count++
            }
        }
        return listOf(MediaAlbum(null, "全部媒体", cover, count = total)) +
            albums.values.sortedWith(compareByDescending<MediaAlbum> { it.count }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id })
    }

    private fun media(cursor: Cursor): LocalMedia {
        val collection = if (cursor.getInt(5) == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE)
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        return LocalMedia(ContentUris.withAppendedId(collection, cursor.getLong(0)),
            cursor.getString(1) ?: "未命名媒体", cursor.getString(2), cursor.getLong(3))
    }

    companion object {
        const val PAGE_SIZE = 96
        private val COLUMNS = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.Files.FileColumns.MEDIA_TYPE)
    }
}
