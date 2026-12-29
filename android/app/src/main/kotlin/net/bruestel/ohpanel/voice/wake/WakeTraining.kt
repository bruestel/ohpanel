package net.bruestel.ohpanel.voice.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.bruestel.ohpanel.sound.Player
import net.bruestel.ohpanel.sound.Sound
import net.bruestel.ohpanel.voice.MicRecorder
import net.bruestel.ohpanel.voice.SileroVad
import net.bruestel.ohpanel.voice.VoiceAssistant
import net.bruestel.ohpanel.voice.VoiceTimers
import net.bruestel.ohpanel.voice.Wav
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Recordings to train a wake word with, started from the web page: the panel leads one person through them on its screen
 * (TrainingOverlay) -- where to stand, what to say, a tone when to -- with the microphone and the source the wake word
 * listens with. Each is checked and asked for again where it is no good. Kept in files/wake-training/<id> (WAV, 16 kHz
 * mono, and meta.json) until deleted in the web page: in no backup, sent nowhere.
 *
 * The microphone is taken for all of it (MicRecorder.busy): neither the wake word nor the assistant listens meanwhile.
 */
object WakeTraining {
    private const val TAG = "OHpanel.Training"
    private const val RATE = 16000
    /** 50 ms */
    private const val FRAME = 800
    private const val MIN_FREE = 200L * 1024 * 1024
    private const val TRIES = 3
    private const val WAIT_START_MS = 3 * 60_000L
    private const val WAIT_PAUSED_MS = 10 * 60_000L
    private val GO = listOf(Sound.Note(880, 140))
    private val GOOD = listOf(Sound.Note(1320, 50), Sound.Note(1760, 80))
    private val AGAIN = listOf(Sound.Note(440, 160))

    enum class Phase { START, MOVE, READY, LISTEN, GOOD, AGAIN, PAUSED, DONE }

    /** What the screen shows (and the web page follows). [seconds]: left to move. */
    data class View(val id: String, val person: String, val word: String, val take: Take?, val index: Int, val total: Int,
                    val phase: Phase, val seconds: Int = 0, val level: Float = 0f, val why: TakeCheck.Problem? = null)

    @Serializable
    data class Clip(val file: String, val kind: String, val text: String, val metres: Int, val side: String, val style: String,
                    val ms: Int, val snr: Float,
                    /** kept although: "loud", "quiet", ... */
                    val problem: String? = null)
    @Serializable
    data class Session(val id: String, val person: String, val word: String, val panel: String, val model: String,
                       val language: String, val at: Long, val total: Int, val clips: List<Clip> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _view = MutableStateFlow<View?>(null)
    val view: StateFlow<View?> = _view
    /** why the last one broke off (the microphone, say); null: it did not */
    @Volatile var error: String? = null; private set

    private enum class Cmd { GO, PAUSE, BACK, CANCEL }
    @Volatile private var cmd: Cmd? = null
    private class Stop : Exception()
    private class Redo : Exception()
    private class Back : Exception()
    private class Closed : Exception()
    private class Disturbed : Exception()

    // ---- kept recordings
    private fun root(c: Context) = File(c.filesDir, "wake-training")
    private val ID = Regex("[0-9a-z-]{1,80}")
    private fun dir(c: Context, id: String): File? = if (ID.matches(id)) File(root(c), id).takeIf { File(it, "meta.json").exists() } else null

    @Synchronized fun session(c: Context, id: String): Session? =
        dir(c, id)?.let { d -> runCatching { json.decodeFromString(Session.serializer(), File(d, "meta.json").readText()) }.getOrNull() }

    fun sessions(c: Context): List<Session> =
        root(c).list().orEmpty().mapNotNull { session(c, it) }.sortedByDescending { it.at }

    @Synchronized private fun save(c: Context, s: Session) {
        val d = File(root(c), s.id).apply { mkdirs() }
        val tmp = File(d, "meta.tmp")
        tmp.writeText(json.encodeToString(Session.serializer(), s))
        check(tmp.renameTo(File(d, "meta.json"))) { "could not be stored" }
    }

    fun clip(c: Context, id: String, file: String): File? =
        session(c, id)?.clips?.firstOrNull { it.file == file }?.let { File(dir(c, id), it.file) }?.takeIf { it.exists() }

    /** A person's recordings, or one of them, deleted; why not, or null. */
    @Synchronized fun delete(c: Context, id: String, file: String? = null): String? {
        if (_view.value?.id == id) return "they are being recorded"
        val s = session(c, id) ?: return "no such recordings"
        val d = dir(c, id)!!
        if (file == null) return if (d.deleteRecursively()) null else "not all could be deleted"
        if (s.clips.none { it.file == file }) return "no such recording"
        File(d, file).delete()
        save(c, s.copy(clips = s.clips.filter { it.file != file }))
        return null
    }

    /** All of them, with a factory reset; one being recorded ended first, or it would store its take after this. */
    fun clear(c: Context): Boolean {
        val until = System.currentTimeMillis() + 3_000
        while (_view.value != null && System.currentTimeMillis() < until) { cmd = Cmd.CANCEL; Thread.sleep(50) }
        return root(c).deleteRecursively()
    }

    /**
     * As a ZIP: <word>/<person>/word/... to wake on, <word>/<person>/not-word/... not to; each file named by the panel too
     * (two panels' ZIPs unpacked into one folder stay apart), and recordings.csv with where and how each was said.
     */
    fun zip(c: Context, list: List<Session>, out: OutputStream) = ZipOutputStream(out).use { z ->
        z.setLevel(1)
        val csv = StringBuilder("file,kind,person,word,text,metres,side,style,ms,snr_db,problem,panel,model,language,recorded\n")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val when_ = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT)
        for (s in list) for (k in s.clips) {
            val f = File(dir(c, s.id) ?: continue, k.file)
            if (!f.exists()) continue
            val name = "${Take.slug(s.word)}/${Take.slug(s.person)}/${if (k.kind == "word") "word" else "not-word"}/" +
                "${Take.slug(s.panel)}-${s.id.substringBefore('-')}-${k.file}"
            z.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            csv.append(listOf(q(name), k.kind, q(s.person), q(s.word), q(k.text), k.metres, k.side, k.style, k.ms, "%.1f".format(java.util.Locale.ROOT, k.snr),
                k.problem.orEmpty(), q(s.panel), q(s.model), s.language, when_.format(s.at)).joinToString(",")).append('\n')
        }
        z.putNextEntry(ZipEntry("recordings-${list.firstOrNull()?.let { Take.slug(it.panel) } ?: "none"}.csv")); z.write(csv.toString().toByteArray()); z.closeEntry()
    }

    // ---- recording
    /** Led through by the panel from here; why not, or null. */
    fun start(c: Context, person: String, word: String, similar: List<String>, panel: String, model: String): String? {
        if (person.isBlank() || person.length > 40) return "person: a name, 40 characters at most"
        if (word.isBlank() || word.length > 40) return "word: the wake word, 40 characters at most"
        if (similar.size > Take.MAX_SIMILAR || similar.any { it.isBlank() || it.length > 40 }) return "similar: ${Take.MAX_SIMILAR} phrases at most, 40 characters each"
        if (similar.any { it.equals(word, true) }) return "similar: not the wake word itself"
        val at = System.currentTimeMillis()
        val plan = Take.plan(word, similar)
        return lead(c, Session("${at.toString(36)}-${Take.slug(person)}", person, word, panel, model, TrainingTexts.language(), at, plan.size), plan)
    }

    /** One of those kept once more; the old one stays until the new one is good. Why not, or null. Nothing is deleted between its reading and [view]. */
    @Synchronized fun again(c: Context, id: String, file: String): String? {
        val s = session(c, id) ?: return "no such recordings"
        val k = s.clips.firstOrNull { it.file == file } ?: return "no such recording"
        val t = Take.of(k.kind, k.text, k.metres, k.side, k.style) ?: return "it cannot be recorded again"
        return lead(c, s, listOf(t), file.substringBefore('-').toIntOrNull() ?: return "it cannot be recorded again")
    }

    /** [only]: the number of the one take to replace; null: all of them, from the first. */
    private fun lead(c: Context, s: Session, plan: List<Take>, only: Int? = null): String? {
        if (c.filesDir.usableSpace < MIN_FREE) return "not enough room on the panel"
        if (!android.provider.Settings.canDrawOverlays(c)) return "OHpanel may not draw on the screen yet: try again in a minute"
        // its Stop would be under the training's screen
        if (VoiceTimers.isRinging()) return "a timer is ringing: stop it first"
        if (!MicRecorder.busy.compareAndSet(false, true)) return "the microphone is in use: try again in a moment"
        cmd = null
        error = null
        _view.value = View(s.id, s.person, s.word, null, 0, plan.size, Phase.START)
        thread(name = "OHpanel.Training") {
            try {
                MicRecorder.grant(c)?.let { throw IllegalStateException(it) }
                WakeWord.yieldMic()
                Runner(c, s, plan, only).run()
            } catch (_: Stop) {
                Log.i(TAG, "ended before its end")
            } catch (e: Throwable) {
                Log.e(TAG, "recording", e)
                error = e.message ?: e.toString()
            } finally {
                _view.value = null
                MicRecorder.busy.set(false)
            }
        }
        return null
    }

    /** "go" (begin, go on), "pause", "back" (the last one once more), "cancel" (what is recorded stays). */
    fun command(name: String, from: String = "the web page"): String? {
        Log.i(TAG, "$name, from $from")
        if (_view.value == null) return "nothing is being recorded"
        cmd = when (name) { "go" -> Cmd.GO; "pause" -> Cmd.PAUSE; "back" -> Cmd.BACK; "cancel" -> Cmd.CANCEL
            else -> return "do: go, pause, back or cancel" }
        return null
    }

    private class Heard(val pcm: ShortArray, val ms: Int, val snr: Float, val problem: TakeCheck.Problem?)

    private class Runner(val c: Context, var s: Session, val plan: List<Take>, val only: Int?) {
        val vad = SileroVad.load(c)
        val volume = VoiceAssistant.config(c).volume.coerceAtLeast(30)
        val texts = TrainingTexts.now()
        var i = 0
        /** all recorded, the thanks shown: any key but "Repeat" closes it */
        private var over = false
        /** the spot they stand at; null: to be told again */
        private var last: Take? = null
        private var tries = 0
        private val said = HashMap<String, Pair<ShortArray, Int>>()
        private var mute = 0

        /**
         * Spoken by the voice server, to its end and until the room is quiet again; false: not to be had (none set up, not
         * reachable), the screen alone then.
         */
        fun say(text: String): Boolean {
            if (mute >= 2) return false
            val (pcm, rate) = said[text] ?: run {
                val r = java.util.concurrent.FutureTask { VoiceAssistant.spoken(c, text) }
                thread(name = "OHpanel.TrainingVoice") { r.run() }
                val until = System.currentTimeMillis() + 6_000
                while (!r.isDone && System.currentTimeMillis() < until) nap(50)
                val got = if (r.isDone) runCatching { r.get() }.onFailure { Log.w(TAG, "not spoken: ${it.cause?.message}") }.getOrNull() else null
                if (got == null || got.first.isEmpty()) { mute++; return false }
                mute = 0
                got.also { said[text] = it }
            }
            // an announcement is spoken: to its end, this would cut it off
            while (loudNow()) nap(300)
            val over = java.util.concurrent.CountDownLatch(1)
            Player.playPcm(pcm, rate, volume) { over.countDown() }
            try {
                while (over.count > 0) nap(50)
                nap(350)
            } catch (e: Exception) { Player.stop(); throw e }
            return true
        }

        fun show(phase: Phase, seconds: Int = 0, level: Float = 0f, why: TakeCheck.Problem? = null) {
            _view.value = View(s.id, s.person, s.word, plan.getOrNull(i), i, plan.size, phase, seconds, level, why)
        }

        /** What was asked for meanwhile (the screen's keys, the web page). */
        fun obey() {
            val now = cmd ?: return
            cmd = null
            if (over && now != Cmd.BACK) throw Closed()
            when (now) {
                Cmd.CANCEL -> throw Stop()
                Cmd.BACK -> throw Back()
                Cmd.PAUSE -> { pause(null); throw Redo() }
                Cmd.GO -> Unit
            }
        }

        fun nap(ms: Long) {
            val until = System.currentTimeMillis() + ms
            while (true) { obey(); val left = until - System.currentTimeMillis(); if (left <= 0) return; Thread.sleep(minOf(left, 50)) }
        }

        /** Until it goes on; left alone too long: ended. */
        fun pause(why: TakeCheck.Problem?) = await(Phase.PAUSED, WAIT_PAUSED_MS, why)

        fun await(phase: Phase, most: Long, why: TakeCheck.Problem? = null) {
            show(phase, why = why)
            val until = System.currentTimeMillis() + most
            while (true) {
                val now = cmd; cmd = null
                when (now) { Cmd.GO -> return; Cmd.CANCEL -> throw Stop(); Cmd.BACK -> throw Back(); else -> Unit }
                if (System.currentTimeMillis() > until) throw Stop()
                Thread.sleep(50)
            }
        }

        fun run() {
            while (true) try { await(Phase.START, WAIT_START_MS); break } catch (_: Back) { }
            while (true) {
                takes()
                over = true
                show(Phase.DONE)
                try { say(texts.plain(texts.done.replace("{p}", s.person))); nap(10_000); return }
                catch (_: Closed) { return }
                catch (_: Back) { over = false; back() }
            }
        }

        /** The last one once more. */
        fun back() {
            last = null; tries = 0
            if (i > 0) i--
        }

        /** From this one to the last. */
        fun takes() {
            while (i < plan.size) try {
                val t = plan[i]
                val before = last
                if (!t.sameSpot(before)) {
                    // time to walk where it is further, to read what is new
                    val sec = if (before == null) 5 else if (before.place != t.place) 9 else 6
                    val from = System.currentTimeMillis()
                    show(Phase.MOVE)
                    say(texts.prompt(t, moved = true))
                    val left = sec - ((System.currentTimeMillis() - from) / 1000).toInt()
                    for (n in maxOf(left, 2) downTo 1) { show(Phase.MOVE, n); nap(1000) }
                    last = t
                } else {
                    show(Phase.READY)
                    if (!say(texts.prompt(t, moved = false))) nap(1300)
                }
                // a timer rings, an announcement is spoken: not into the recording
                while (loudNow()) nap(300)
                val h = record(t)
                tries++
                val good = old(i).let { it != null && it.problem == null }
                if (h == null || h.problem != null && (tries < TRIES || good)) {
                    val why = h?.problem ?: TakeCheck.Problem.NOTHING
                    Log.i(TAG, "${t.slug}: $why")
                    // nobody there, it seems, or a good one would be lost to it: not on and on
                    if (tries >= TRIES) {
                        tries = 0; last = null
                        // the good one from before stays, and it goes on with the next ("Repeat" means this one still);
                        // all of them there: the last screen has its "Repeat"
                        if (good && only == null && ++i == plan.size) continue
                        pause(why); continue
                    }
                    show(Phase.AGAIN, why = why); Player.play(AGAIN, volume); nap(500)
                    if (!say(texts.why(why) + ". " + texts.again + ".")) nap(1100)
                    continue
                }
                keep(t, h)
                tries = 0
                show(Phase.GOOD); Player.play(GOOD, volume)
                // done with it before the pause: "Repeat" now means this one, "Pause" does not ask for it again
                i++
                nap(700)
            } catch (_: Disturbed) {
                Log.i(TAG, "the panel itself was heard: once more")
            } catch (_: Redo) {
                last = null
            } catch (_: Back) {
                back()
            }
        }

        /** the number in its file's name */
        fun number(n: Int) = only ?: (n + 1)

        fun loudNow() = VoiceTimers.isRinging() || VoiceAssistant.state.value is VoiceAssistant.State.Speaking

        fun keep(t: Take, h: Heard) {
            val old = old(i)
            val file = "%02d-%s.wav".format(number(i), t.slug)
            val d = File(root(c), s.id).apply { mkdirs() }
            // the one before it is there until this one is, whatever happens
            val tmp = File(d, "clip.tmp")
            tmp.writeBytes(Wav.write(h.pcm, RATE))
            check(tmp.renameTo(File(d, file))) { "could not be stored" }
            s = s.copy(clips = (s.clips.filter { it != old } + Clip(file, t.kind.name.lowercase(), t.text, t.place.metres, t.side.name.lowercase(),
                t.style.name.lowercase(), h.ms, h.snr, h.problem?.name?.lowercase())).sortedBy { it.file })
            save(c, s)
        }

        /** the one of this number, recorded before */
        fun old(n: Int) = s.clips.firstOrNull { it.file.startsWith("%02d-".format(number(n))) }

        /** A take, from its tone on; null: nothing was said. */
        @SuppressLint("MissingPermission")
        fun record(t: Take): Heard? {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
            check(rec.state == AudioRecord.STATE_INITIALIZED) { rec.release(); "the microphone is not ready" }
            vad?.reset()
            val chunk = FloatArray(SileroVad.CHUNK); var filled = 0; var prob = 0f
            val frames = ArrayList<ShortArray>(); val said = SpeechFinder(); var best = 0f
            var ended = false
            try {
                rec.startRecording()
                Player.play(GO, volume)
                show(Phase.LISTEN)
                var skip = (GO.sumOf { it.ms } + 250) / 50   // the tone and its echo
                while (true) {
                    obey()
                    val f = ShortArray(FRAME)
                    var got = 0
                    while (got < FRAME) { val n = rec.read(f, got, FRAME - got); check(n >= 0) { "microphone read: $n" }; got += n }
                    // at each moment, not at the end: an announcement may be over by then, and would be kept as the word
                    if (loudNow()) throw Disturbed()
                    if (skip > 0) { skip--; continue }
                    val level = TakeCheck.rms(f)
                    frames += f
                    if (vad != null) for (v in f) {
                        chunk[filled++] = v / 32768f
                        if (filled == chunk.size) { prob = vad.process(chunk); filled = 0 }
                    }
                    best = maxOf(best, prob)
                    said.feed(prob, level)
                    show(Phase.LISTEN, 0, (level / 4000).coerceIn(0.0, 1.0).toFloat())
                    if (said.first < 0 && frames.size >= 5 * 20) break
                    if (said.quiet >= 12) { ended = true; break }
                    if (said.first >= 0 && frames.size - said.first >= 4 * 20) break
                }
            } finally { runCatching { rec.stop() }; rec.release() }
            Log.i(TAG, "${t.slug}: ${said.spoken} of ${frames.size} frames, voice %.2f, level %.0f".format(best, said.levels.maxOrNull() ?: 0.0))
            if (said.first < 0) return null
            fun join(from: Int, to: Int) = ShortArray((to - from) * FRAME).also { o -> for (n in from until to) frames[n].copyInto(o, (n - from) * FRAME) }
            val b = said.bounds()
            val noise = said.noise(b.first)
            val word = join(b.first, b.last + 1)
            val snr = TakeCheck.snr(TakeCheck.rms(word), noise)
            val ms = (b.last + 1 - b.first) * 50
            // half a second before and after it, as the word comes in a room
            val pcm = join(maxOf(0, b.first - 10), minOf(frames.size, b.last + 11))
            return Heard(pcm, ms, snr, if (!ended) TakeCheck.Problem.LONG else TakeCheck.of(word, ms, noise))
        }
    }
}
