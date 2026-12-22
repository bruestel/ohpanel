package net.bruestel.ohpanel.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnBackgroundTest {
    @Test fun `the picture's middle fills the screen`() {
        assertEquals(listOf(420, 0, 1080, 1080), OwnBackground.cut(1920, 1080, 480, 480))     // sideways on the square one
        assertEquals(listOf(0, 420, 1080, 1080), OwnBackground.cut(1080, 1920, 480, 480))
        assertEquals(listOf(0, 0, 1334, 750), OwnBackground.cut(1334, 750, 1334, 750))
        assertEquals(listOf(1, 0, 1, 4000), OwnBackground.cut(3, 4000, 1, 4000))               // never nothing
    }

    @Test fun `an id the configuration can hold, the same for the same picture`() {
        val a = OwnBackground.idOf(byteArrayOf(1, 2, 3))
        assertTrue(a, Regex("^[a-z0-9]([a-z0-9-]{0,22}[a-z0-9])?$").matches(a))
        assertEquals(a, OwnBackground.idOf(byteArrayOf(1, 2, 3)))
    }
}
