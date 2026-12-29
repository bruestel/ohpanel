package net.bruestel.ohpanel.voice.wake

import kotlin.math.abs
import kotlin.math.sqrt

/** What one person says for a wake word's training, in order (WakeTraining records it). */
data class Take(val kind: Kind, val place: Place, val side: Side, val style: Style, val text: String) {
    enum class Kind { WORD, SIMILAR }
    enum class Place(val metres: Int) { NEAR(1), FAR(3) }
    /** where the person stands, seen by them facing the panel; [AWAY]: in front, their back to it */
    enum class Side { FRONT, LEFT, RIGHT, AWAY }
    enum class Style { NORMAL, QUIET, LOUD, FAST }

    /** the same spot and the same thing to do as [o]: no time to move needed */
    fun sameSpot(o: Take?) = o != null && o.kind == kind && o.place == place && o.side == side

    /** its file's name without number and ending */
    val slug: String get() = when (kind) {
        Kind.WORD -> "${place.metres}m-${side.name}-${style.name}".lowercase()
        Kind.SIMILAR -> "similar-${slug(text)}"
    }

    companion object {
        const val MAX_SIMILAR = 8

        /** ASCII, for a file's name. */
        fun slug(s: String): String = java.text.Normalizer.normalize(s.replace("ß", "ss"), java.text.Normalizer.Form.NFD)
            .lowercase().replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "x" }

        /** A recording's take again, from what is stored of it; null: not one of this panel's. */
        fun of(kind: String, text: String, metres: Int, side: String, style: String): Take? {
            fun <E : Enum<E>> List<E>.named(n: String) = firstOrNull { it.name.equals(n, true) }
            return Take(Kind.values().toList().named(kind) ?: return null, Place.values().firstOrNull { it.metres == metres } ?: return null,
                Side.values().toList().named(side) ?: return null, Style.values().toList().named(style) ?: return null, text)
        }

        /**
         * The word from each spot, near ones first (one walk), spoken three ways (quietly near, loudly far); twice with the back to the panel;
         * then what is not to wake it: phrases like it.
         */
        fun plan(word: String, similar: List<String>): List<Take> = buildList {
            fun say(p: Place, s: Side, vararg how: Style) = how.forEach { add(Take(Kind.WORD, p, s, it, word)) }
            for (s in listOf(Side.FRONT, Side.LEFT, Side.RIGHT)) say(Place.NEAR, s, Style.NORMAL, Style.QUIET, Style.FAST)
            say(Place.NEAR, Side.AWAY, Style.NORMAL, Style.NORMAL)
            for (s in listOf(Side.FRONT, Side.LEFT, Side.RIGHT)) say(Place.FAR, s, Style.NORMAL, Style.LOUD, Style.FAST)
            similar.forEach { add(Take(Kind.SIMILAR, Place.NEAR, Side.FRONT, Style.NORMAL, it)) }
        }
    }
}

/** Whether a recording is good to train with. */
object TakeCheck {
    enum class Problem { NOTHING, LOUD, QUIET, SHORT, LONG }

    fun rms(s: ShortArray, from: Int = 0, to: Int = s.size): Double {
        if (to <= from) return 0.0
        var sq = 0.0
        for (i in from until to) sq += s[i].toDouble() * s[i]
        return sqrt(sq / (to - from))
    }

    /** The speech of a word ([pcm], the pauses around it left out) of [ms], against the room's noise before it. */
    fun of(pcm: ShortArray, ms: Int, noise: Double): Problem? = when {
        pcm.count { abs(it.toInt()) >= 32700 } > pcm.size / 1000 -> Problem.LOUD
        ms < 250 -> Problem.SHORT
        rms(pcm) < maxOf(noise * 1.5, 40.0) -> Problem.QUIET
        else -> null
    }

    /** The speech over the room's noise, dB. */
    fun snr(speech: Double, noise: Double) = (20 * kotlin.math.log10(speech.coerceAtLeast(1.0) / noise.coerceAtLeast(10.0))).toFloat()
}

/**
 * Where in a take something is said, in frames of 50 ms: by the voice detection, and by the level over the room's own --
 * the detection alone misses quiet and distant words, or hears them late.
 */
class SpeechFinder {
    val levels = ArrayList<Double>()
    private var run = 0
    /** the first and the last frame with speech; -1: none yet */
    var first = -1; private set
    var last = -1; private set
    var spoken = 0; private set

    /** The room's level: the quieter part of what there was so far. */
    private fun floor() = levels.sorted()[levels.size / 5]

    /** The next frame: the detection's [prob] (0..1) and its [level] (RMS). */
    fun feed(prob: Float, level: Double) {
        levels += level
        val n = levels.size - 1
        val over = n >= SETTLE && level > maxOf(LOUD, floor() * 4)
        run = if (over) run + 1 else 0
        if (n < SETTLE || prob < VOICE && run < RUN) return
        if (first < 0) first = if (run >= RUN) n - RUN + 1 else n
        last = n; spoken++
    }

    val quiet get() = if (last < 0) 0 else levels.size - 1 - last

    /** First and last with what belongs to them: the word's soft beginning and end. */
    fun bounds(): IntRange {
        val soft = maxOf(SOFT, floor() * 2.5)
        var a = first; var b = last
        // over gaps of up to three frames: "hey" and what follows, a hard consonant
        while (true) a = (maxOf(SETTLE, a - 4, first - 10) until a).firstOrNull { levels[it] > soft } ?: break
        while (true) b = (minOf(levels.size - 1, b + 4) downTo b + 1).firstOrNull { levels[it] > soft } ?: break
        // the detection still says so a moment after the last sound
        while (b > a && levels[b] <= soft) b--
        return a..b
    }

    /** The room's level before it was said; said at once: the quietest moments. */
    fun noise(from: Int): Double = if (from >= 4) levels.subList(0, from).sorted()[from / 4] else floor()

    private companion object {
        const val VOICE = 0.5f
        const val LOUD = 120.0
        const val SOFT = 40.0
        /** so many loud ones in a row: a word, no click */
        const val RUN = 3
        /** the tone may still ring in the first ones */
        const val SETTLE = 4
    }
}
