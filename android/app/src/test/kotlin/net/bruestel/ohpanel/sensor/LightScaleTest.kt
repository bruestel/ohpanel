package net.bruestel.ohpanel.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.ln

class LightScaleTest {
    private val gen1 = LightScale.perCount("ls_stk3a5x")
    private val gen2 = LightScale.perCount("ls_stk3acx")

    @Test fun `the same light is the same lux on both panels, as measured`() {
        assertEquals(127.0, LightScale.lux(1576f, gen1), 2.0)
        assertEquals(127.0, LightScale.lux(8301f, gen2), 2.0)
    }

    @Test fun `a chip not measured counts as the first generation's`() {
        assertEquals(gen1, LightScale.perCount("ls_stk3x3x"), 0.0)
        assertEquals(gen1, LightScale.perCount(null), 0.0)
    }

    @Test fun `tenths in the dark, whole lux above`() {
        assertEquals(2.6, LightScale.lux(32f, gen1), 0.0)
        assertEquals(52.0, LightScale.lux(649f, gen1), 0.0)
        assertEquals(0.0, LightScale.lux(0f, gen2), 0.0)
    }

    @Test fun `the first generation's brightness stays as it was with the counts`() {
        for (count in listOf(10f, 100f, 640f, 2000f)) {
            val before = (ln(count.toDouble()) - ln(10.0)) / (ln(2000.0) - ln(10.0))
            assertEquals(before, LightScale.share(count * gen1), 0.0001)
        }
        assertEquals(0.0, LightScale.share(0.0), 0.0)
        assertEquals(1.0, LightScale.share(5000.0), 0.0)
    }

    @Test fun `only the first value can be the placeholder`() {
        assertTrue(LightScale.isPlaceholder(10240f, first = true))
        assertFalse(LightScale.isPlaceholder(10240f, first = false))
        assertFalse(LightScale.isPlaceholder(609f, first = true))
    }

    @Test fun `noise`() {
        assertTrue(LightScale.isNoise(1.0, 1.2))
        assertFalse(LightScale.isNoise(1.0, 1.3))
        assertTrue(LightScale.isNoise(100.0, 109.0))
        assertFalse(LightScale.isNoise(100.0, 111.0))
    }

    @Test fun `the chip is the light sensor in use`() {
        val root = kotlin.io.path.createTempDirectory("i2c").toFile()
        fun device(id: String, name: String, bound: Boolean) =
            File(root, id).apply { mkdirs(); File(this, "name").writeText("$name\n"); if (bound) File(this, "input").mkdir() }
        try {
            assertNull(LightScale.chip(root))
            device("2-0047", "ls_stk3x3x", false)
            device("1-002e", "chsc_cap_touch", true)
            device("2-0048-1", "ps_stk3acx", true)
            device("2-0048", "ls_stk3acx", true)
            assertEquals("ls_stk3acx", LightScale.chip(root))
        } finally { root.deleteRecursively() }
    }
}
