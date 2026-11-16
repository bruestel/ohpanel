package net.bruestel.ohpanel.voice.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The port against the C original: wake/sample.wav (speech -- "Okay Nabu" by Piper's thorsten voice, CC0 --, a clipped
 * tone with noise, near silence, a -32768) and wake/features.txt, what pymicro-features (TFLite Micro's audio frontend
 * with microWakeWord's configuration) made of it, fed 10 ms at a time. Every number has to be the same.
 */
class MicroFrontendTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream("wake/$name")!!.readBytes()

    private fun samples(): ShortArray {
        val b = ByteBuffer.wrap(resource("sample.wav")).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= b.limit()) {
            val id = String(b.array(), pos, 4)
            val len = b.getInt(pos + 4)
            if (id == "data") return ShortArray(len / 2) { b.getShort(pos + 8 + it * 2) }
            pos += 8 + len
        }
        error("no data")
    }

    @Test
    fun sameAsTheOriginal() {
        val expected = String(resource("features.txt")).trim().lines().map { l -> l.split(' ').map { it.toInt() } }
        val pcm = samples()
        val fe = MicroFrontend()
        val out = IntArray(MicroFrontend.CHANNELS)
        val got = ArrayList<List<Int>>()
        var i = 0
        while (i + MicroFrontend.STEP <= pcm.size) {
            if (fe.process(pcm, i, MicroFrontend.STEP, out)) got += out.toList()
            i += MicroFrontend.STEP
        }
        assertEquals(expected.size, got.size)
        var differing = 0
        expected.indices.forEach { if (expected[it] != got[it]) differing++ }
        for (k in expected.indices) assertEquals("feature $k", expected[k], got[k])
        assertEquals(0, differing)
        assertTrue(got.any { f -> f.any { it > 400 } })     // the speech is in it
    }

    @Test
    fun quantizedAsEsphome() {
        assertEquals(-128, MicroFrontend.quantize(0).toInt())
        assertEquals(127, MicroFrontend.quantize(670).toInt())
        assertEquals(0, MicroFrontend.quantize(333).toInt())
    }
}
