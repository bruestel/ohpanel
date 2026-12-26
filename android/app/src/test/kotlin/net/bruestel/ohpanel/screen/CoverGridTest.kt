package net.bruestel.ohpanel.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverGridTest {
    private fun check(w: Float, h: Float, cols: Int, rows: Int) {
        val g = CoverGrid.of(w, h, 10f, 20f)
        assertEquals(cols to rows, g.cols to g.rows)
        assertTrue(g.left >= -0.01f && g.left + g.cols * g.side + (g.cols - 1) * g.across <= w + 0.01f)
        assertTrue(g.rows * (g.side + 20f) + (g.rows - 1) * 10f <= h + 0.01f)
    }

    @Test fun square() = check(426f, 340f, 3, 2)
    @Test fun upright() = check(296f, 459f, 2, 3)
    @Test fun oneRow() {
        val g = CoverGrid.row(426f, 180f, 10f, 42f)
        assertEquals(3 to 1, g.cols to g.rows)
        assertTrue(g.side + 42f <= 180f && g.left >= -0.01f)
        assertTrue(CoverGrid.row(900f, 180f, 10f, 42f).let { it.side + 42f <= 180.01f && it.left >= -0.01f })
    }
    @Test fun wide() = check(521f, 210f, 5, 2)
}
