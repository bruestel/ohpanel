package net.bruestel.ohpanel.voice

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * The sounds a ringing timer plays ([VoiceTimers]): each made here as PCM (16 bit mono, [RATE]) -- bells and mallets
 * with their partials dying away, not the buzzer's plain sines --, one round of it (1.5 to 2.5 s), then a pause in
 * which the microphone hears "Hey Genie" well. Chosen under Settings → Voice (timer_sound).
 */
object TimerSounds {
    const val RATE = 22050
    const val DEFAULT = "chimes"

    /** name to what the web page shows */
    val ALL = linkedMapOf(
        "chimes" to "Chimes",
        "bell" to "Door bell",
        "marimba" to "Marimba",
        "harp" to "Harp",
        "gentle" to "Gentle swell",
        "digital" to "Digital beeps",
        "alarm" to "Alarm clock (loud)",
    )

    private val cache = HashMap<String, ShortArray>()

    /** One round of [name] (an unknown name: the default). */
    fun round(name: String): ShortArray = synchronized(cache) {
        val n = if (name in ALL) name else DEFAULT
        cache.getOrPut(n) { make(n) }
    }

    private fun make(name: String): ShortArray = when (name) {
        "bell" -> mix(2.4, listOf(0.0 to bell(1319.0, 1.3), 0.55 to bell(1047.0, 1.6)))
        "marimba" -> mix(2.0, listOf(392.0, 494.0, 587.0, 784.0, 587.0, 784.0).mapIndexed { i, hz -> i * 0.16 to marimba(hz) })
        "harp" -> mix(2.4, listOf(523.0, 587.0, 659.0, 784.0, 880.0, 1047.0, 1175.0, 1319.0).mapIndexed { i, hz -> i * 0.09 to pluck(hz) })
        "gentle" -> mix(2.2, listOf(0.0 to swell(listOf(523.0, 659.0, 784.0), 2.0)))
        "digital" -> mix(1.6, (0 until 2).flatMap { g -> (0 until 4).map { b -> g * 0.8 + b * 0.16 to beep(2000.0, 0.08) } })
        "alarm" -> mix(2.0, (0 until 16).map { i -> i * 0.12 to beep(if (i % 2 == 0) 3200.0 else 2400.0, 0.12, 1.0) })
        else -> mix(2.4, listOf(1047.0, 1319.0, 1568.0, 2093.0).mapIndexed { i, hz -> i * 0.2 to bell(hz, 1.2) })   // chimes
    }

    /**
     * The genie's "understood": a spell's sparkle -- small bells running up a bright chord (E major with its ninth),
     * the last one ringing on a moment, a shimmer above; under half a second. Quiet by itself (the volume scales it).
     */
    val genie: ShortArray by lazy {
        val run = listOf(1319.0, 1480.0, 1661.0, 1976.0, 2489.0, 2637.0)
        mix(0.55, run.mapIndexed { i, hz -> i * 0.045 to bell(hz, if (i == run.size - 1) 0.5 else 0.22) } +
            listOf(0.12 to shimmer(5274.0, 0.35)), level = 0.45f)
    }

    /**
     * While the answer is awaited (VoiceAssistant's wait_tone), each quiet, one round of it every [waitEvery] ms:
     * - "breath": the lamp breathing -- a low soft chord swelling in and away, as the glow behind the genie does;
     * - "sparkle": a single small bell, now and then, each time another note of the genie's chord;
     * - "musicbox": two soft notes in turn, as a music box in the lamp.
     */
    fun waitRound(name: String, round: Int): ShortArray = when (name) {
        "breath" -> breath
        "sparkle" -> sparkles[round % sparkles.size]
        else -> musicbox[round % musicbox.size]
    }

    fun waitEvery(name: String): Long = when (name) { "breath" -> 1700L; "sparkle" -> 1500L; else -> 800L }

    private val breath: ShortArray by lazy { mix(1.3, listOf(0.0 to swell(listOf(165.0, 247.0, 330.0, 415.0), 1.3)), level = 0.25f) }
    private val sparkles: List<ShortArray> by lazy {
        listOf(2637.0, 1976.0, 2489.0, 3136.0, 2217.0).map { mix(0.5, listOf(0.0 to bell(it, 0.45)), level = 0.2f) }
    }
    private val musicbox: List<ShortArray> by lazy {
        listOf(1319.0, 988.0).map { mix(0.6, listOf(0.0 to tine(it)), level = 0.2f) }
    }

    // ---- the instruments: float samples -1..1 at RATE

    /** a music box's tine: a clear note, a little metal over it, dying away */
    private fun tine(hz: Double) = tone(0.6) { t ->
        min(1.0, t / 0.002) * (0.8 * sin(2 * PI * hz * t) * exp(-t / 0.22) + 0.2 * sin(2 * PI * hz * 3.0 * t) * exp(-t / 0.05))
    }

    /** a faint high shimmer, trembling (the genie's sparkle) */
    private fun shimmer(hz: Double, sec: Double) = tone(sec) { t ->
        val env = sin(PI * t / sec).let { it * it } * 0.25
        env * sin(2 * PI * hz * t) * (0.6 + 0.4 * sin(2 * PI * 23 * t))
    }

    /** a bell: inharmonic partials, the higher dying sooner */
    private fun bell(hz: Double, sec: Double) = tone(sec) { t ->
        val attack = min(1.0, t / 0.004)
        attack * (0.55 * sin(2 * PI * hz * t) * exp(-t / (sec / 3)) +
            0.25 * sin(2 * PI * hz * 2.0 * t) * exp(-t / (sec / 5)) +
            0.12 * sin(2 * PI * hz * 2.76 * t) * exp(-t / (sec / 8)) +
            0.08 * sin(2 * PI * hz * 5.4 * t) * exp(-t / (sec / 14)))
    }

    /** a mallet on wood: the fundamental and a fourth partial, quickly gone */
    private fun marimba(hz: Double) = tone(0.6) { t ->
        min(1.0, t / 0.002) * (0.75 * sin(2 * PI * hz * t) * exp(-t / 0.18) + 0.25 * sin(2 * PI * hz * 4.0 * t) * exp(-t / 0.03))
    }

    /** a plucked string */
    private fun pluck(hz: Double) = tone(0.9) { t ->
        min(1.0, t / 0.003) * (0.6 * sin(2 * PI * hz * t) + 0.25 * sin(2 * PI * hz * 2 * t) * exp(-t / 0.15) +
            0.15 * sin(2 * PI * hz * 3 * t) * exp(-t / 0.08)) * exp(-t / 0.3)
    }

    /** a chord swelling in and away */
    private fun swell(hz: List<Double>, sec: Double) = tone(sec) { t ->
        val env = sin(PI * t / sec).let { it * it }
        env * hz.sumOf { sin(2 * PI * it * t) + 0.2 * sin(2 * PI * it * 2 * t) } / (hz.size * 1.2)
    }

    /** a beep, a little square (third harmonic) for its edge */
    private fun beep(hz: Double, sec: Double, edge: Double = 0.3) = tone(sec) { t ->
        val env = min(1.0, min(t, sec - t) / 0.004)
        env * (sin(2 * PI * hz * t) + edge * sin(2 * PI * hz * 3 * t) / 3) / (1 + edge / 3)
    }

    private fun tone(sec: Double, f: (Double) -> Double): FloatArray =
        FloatArray((sec * RATE).toInt()) { i -> f(i.toDouble() / RATE).toFloat() }

    /** the pieces at their start (s), in [sec] all, kept below clipping */
    private fun mix(sec: Double, pieces: List<Pair<Double, FloatArray>>, level: Float = 0.9f): ShortArray {
        val out = FloatArray((sec * RATE).toInt())
        for ((at, p) in pieces) {
            val o = (at * RATE).toInt()
            for (i in p.indices) if (o + i < out.size) out[o + i] += p[i]
        }
        val peak = out.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-6f)
        val scale = level / peak * Short.MAX_VALUE
        // the end faded: no click where it is cut
        val fade = RATE / 50
        return ShortArray(out.size) { i ->
            val f = if (i > out.size - fade) (out.size - i).toFloat() / fade else 1f
            (out[i] * scale * f).toInt().toShort()
        }
    }
}
