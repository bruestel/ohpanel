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
    /** the speech playing: its level for the voice assistant's glow */
    @Volatile private var speech: Spoken? = null

    /** The touch's tone, ready to play: its sound made and handed over once ([key]: what it was made from). */
    private class Ready(val key: Any, val track: AudioTrack)
    private var ready: Ready? = null
    /** longer than this it is played as any other */
    private const val TOUCH_MS = 400

    /**
     * A touch's tone: heard as soon as can be -- a track kept with its whole sound, at the speaker's own rate, on
     * Android's fast path; making one for each touch took the most of the time. What else plays it cuts off, as a tone does.
     */
    fun touch(notes: List<Sound.Note>, volume: Int) {
        if (notes.isEmpty() || volume <= 0) return
        if (notes.sumOf { it.ms } > TOUCH_MS) return play(notes, volume)
        synchronized(lock) {
            if (track?.playState == AudioTrack.PLAYSTATE_PLAYING) stopLocked()
            for (again in 0..1) {
                val r = prepareLocked(notes, volume) ?: break
                val ok = runCatching {
                    if (r.track.playState != AudioTrack.PLAYSTATE_STOPPED) r.track.stop()
                    val set = r.track.reloadStaticData()   // from its start again
                    if (set == AudioTrack.SUCCESS) r.track.play()
                    set == AudioTrack.SUCCESS
                }.getOrDefault(false)
                if (ok) return
                runCatching { r.track.release() }; ready = null   // the audio service started anew, say: made again, once
            }
        }
        play(notes, volume)
    }

    /** The touch's tone made ready, before the first touch. */
    fun prepareTouch(notes: List<Sound.Note>, volume: Int) {
        if (notes.isNotEmpty() && volume > 0 && notes.sumOf { it.ms } <= TOUCH_MS) synchronized(lock) { prepareLocked(notes, volume) }
    }

    private fun prepareLocked(notes: List<Sound.Note>, volume: Int): Ready? {
        val key = notes to volume
        ready?.let { if (it.key == key) return it; runCatching { it.track.release() }; ready = null }
        val rate = AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: RATE
        val pcm = sound(notes + Sound.Note(0, 20), rate, gainOf(volume))
        return runCatching {
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            check(t.write(pcm, 0, pcm.size) == pcm.size) { "not written" }
            Ready(key, t).also { ready = it }
        }.onFailure { Log.w(TAG, "the touch's tone", it) }.getOrNull()
    }

    private fun gainOf(volume: Int) = (volume.coerceIn(0, 100) / 100.0).let { it * it } * 0.9 * Short.MAX_VALUE

    /** Notes as sound, whole. */
    internal fun sound(notes: List<Sound.Note>, rate: Int, gain: Double): ShortArray {
        val out = ShortArray(notes.sumOf { (it.ms.toLong() * rate / 1000).toInt() })
        var at = 0
        for (n in notes) {
            val len = (n.ms.toLong() * rate / 1000).toInt()
            for (i in 0 until len) out[at++] = sample(n, i, len, rate, gain)
        }
        return out
    }

    /** A note's sample [i] of [len]: a sine, softly in and out. */
    private fun sample(n: Sound.Note, i: Int, len: Int, rate: Int, gain: Double): Short {
        if (n.hz <= 0) return 0
        val ramp = rate * RAMP_MS / 1000
        val env = minOf(1.0, i.toDouble() / ramp, (len - i).toDouble() / ramp)
        return (gain * n.level / 100.0 * env * sin(2 * PI * n.hz / rate * i)).toInt().toShort()
    }

    fun play(notes: List<Sound.Note>, volume: Int) {
        if (notes.isEmpty() || volume <= 0) return
        val gain = gainOf(volume)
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

    /**
     * Speech (the voice assistant's answer, 16 bit mono PCM) at its own rate; as a tone, it cuts off what plays and
     * is cut off by what comes next. [onDone] when it has played to its end or was cut off.
     */
    fun playPcm(pcm: ShortArray, rate: Int, volume: Int, onDone: () -> Unit = {}) {
        var given = false
        playPieces(rate, volume, { if (given) null else { given = true; pcm } }, onDone)
    }

    /**
     * Speech as it comes, piece by piece ([next] blocks until the next is there; null: the end): each played as
     * soon as it is there, right after the one before. [onDone] when the last has played to its end or it was cut off.
     */
    fun playPieces(rate: Int, volume: Int, next: () -> ShortArray?, onDone: () -> Unit = {}) {
        val gain = (volume.coerceIn(0, 100) / 100.0).let { it * it }
        val t = synchronized(lock) {
            stopLocked()
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(min, CHUNK * 4))
                    .build()
            }.getOrElse { Log.w(TAG, "no audio track", it); onDone(); return }.also { track = it }
        }
        val mine = ++current
        val said = Spoken(t)
        speech = said
        Thread({
            try {
                var started = false
                while (current == mine) {
                    val piece = runCatching(next).getOrNull() ?: break
                    said.add(piece)
                    val scaled = ShortArray(piece.size) { (piece[it] * gain).toInt().toShort() }
                    if (!started) { runCatching { t.play() }.onFailure { return@Thread }; started = true }
                    var off = 0
                    while (off < scaled.size && current == mine) {
                        val n = runCatching { t.write(scaled, off, minOf(CHUNK, scaled.size - off)) }.getOrDefault(-1)
                        if (n < 0) return@Thread
                        off += n
                    }
                }
                if (!started) return@Thread
                synchronized(lock) { if (current == mine && track === t) runCatching { t.stop() } }
                // stop() lets the rest play: wait for it, so the caller knows when the answer ended -- until the head
                // reaches the end or stands still (after an underrun it may stop short of it, never reaching it)
                val total = said.size
                val until = System.currentTimeMillis() + 2_000L + total * 1000L / rate
                var head = -1
                var still = 0
                while (current == mine && System.currentTimeMillis() < until) {
                    val h = runCatching { t.playbackHeadPosition }.getOrDefault(total)
                    if (h >= total) break
                    still = if (h == head) still + 1 else 0
                    if (still >= 4) break           // 200 ms without a sample played: done
                    head = h
                    Thread.sleep(50)
                }
            } finally {
                onDone()
            }
        }, "ohpanel-speech").start()
    }

    /** The speech played so far (as given, before the volume), for its level. */
    private class Spoken(val track: AudioTrack) {
        @Volatile var pcm = ShortArray(0)
        @Volatile var size = 0
        fun add(piece: ShortArray) {
            if (size + piece.size > pcm.size) pcm = pcm.copyOf(maxOf(pcm.size * 2, size + piece.size))
            piece.copyInto(pcm, size)
            size += piece.size
        }
    }

    /**
     * How loud the speech playing is where it plays now, 0..1 (its own level, the volume aside); 0 when none plays.
     * Read from the voice assistant's glow, a frame at a time.
     */
    fun speechLevel(): Float {
        val sp = speech ?: return 0f
        val t = sp.track
        if (track !== t) return 0f
        val pcm = sp.pcm
        val size = minOf(sp.size, pcm.size)
        val at = runCatching { t.playbackHeadPosition }.getOrDefault(-1)
        if (at < 0 || at >= size) return 0f
        val to = minOf(size, at + 800)
        var sq = 0.0
        for (i in at until to) sq += pcm[i].toDouble() * pcm[i]
        return (kotlin.math.sqrt(sq / maxOf(1, to - at)) / 6000.0).coerceIn(0.0, 1.0).toFloat()
    }

    /** What plays, stopped. */
    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        current++
        track?.let { runCatching { it.pause(); it.flush(); it.stop() }; it.release() }
        track = null
        speech = null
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
        for (n in notes + Sound.Note(0, 20)) {   // a little silence at the end
            val len = (n.ms.toLong() * RATE / 1000).toInt()
            for (i in 0 until len) {
                buf[used++] = sample(n, i, len, RATE, gain)
                if (used == CHUNK && !flush()) return
            }
        }
        if (!flush()) return
        // all written: in stream mode stop() lets the rest play to its end; the track is let go at the next tone
        synchronized(lock) { if (current == mine && track === t) runCatching { t.stop() } }
    }
}
