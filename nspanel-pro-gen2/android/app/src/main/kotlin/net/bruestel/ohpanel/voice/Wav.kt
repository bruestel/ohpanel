package net.bruestel.ohpanel.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** WAV, 16 bit PCM: what the panel sends as what was said, and an answer's speech from a provider that sends it whole. */
object Wav {
    fun write(pcm: ShortArray, rate: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size * 2)
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(pcm.size * 2)
        out.write(h.array())
        val b = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.asShortBuffer().put(pcm)
        out.write(b.array())
        return out.toByteArray()
    }

    /** A 16 bit PCM WAV (mono, or the first channel): its samples and rate. */
    fun read(bytes: ByteArray): Pair<ShortArray, Int> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 12 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "no WAV" }
        var pos = 12
        var rate = 22050
        var channels = 1
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val len = b.getInt(pos + 4)
            if (id == "fmt ") {
                channels = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12)
                require(b.getShort(pos + 22).toInt() == 16) { "WAV: 16 bit only" }
            } else if (id == "data") {
                val n = minOf(len, bytes.size - pos - 8) / (2 * channels)
                val s = ShortArray(n) { b.getShort(pos + 8 + it * 2 * channels) }
                return s to rate
            }
            pos += 8 + len + (len and 1)
        }
        throw IllegalArgumentException("WAV without data")
    }
}
