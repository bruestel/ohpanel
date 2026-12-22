package net.bruestel.ohpanel.screen

import org.junit.Assert.assertEquals
import org.junit.Test

/** The screen's shape (Shape.of, the one place that decides) and the grids that follow it. */
class GeoTest {
    private fun screen(w: Int, h: Int) = Geo(w, h, 1f, 1f)

    @Test fun shapes() {
        assertEquals(Shape.SQUARE, screen(480, 480).shape)
        assertEquals(Shape.WIDE, screen(1334, 750).shape)
        assertEquals(Shape.UPRIGHT, screen(750, 1334).shape)
    }

    /** A page above home's buttons, and one at another scale, keep the screen's: 480 x 365 is still the square one. */
    @Test fun partsKeepTheShape() {
        assertEquals(Shape.SQUARE, screen(480, 480).part(h = 365).shape)
        assertEquals(Shape.WIDE, screen(1334, 750).part(w = 1278).part(h = 497).shape)
        assertEquals(Shape.UPRIGHT, screen(750, 1334).part(h = 800).uprightScale().shape)
        assertEquals(750 / 320f, screen(750, 1334).part(h = 800).uprightScale().s, 1e-4f)
    }

    /** Stations: four across on the wide screen however many, two upright, on the square one as they fit. */
    @Test fun stationsAcross() {
        val wide = screen(1334, 750).part(w = 1278)
        for (g in listOf(wide, wide.part(h = 497))) {
            for (n in listOf(5, 6, 8, 20)) assertEquals("$n", listOf(4, 2), tileGrid(g, n).let { listOf(it.cols, it.rows) })
            assertEquals(1, tileGrid(g, 4).rows)
        }
        assertEquals(2, tileGrid(screen(750, 1334).uprightScale(), 6).cols)
        assertEquals(3, tileGrid(screen(480, 480), 6).cols)
        assertEquals(3, tileGrid(screen(480, 480).part(h = 365), 6).cols)
        assertEquals(4, tileGrid(screen(480, 480).part(h = 365), 10).cols)
    }

    /** A text made smaller for its room fits it, its width rounded up to whole px as Compose tells it. */
    @Test fun fittedFitsRoundedUp() {
        for (w in 201..250) for (room in listOf(200f, 200.25f, 200.75f, 200.99f)) {
            val f = fitted(w.toFloat(), room)
            assertEquals("$w $room", true, kotlin.math.ceil(w * f) <= room)
        }
        assertEquals(1f, fitted(200f, 200f), 0f)
        assertEquals(0.8f, fitted(400f, 200f), 0f)
    }
}
