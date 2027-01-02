package net.bruestel.ohpanel.voice.wake

import net.bruestel.ohpanel.voice.wake.TakeCheck.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingPlanTest {
    private val plan = Take.plan("Hey Genie", listOf("Hey Jenny", "Genial"))

    @Test fun `the word from each spot three ways, twice turned away, then what is not to wake it`() {
        val said = plan.filter { it.kind == Take.Kind.WORD }
        assertEquals(20, said.size)
        for (p in Take.Place.values()) for (s in listOf(Take.Side.FRONT, Take.Side.LEFT, Take.Side.RIGHT))
            assertEquals(setOf(Take.Style.NORMAL, if (p == Take.Place.NEAR) Take.Style.QUIET else Take.Style.LOUD, Take.Style.FAST), said.filter { it.place == p && it.side == s }.map { it.style }.toSet())
        assertEquals(2, said.count { it.side == Take.Side.AWAY })
        assertEquals(listOf("similar-hey-jenny", "similar-genial"), plan.drop(20).map { it.slug })
    }

    @Test fun `far away once only - one walk there and one back`() {
        assertEquals(2, plan.zipWithNext().count { (a, b) -> a.place != b.place })
        assertTrue(plan[1].sameSpot(plan[0])); assertTrue(!plan[3].sameSpot(plan[2])); assertTrue(!plan[0].sameSpot(null))
    }

    @Test fun `each again from what is stored of it`() {
        for (t in plan) assertEquals(t, Take.of(t.kind.name.lowercase(), t.text, t.place.metres, t.side.name.lowercase(), t.style.name.lowercase()))
        assertNull(Take.of("word", "Hey Genie", 2, "front", "normal"))
    }

    @Test fun `names for files`() {
        assertEquals("jorg-grosse", Take.slug("Jörg Große")); assertEquals("x", Take.slug("…")); assertEquals("a-b", Take.slug("../a/b"))
    }

    @Test fun `too loud, too short, lost in the noise, or good`() {
        fun tone(level: Int) = ShortArray(16000) { (level * kotlin.math.sin(it / 5.0)).toInt().toShort() }
        assertNull(TakeCheck.of(tone(3000), 900, 50.0))
        assertEquals(Problem.QUIET, TakeCheck.of(tone(100), 900, 80.0))
        assertEquals(Problem.SHORT, TakeCheck.of(tone(3000), 200, 50.0))
        assertEquals(Problem.LOUD, TakeCheck.of(ShortArray(16000) { if (it % 40 == 0) 32767 else 500 }, 900, 50.0))
        assertEquals(20f, TakeCheck.snr(1000.0, 100.0), 0.01f)
    }

    private fun find(levels: List<Int>, prob: (Int) -> Float = { 0f }) = SpeechFinder().apply { levels.forEachIndexed { i, l -> feed(prob(i), l.toDouble()) } }
    // from both panels' microphones, 50 ms each
    private val gen2 = listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 42, 461, 435, 169, 293, 458, 618, 826, 287, 79, 25, 10, 4, 1, 1, 1, 0, 0, 0, 0, 0, 0)
    private val gen1 = listOf(177, 115, 50, 18, 7, 6, 173, 845, 675, 352, 211, 511, 705, 562, 158, 108, 49, 22, 7, 4, 3, 2, 2, 2, 1, 1, 1, 1)

    @Test fun `a word the voice detection misses is found by its level, whole`() {
        assertEquals(9..18, find(gen2).bounds())
        assertEquals(6..16, find(gen1).bounds())
        // heard late by the detection: the beginning is there all the same
        assertEquals(6..16, find(gen1) { if (it in 11..14) 0.9f else 0.1f }.bounds())
        assertTrue(find(gen2).quiet >= 12)
        // "hey", a gap, "genie"
        assertEquals(7..15, find(listOf(0, 0, 0, 0, 0, 0, 1, 153, 84, 22, 125, 336, 733, 535, 130, 49, 14, 5, 2, 1, 1, 0, 0)).bounds())
    }

    @Test fun `neither the tone's end, a click nor a steady noise is a word`() {
        assertEquals(-1, find(listOf(400, 300, 200, 130) + List(40) { 3 }).first)
        assertEquals(-1, find(List(20) { 3 } + listOf(3000, 900) + List(20) { 3 }).first)
        assertEquals(-1, find(List(60) { 300 + it % 7 * 20 }).first)
    }

    @Test fun `spoken - where, then what and how`() {
        val t = TrainingTexts.now()
        assertEquals("Please move to the left side, three metres from the panel. Say the wake word loudly after the tone.",
            t.prompt(Take(Take.Kind.WORD, Take.Place.FAR, Take.Side.LEFT, Take.Style.LOUD, "Hey Genie"), true))
        // every language of the panel (shared/texts/texts.json), each with all the ways to say it and all the places
        assertEquals(26, TrainingTexts.languages.size)
        for (l in TrainingTexts.languages) {
            assertEquals(l, 5, TrainingTexts.of(l).ask.size)
            assertEquals(l, 7, TrainingTexts.of(l).places.size)
            for (x in plan) assertTrue(l, TrainingTexts.of(l).prompt(x, true).length > 20)
        }
        assertEquals("Say the wake word quietly after the tone.", t.prompt(Take(Take.Kind.WORD, Take.Place.NEAR, Take.Side.FRONT, Take.Style.QUIET, "Hey Genie"), false))
    }
}
