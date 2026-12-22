package net.bruestel.ohpanel.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Where a touch takes hold of the thermostat's ring (onRing): degrees clockwise from the right, its opening 45..135. */
class RingTest {
    private fun at(deg: Double, r: Float = 112f) = Math.toRadians(deg).let { onRing((r * cos(it)).toFloat(), (r * sin(it)).toFloat()) }

    @Test fun onIt() {
        for (d in listOf(135.0, 180.0, 270.0, 0.0, 45.0)) assertTrue("$d", at(d))
        assertTrue(at(50.0)); assertTrue(at(130.0))   // its ends' knobs, a little past them
    }

    @Test fun notInTheOpeningInsideOrBeyond() {
        for (d in listOf(60.0, 75.0, 90.0, 105.0, 120.0)) assertFalse("$d", at(d))
        assertFalse(at(270.0, 80f)); assertFalse(at(270.0, 135f))
    }

    /** Upright at 750 px: round plus (and minus), under the ring, nothing takes hold of it but the ring's own margin. */
    @Test fun roundTheKeysUnderIt() {
        val kr = 148f / 130f   // design px per ring px there
        for (x in 60..148 step 4) for (y in 120..185 step 5) {
            val rx = x / kr; val ry = y / kr
            if (kotlin.math.hypot(rx, ry) > 130f) { assertFalse(onRing(rx, ry)); assertFalse(onRing(-rx, ry)) }
        }
        // above plus and between the two, inside the ring's square
        assertFalse(onRing(116 / kr, 128 / kr)); assertFalse(onRing(40 / kr, 140 / kr)); assertFalse(onRing(-116 / kr, 128 / kr))
    }
}
