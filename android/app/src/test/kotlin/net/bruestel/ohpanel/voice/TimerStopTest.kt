package net.bruestel.ohpanel.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What said while a timer rings stops it, and what goes to the assistant. */
class TimerStopTest {
    @Test fun stops() {
        for (s in listOf("Stopp", "Stop.", "Okay, danke", "Aus", "Timer aus", "Mach den Timer aus", "Turn it off", "Wecker ausmachen", "thanks"))
            assertTrue(s, VoiceTimers.isStop(s))
    }

    @Test fun otherWishesPass() {
        for (s in listOf("", "Licht aus", "Mach das Licht aus", "Radio aus", "Lights off", "Noch 5 Minuten", "noch fünf Minuten", "Wie spät ist es?"))
            assertFalse(s, VoiceTimers.isStop(s))
    }
}
