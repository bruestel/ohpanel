package net.bruestel.ohpanel.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.bruestel.ohpanel.sound.Player
import okhttp3.Call
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * The voice server's timers for this panel's room (ohpanel-voice, API.md "Timers"): followed through its events
 * (GET /v1/events, server-sent, kept open; after a break connected again a few seconds later -- the first event is the
 * whole list). Shown by [TimerOverlay]: a countdown while they run, the whole screen while one rings.
 *
 * A ringing timer rings here until it is stopped (the overlay's button: DELETE /v1/timers/{id}; or "Stopp" to the
 * assistant -- the server cancels it, the next list is without it): its announcement spoken once (POST /v1/tts with
 * the panel's voice), then the alarm, a second of it every few seconds. While the assistant listens or speaks the
 * alarm waits: the microphone hears "Stopp" or "noch 5 Minuten". One that switched things when due says its
 * announcement once.
 *
 * Without the voice server as the provider: nothing.
 */
object VoiceTimers {
    private const val TAG = "OHpanel.Timers"
    private const val RETRY_MS = 5000L
    private const val REFUSED_RETRY_MS = 60_000L
    /** how long a timer may ring, minutes (timer_ring_max); then it stops by itself, as if Stop was pressed */
    val RING_MAX = listOf(1, 2, 5, 10, 15, 30)
    const val RING_MAX_DEFAULT = 5
    /** the alarm (a second of it), then quiet this long */
    private const val ALARM_PAUSE_MS = 2500L

    /** [created]: when it was set (or made longer), server clock ms -- its whole time is [due] less it */
    data class Timer(val id: String, val label: String, val due: Long, val ringing: Boolean, val announce: String,
                     val created: Long = 0L)

    /** the server makes timers longer ("+5 min" on the screen); false once it said it cannot (one from before) */
    val canExtend = MutableStateFlow(true)

    private val _timers = MutableStateFlow<List<Timer>>(emptyList())
    /** the timers as the server last told, the next due first */
    val timers: StateFlow<List<Timer>> = _timers
    /** the server's clock minus the panel's time since its start, ms: a countdown from a timer's due counts by the
     *  server's, whatever happens to the panel's own clock (set by NTP after a power cut) */
    @Volatile var offsetMs = 0L; private set

    @Volatile private var app: Context? = null
    @Volatile private var generation = 0
    @Volatile private var call: Call? = null
    @Volatile private var follower: Thread? = null
    @Volatile private var appliedKey: String? = null
    /** stopped here, the server not told yet (not reachable): not rung again, the stop tried again */
    private val stopping = ConcurrentHashMap.newKeySet<String>()
    /** announcements of ringing timers still to be said (once each) */
    private val toAnnounce = ConcurrentHashMap<String, String>()
    @Volatile private var ringer: Thread? = null
    /** when each timer started ringing here (the panel's time since its start, ms) */
    private val ringingSince = ConcurrentHashMap<String, Long>()

    /** The server's clock now, ms. */
    fun serverNow(): Long = SystemClock.elapsedRealtime() + offsetMs

    /** As set: following the voice server's timers, or not (another provider, none, not set up). */
    fun apply(context: Context, force: Boolean = false) {
        app = context.applicationContext
        val cfg = VoiceAssistant.config(context)
        // the same server, room and certificate check, still following: left connected (another setting saved)
        val key = listOf(cfg.provider, cfg.server, cfg.room, cfg.tlsVerify, cfg.serverCa).joinToString("\n")
        if (!force && key == appliedKey && follower?.isAlive == true) return
        appliedKey = key
        val gen = synchronized(this) { ++generation }
        call?.cancel()
        if (cfg.provider != OhpanelVoice.id || OhpanelVoice.problem(cfg) != null) { _timers.value = emptyList(); return }
        follower = thread(name = "OHpanel.Timers", isDaemon = true) { follow(gen) }
    }

    private fun follow(gen: Int) {
        while (gen == generation) {
            val ctx = app ?: return
            val cfg = VoiceAssistant.config(ctx)
            var wait = RETRY_MS
            try {
                val c = OhpanelVoice.streamClient(cfg).newCall(OhpanelVoice.events(cfg, cfg.room))
                call = c
                if (gen != generation) { c.cancel(); return }
                c.execute().use { r ->
                    if (r.code == 401 || r.code == 403) { wait = REFUSED_RETRY_MS; throw IllegalStateException("not let in (HTTP ${r.code})") }
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    Log.i(TAG, "following the timers")
                    canExtend.value = true   // asked anew: the server may be a newer one now
                    val src = r.body?.source() ?: throw IllegalStateException("no body")
                    val data = StringBuilder()
                    while (gen == generation) {
                        val line = src.readUtf8Line() ?: break
                        when {
                            line.startsWith("data:") -> data.append(line.removePrefix("data:").trimStart())
                            line.isEmpty() && data.isNotEmpty() -> { event(data.toString()); data.setLength(0) }
                        }
                    }
                }
            } catch (e: Exception) {
                if (gen != generation) return
                Log.w(TAG, "events: ${e.message}")
            }
            if (gen != generation) return
            Thread.sleep(wait)
        }
    }

    private fun event(json: String) {
        val j = runCatching { JSONObject(json) }.getOrNull() ?: return
        when (j.optString("type")) {
            "timers" -> {
                if (j.has("now")) offsetMs = (j.getDouble("now") * 1000).toLong() - SystemClock.elapsedRealtime()
                val list = j.optJSONArray("timers") ?: return
                _timers.value = (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::timer) }
                    .filter { it.id !in stopping }.sortedBy { it.due }
                val ringingNow = _timers.value.filter { it.ringing }.map { it.id }.toSet()
                toAnnounce.keys.retainAll(ringingNow)
                // one running again (+5 min): its next ringing counts from then, not from this one
                ringingSince.keys.retainAll(ringingNow)
                if (_timers.value.any { it.ringing }) ring()
            }
            "timer_done" -> {
                val t = j.optJSONObject("timer")?.let(::timer) ?: return
                if (t.id in stopping) return
                if (j.optBoolean("ring")) {
                    if (t.announce.isNotEmpty()) toAnnounce[t.id] = t.announce
                    // the list with it ringing comes too; rung at once all the same
                    _timers.value = (_timers.value.filter { it.id != t.id } + t.copy(ringing = true)).sortedBy { it.due }
                    ring()
                } else if (t.announce.isNotEmpty()) thread(name = "OHpanel.TimerSay") {
                    // after what the assistant says now (a minute at most)
                    val until = System.currentTimeMillis() + 60_000
                    while (!assistantIdle() && System.currentTimeMillis() < until) Thread.sleep(300)
                    say(t.announce)
                }
            }
        }
    }

    private fun timer(o: JSONObject) = Timer(o.optString("id"), o.optString("label"), (o.optDouble("due", 0.0) * 1000).toLong(),
        o.optString("state") == "ringing", o.optString("announce"), (o.optDouble("created", 0.0) * 1000).toLong())

    /** How long it has rung here, ms; 0 while it does not. */
    fun ringingFor(id: String): Long = ringingSince[id]?.let { SystemClock.elapsedRealtime() - it } ?: 0L

    /** Longer by [seconds]: a ringing one rings again that much later (as "noch 5 Minuten"). */
    fun extend(id: String, seconds: Int) {
        val ctx = app ?: return
        thread(name = "OHpanel.TimerExtend") {
            runCatching { OhpanelVoice.extendTimer(VoiceAssistant.config(ctx), id, seconds) }
                .onSuccess { if (it == OhpanelVoice.Extended.UNSUPPORTED) { Log.w(TAG, "the voice server cannot make timers longer"); canExtend.value = false } }
                .onFailure { Log.w(TAG, "extend $id: ${it.message}") }
        }
    }

    /**
     * Stopped (the overlay's button, or "Hey Genie" with nothing said after it while ringing): a ringing one, or a
     * running one cancelled. At once here; the server told, again and again while it cannot be reached (a restart):
     * meanwhile its lists do not bring it back.
     */
    fun stop(id: String) {
        val ctx = app ?: return
        stopping += id
        _timers.value = _timers.value.filter { it.id != id }
        toAnnounce.remove(id)
        thread(name = "OHpanel.TimerStop") {
            for (attempt in 0 until 60) {
                val ok = runCatching { OhpanelVoice.stopTimer(VoiceAssistant.config(ctx), id); true }
                    .onFailure { Log.w(TAG, "stop $id: ${it.message}") }.getOrDefault(false)
                if (ok) break
                Thread.sleep(5000)
            }
            stopping -= id
        }
    }

    /** Every ringing one stopped. */
    fun stopRinging() = _timers.value.filter { it.ringing }.forEach { stop(it.id) }

    fun isRinging() = ringing()

    private val STOP_WORDS = setOf("stopp", "stop", "stoppe", "stoppen", "halt", "ruhe", "still", "ok",
        "okay", "danke", "genug", "schluss", "ende", "beenden", "abbrechen", "quiet", "enough", "thanks", "cancel", "dismiss")

    /** these stop only with nothing else named than the timer: "Timer aus", not "Licht aus" */
    private val OFF_WORDS = setOf("aus", "ausmachen", "ausschalten", "off")
    private val WITH_OFF = setOf("timer", "wecker", "alarm", "den", "der", "das", "ihn", "es", "bitte", "mach", "mache", "schalte",
        "turn", "switch", "the", "it", "please")

    /** A short sentence with a stop word ("Stopp", "Okay danke", "Timer aus"); not "noch 5 Minuten", not "Licht aus". */
    fun isStop(transcript: String): Boolean {
        val words = transcript.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 4 || words.any { it == "noch" || it.any(Char::isDigit) }) return false
        if (words.any { it in OFF_WORDS }) return words.all { it in OFF_WORDS || it in WITH_OFF || it in STOP_WORDS }
        return words.any { it in STOP_WORDS }
    }

    private fun ringing() = _timers.value.any { it.ringing }

    /** The ringing: while a timer rings, its announcement once, then the alarm -- waiting while the assistant is busy. */
    @Synchronized private fun ring() {
        if (ringer?.isAlive == true) return
        ringer = thread(name = "OHpanel.TimerRing", isDaemon = true) {
            Log.i(TAG, "ringing")
            var round = 0
            while (ringing()) {
                // rung long enough: stopped, as the Stop button does (the server told)
                val now = SystemClock.elapsedRealtime()
                val max = ringMax(app ?: break) * 60_000L
                for (t in _timers.value.filter { it.ringing }) {
                    val since = ringingSince.getOrPut(t.id) { now }
                    if (now - since >= max) { Log.i(TAG, "${t.id} rang ${max / 60_000} min: stopped"); stop(t.id) }
                }
                ringingSince.keys.retainAll(_timers.value.filter { it.ringing }.map { it.id }.toSet())
                if (!ringing()) break
                if (!assistantIdle()) { Thread.sleep(300); continue }
                val say = toAnnounce.entries.firstOrNull()
                // heard, not shown: the ringing screen shows it, the genie would cover it
                if (say != null) { toAnnounce.remove(say.key); say(say.value, quiet = true); continue }
                val ctx = app ?: break
                val sound = sound(ctx)
                val pcm = TimerSounds.round(sound.name)
                Player.playPcm(pcm, TimerSounds.RATE, sound.volume(round++))
                val until = System.currentTimeMillis() + pcm.size * 1000L / TimerSounds.RATE + ALARM_PAUSE_MS
                while (System.currentTimeMillis() < until && ringing() && assistantIdle()) Thread.sleep(100)
            }
            // stopped while the alarm played: cut off (never the assistant's speech)
            if (assistantIdle()) Player.stop()
            Log.i(TAG, "ringing stopped")
        }
    }

    /** The sound as set (prefs "voice": timer_sound, timer_volume, timer_rising). */
    data class SoundSet(val name: String, val volume: Int, val rising: Boolean) {
        /** rising: from a third of it, louder each round */
        fun volume(round: Int) = if (rising) (volume * (0.35 + 0.15 * round)).toInt().coerceAtMost(volume) else volume
    }

    /** timer_ring_max: minutes a timer rings at most */
    fun ringMax(context: Context): Int = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        .getInt("timer_ring_max", RING_MAX_DEFAULT).takeIf { it in RING_MAX } ?: RING_MAX_DEFAULT

    fun sound(context: Context): SoundSet = context.getSharedPreferences("voice", Context.MODE_PRIVATE).let {
        SoundSet(it.getString("timer_sound", TimerSounds.DEFAULT).orEmpty().takeIf { n -> n in TimerSounds.ALL } ?: TimerSounds.DEFAULT,
            it.getInt("timer_volume", 80), it.getBoolean("timer_rising", true))
    }

    /** One round of [name] at [volume] (the web page's ▶). */
    fun preview(name: String, volume: Int) = Player.playPcm(TimerSounds.round(name), TimerSounds.RATE, volume)

    private fun assistantIdle() = VoiceAssistant.state.value.let { it is VoiceAssistant.State.Idle || it is VoiceAssistant.State.Told }

    /** [text] in the panel's voice, shown as the assistant's answer is; returns once spoken. */
    private fun say(text: String, quiet: Boolean = false) {
        val ctx = app ?: return
        val done = CountDownLatch(1)
        runCatching { VoiceAssistant.announce(ctx, text, quiet) { done.countDown() } }
            .onFailure { Log.w(TAG, "announce", it); done.countDown() }
        done.await()
    }
}
