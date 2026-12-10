package io.leancast.phone

data class MediaAccess(val images: Boolean, val videos: Boolean, val limited: Boolean) {
    val granted: Boolean get() = images || videos

    companion object {
        const val STORAGE = "android.permission.READ_EXTERNAL_STORAGE"
        const val IMAGES = "android.permission.READ_MEDIA_IMAGES"
        const val VIDEOS = "android.permission.READ_MEDIA_VIDEO"
        const val SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"

        fun permissions(sdk: Int): Array<String> = when {
            sdk >= 34 -> arrayOf(IMAGES, VIDEOS, SELECTED)
            sdk >= 33 -> arrayOf(IMAGES, VIDEOS)
            else -> arrayOf(STORAGE)
        }

        fun resolve(sdk: Int, permissions: Set<String>): MediaAccess {
            if (sdk < 33) return MediaAccess(STORAGE in permissions, STORAGE in permissions, false)
            val selected = sdk >= 34 && SELECTED in permissions
            val images = IMAGES in permissions
            val videos = VIDEOS in permissions
            return MediaAccess(images || selected, videos || selected, selected && (!images || !videos))
        }
    }
}
