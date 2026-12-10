package io.leancast.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class MediaGridAdapter(private val context: Context) : BaseAdapter(), AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val tasks = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, ArrayBlockingQueue(64))
    private val holders = mutableSetOf<Cell>()
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private var items = emptyList<LocalMedia>()
    private var albums: List<MediaAlbum>? = null
    private var selected: String? = null
    @Volatile private var closed = false

    fun submit(value: List<LocalMedia>) {
        albums = null
        items = value
        notifyDataSetChanged()
    }

    fun submitAlbums(value: List<MediaAlbum>) {
        albums = value
        notifyDataSetChanged()
    }

    fun select(uri: String?) {
        if (uri == selected) return
        selected = uri
        holders.forEach { it.highlight(!it.albumMode && it.key == uri && uri != null) }
    }

    override fun getCount() = albums?.size ?: items.size
    override fun getItem(position: Int): Any = albums?.get(position) ?: items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val cell = convertView as? Cell ?: Cell().also { holders.add(it) }
        val album = albums?.get(position)
        val item = if (album == null) items[position] else album.cover
        cell.bindAlbum(album)
        if (item == null) {
            cell.key = null
            cell.signal.cancel()
            cell.future?.cancel(true)
            cell.image.setImageResource(android.R.drawable.ic_menu_gallery)
            cell.image.scaleType = ImageView.ScaleType.CENTER_INSIDE
            cell.video.visibility = View.GONE
            cell.highlight(false)
            return cell
        }
        val key = item.uri.toString()
        cell.image.scaleType = ImageView.ScaleType.CENTER_CROP
        cell.contentDescription = if (album != null) "${album.name}，${album.count} 项，${album.path}"
            else "${if (item.mime.startsWith("video/")) "视频" else "照片"}：${item.title}"
        cell.video.visibility = if (album == null && item.mime.startsWith("video/")) View.VISIBLE else View.GONE
        cell.highlight(album == null && key == selected)
        if (cell.key == key) return cell
        cell.key = key
        cell.signal.cancel()
        cell.future?.cancel(true)
        tasks.purge()
        cell.signal = CancellationSignal()
        val signal = cell.signal
        cell.image.setImageDrawable(null)
        cache.get(key)?.let { cell.image.setImageBitmap(it); return cell }
        try {
            cell.future = tasks.submit {
                val bitmap = runCatching {
                    signal.throwIfCanceled()
                    thumbnail(item, signal).also { signal.throwIfCanceled() }
                }.getOrNull()
                main.post {
                    if (!closed && bitmap != null) cache.put(key, bitmap)
                    if (!closed && cell.key == key && !signal.isCanceled) {
                        cell.image.setImageBitmap(bitmap)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            cell.key = null
        }
        return cell
    }

    private fun thumbnail(item: LocalMedia, signal: CancellationSignal): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return resolver.loadThumbnail(item.uri, Size(256, 256), signal)
            } catch (_: java.io.IOException) {
                // Some document providers expose files without implementing thumbnail requests.
            }
            signal.throwIfCanceled()
        }
        if (item.mime.startsWith("image/")) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            signal.throwIfCanceled()
            var sample = 1
            while (options.outWidth / sample > 384 || options.outHeight / sample > 384) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            return resolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, item.uri)
            if (Build.VERSION.SDK_INT >= 27) {
                return retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
            }
            val original = retriever.getFrameAtTime(0) ?: return null
            val ratio = minOf(1f, 256f / maxOf(original.width, original.height))
            return if (ratio == 1f) original else Bitmap.createScaledBitmap(original,
                (original.width * ratio).toInt().coerceAtLeast(1),
                (original.height * ratio).toInt().coerceAtLeast(1), true).also { original.recycle() }
        } finally {
            retriever.release()
        }
    }

    override fun close() {
        closed = true
        holders.forEach { it.signal.cancel(); it.future?.cancel(true) }
        tasks.shutdownNow()
        cache.evictAll()
        holders.clear()
    }

    private inner class Cell : FrameLayout(context) {
        var key: String? = null
        var signal = CancellationSignal()
        var future: Future<*>? = null
        var albumMode = false
        private val captionHeight = (dp(56) * maxOf(1f, resources.configuration.fontScale)).toInt()
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(240, 242, 245))
        }
        val video = ImageView(context).apply {
            setImageResource(R.drawable.ic_video)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val outline = View(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), Color.rgb(36, 89, 224))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val albumName = TextView(context).apply {
            textSize = 16f
            setTextColor(Color.rgb(28, 35, 46))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        private val albumDetail = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.rgb(108, 117, 132))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        private val caption = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(Color.WHITE)
            addView(albumName)
            addView(albumDetail)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        init {
            addView(image, LayoutParams(-1, -1))
            addView(video, LayoutParams(dp(44), dp(44), Gravity.CENTER))
            addView(outline, LayoutParams(-1, -1))
            addView(caption, LayoutParams(-1, captionHeight, Gravity.BOTTOM))
        }
        fun bindAlbum(album: MediaAlbum?) {
            albumMode = album != null
            caption.visibility = if (albumMode) View.VISIBLE else View.GONE
            val margin = if (albumMode) captionHeight else 0
            (image.layoutParams as LayoutParams).let {
                if (it.bottomMargin != margin) {
                    it.bottomMargin = margin
                    image.layoutParams = it
                }
            }
            if (album != null) {
                albumName.text = album.name
                albumDetail.text = "${album.count} 项" + if (album.path.isEmpty()) "" else "  ${album.path}"
                contentDescription = "${album.name}，${album.count} 项，${album.path}"
            }
        }
        fun highlight(value: Boolean) { outline.visibility = if (value) View.VISIBLE else View.GONE }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(widthMeasureSpec) + if (albumMode) captionHeight else 0
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
