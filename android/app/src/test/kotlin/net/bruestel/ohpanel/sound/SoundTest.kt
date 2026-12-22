package net.bruestel.ohpanel.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTest {
    private fun ok(s: String) = (Sound.melodyNotes(s) as Sound.Parsed.Ok).notes
    private fun err(s: String) = (Sound.melodyNotes(s) as Sound.Parsed.Error).why

    @Test fun a4IsA440WithItsBreak() {
        // b=63: a whole note 3809 ms, a quarter 952; its break 20 ms
        assertEquals(listOf(Sound.Note(440, 932), Sound.Note(0, 20)), ok("::a4"))
    }

    @Test fun defaultsDottedSharpAndOctave() {
        val n = ok("x:d=8,o=5,b=120:c#.6,p")
        // an eighth at 120: 250 ms, dotted 375; c#6 = 1109 Hz
        assertEquals(Sound.Note(1109, 355), n[0])
        assertEquals(Sound.Note(0, 20), n[1])
        assertEquals(Sound.Note(0, 250), n[2])
    }

    @Test fun errorsAsTheEsp32s() {
        assertEquals("more than two colons", err("a:b:c:d"))
        assertEquals("\"x1\" is no default (d=4, o=6, b=63)", err("n:x1:c"))
        assertEquals("\"o=9\": d is 1, 2, 4, 8, 16 or 32, o 3 to 8, b 20 to 900", err("n:o=9:c"))
        assertEquals("\"3c\" is no note (e.g. 8c#6.)", err("::3c"))
        assertEquals("no notes", err("n:d=4:"))
    }

    @Test fun tonesAndNames() {
        assertTrue(Sound.soundNotes("ding-dong") is Sound.Parsed.Ok)
        assertEquals("no such tone", (Sound.soundNotes("dingdong") as Sound.Parsed.Error).why)
        assertNull(Sound.melodyNameError("doorbell"))
        assertEquals("\"beep\" is a tone's name already", Sound.melodyNameError("beep"))
        assertEquals("a melody's name begins with a letter", Sound.melodyNameError("1a"))
    }

    @Test fun theExamplesPlay() {
        listOf(
            "korobeiniki:d=4,o=6,b=150:e,8b5,8c,d,8c,8b5,a5,8a5,8c,e,8d,8c,b5.,8c,d,e,c,a5,a5,p,8p,d,8f,a,8g,8f,e.,8c,e,8d,8c,b5,8b5,8c,d,e,c,a5,a5,p",
            "westminster:d=4,o=6,b=100:e,g#,f#,2b5,e,f#,g#,2e,g#,e,f#,2b5,b5,f#,g#,2e",
        ).forEach { assertTrue(it, Sound.melodyNotes(it) is Sound.Parsed.Ok) }
    }
}
