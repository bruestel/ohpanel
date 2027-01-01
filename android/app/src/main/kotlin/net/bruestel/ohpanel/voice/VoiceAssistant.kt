package net.bruestel.ohpanel.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.settings.DeviceSettings
import net.bruestel.ohpanel.sound.Player
import net.bruestel.ohpanel.sound.Sound
import net.bruestel.ohpanel.voice.wake.WakeWord
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * The voice assistant on the panel: its wake word (WakeWord; or the web page) has it listen, the end of what is said is
 * found on the panel: Silero VAD ([SileroVad]) tells speech from music, a TV or noise under it; the level besides (the
 * audio HAL gives digital silence between words; and the level alone where the VAD's weights are missing). The speech goes as WAV to the
 * provider chosen ([VoiceProvider]: so far one's own voice server, [OhpanelVoice]), its answer is played as it comes;
 * an answer that asks back has it listen again. Set up in prefs "voice"; without a provider, or one not set up, off.
 */
object VoiceAssistant {
    private const val TAG = "OHpanel.Voice"
    private const val PREFS = "voice"
    private const val RATE = 16000
    private const val FRAME = RATE / 20                 // 50 ms
    private const val START_LEVEL = 400.0              // RMS that counts as speech
    private const val SILENCE_LEVEL = 150.0
    private const val END_SILENCE_FRAMES = 11          // 0.55 s quiet after speech: the sentence is over
    private const val NO_SPEECH_FRAMES = 120           // 6 s without a word: given up
    /** Silero's own thresholds: speech from this probability on, no longer speech below the lower one */
    private const val VAD_SPEECH = 0.5f
    private const val VAD_QUIET = 0.35f
    /** understood (the server's "heard"): two short rising notes, quiet -- the answer is on its way (heard_tone) */
    private val HEARD_TONE = listOf(Sound.Note(660, 55, 30), Sound.Note(0, 25), Sound.Note(880, 70, 30))
    /** still waiting for the answer: a soft tick now and then (wait_tone) */
    private val WAIT_TICK = listOf(Sound.Note(523, 40, 15))
    private const val WAIT_FIRST_MS = 1500L
    private const val WAIT_EVERY_MS = 1200L
    val HEARD_TONES = listOf("off", "short", "genie")
    val WAIT_TONES = listOf("off", "quiet", "breath", "sparkle", "musicbox")
    private const val MAX_FRAMES = 240                 // 12 s at most
    private const val PREROLL_FRAMES = 6               // 0.3 s before the first loud frame kept
    // the start tone plays once the microphone runs (speaker and microphone share the codec: a tone before the
    // recording started disturbed what came after); its time and its echo are not listened to
    private const val TONE_FRAMES = 8                  // 0.4 s
    /** a notice (nothing heard, a failure) and an answer without speech stay this long */
    private const val NOTICE_MS = 4000L
    private const val ANNOUNCE_WAIT_MS = 60_000L
    private const val SILENT_REPLY_MS = 8000L

    /** What went wrong or what to tell, in the panel's language on its screen (VoiceTexts). */
    enum class Notice { NOTHING_HEARD, MIC_BUSY, MIC_FAILED, SERVER_UNREACHABLE, SERVER_FAILED }

    sealed interface State {
        data object Idle : State
        /** [prompt]: listening for the answer to the reply that asked back (shown meanwhile) */
        data class Listening(val level: Float, val prompt: String? = null) : State
        data class Thinking(val transcript: String? = null) : State
        /** [language]: the answer's ("de", "en", ...; empty: not told) */
        /** [done]: commands sent, none failed (the genie is glad); [quiet]: heard only, nothing on the screen (a
         *  ringing timer's announcement: its screen shows it already) */
        data class Speaking(val transcript: String, val reply: String, val language: String = "", val persona: String = "",
                            val done: Boolean = false, val quiet: Boolean = false) : State
        data class Told(val notice: Notice) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled
    private val _showText = MutableStateFlow(false)
    /** the server's answers shown as text on the screen too (show_text; off: only heard) */
    val showText: StateFlow<Boolean> = _showText
    private val _showTranscript = MutableStateFlow(false)
    /** what was understood shown as text on the screen (show_transcript; off: not shown) */
    val showTranscript: StateFlow<Boolean> = _showTranscript
    private val _showStatus = MutableStateFlow(false)
    /** what it is doing shown in words ("I'm listening …", "One moment …"; show_status; off: the glow alone) */
    val showStatus: StateFlow<Boolean> = _showStatus

    @Volatile private var stopListening = false
    /** listening for an answer to a question back given up (a touch): nothing sent */
    @Volatile private var cancelled = false
    /** the reply asks back: listened again this many times in a row at most (no loop) */
    private const val MAX_FOLLOW_UPS = 3

    const val MAX_CONTEXT = 500
    val TLS_VERIFY = listOf("full", "chain", "none")

    /** the sentence the panel's voice is tried with when none is given: plain, no character's words */
    const val SAMPLE = "The living room light is on now."
    const val MAX_SAMPLE = 300

    /**
     * [provider] empty: none, the assistant off. The rest as the provider takes it ([OhpanelVoice]: all of it);
     * [voice] and [speaker] empty: the provider's own. [voices]: one voice for each other language (a comma list), for
     * an answer in the language spoken.
     */
    data class Config(val provider: String, val server: String, val room: String, val volume: Int, val context: String,
                      val voice: String = "", val speaker: String = "", val voices: String = "", val persona: String = "",
                      /** the voice server's own CA, paired with (ServerTrust): trusted for it besides the system's */
                      val serverCa: String = "",
                      /** what is checked of an https server's certificate: full, chain, none (OhpanelVoice) */
                      val tlsVerify: String = "full")

    fun config(context: Context): Config {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val server = p.getString("server", "").orEmpty()
        // stored before there was a choice: a server set is one's own voice server
        val provider = p.getString("provider", null) ?: if (server.isNotEmpty()) OhpanelVoice.id else ""
        return Config(provider, server, p.getString("room", "").orEmpty(), p.getInt("volume", 80),
            p.getString("context", "").orEmpty(), p.getString("voice", "").orEmpty(), p.getString("speaker", "").orEmpty(),
            p.getString("voices", "").orEmpty(), p.getString("persona", "").orEmpty(), p.getString("server_ca", "").orEmpty(),
            p.getString("tls_verify", "full").orEmpty().takeIf { it in TLS_VERIFY } ?: "full")
    }

    fun configJson(context: Context): JsonObject = config(context).let {
        buildJsonObject {
            put("provider", it.provider)
            put("server", it.server); put("room", it.room); put("volume", it.volume); put("context", it.context)
            put("voice", it.voice); put("speaker", it.speaker); put("voices", it.voices); put("persona", it.persona)
            put("server_ca", it.serverCa); put("tls_verify", it.tlsVerify)
            ServerTrust.describe(it.serverCa)?.let { ca -> put("server_ca_sha256", ca.sha256); put("server_ca_subject", ca.subject) }
        }.let { j -> JsonObject(j + WakeWord.config(context).let { w ->
            buildJsonObject { put("wake_word", w.model); put("wake_word_effective", WakeWord.effective(context, w.model)); put("wake_sensitivity", w.sensitivity) } } +
            VoiceGlow.look(context).let { g -> buildJsonObject {
                put("glow_effect", g.effect); put("glow_color", g.color)
                put("glow_state_colors", g.stateColors); put("glow_darken", g.darken)
                put("glow_thinking_color", g.thinkingColor); put("glow_speaking_color", g.speakingColor)
            } } + VoiceTimers.sound(context).let { t -> buildJsonObject {
                put("timer_sound", t.name); put("timer_volume", t.volume); put("timer_rising", t.rising)
                put("timer_ring_max", VoiceTimers.ringMax(context))
            } } + buildJsonObject {
                put("show_text", context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_text", false))
                put("show_transcript", context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_transcript", false))
                put("show_status", context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_status", false))
                put("heard_tone", heardTone(context)); put("wait_tone", waitTone(context))
                put("tone_volume", toneVolume(context))
                put("say_item", context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("say_item", "").orEmpty())
            }) }
    }

    /** The providers to choose from: [{id, title}]. */
    fun providersJson(): JsonArray = JsonArray(VoiceProvider.ALL.map { buildJsonObject { put("id", it.id); put("title", it.title) } })

    /** The provider chosen and set up, or why not. */
    private fun ready(cfg: Config): VoiceProvider {
        val p = VoiceProvider.of(cfg.provider) ?: throw IllegalStateException("no voice assistant provider chosen")
        p.problem(cfg)?.let { throw IllegalStateException(it) }
        return p
    }

    /** The CA the https voice server at [server] shows, to be confirmed by its fingerprint: {pem, sha256, subject, not_after}. */
    fun fetchServerCa(server: String): JsonObject = ServerTrust.fetch(server.trim().trimEnd('/')).let { ca ->
        buildJsonObject { put("pem", ca.pem); put("sha256", ca.sha256); put("subject", ca.subject); put("not_after", ca.notAfter / 1000) }
    }

    /** Why these would not do, or null -- nothing stored (a backup is checked whole first). */
    fun problem(provider: String?, server: String?, volume: Int?, context: String? = null): String? {
        if (provider != null && provider.isNotEmpty() && VoiceProvider.of(provider) == null)
            return "provider: one of ${VoiceProvider.ALL.joinToString { it.id }} or none"
        val s = server?.trim()?.trimEnd('/')
        if (s != null && s.isNotEmpty() && !Regex("^https://[^/\\s?#]+$").matches(s)) return "server: https://host:port"
        if (volume != null && volume !in 0..100) return "volume: 0 to 100"
        if (context != null && context.trim().length > MAX_CONTEXT) return "context: $MAX_CONTEXT characters at most"
        return null
    }

    /** Null when stored, else why not. */
    fun setConfig(context: Context, provider: String?, server: String?, room: String?, volume: Int?,
                  contextText: String? = null, voice: String? = null, speaker: String? = null,
                  wakeWord: String? = null, wakeSensitivity: String? = null,
                  glowEffect: String? = null, glowColor: String? = null,
                  glowStateColors: Boolean? = null, glowDim: Boolean? = null, voices: String? = null,
                  persona: String? = null, serverCa: String? = null, tlsVerify: String? = null,
                  timerSound: String? = null, timerVolume: Int? = null, timerRising: Boolean? = null,
                  showText: Boolean? = null, glowThinkingColor: String? = null, glowSpeakingColor: String? = null,
                  showTranscript: Boolean? = null, sayItem: String? = null,
                  showStatus: Boolean? = null, heardTone: String? = null, waitTone: String? = null,
                  timerRingMax: Int? = null, glowDarken: String? = null, toneVolume: Int? = null): String? {
        if (toneVolume != null && toneVolume !in 0..100) return "tone_volume: 0 to 100"
        if (timerRingMax != null && timerRingMax !in VoiceTimers.RING_MAX) return "timer_ring_max: ${VoiceTimers.RING_MAX.joinToString()} (minutes)"
        if (heardTone != null && heardTone !in HEARD_TONES) return "heard_tone: ${HEARD_TONES.joinToString()}"
        if (waitTone != null && waitTone !in WAIT_TONES) return "wait_tone: ${WAIT_TONES.joinToString()}"
        if (sayItem != null && sayItem.isNotBlank() && !net.bruestel.ohpanel.openhab.OpenhabClient.validName(sayItem.trim()))
            return "say_item: an item's name"
        if (timerSound != null && timerSound !in TimerSounds.ALL) return "timer_sound: ${TimerSounds.ALL.keys.joinToString()}"
        if (timerVolume != null && timerVolume !in 0..100) return "timer_volume: 0 to 100"
        if (tlsVerify != null && tlsVerify !in TLS_VERIFY) return "tls_verify: ${TLS_VERIFY.joinToString()}"
        problem(provider, server, volume, contextText)?.let { return it }
        // as stored (another card's save sends it back): not checked again, a model gone kept for when it is back
        val newWake = wakeWord?.takeIf { it.trim() != WakeWord.config(context).model }
        WakeWord.problem(context, newWake?.trim(), wakeSensitivity)?.let { return it }
        VoiceGlow.problem(glowEffect, glowColor?.trim(), glowThinkingColor?.trim(), glowSpeakingColor?.trim(), glowDarken)?.let { return it }
        if (voice != null && !Regex("^[A-Za-z0-9_.-]{0,64}$").matches(voice.trim())) return "voice: a voice's name"
        if (speaker != null && speaker.trim().length > 64) return "speaker: 64 characters at most"
        if (serverCa != null && serverCa.isNotBlank() && ServerTrust.parse(serverCa) == null) return "server_ca: a certificate (PEM)"
        if (persona != null && !Regex("^[A-Za-z0-9_.-]{0,64}$").matches(persona.trim())) return "persona: a character's name"
        if (voices != null && !Regex("^[A-Za-z0-9_.,-]{0,1000}$").matches(voices.replace(" ", ""))) return "voices: voices' names, comma separated"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            provider?.let { putString("provider", it.trim()) }
            voice?.let { putString("voice", it.trim()) }
            speaker?.let { putString("speaker", it.trim()) }
            persona?.let { putString("persona", it.trim()) }
            serverCa?.let { putString("server_ca", it.trim()) }
            tlsVerify?.let { putString("tls_verify", it) }
            voices?.let { putString("voices", it.replace(" ", "").split(',').filter { v -> v.isNotEmpty() }.joinToString(",")) }
            server?.let { putString("server", it.trim().trimEnd('/')) }
            room?.let { putString("room", it.trim()) }
            volume?.let { putInt("volume", it) }
            contextText?.let { putString("context", it.trim()) }
            wakeWord?.let { putString("wake_word", it.split(',').map { w -> w.trim() }.filter { w -> w.isNotEmpty() }.distinct().joinToString(",")) }
            wakeSensitivity?.let { putString("wake_sensitivity", it) }
            glowEffect?.let { putString("glow_effect", it) }
            glowColor?.let { putString("glow_color", it.trim().uppercase()) }
            glowStateColors?.let { putBoolean("glow_state_colors", it) }
            // glow_dim (a backup from before): on, strong; off, as it comes (auto)
            (glowDarken ?: if (glowDim == true) "strong" else null)?.let { putString("glow_darken", it) }
            glowThinkingColor?.let { putString("glow_thinking_color", it.trim().uppercase()) }
            glowSpeakingColor?.let { putString("glow_speaking_color", it.trim().uppercase()) }
            timerSound?.let { putString("timer_sound", it) }
            timerVolume?.let { putInt("timer_volume", it) }
            timerRising?.let { putBoolean("timer_rising", it) }
            timerRingMax?.let { putInt("timer_ring_max", it) }
            showText?.let { putBoolean("show_text", it) }
            showTranscript?.let { putBoolean("show_transcript", it) }
            sayItem?.let { putString("say_item", it.trim()) }
            showStatus?.let { putBoolean("show_status", it) }
            heardTone?.let { putString("heard_tone", it) }
            waitTone?.let { putString("wait_tone", it) }
            toneVolume?.let { putInt("tone_volume", it) }
        }.commit()
        load(context)
        return null
    }

    /** The provider's health: {ok, ...}, or why it did not answer. */
    fun health(context: Context): JsonObject {
        val cfg = config(context)
        val p = VoiceProvider.of(cfg.provider)
            ?: return buildJsonObject { put("ok", false); put("error", "no provider chosen") }
        val h = p.health(cfg)
        if (p !== OhpanelVoice) return h
        // the panel's token there: "ok", "none", "refused" or "revoked" (let in on the server: Security → Panels)
        return JsonObject(h + buildJsonObject { put("token", OhpanelVoice.tokenStatus(cfg)) })
    }

    /**
     * Pairing with the voice server (the web page's "Pair"): its status ("pending": approve the code on the voice
     * server; "ok": a server from before approval let it in at once). Approved, the timers followed anew.
     */
    fun pair(context: Context): String = config(context).let { cfg ->
        if (cfg.provider != OhpanelVoice.id) return "none"
        val app = context.applicationContext
        OhpanelVoice.pair(cfg) { VoiceTimers.apply(app, force = true) }
    }

    /** Pairing as it stands: {token, code?, left? (s)}. */
    fun pairing(context: Context): JsonObject = buildJsonObject {
        val cfg = config(context)
        val s = if (cfg.provider == OhpanelVoice.id) OhpanelVoice.tokenStatus(cfg) else "none"
        put("token", s)
        VoiceToken.pairing?.takeIf { s == "pending" }?.let {
            put("code", it.code)
            put("left", ((it.expires - System.currentTimeMillis()) / 1000).coerceAtLeast(0))
        }
    }


    /**
     * The panel's voice tried (the web page's ▶): [text] (empty: [SAMPLE]) spoken by the provider as it answers this
     * panel -- the voice server's voice and character for it -- and played at the panel's volume. The voice used.
     */
    fun preview(context: Context, text: String): String {
        val cfg = config(context)
        val (speech, used) = ready(cfg).speak(cfg, text.trim().ifEmpty { SAMPLE }.take(MAX_SAMPLE), "", "")
        Player.playPieces(speech.rate, cfg.volume, speech::next) { speech.close() }
        return used
    }

    /** [text] spoken by the provider, in a plain voice without a character, whole: samples and rate. Fails without a provider. */
    fun spoken(context: Context, text: String): Pair<ShortArray, Int> {
        val cfg = config(context)
        ready(cfg).speak(cfg, text, "", "", neutral = true).first.use { s ->
            val parts = generateSequence { s.next() }.toList()
            val all = ShortArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) { p.copyInto(all, at); at += p.size }
            return all to s.rate
        }
    }

    /** What the panel does now, for the web interface. */
    fun stateJson(): JsonObject = buildJsonObject {
        when (val s = _state.value) {
            is State.Idle -> put("state", "idle")
            is State.Listening -> { put("state", "listening"); put("level", s.level); s.prompt?.let { put("prompt", it) } }
            is State.Thinking -> put("state", "thinking")
            is State.Speaking -> { put("state", "speaking"); put("transcript", s.transcript); put("reply", s.reply); put("language", s.language); put("persona", s.persona) }
            is State.Told -> { put("state", "told"); put("notice", s.notice.name.lowercase()) }
        }
    }

    /** The wipe: no provider, the button gone. */
    fun reset(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit().also { VoiceToken.forget(); load(context) }

    /** As stored: the assistant on or off, the wake word listened for or not. */
    fun load(context: Context) {
        val cfg = config(context)
        _enabled.value = VoiceProvider.of(cfg.provider)?.problem(cfg) == null
        _showText.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_text", false)
        _showTranscript.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_transcript", false)
        _showStatus.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("show_status", false)
        SayItem.apply(context)
        appContext = context.applicationContext
        VoiceToken.init(context)
        WakeWord.apply(context)
        VoiceTimers.apply(context)
    }

    /**
     * [text] spoken in the panel's voice (a timer's announcement: the provider's speech only, no model), shown as an
     * answer is, off the main thread -- [quiet]: heard only, the glow and the genie not shown; [onDone] once spoken or cut off (a touch).
     */
    fun announce(context: Context, text: String, quiet: Boolean = false, onDone: () -> Unit) {
        val cfg = config(context)
        val (speech, _) = ready(cfg).speak(cfg, text, cfg.voice, cfg.speaker)
        val speaking = State.Speaking("", text, quiet = quiet)
        // made ready meanwhile, the assistant may have begun to listen (or another announcement to speak): after that,
        // a minute at most
        val until = SystemClock.elapsedRealtime() + ANNOUNCE_WAIT_MS
        while (true) {
            val now = _state.value
            if ((now is State.Idle || now is State.Told) && _state.compareAndSet(now, speaking)) break
            if (SystemClock.elapsedRealtime() > until) { _state.value = speaking; break }
            Thread.sleep(200)
        }
        Player.playPieces(speech.rate, cfg.volume, speech::next) { speech.close(); _state.compareAndSet(speaking, State.Idle); onDone() }
    }

    /** The wake word heard: listens, unless the assistant is busy already. [detection]: told what came of it. */
    fun wake(context: Context, detection: WakeWord.Detection? = null) {
        if (_state.value is State.Idle || _state.value is State.Told) start(context.applicationContext, detection)
        else detection?.outcome("busy")
    }

    /** The web page's "Listen": listens; while listening, ends it (what was said goes); while answering, stops it. */
    fun tap(context: Context) {
        when (val s = _state.value) {
            is State.Listening -> if (s.prompt != null) cancel() else stopListening = true
            is State.Thinking -> {}
            is State.Speaking -> { Player.stop(); _state.value = State.Idle }
            else -> start(context.applicationContext)
        }
    }

    /**
     * The screen touched (any app's, ScreenKeeper sees it): listening for the answer to a question back is given up,
     * and an answer being spoken stops.
     */
    fun touched() {
        when (val s = _state.value) {
            is State.Listening -> if (s.prompt != null) cancel()
            is State.Speaking -> { Player.stop(); _state.compareAndSet(s, State.Idle) }
            else -> {}
        }
    }

    private fun cancel() { cancelled = true; stopListening = true }

    /** A notice, gone again after a while unless something else came meanwhile. */
    private fun tell(n: Notice) {
        val told = State.Told(n)
        _state.value = told
        thread(name = "OHpanel.VoiceNotice") {
            Thread.sleep(NOTICE_MS)
            _state.compareAndSet(told, State.Idle)
        }
    }

    /**
     * Listens, asks the provider, speaks its answer as it comes; when the answer asks back, listens again (the
     * question shown, a start tone as before), [MAX_FOLLOW_UPS] times in a row at most -- nothing heard then ends it
     * quietly.
     */
    private fun start(context: Context, detection: WakeWord.Detection? = null) {
        val cfg = config(context)
        val provider = runCatching { ready(cfg) }.getOrNull() ?: return run { detection?.outcome("not_set_up") }
        if (!MicRecorder.busy.compareAndSet(false, true)) { detection?.outcome("mic_busy"); return tell(Notice.MIC_BUSY) }
        stopListening = false
        cancelled = false
        _state.value = State.Listening(0f)
        val panel = DeviceSettings(context).name
        // the connection opened while the panel listens: no handshake when the sentence goes
        thread(name = "OHpanel.VoiceWarm") { provider.warm(cfg) }
        // the wake word's recording, still running: what follows the word is heard with no gap
        var handed = WakeWord.takeHandover()
        thread(name = "OHpanel.Voice") {
            var micHeld = true
            var prompt: String? = null
            var followUps = 0
            try {
                while (true) {
                    val rec = handed.also { handed = null }
                    if (rec == null) WakeWord.yieldMic()
                    if (MicRecorder.grant(context) != null) { rec?.release(); detection?.outcome("mic_failed"); return@thread tell(Notice.MIC_FAILED) }
                    // a timer ringing: no tone and nothing skipped -- "Stopp" may come right after the word
                    val ringing = VoiceTimers.isRinging()
                    if (ringing) Player.stop()
                    val pcm = listen(prompt, rec, tone = !ringing) {
                        Player.play(listOf(Sound.Note(880, 60, 60), Sound.Note(0, 30), Sound.Note(1320, 60, 60)), cfg.volume)
                    }
                    MicRecorder.busy.set(false)
                    micHeld = false
                    if (pcm == null || cancelled) {
                        Log.i(TAG, if (cancelled) "listening given up" else "nothing heard")
                        detection?.outcome(if (cancelled) "cancelled" else "nothing")
                        // a timer ringing and only "Hey Genie" said (or the rest lost under its sound): it stops
                        if (!cancelled && prompt == null && VoiceTimers.isRinging()) {
                            Log.i(TAG, "nothing heard while a timer rings: stopped")
                            VoiceTimers.stopRinging()
                            _state.value = State.Idle
                            return@thread
                        }
                        // after a question back: quietly, nothing sent
                        if (prompt != null || cancelled) _state.value = State.Idle else tell(Notice.NOTHING_HEARD)
                        return@thread
                    }
                    _state.value = State.Thinking()
                    val ringingAsked = prompt == null && VoiceTimers.isRinging()
                    // the answer's head there (or a failure): the waiting tick stops
                    val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                    val waitPlayed = java.util.concurrent.atomic.AtomicBoolean(false)
                    val answer = try {
                        provider.ask(cfg, panel, Wav.write(pcm, RATE)) { heard ->
                            // what was understood shown at once, the answer still being thought
                            if (heard.isNotBlank()) _state.compareAndSet(State.Thinking(), State.Thinking(heard))
                            detection?.outcome(if (heard.isBlank()) "not_understood" else "heard", heard.takeIf { it.isNotBlank() })
                            // understood (not nothing: that has its own sound): a short tone; and, as set, a soft tick
                            // while the answer is still to come. At volume 0 none: one unheard would still cut off
                            // what else plays (a doorbell's melody)
                            if (heard.isNotBlank() && !ringingAsked && toneVolume(context) > 0) {
                                when (heardTone(context)) {
                                    "short" -> Player.play(HEARD_TONE, toneVolume(context))
                                    "genie" -> Player.playPcm(TimerSounds.genie, TimerSounds.RATE, toneVolume(context))
                                }
                                val wait = waitTone(context)
                                if (wait != "off") thread(name = "OHpanel.VoiceWait", isDaemon = true) {
                                    var next = System.currentTimeMillis() + WAIT_FIRST_MS
                                    var round = 0
                                    while (!answered.get()) {
                                        if (System.currentTimeMillis() >= next) {
                                            waitPlayed.set(true)
                                            playWait(wait, round++, toneVolume(context))
                                            next += if (wait == "quiet") WAIT_EVERY_MS else TimerSounds.waitEvery(wait)
                                        }
                                        Thread.sleep(50)
                                    }
                                }
                            }
                            // a timer ringing and "Stopp" (or nothing understood): stopped already now
                            if (ringingAsked && (heard.isBlank() || VoiceTimers.isStop(heard))) {
                                Log.i(TAG, "while a timer rings, heard: \"$heard\"")
                                VoiceTimers.stopRinging()
                            }
                        }
                    } catch (e: IOException) {
                        Log.w(TAG, "voice assistant provider not reachable", e)
                        detection?.outcome("unreachable")
                        return@thread tell(Notice.SERVER_UNREACHABLE)
                    } finally {
                        answered.set(true)
                        // a waiting sound still sounding: gone before the answer is heard
                        if (waitPlayed.get()) Player.stop()
                    }
                    detection?.outcome(if (answer.transcript.isBlank()) "not_understood" else "heard", answer.transcript.takeIf { it.isNotBlank() })
                    // a timer ringing and "Stopp" said -- or nothing understood: the user reacted to it -- stopped here
                    // at once, whatever the server makes of it
                    if (ringingAsked) {
                        Log.i(TAG, "while a timer rang: \"${answer.transcript}\"")
                        if (answer.transcript.isBlank() || VoiceTimers.isStop(answer.transcript)) {
                            VoiceTimers.stopRinging()
                            if (answer.transcript.isBlank()) { answer.speech?.close(); _state.value = State.Idle; return@thread }
                        }
                    }
                    val speaking = State.Speaking(answer.transcript, answer.reply, answer.language, answer.persona,
                        (answer.details.optJSONArray("commands")?.length() ?: 0) > 0 && (answer.details.optJSONArray("failed")?.length() ?: 0) == 0)
                    _state.value = speaking
                    val speech = answer.speech
                    Log.i(TAG, "answer${if (answer.expectReply) ", asking back" else ""}${if (speech == null) ", no speech" else ""}")
                    if (speech == null) {
                        // an answer without speech: its words shown a while (a question: until answered)
                        if (!answer.expectReply) {
                            Thread.sleep(SILENT_REPLY_MS)
                            _state.compareAndSet(speaking, State.Idle)
                            return@thread
                        }
                    } else {
                        val done = java.util.concurrent.CountDownLatch(1)
                        Player.playPieces(speech.rate, cfg.volume, speech::next) { speech.close(); done.countDown() }
                        done.await()
                    }
                    // stopped meanwhile (a touch), or nothing asked: done
                    if (_state.value != speaking) return@thread
                    if (!answer.expectReply || followUps >= MAX_FOLLOW_UPS) { _state.compareAndSet(speaking, State.Idle); return@thread }
                    followUps++
                    prompt = answer.reply
                    if (!MicRecorder.busy.compareAndSet(false, true)) { _state.compareAndSet(speaking, State.Idle); return@thread }
                    micHeld = true
                    stopListening = false
                    cancelled = false
                    _state.value = State.Listening(0f, prompt)
                    Log.i(TAG, "listening for the answer to the question back ($followUps)")
                }
            } catch (e: MicException) {
                Log.w(TAG, "microphone", e)
                detection?.outcome("mic_failed")
                tell(Notice.MIC_FAILED)
            } catch (e: Exception) {
                Log.w(TAG, "voice failed", e)
                detection?.outcome("failed")
                tell(Notice.SERVER_FAILED)
            } finally {
                handed?.let { runCatching { it.stop() }; it.release() }
                if (micHeld) MicRecorder.busy.set(false)
            }
        }
    }

    private class MicException(message: String) : Exception(message)

    /**
     * What is said, as PCM; null when nothing was (or listening was given up). [prompt]: the question it answers. [started] once the microphone runs (the start tone): that time
     * and its echo are not listened to.
     */
    @SuppressLint("MissingPermission")
    /** the app, for the VAD's weights (set by [load]) */
    @Volatile private var appContext: Context? = null
    /** the tone once understood: "short" (the default), "genie" (a spell's sparkle) or "off" */
    fun heardTone(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("heard_tone", "short")
        .takeIf { it in HEARD_TONES } ?: "short"
    /** the tone while the answer is awaited: "off" (the default) or "quiet" */
    fun waitTone(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("wait_tone", "off")
        .takeIf { it in WAIT_TONES } ?: "off"
    /** how loud these two are, whatever the speech's volume; as loud as it while none was set */
    fun toneVolume(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let { it.getInt("tone_volume", it.getInt("volume", 80)) }

    /** A tone played as it would be (the web page's ▶): "short", "genie", "tick"; [volume]: as set. False: none such. */
    fun previewTone(context: Context, name: String, volume: Int = toneVolume(context)): Boolean {
        when (name) {
            "short" -> Player.play(HEARD_TONE, volume)
            "genie" -> Player.playPcm(TimerSounds.genie, TimerSounds.RATE, volume)
            "tick", "quiet" -> Player.play(WAIT_TICK + Sound.Note(0, WAIT_EVERY_MS.toInt() - 40) + WAIT_TICK, volume)
            "breath", "sparkle", "musicbox" -> {
                // three rounds as they would come, their pauses between
                val gap = (TimerSounds.waitEvery(name) * TimerSounds.RATE / 1000).toInt()
                val out = ShortArray(gap * 2 + TimerSounds.waitRound(name, 2).size)
                for (r in 0 until 3) TimerSounds.waitRound(name, r).let { it.copyInto(out, r * gap, 0, minOf(it.size, out.size - r * gap)) }
                Player.playPcm(out, TimerSounds.RATE, volume)
            }
            else -> return false
        }
        return true
    }

    private fun playWait(name: String, round: Int, volume: Int) {
        if (name == "quiet") Player.play(WAIT_TICK, volume)
        else Player.playPcm(TimerSounds.waitRound(name, round), TimerSounds.RATE, volume)
    }

    @Volatile private var vad: SileroVad? = null
    @Volatile private var vadTried = false

    private fun vad(context: Context): SileroVad? {
        if (!vadTried) { vadTried = true; vad = SileroVad.load(context).also { if (it == null) Log.w(TAG, "Silero VAD not there: the level alone") } }
        return vad
    }

    private fun listen(prompt: String?, handed: AudioRecord? = null, tone: Boolean = true, started: () -> Unit): ShortArray? {
        val vad = appContext?.let { vad(it) }?.also { it.reset() }
        val chunk = FloatArray(SileroVad.CHUNK)
        var filled = 0
        var prob = 0f
        var vadNanos = 0L
        var vadRuns = 0
        val rec = handed ?: run {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE))
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw MicException("AudioRecord not initialized") }
        val frames = ArrayList<ShortArray>()
        var spoke = -1           // index of the first loud frame
        var quiet = 0
        var skipped = 0
        try {
            if (handed == null) rec.startRecording()
            if (tone) started()
            while (frames.size < MAX_FRAMES && !stopListening) {
                val f = ShortArray(FRAME)
                var got = 0
                while (got < FRAME) {
                    val n = rec.read(f, got, FRAME - got)
                    if (n < 0) throw MicException("read: $n")
                    got += n
                }
                if (tone && skipped < TONE_FRAMES) { skipped++; continue }   // the tone and its echo
                frames.add(f)
                var sq = 0.0
                for (s in f) sq += s.toDouble() * s
                val rms = sqrt(sq / FRAME)
                _state.value = State.Listening((rms / 4000.0).coerceIn(0.0, 1.0).toFloat(), prompt)
                // the VAD on each 512 samples as they fill: the newest probability counts
                if (vad != null) for (s in f) {
                    chunk[filled++] = s / 32768f
                    if (filled == SileroVad.CHUNK) {
                        val t0 = System.nanoTime()
                        prob = vad.process(chunk)
                        vadNanos += System.nanoTime() - t0; vadRuns++
                        filled = 0
                    }
                }
                val speech = if (vad != null) prob >= VAD_SPEECH && rms > SILENCE_LEVEL else rms > START_LEVEL
                if (spoke < 0) {
                    if (speech) spoke = frames.size - 1
                    else if (frames.size >= NO_SPEECH_FRAMES) return null
                } else {
                    // over: digital silence, or (the VAD) no speech any more -- music or noise going on
                    quiet = if (rms < SILENCE_LEVEL || (vad != null && prob < VAD_QUIET)) quiet + 1 else 0
                    // a timer ringing: a longer pause allowed ("Hey Genie … noch fünf Minuten"; its sound may start it)
                    if (quiet >= (if (tone) END_SILENCE_FRAMES else END_SILENCE_FRAMES * 2)) break
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            if (vadRuns > 0) Log.i(TAG, "listened ${frames.size * 50} ms, VAD ${vadNanos / vadRuns / 1000} µs a chunk")
        }
        if (spoke < 0) return null
        val from = maxOf(0, spoke - PREROLL_FRAMES)
        val kept = frames.subList(from, frames.size)
        return ShortArray(kept.size * FRAME).also { out -> kept.forEachIndexed { i, f -> f.copyInto(out, i * FRAME) } }
    }
}
