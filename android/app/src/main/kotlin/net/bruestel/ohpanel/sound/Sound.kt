package net.bruestel.ohpanel.sound

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The tones of display.sound and melodies in RTTTL, as the ESP32's (esp32/components/sound/src/Sound.cpp: the same names,
 * notes, rules, numbers and messages). Free of Android so it can be tested on the host; [Player] plays the notes.
 */
object Sound {
    /** a note: `hz` 0 a pause; `level` % of the volume (a note that fades out in steps sounds softer) */
    data class Note(val hz: Int, val ms: Int, val level: Int = 100)

    const val MAX_MELODY_NOTES = 400
    const val MAX_OWN_MELODIES = 8
    const val MAX_MELODY_TEXT = 2048

    private val TONES: List<Pair<String, List<Note>>> = listOf(
        "click" to listOf(Note(1100, 4), Note(1100, 5, 45), Note(1100, 4, 20)),   // struck, then fading: soft
        "tick" to listOf(Note(2700, 12)),
        "beep" to listOf(Note(2700, 120)),
        "double" to listOf(Note(2700, 70), Note(0, 70), Note(2700, 70)),
        "triple" to listOf(Note(2700, 60), Note(0, 60), Note(2700, 60), Note(0, 60), Note(2700, 60)),
        "rising" to listOf(Note(1568, 90), Note(2093, 90), Note(2637, 160)),     // G6 C7 E7
        "falling" to listOf(Note(2637, 90), Note(2093, 90), Note(1568, 160)),
        "ding-dong" to listOf(Note(1760, 220), Note(0, 30), Note(1397, 380)),    // A6 F6
        "alarm" to List(8) { Note(if (it % 2 == 0) 3200 else 2400, 120) },
    )

    /** The notes of a tone; null for "none" and a name that is none of them. */
    fun toneNotes(name: String): List<Note>? = TONES.firstOrNull { it.first == name }?.second

    /** Every tone's name ("none" not among them). */
    val toneNames: List<String> get() = TONES.map { it.first }

    /** The notes of a melody (RTTTL) -- or why it is none. */
    sealed class Parsed {
        data class Ok(val notes: List<Note>) : Parsed()
        data class Error(val why: String) : Parsed()
    }

    private fun isLength(d: Int) = d == 1 || d == 2 || d == 4 || d == 8 || d == 16 || d == 32

    /** a number at `at` (digits only) and past it; -1 for none, or one of more than 4 digits */
    private fun numberAt(s: String, at: Int): Pair<Int, Int> {
        var i = at
        var n = 0
        while (i < s.length && s[i].isDigit() && i - at < 4) n = n * 10 + (s[i++] - '0')
        return (if (i == at || (i < s.length && s[i].isDigit())) -1 else n) to i
    }

    /** a note's semitones above c; -1 for no note (h is b, as in German) */
    private fun semitoneOf(c: Char) = when (c) {
        'c' -> 0; 'd' -> 2; 'e' -> 4; 'f' -> 5; 'g' -> 7; 'a' -> 9; 'b', 'h' -> 11; else -> -1
    }

    /**
     * A melody in RTTTL, the ringtones' notation: "name:d=4,o=5,b=100:8e6,8d#6,e,p,2c.7" -- a name, the defaults
     * (d: a note's length as a fraction of a whole one, 1 to 32; o: its octave, 3 to 8; b: beats, quarters, a
     * minute), then the notes: [length]note[#][.][octave][.]. Each note ends in a short break, so that two of the same
     * are heard as two.
     */
    fun melodyNotes(rtttl: String): Parsed {
        val text = rtttl.filterNot { it.isWhitespace() }.lowercase()
        val last = text.lastIndexOf(':')
        val notes = if (last < 0) text else text.substring(last + 1)
        var defaults = ""
        if (last >= 0) {
            val first = text.indexOf(':')
            if (first == last) {
                defaults = text.substring(0, last)
                if ('=' !in defaults) defaults = ""   // "name:notes"
            } else if (text.indexOf(':', first + 1) != last) {
                return Parsed.Error("more than two colons")
            } else {
                defaults = text.substring(first + 1, last)
            }
        }
        var length = 4
        var octave = 6
        var bpm = 63
        for (d in defaults.split(',')) {
            if (d.isEmpty()) continue
            val (v, i) = if (d.length > 2 && d[1] == '=') numberAt(d, 2) else -1 to 2
            if (v < 0 || i != d.length) return Parsed.Error("\"$d\" is no default (d=4, o=6, b=63)")
            when {
                d[0] == 'd' && isLength(v) -> length = v
                d[0] == 'o' && v in 3..8 -> octave = v
                d[0] == 'b' && v in 20..900 -> bpm = v
                else -> return Parsed.Error("\"$d\": d is 1, 2, 4, 8, 16 or 32, o 3 to 8, b 20 to 900")
            }
        }
        val whole = 240000 / bpm   // ms
        val out = mutableListOf<Note>()
        var count = 0
        for (n in notes.split(',')) {
            if (n.isEmpty()) continue
            var i = 0
            var d = length
            if (n[0].isDigit()) numberAt(n, 0).let { d = it.first; i = it.second }
            val c = if (i < n.length) n[i++] else '?'
            val pause = c == 'p'
            var semitone = semitoneOf(c)
            var ok = isLength(d) && (semitone >= 0 || pause)
            if (ok && !pause && i < n.length && n[i] == '#') { semitone++; i++ }
            var dotted = false
            if (i < n.length && n[i] == '.') { dotted = true; i++ }
            var o = octave
            if (i < n.length && n[i].isDigit()) { o = n[i++] - '0'; ok = ok && o in 3..8 }
            if (i < n.length && n[i] == '.' && !dotted) { dotted = true; i++ }
            if (!ok || i != n.length) return Parsed.Error("\"$n\" is no note (e.g. 8c#6.)")
            if (++count > MAX_MELODY_NOTES) return Parsed.Error("more than $MAX_MELODY_NOTES notes")   // notes and pauses
            val ms = whole / d * (if (dotted) 3 else 2) / 2
            if (pause) { out += Note(0, ms); continue }
            // a4 is 440 Hz; a short break at its end, a tenth of it (at most 20 ms)
            val hz = (440.0 * 2.0.pow((semitone - 9) / 12.0 + (o - 4))).roundToInt()
            val gap = minOf(ms / 10, 20)
            out += Note(hz, ms - gap)
            if (gap > 0) out += Note(0, gap)
        }
        if (out.isEmpty()) return Parsed.Error("no notes")
        return Parsed.Ok(out)
    }

    /** Whether `name` can name a melody of one's own; why not. */
    fun melodyNameError(name: String): String? = when {
        name.isEmpty() || name.length > 24 -> "a melody's name has 1 to 24 characters"
        !name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' } -> "a melody's name has only a-z, 0-9, - and _"
        name[0] !in 'a'..'z' -> "a melody's name begins with a letter"
        name == "none" || toneNotes(name) != null -> "\"$name\" is a tone's name already"
        else -> null
    }

    /** A tone's name or a melody (one note too): what plays it; an error for neither. */
    fun soundNotes(sound: String): Parsed {
        toneNotes(sound)?.let { return Parsed.Ok(it) }
        // a melody, a single note too ("2a"); what looks like no melody at all is a tone's name unknown
        val m = melodyNotes(sound)
        if (m is Parsed.Ok) return m
        if (sound.none { it == ':' || it == ',' }) return Parsed.Error("no such tone")
        return m
    }
}
