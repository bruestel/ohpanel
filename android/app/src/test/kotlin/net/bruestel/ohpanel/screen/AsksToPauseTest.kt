package net.bruestel.ohpanel.screen

import net.bruestel.ohpanel.spotify.Playing
import net.bruestel.ohpanel.spotify.Sonos
import net.bruestel.ohpanel.spotify.Speaker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class AsksToPauseTest {
    private val sonos = Sonos()
    private fun room(id: String) = Speaker.OfSonos(sonos, Sonos.Group(id, "10.0.0.5", listOf(Sonos.Room(id, id, "10.0.0.5"))))
    private fun plays(on: Boolean) = Playing(on, "Title", "Artist", "Album", "", 20, false)

    @Test fun onlyWhereTheOneLeftPlays() {
        assertTrue(asksToPause(room("R1"), plays(true), room("R2")))
        assertFalse(asksToPause(room("R1"), plays(false), room("R2")))
        assertFalse(asksToPause(room("R1"), null, room("R2")))
    }
    @Test fun notForTheSameOrTheFirst() {
        assertFalse(asksToPause(room("R1"), plays(true), room("R1")))
        assertFalse(asksToPause(null, null, room("R1")))
    }

    @Test fun `the title that plays - by its name and whose it is, from its list where that is known`() {
        val one = net.bruestel.ohpanel.spotify.SpotifyLibrary.Title(3, "spotify:track:1", "T", "X, Y", "")
        val now = Playing(true, "T", "X", "", "", 5, false)
        assertEquals(true, now.isOf(one, "spotify:album:a"))
        assertEquals(true, now.copy(list = "spotify:album:a").isOf(one, "spotify:album:a"))
        assertEquals(false, now.copy(list = "spotify:album:b").isOf(one, "spotify:album:a"))
        assertEquals(false, now.copy(title = "U").isOf(one, "spotify:album:a"))
        assertEquals(false, now.copy(artist = "Z").isOf(one))
        assertEquals(false, (null as Playing?).isOf(one, "spotify:album:a"))
    }
}
