package io.leancast.domain.cast

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageOrientationTest {
    @Test
    fun `maps every EXIF orientation including mirrored photos`() {
        val expected = listOf(
            ImageOrientation(0, false),
            ImageOrientation(0, true),
            ImageOrientation(180, false),
            ImageOrientation(180, true),
            ImageOrientation(90, true),
            ImageOrientation(90, false),
            ImageOrientation(270, true),
            ImageOrientation(270, false),
        )
        assertEquals(expected, (1..8).map { ImageOrientation.fromExif(it) })
        assertEquals(ImageOrientation(0, false), ImageOrientation.fromExif(0))
    }
}
