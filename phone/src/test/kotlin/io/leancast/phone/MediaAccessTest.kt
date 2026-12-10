package io.leancast.phone

import org.junit.Assert.*
import org.junit.Test

class MediaAccessTest {
    @Test fun `independent granular grants do not expose ungranted media types`() {
        assertEquals(MediaAccess(true, false, false), MediaAccess.resolve(33, setOf(MediaAccess.IMAGES)))
        assertEquals(MediaAccess(false, true, false), MediaAccess.resolve(34, setOf(MediaAccess.VIDEOS)))
        assertFalse(MediaAccess.resolve(33, setOf(MediaAccess.STORAGE)).granted)
    }

    @Test fun `Android 14 selected media access includes both types without claiming full access`() {
        assertArrayEquals(arrayOf(MediaAccess.IMAGES, MediaAccess.VIDEOS, MediaAccess.SELECTED),
            MediaAccess.permissions(34))
        assertEquals(MediaAccess(true, true, true), MediaAccess.resolve(34, setOf(MediaAccess.SELECTED)))
        assertEquals(MediaAccess(true, true, true),
            MediaAccess.resolve(34, setOf(MediaAccess.IMAGES, MediaAccess.SELECTED)))
        assertEquals(MediaAccess(true, true, false),
            MediaAccess.resolve(34, setOf(MediaAccess.IMAGES, MediaAccess.VIDEOS, MediaAccess.SELECTED)))
    }

    @Test fun `denied access stays denied without a picker fallback`() {
        for (sdk in listOf(26, 32, 33, 34, 35)) {
            val denied = MediaAccess.resolve(sdk, emptySet())
            assertFalse(denied.granted)
            assertFalse(denied.limited)
        }
        assertFalse(MediaAccess.resolve(33, setOf(MediaAccess.SELECTED)).granted)
    }
}
