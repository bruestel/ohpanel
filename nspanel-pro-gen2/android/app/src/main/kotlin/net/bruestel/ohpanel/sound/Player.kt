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
 *
 * Made as it plays, note by note, on a thread of its own: a melody may last long (400 notes at 20 beats a minute), and
 * neither its whole sound in memory nor the caller (the openHAB listener, a web request) waiting would do.
 */
object Player {
    private const val TAG = "OHpanel.Sound"
    private const val RATE = 44100
    /** in and out of each note, against a click */
    private const val RAMP_MS = 3
    /** made and written in pieces of this many samples */
    private const val CHUNK = 2048

    private val lock = Any()
    private var track: AudioTrack? = null
    /** each play its own; one that is not the current any more stops */
    @Volatile private var current = 0

    fun play(notes: List<Sound.Note>, volume: Int) {
        if (notes.isEmpty() || volume <= 0) return
        val gain = (volume.coerceIn(0, 100) / 100.0).let { it * it } * 0.9 * Short.MAX_VALUE
        val t = synchronized(lock) {
            stopLocked()
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(min, CHUNK * 4))
                    .build()
            }.getOrElse { Log.w(TAG, "no audio track", it); return }.also { track = it }
        }
        val mine = ++current
        Thread({ stream(t, mine, notes, gain) }, "ohpanel-sound").start()
    }

    /** What plays, stopped. */
    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        current++
        track?.let { runCatching { it.pause(); it.flush(); it.stop() }; it.release() }
        track = null
    }

    private fun stream(t: AudioTrack, mine: Int, notes: List<Sound.Note>, gain: Double) {
        val buf = ShortArray(CHUNK)
        var used = 0
        fun flush(): Boolean {
            if (used == 0) return true
            if (current != mine) return false
            val wrote = runCatching { t.write(buf, 0, used) }.getOrDefault(-1)
            used = 0
            return wrote >= 0 && current == mine
        }
        runCatching { t.play() }.onFailure { return }
        val ramp = RATE * RAMP_MS / 1000
        for (n in notes + Sound.Note(0, 20)) {   // a little silence at the end
            val len = (n.ms.toLong() * RATE / 1000).toInt()
            val a = gain * n.level / 100.0
            val w = 2 * PI * n.hz / RATE
            for (i in 0 until len) {
                buf[used++] = if (n.hz <= 0) 0 else {
                    val env = minOf(1.0, i.toDouble() / ramp, (len - i).toDouble() / ramp)
                    (a * env * sin(w * i)).toInt().toShort()
                }
                if (used == CHUNK && !flush()) return
            }
        }
        if (!flush()) return
        // all written: in stream mode stop() lets the rest play to its end; the track is let go at the next tone
        synchronized(lock) { if (current == mine && track === t) runCatching { t.stop() } }
    }
}
