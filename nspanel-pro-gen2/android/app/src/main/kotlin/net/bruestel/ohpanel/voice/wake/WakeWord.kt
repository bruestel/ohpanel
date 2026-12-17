package net.bruestel.ohpanel.voice.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.voice.MicRecorder
import net.bruestel.ohpanel.voice.VoiceAssistant
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * The wake word: the panel listens all the time, on the panel alone, for a word that starts the voice assistant as its
 * web page's "Listen" does. microWakeWord's models (ESPHome's: streaming, quantized, for TFLite) on the features
 * [MicroFrontend] makes, as ESPHome's micro_wake_word runs them: every 10 ms 40 features, the model fed its stride of
 * them (3: every 30 ms), the mean of its last probabilities (sliding_window_size) against its probability_cutoff.
 *
 * The models: assets/wake/<id>.json + .tflite (ESPHome's micro-wake-word-models, v2), and one's own (trained later)
 * the same way in files/wake. Chosen in prefs "voice" (wake_word: the models' ids, comma separated, [MAX_WORDS] at
 * most, empty off; wake_sensitivity). Several: one microphone and one frontend, each model fed the same features in
 * turn (as ESPHome runs up to three) -- the first past its cutoff wakes.
 *
 * The microphone is the voice assistant's first: while it has it (MicRecorder.busy) or
 * the assistant is not idle (thinking, speaking: its own answer is not to wake it), this lets go of it.
 */
object WakeWord {
    private const val TAG = "OHpanel.Wake"
    private const val PREFS = "voice"
    /** after a start or a detection: the model's state settles first (ESPHome: 100 slices) */
    private const val SETTLE_FEATURES = 100
    private const val WAIT_MS = 200L

    /** low: fewer false wakes, a word said clearly; high: more readily, more false ones */
    val SENSITIVITIES = listOf("low", "normal", "high")
    /** the wake word while none was chosen (Off chosen: stored empty, stays off) */
    const val DEFAULT_MODEL = "hey_openhab"
    /** wake words listened for at once at most: each adds its false wakes */
    const val MAX_WORDS = 3

    class Model(val id: String, val wakeWord: String, val cutoff: Float, val window: Int, val builtIn: Boolean,
                val load: () -> ByteBuffer)

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    /** the recorder is open (the microphone held) */
    @Volatile private var holding = false
    @Volatile var detections = 0; private set
    @Volatile var lastDetection = 0L; private set
    /** the highest mean in the last seconds, for the web page (0..1) */
    @Volatile private var recentPeak = 0f
    @Volatile private var recentPeakAt = 0L
    @Volatile private var error: String? = null
    @Volatile private var chosen: List<Model> = emptyList()
    /** the word heard last */
    @Volatile private var lastWord: String? = null

    /**
     * A detection, for the web page (false wakes checked there): when, which word, how sure the model was against its
     * cutoff, and what came of it -- the assistant fills that in ([Detection.outcome]; what it understood, or nothing).
     */
    class Detection(val at: Long, val word: String, val score: Float, val cutoff: Float) {
        @Volatile var outcome: String? = null
        @Volatile var text: String? = null
        /** what came of it, once: the first one counts (a question back's answers are not this word's) */
        fun outcome(what: String, text: String? = null) {
            if (outcome != null) return
            this.text = text; outcome = what
            saveHistory()
        }
    }
    /** the last detections, the newest first; kept in files/wake_history.json across restarts */
    private val history = ArrayDeque<Detection>()
    private const val HISTORY = 30
    private const val HISTORY_FILE = "wake_history.json"
    @Volatile private var historyFile: File? = null

    /** The detections kept from before (once, the first time listening is set up). */
    private fun loadHistory(context: Context) {
        if (historyFile != null) return
        val f = File(context.filesDir, HISTORY_FILE)
        historyFile = f
        runCatching {
            if (!f.exists()) return
            val a = org.json.JSONArray(f.readText())
            synchronized(history) {
                history.clear()
                for (i in 0 until minOf(a.length(), HISTORY)) {
                    val o = a.getJSONObject(i)
                    history.addLast(Detection(o.getLong("at"), o.getString("word"), o.getDouble("score").toFloat(),
                        o.getDouble("cutoff").toFloat()).also { d ->
                        d.text = o.optString("text").ifEmpty { null }
                        // one cut short by a restart: nothing known of it
                        d.outcome = o.optString("outcome").ifEmpty { "unknown" }
                    })
                }
            }
        }.onFailure { Log.w(TAG, "wake history: ${it.message}") }
    }

    private fun saveHistory() {
        val f = historyFile ?: return
        runCatching {
            val a = org.json.JSONArray()
            synchronized(history) {
                for (d in history) a.put(JSONObject().apply {
                    put("at", d.at); put("word", d.word); put("score", d.score.toDouble()); put("cutoff", d.cutoff.toDouble())
                    d.outcome?.let { put("outcome", it) }
                    d.text?.let { put("text", it) }
                })
                // under the lock: two writes (a detection, an outcome) never mixed
                val tmp = File(f.parentFile, "$HISTORY_FILE.tmp")
                tmp.writeText(a.toString())
                tmp.renameTo(f)
            }
        }.onFailure { Log.w(TAG, "wake history: ${it.message}") }
    }

    // ---- the models
    fun models(context: Context): List<Model> {
        val out = ArrayList<Model>()
        runCatching { context.assets.list("wake") }.getOrNull().orEmpty().filter { it.endsWith(".json") }.sorted().forEach { f ->
            val id = f.removeSuffix(".json")
            runCatching {
                val j = JSONObject(context.assets.open("wake/$f").bufferedReader().readText())
                out += model(id, j, true) { direct(context.assets.open("wake/$id.tflite").readBytes()) }
            }.onFailure { Log.w(TAG, "model $f", it) }
        }
        File(context.filesDir, "wake").listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            val id = f.name.removeSuffix(".json")
            val t = File(f.parentFile, "$id.tflite")
            if (t.exists() && out.none { it.id == id }) runCatching {
                out += model(id, JSONObject(f.readText()), false) { direct(t.readBytes()) }
            }.onFailure { Log.w(TAG, "model ${f.name}", it) }
        }
        return out
    }

    private fun model(id: String, j: JSONObject, builtIn: Boolean, load: () -> ByteBuffer): Model {
        val m = j.getJSONObject("micro")
        require(m.optInt("feature_step_size", 10) == 10) { "feature_step_size: 10 ms only" }
        return Model(id, j.optString("wake_word", id), m.getDouble("probability_cutoff").toFloat(),
            m.optInt("sliding_window_size", 5), builtIn, load)
    }

    private fun direct(b: ByteArray): ByteBuffer =
        ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).put(b).also { it.rewind() }

    fun modelsJson(context: Context): JsonArray = JsonArray(models(context).map {
        buildJsonObject { put("id", it.id); put("wake_word", it.wakeWord); put("cutoff", it.cutoff); put("built_in", it.builtIn) }
    })

    // ---- the setting
    /** [models]: the ids chosen, in their order (none: off); [model] as stored, a comma list. */
    data class Config(val model: String, val sensitivity: String) {
        val models: List<String> get() = ids(model)
    }

    private fun ids(list: String) = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun config(context: Context): Config = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let {
        Config(it.getString("wake_word", DEFAULT_MODEL).orEmpty(), it.getString("wake_sensitivity", "normal").orEmpty())
    }

    /** Why these would not do, or null. */
    fun problem(context: Context, model: String?, sensitivity: String?): String? {
        if (model != null) {
            val ids = ids(model)
            if (ids.size > MAX_WORDS) return "wake_word: $MAX_WORDS at most"
            val known = models(context)
            ids.firstOrNull { id -> known.none { it.id == id } }?.let {
                return "wake_word: $it is none of ${known.joinToString { m -> m.id }}"
            }
        }
        if (sensitivity != null && sensitivity !in SENSITIVITIES) return "wake_sensitivity: ${SENSITIVITIES.joinToString()}"
        return null
    }

    /** The cutoff at this sensitivity: from the model's own, toward 1 (low) or away from it (high). */
    fun cutoff(model: Model, sensitivity: String): Float = when (sensitivity) {
        "low" -> model.cutoff + (1 - model.cutoff) / 2
        "high" -> (model.cutoff - maxOf(0.05f, (1 - model.cutoff) * 2)).coerceAtLeast(0.5f)
        else -> model.cutoff
    }

    fun stateJson(): JsonObject = buildJsonObject {
        put("model", chosen.joinToString(",") { it.id })
        lastWord?.let { put("last_word", it) }
        put("listening", holding)
        put("detections", detections)
        put("last_detection", lastDetection / 1000)
        put("peak", if (System.currentTimeMillis() - recentPeakAt < 3000) recentPeak else 0f)
        error?.let { put("error", it) }
        put("history", JsonArray(synchronized(history) { history.toList() }.map { d ->
            buildJsonObject {
                put("at", d.at)
                put("word", d.word)
                put("score", Math.round(d.score * 1000) / 1000f)
                put("cutoff", Math.round(d.cutoff * 1000) / 1000f)
                d.outcome?.let { put("outcome", it) }
                d.text?.let { put("text", it) }
            }
        }))
    }

    // ---- running
    @Volatile private var appliedKey: String? = null

    /** As set: listening for the model chosen (the voice assistant set up), or not. */
    @Synchronized
    fun apply(context: Context) {
        val app = context.applicationContext
        // not while OHpanel compiles itself after an update: listening takes a core of its own
        if (!net.bruestel.ohpanel.system.SelfCompile.clear) {
            net.bruestel.ohpanel.system.SelfCompile.whenClear { apply(app) }
            return
        }
        loadHistory(app)
        val cfg = config(app)
        val all = models(app)
        val ms = if (VoiceAssistant.enabled.value) cfg.models.mapNotNull { id -> all.firstOrNull { it.id == id } }.take(MAX_WORDS) else emptyList()
        // the same models at the same sensitivity, still listening: left as they are (another voice setting saved)
        val key = ms.takeIf { it.isNotEmpty() }?.let { l -> l.joinToString(",") { it.id } + "|" + cfg.sensitivity }
        if (key != null && key == appliedKey && running && thread?.isAlive == true && error == null) return
        appliedKey = key
        stop()
        chosen = ms
        error = null
        if (ms.isEmpty()) return
        running = true
        thread = thread(name = "OHpanel.Wake") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            try {
                run(app, ms, cfg.sensitivity)
            } catch (e: Throwable) {
                Log.w(TAG, "wake word stopped", e)
                error = e.message ?: e.toString()
            } finally {
                holding = false
            }
        }
    }

    private fun stop() {
        running = false
        thread?.let { it.interrupt(); it.join(2000) }
        thread = null
    }

    /** Before another takes the microphone: until this has let go of it (a moment at most). */
    /**
     * The microphone as it was when the word was heard, still recording: the assistant takes it ([takeHandover]) and
     * hears what follows the word at once -- "Hey Genie, Stopp" in one breath -- with no gap for a new recording to
     * start. Not taken (the assistant busy): released.
     */
    @Volatile private var handover: AudioRecord? = null

    fun takeHandover(): AudioRecord? = synchronized(this) { handover.also { handover = null } }

    fun yieldMic() {
        val until = System.currentTimeMillis() + 500
        while (holding && System.currentTimeMillis() < until) Thread.sleep(5)
    }

    private fun micWanted() = MicRecorder.busy.get() || VoiceAssistant.state.value !is VoiceAssistant.State.Idle

    /** A model listening: its interpreter, its input filled stride by stride, its last probabilities. */
    private class Listener(val m: Model, val cutoff: Float) {
        val interpreter = Interpreter(m.load(), Interpreter.Options().setNumThreads(1))
        val stride: Int
        val inBuf: ByteBuffer
        val outBuf: ByteBuffer = ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder())
        val probs = FloatArray(m.window)
        var slot = 0
        var settle = 0

        init {
            val inShape = interpreter.getInputTensor(0).shape()       // [1, stride, 40]
            require(inShape[2] == MicroFrontend.CHANNELS) { "${m.id}: model input ${inShape.joinToString()}" }
            stride = inShape[1]
            inBuf = ByteBuffer.allocateDirect(stride * MicroFrontend.CHANNELS).order(ByteOrder.nativeOrder())
        }

        fun reset() { interpreter.resetVariableTensors(); probs.fill(0f); inBuf.clear(); slot = 0; settle = SETTLE_FEATURES }

        /** One slice of features: the mean of its last probabilities once its stride is full and it has settled, else -1. */
        fun feed(features: IntArray): Float {
            for (v in features) inBuf.put(MicroFrontend.quantize(v))
            if (inBuf.position() < inBuf.capacity()) return -1f
            inBuf.rewind(); outBuf.rewind()
            interpreter.run(inBuf, outBuf)
            inBuf.clear()
            val p = (outBuf.get(0).toInt() and 0xFF) / 255f
            if (settle > 0) { settle -= stride; return -1f }
            probs[slot] = p
            slot = (slot + 1) % probs.size
            return probs.sum() / probs.size
        }
    }

    @SuppressLint("MissingPermission")
    private fun run(context: Context, models: List<Model>, sensitivity: String) {
        val listeners = models.map { Listener(it, cutoff(it, sensitivity)) }
        try {
            val fe = MicroFrontend()
            val features = IntArray(MicroFrontend.CHANNELS)
            val pcm = ShortArray(MicroFrontend.STEP)
            for (l in listeners) Log.i(TAG, "listening for ${l.m.wakeWord} (${l.m.id}, cutoff ${l.cutoff}, stride ${l.stride})")
            MicRecorder.grant(context)?.let { error = it }

            while (running) {
                if (micWanted()) { Thread.sleep(WAIT_MS); continue }
                // a fresh start each time: the models' and the frontend's state from before do not count
                fe.reset(); listeners.forEach { it.reset() }
                val min = AudioRecord.getMinBufferSize(MicroFrontend.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, MicroFrontend.RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, MicroFrontend.RATE / 2))
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release(); error = "the microphone is not ready"; Thread.sleep(5000); continue
                }
                var heard: Model? = null
                var heardScore = 0f
                var heardCutoff = 0f
                var handed = false
                try {
                    rec.startRecording()
                    holding = true
                    error = null
                    while (running && !micWanted() && heard == null) {
                        var got = 0
                        while (got < pcm.size) {
                            val n = rec.read(pcm, got, pcm.size - got)
                            if (n < 0) throw IllegalStateException("microphone read: $n")
                            got += n
                        }
                        if (!fe.process(pcm, 0, pcm.size, features)) continue
                        val now = System.currentTimeMillis()
                        for (l in listeners) {
                            val mean = l.feed(features)
                            if (mean < 0f) continue
                            if (mean > recentPeak || now - recentPeakAt > 3000) { recentPeak = mean; recentPeakAt = now }
                            if (mean > l.cutoff) { heard = l.m; heardScore = mean; heardCutoff = l.cutoff; break }
                        }
                    }
                    if (heard != null) synchronized(this) { handover?.release(); handover = rec; handed = true }
                } finally {
                    if (!handed) { runCatching { rec.stop() }; rec.release() }
                    holding = false
                }
                heard?.let { m ->
                    detections++
                    lastDetection = System.currentTimeMillis()
                    lastWord = m.wakeWord
                    Log.i(TAG, "${m.wakeWord} heard (${"%.3f".format(heardScore)}, cutoff ${"%.3f".format(heardCutoff)})")
                    val d = Detection(lastDetection, m.wakeWord, heardScore, heardCutoff)
                    synchronized(history) { history.addFirst(d); while (history.size > HISTORY) history.removeLast() }
                    saveHistory()
                    VoiceAssistant.wake(context, d)
                    Thread.sleep(WAIT_MS)     // the assistant takes the microphone
                    // not taken: let go
                    takeHandover()?.let { runCatching { it.stop() }; it.release() }
                }
            }
        } finally {
            listeners.forEach { it.interpreter.close() }
        }
    }
}
