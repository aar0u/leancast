package io.leancast.domain.cast

data class ImageOrientation(val rotationDegrees: Int, val flipHorizontally: Boolean) {
    companion object {
        fun fromExif(value: Int): ImageOrientation = when (value) {
            2 -> ImageOrientation(0, true)
            3 -> ImageOrientation(180, false)
            4 -> ImageOrientation(180, true)
            5 -> ImageOrientation(90, true)
            6 -> ImageOrientation(90, false)
            7 -> ImageOrientation(270, true)
            8 -> ImageOrientation(270, false)
            else -> ImageOrientation(0, false)
        }
    }
}
