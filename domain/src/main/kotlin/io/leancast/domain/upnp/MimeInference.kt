package io.leancast.domain.upnp

/**
 * Media type inference for cast URLs. Deliberately fuzzy: CN senders hide
 * HLS manifests mid-path or in query strings (e.g. youku `/playlist/m3u8?vid=`),
 * so "m3u8" anywhere in the URL selects the HLS MIME type. Returns null for
 * progressive media so the player sniffs the container itself.
 */
object MimeInference {

    const val HLS: String = "application/vnd.apple.mpegurl"
    const val DASH: String = "application/dash+xml"

    fun isImage(uri: String, metadata: String?): Boolean {
        val path = uri.substringBefore('?').substringBefore('#')
        return listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp")
            .any { path.endsWith(it, ignoreCase = true) } ||
            metadata?.contains("object.item.imageItem", ignoreCase = true) == true ||
            metadata?.contains("http-get:*:image/", ignoreCase = true) == true
    }

    fun guessMimeType(uri: String?): String? {
        if (uri == null) return null
        return when {
            uri.contains("m3u8", ignoreCase = true) -> HLS
            uri.contains(".mpd", ignoreCase = true) -> DASH
            else -> null
        }
    }
}
