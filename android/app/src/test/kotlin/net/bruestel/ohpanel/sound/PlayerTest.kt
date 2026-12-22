package net.bruestel.ohpanel.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The touch's tone as it is made ready (Player.sound). */
class PlayerTest {
    @Test fun theClickAsSound() {
        for (rate in listOf(44100, 48000)) {
            val notes = Sound.toneNotes("click")!!
            val pcm = Player.sound(notes + Sound.Note(0, 20), rate, 10000.0)
            assertEquals(notes.sumOf { it.ms * rate / 1000 } + 20 * rate / 1000, pcm.size)
            assertEquals(0, pcm.first().toInt())
            assertTrue(pcm.takeLast(rate / 100).all { it.toInt() == 0 })
            // struck, then fading: each note softer than the one before
            val four = 4 * rate / 1000; val five = 5 * rate / 1000
            val tops = listOf(0 until four, four until four + five, four + five until 2 * four + five).map { r -> r.maxOf { kotlin.math.abs(pcm[it].toInt()) } }
            assertTrue("$tops", tops[0] in 5000..10000 && tops[0] > tops[1] && tops[1] > tops[2] && tops[2] > 0)
        }
    }
}
