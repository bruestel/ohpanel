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
    const val DEFAULT_MODEL = "alexa"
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

    // ---- one's own models: brought in by the web page (the voice page's), taken away again
    /** a model's file at most (ESPHome's are 50 to 70 KB) */
    const val MAX_MODEL_BYTES = 1024 * 1024
    private const val MAX_JSON_BYTES = 16 * 1024
    private val OWN_ID = Regex("[a-z0-9_]{1,40}")

    private fun ownDir(context: Context) = File(context.filesDir, "wake")
    private fun builtInIds(context: Context) =
        runCatching { context.assets.list("wake") }.getOrNull().orEmpty().filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }

    /**
     * One's own model kept in files/wake (one there by this id replaced), chosen at once if it is: checked first, so that no
     * broken one stops the listening -- its description as ESPHome's (micro: probability_cutoff, feature_step_size 10,
     * sliding_window_size), the model loaded as it will listen (in [1, 3, 40] int8, out [1, 1] uint8). Why not, or null.
     */
    fun addOwn(context: Context, id: String, json: String, tflite: ByteArray): String? {
        if (!OWN_ID.matches(id)) return "the name: a to z, 0 to 9 and _ only (40 at most)"
        if (id in builtInIds(context)) return "$id is a built-in wake word's name"
        if (json.length > MAX_JSON_BYTES) return "the .json: larger than 16 KB"
        if (tflite.isEmpty() || tflite.size > MAX_MODEL_BYTES) return "the .tflite: empty or larger than 1 MB"
        val j = runCatching { JSONObject(json) }.getOrNull() ?: return "the .json: not JSON"
        val m = j.optJSONObject("micro") ?: return "the .json: no \"micro\" (ESPHome's microWakeWord description)"
        val cutoff = m.optDouble("probability_cutoff", Double.NaN)
        if (!(cutoff > 0 && cutoff < 1)) return "the .json: micro.probability_cutoff, between 0 and 1"
        if (!m.has("feature_step_size") || m.optInt("feature_step_size", -1) != 10) return "the .json: micro.feature_step_size 10 only"
        if (!m.has("sliding_window_size") || m.optInt("sliding_window_size", 0) !in 1..100) return "the .json: micro.sliding_window_size, 1 to 100"
        runCatching {
            Interpreter(direct(tflite), Interpreter.Options().setNumThreads(1)).use { i ->
                val inT = i.getInputTensor(0); val outT = i.getOutputTensor(0)
                require(inT.shape().contentEquals(intArrayOf(1, 3, MicroFrontend.CHANNELS)) && inT.dataType() == org.tensorflow.lite.DataType.INT8) {
                    "input ${inT.shape().joinToString(",", "[", "]")} ${inT.dataType()}, not [1,3,40] INT8" }
                require(outT.shape().contentEquals(intArrayOf(1, 1)) && outT.dataType() == org.tensorflow.lite.DataType.UINT8) {
                    "output ${outT.shape().joinToString(",", "[", "]")} ${outT.dataType()}, not [1,1] UINT8" }
                // once, as listening runs it
                i.run(ByteBuffer.allocateDirect(3 * MicroFrontend.CHANNELS).order(ByteOrder.nativeOrder()),
                    ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder()))
            }
        }.onFailure { return "the .tflite: ${it.message ?: it.javaClass.simpleName}" }
        synchronized(this) {
            val dir = ownDir(context).apply { mkdirs() }
            // the model first, its description last: models() takes a .json with its .tflite there, never half of one
            val t = File(dir, "$id.tflite"); val d = File(dir, "$id.json")
            val tt = File(dir, "$id.tflite.tmp"); val dt = File(dir, "$id.json.tmp")
            runCatching {
                tt.writeBytes(tflite); dt.writeText(json)
                d.delete()
                check(tt.renameTo(t) && dt.renameTo(d)) { "could not be stored" }
            }.onFailure { tt.delete(); dt.delete(); return it.message ?: "could not be stored" }
        }
        Log.i(TAG, "own wake word $id stored (${tflite.size} bytes)")
        reload(context)
        return null
    }

    /** One's own model deleted; chosen, it is no longer (the others listened for still). Why not, or null. */
    fun deleteOwn(context: Context, id: String): String? {
        if (id in builtInIds(context)) return "$id is built in"
        if (!OWN_ID.matches(id)) return "no wake word of one's own named $id"
        synchronized(this) {
            val d = File(ownDir(context), "$id.json"); val t = File(ownDir(context), "$id.tflite")
            if (!d.exists() && !t.exists()) return "no wake word of one's own named $id"
            d.delete(); t.delete()
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val left = ids(prefs.getString("wake_word", DEFAULT_MODEL).orEmpty())
            // the only one chosen: the default in its place, not off
            if (id in left) prefs.edit().putString("wake_word", left.filter { it != id }.ifEmpty { listOf(DEFAULT_MODEL) }.joinToString(",")).commit()
        }
        Log.i(TAG, "own wake word $id deleted")
        reload(context)
        return null
    }

    /** Listening set up anew, also for the same ids (a model replaced or gone). */
    private fun reload(context: Context) {
        synchronized(this) { appliedKey = null }
        apply(context)
    }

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

    /**
     * What these ids (a comma list) listen for: the ones there are, a model gone left out (once built in, one's own
     * deleted or unreadable); none of them there any more, the default -- a panel never turned off by a model gone.
     * Empty (Off chosen): empty. The stored setting stays as it is (an own model unreadable for a while comes back).
     */
    fun effective(context: Context, list: String): String {
        val wanted = ids(list)
        val all = models(context)
        val there = wanted.filter { id -> all.any { it.id == id } }
        return (if (there.isEmpty() && wanted.isNotEmpty()) listOf(DEFAULT_MODEL) else there).joinToString(",")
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
        val ms = if (VoiceAssistant.enabled.value) ids(effective(app, cfg.model)).mapNotNull { id -> all.firstOrNull { it.id == id } }.take(MAX_WORDS) else emptyList()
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

    /**
     * How sure the model [id] is of recordings (WakeTraining's, 16 kHz): the highest mean of each, as listening has it, and
     * its cutoff as set. Null: no such model. Each begins after a moment of the recording's own quiet, as the model settles.
     */
    fun scores(context: Context, id: String, clips: List<File>): Pair<Float, Map<String, Float>>? {
        val m = models(context).firstOrNull { it.id == id } ?: return null
        val l = Listener(m, cutoff(m, config(context).sensitivity))
        try {
            val fe = MicroFrontend(); val features = IntArray(MicroFrontend.CHANNELS)
            return l.cutoff to clips.associate { f ->
                val said = net.bruestel.ohpanel.voice.Wav.read(f.readBytes()).first
                val quiet = TakeCheck.rms(said, 0, minOf(said.size, 1600)).coerceIn(1.0, 300.0)
                val rnd = java.util.Random(1)
                fun hush(ms: Int) = ShortArray(ms * MicroFrontend.RATE / 1000) { (rnd.nextGaussian() * quiet).toInt().toShort() }
                val pcm = hush(1500) + said + hush(300)
                fe.reset(); l.reset()
                var best = 0f
                for (at in 0..pcm.size - MicroFrontend.STEP step MicroFrontend.STEP)
                    if (fe.process(pcm, at, MicroFrontend.STEP, features)) best = maxOf(best, l.feed(features))
                f.name to best
            }
        } finally { l.interpreter.close() }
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
                var broken = false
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
                } catch (e: IllegalStateException) {
                    // the recording did not start or broke off (Android's audio server restarted): tried again below
                    Log.w(TAG, "the microphone broke off", e)
                    error = e.message ?: e.toString()
                    broken = true
                } finally {
                    if (!handed) { runCatching { rec.stop() }; rec.release() }
                    holding = false
                }
                if (broken) { Thread.sleep(5000); continue }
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
