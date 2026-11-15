package net.bruestel.ohpanel.sound

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin

/**
 * The tones on the panel's speaker, as the ESP32's buzzer plays them: the notes made here as sound (a sine for each,
 * softly in and out so it does not click), played at once; a tone that comes while another plays cuts it off. The
 * volume, 0 to 100, as the buzzer's: the ear hears the loudness on a log scale, so the level grows with its square.
 * Played as media, whose volume on the panel is at its top: the volume here is what counts.
 */
object Player {
    private const val TAG = "OHpanel.Sound"
    private const val RATE = 44100
    /** in and out of each note, against a click */
    private const val RAMP_MS = 3

    private val lock = Any()
    private var track: AudioTrack? = null

    fun play(notes: List<Sound.Note>, volume: Int) {
        if (notes.isEmpty() || volume <= 0) return
        val pcm = render(notes, volume.coerceIn(0, 100))
        synchronized(lock) {
            stopLocked()
            val t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .build()
            }.getOrElse { Log.w(TAG, "no audio track", it); return }
            t.write(pcm, 0, pcm.size)
            t.play()
            track = t
        }
    }

    /** What plays, stopped. */
    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }

    private fun render(notes: List<Sound.Note>, volume: Int): ShortArray {
        val total = notes.sumOf { it.ms.toLong() * RATE / 1000 }.toInt()
        val out = ShortArray(total + RATE / 50)   // a little silence at the end
        val gain = (volume / 100.0).let { it * it } * 0.9 * Short.MAX_VALUE
        val ramp = RATE * RAMP_MS / 1000
        var at = 0
        for (n in notes) {
            val len = (n.ms.toLong() * RATE / 1000).toInt()
            if (n.hz > 0) {
                val a = gain * n.level / 100.0
                val w = 2 * PI * n.hz / RATE
                for (i in 0 until len) {
                    val env = minOf(1.0, i.toDouble() / ramp, (len - i).toDouble() / ramp)
                    out[at + i] = (a * env * sin(w * i)).toInt().toShort()
                }
            }
            at += len
        }
        return out
    }
}
