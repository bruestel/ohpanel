package net.bruestel.ohpanel.voice

import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * One's own voice server (ohpanel-voice, its API.md): speech recognition, the model, openHAB and speech on a machine
 * of one's own. Asked with the panel's name (?panel=, its key for the conversation and for its panels' rooms), the
 * room when one is set (?room=, before the server's own), the context (?context=, free text the model is given along)
 * and the voice and speaker when chosen, and the voices for other languages (?voices=: the server answers in the
 * language spoken, with the first of them that speaks it), and the character (?persona=: how the model speaks and
 * the voice sounds).
 *
 * Its answers streamed (?stream=1, its API.md): the reply in the first line, as soon as the model has answered, then
 * the speech in pieces (sentences, clauses) as they are made -- the panel speaks the first while the rest are made.
 * A server that does not stream (its answer JSON, the speech a WAV in it) is understood too.
 */
object OhpanelVoice : VoiceProvider {
    override val id = "ohpanel-voice"
    override val title = "OHpanel Voice (your own voice server)"

    /**
     * One client for all calls (voice, text, speech, voices, ...): its pooled connection is reused -- okhttp keeps it
     * 5 minutes, the server 330 s --, so a sentence costs no new TLS handshake. Trusting the system's CAs (a
     * certificate from Let's Encrypt) and the one CA paired with (Settings → Voice assistant: the voice server's own,
     * its fingerprint confirmed); the host name checked as ever (the server's certificate names its address).
     */
    @Volatile private var client: OkHttpClient? = null
    @Volatile private var clientKey: String? = null

    /**
     * The client for [cfg]: built anew when the CA or what is checked changed. [VoiceAssistant.Config.tlsVerify]:
     * "full" the chain (system CAs, the CA set) and the host name; "chain" the chain only (a certificate whose name
     * does not match the address); "none" every certificate (encrypted, but anyone could stand in between).
     */
    private fun http(cfg: VoiceAssistant.Config): OkHttpClient = synchronized(this) {
        val key = cfg.tlsVerify + "\n" + cfg.serverCa
        if (client != null && clientKey == key) return client!!
        val b = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        val tm = if (cfg.tlsVerify == "none") ServerTrust.trustAll() else ServerTrust.trustManager(cfg.serverCa)
        tm?.let {
            val ctx = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(it), null) }
            b.sslSocketFactory(ctx.socketFactory, it)
        }
        if (cfg.tlsVerify != "full") b.hostnameVerifier { _, _ -> true }
        b.addInterceptor(::authorize)
        clientKey = key
        b.build().also { client = it }
    }

    /** The server as the token is kept for: scheme://host:port of [u]. */
    private fun base(u: okhttp3.HttpUrl) = "${u.scheme}://${u.host}:${u.port}"

    /**
     * The panel's token on every /v1/ call but /v1/health and /v1/register (VoiceToken). A 401: the token missing or
     * removed on the server -- dropped, the 401 as it came; the web page offers pairing (never asked for here: a request
     * waits for someone to approve it).
     */
    private fun authorize(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val u = chain.request().url
        val path = u.encodedPath
        if (!path.startsWith("/v1/") || path == "/v1/health" || path.startsWith("/v1/register")) return chain.proceed(chain.request())
        val token = VoiceToken.get(base(u))
        val res = chain.proceed(chain.request().let { r -> if (token == null) r else r.newBuilder().header("Authorization", "Bearer $token").build() })
        if (res.code == 401) VoiceToken.denied(token != null)
        return res
    }

    /** The token as it stands for [cfg]'s server: "none", "ok", "pending", "rejected", "expired", "revoked". */
    fun tokenStatus(cfg: VoiceAssistant.Config): String {
        if (problem(cfg) != null) return "none"
        val base = runCatching { base(cfg.server.toHttpUrl()) }.getOrNull() ?: return "none"
        val s = VoiceToken.status.value
        return when {
            s == "pending" && VoiceToken.pairing?.server == base -> s
            VoiceToken.get(base) != null -> "ok"
            s == "pending" -> "none"
            else -> s
        }
    }

    /** Pairing with [cfg]'s server started (VoiceToken.pair); [onPaired] once approved. Its status. */
    fun pair(cfg: VoiceAssistant.Config, onPaired: () -> Unit): String {
        check(cfg)
        VoiceToken.pair(http(cfg), base(cfg.server.toHttpUrl()), onPaired)
        return tokenStatus(cfg)
    }

    /** The client for the events: as [http]'s, the stream staying open: the server sends a ping every 25 s, so one silent
     *  for a minute is gone (the server without power, the network away) and is opened anew. */
    fun events(cfg: VoiceAssistant.Config, room: String): Request =
        Request.Builder().url((cfg.server + "/v1/events").toHttpUrl().newBuilder()
            .apply { if (room.isNotEmpty()) addQueryParameter("room", room) }.build())
            .header("Accept", "text/event-stream").get().build()

    fun streamClient(cfg: VoiceAssistant.Config): OkHttpClient = http(cfg).newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    /** DELETE /v1/timers/{id}: a ringing timer stopped, a running one cancelled. False: there was none. */
    fun stopTimer(cfg: VoiceAssistant.Config, id: String): Boolean {
        check(cfg)
        val url = (cfg.server + "/v1/timers").toHttpUrl().newBuilder().addPathSegment(id).build()
        return http(cfg).newCall(Request.Builder().url(url).delete().build()).execute().use { r ->
            if (r.code == 404) return@use false
            if (!r.isSuccessful) throw IllegalStateException("voice server: HTTP ${r.code}")
            true
        }
    }

    enum class Extended { OK, GONE, UNSUPPORTED }

    /** PATCH /v1/timers/{id} {add_seconds}: longer (a ringing one rings again that much later). */
    fun extendTimer(cfg: VoiceAssistant.Config, id: String, seconds: Int): Extended {
        check(cfg)
        val url = (cfg.server + "/v1/timers").toHttpUrl().newBuilder().addPathSegment(id).build()
        val body = JSONObject().put("add_seconds", seconds).toString().toRequestBody("application/json".toMediaType())
        return http(cfg).newCall(Request.Builder().url(url).patch(body).build()).execute().use { r ->
            when {
                r.isSuccessful -> Extended.OK
                r.code == 404 -> Extended.GONE
                // a server from before (it can only stop them)
                r.code == 405 -> Extended.UNSUPPORTED
                else -> throw IllegalStateException("voice server: HTTP ${r.code}")
            }
        }
    }

    override fun problem(cfg: VoiceAssistant.Config): String? =
        if (cfg.server.isEmpty()) "server: the voice server's address" else null

    /** GET /v1/health. Not reachable because its certificate is from no CA trusted here: "untrusted" (pair with it). */
    override fun health(cfg: VoiceAssistant.Config): JsonObject {
        problem(cfg)?.let { return buildJsonObject { put("ok", false); put("error", "no voice server set") } }
        return runCatching {
            http(cfg).newCall(Request.Builder().url(cfg.server + "/v1/health").get().build()).execute().use {
                val body = it.body?.string().orEmpty()
                if (!it.isSuccessful) return@use buildJsonObject { put("ok", false); put("error", "HTTP ${it.code}") }
                val j = JSONObject(body)
                buildJsonObject {
                    put("ok", j.optBoolean("ok", true))
                    put("model", j.optString("model"))
                    put("items", j.optInt("items"))
                }
            }
        }.getOrElse { e ->
            val untrusted = generateSequence(e) { it.cause }.any { it is java.security.cert.CertificateException || it is javax.net.ssl.SSLPeerUnverifiedException }
            buildJsonObject {
                put("ok", false)
                put("error", if (untrusted) "its certificate is not trusted yet" else e.message ?: e.toString())
                if (untrusted) put("untrusted", true)
            }
        }
    }

    /** Before a sentence goes: the connection opened (TLS done) while the panel still listens. */
    override fun warm(cfg: VoiceAssistant.Config) {
        if (problem(cfg) != null) return
        runCatching { http(cfg).newCall(Request.Builder().url(cfg.server + "/v1/health").get().build()).execute().close() }
    }


    override fun ask(cfg: VoiceAssistant.Config, panel: String, wav: ByteArray, heard: (String) -> Unit): VoiceProvider.Answer {
        check(cfg)
        // early=1: what was understood in a line of its own before the answer (a server before it: no such line)
        return answer(cfg, Request.Builder().url(url(cfg, panel, "/v1/voice").newBuilder().addQueryParameter("early", "1").build())
            .post(wav.toRequestBody("audio/wav".toMediaType())).build(), heard)
    }


    /** POST /v1/tts: speech only -- no model, nothing switched. */
    override fun speak(cfg: VoiceAssistant.Config, text: String, voice: String, speaker: String, neutral: Boolean): Pair<VoiceProvider.Speech, String> {
        check(cfg)
        val body = JSONObject().put("text", text)
            .apply { if (voice.isNotEmpty()) put("voice", voice) }
            .apply { if (voice.isNotEmpty() && speaker.isNotEmpty()) put("speaker", speaker) }
            // neutral: no character, not the panel's own either (a server before it speaks as the panel's settings say)
            .apply { if (neutral) put("neutral", true).put("persona", "neutral") else if (cfg.persona.isNotEmpty()) put("persona", cfg.persona) }
            .toString().toRequestBody("application/json".toMediaType())
        val (head, speech) = call(cfg, Request.Builder().url(cfg.server + "/v1/tts?stream=1").post(body).build())
        return (speech ?: throw IllegalStateException("voice server: no speech")) to
            head.optString("voice")
    }



    private fun check(cfg: VoiceAssistant.Config) {
        if (problem(cfg) != null) throw IllegalStateException("no voice server set")
    }

    private fun answer(cfg: VoiceAssistant.Config, req: Request, heard: (String) -> Unit = {}): VoiceProvider.Answer {
        val (j, speech) = call(cfg, req, heard)
        return VoiceProvider.Answer(j.optString("transcript"), j.optString("reply"), speech, j.optBoolean("expect_reply"), j,
            j.optString("language"), if (j.isNull("persona")) "" else j.optString("persona"))
    }

    /**
     * The answer's head (all but the speech) and its speech: streamed (application/x-ndjson: the head line, the
     * "audio" lines, "done") -- returned once the head is there, the speech read as it is played --, or whole (JSON,
     * "audio" a WAV in base64; /v1/tts without streaming: the WAV itself). Before the head, lines with a "stage":
     * "heard" ([heard] its transcript); {"error"} instead of the head: the answer failed after all.
     */
    private fun call(cfg: VoiceAssistant.Config, req: Request, heard: (String) -> Unit = {}): Pair<JSONObject, VoiceProvider.Speech?> {
        val r = http(cfg).newCall(req).execute()
        try {
            if (!r.isSuccessful) throw IllegalStateException("voice server: HTTP ${r.code}")
            val body = r.body ?: throw IllegalStateException("voice server: no answer")
            val type = r.header("Content-Type").orEmpty()
            if ("ndjson" in type) {
                val source = body.source()
                var head: JSONObject
                while (true) {
                    val line = source.readUtf8Line() ?: throw java.io.IOException("voice server: an empty answer")
                    if (line.isBlank()) continue
                    head = JSONObject(line)
                    if (!head.has("stage")) break
                    if (head.optString("stage") == "heard") runCatching { heard(head.optString("transcript")) }
                }
                if (head.has("error") && !head.has("reply")) throw IllegalStateException("voice server: " + head.optString("error"))
                val rate = head.optInt("rate", 22050)
                return head to object : VoiceProvider.Speech {
                    override val rate = rate
                    override fun next(): ShortArray? {
                        while (true) {
                            val line = runCatching { source.readUtf8Line() }.getOrNull() ?: return null.also { close() }
                            if (line.isBlank()) continue
                            val j = runCatching { JSONObject(line) }.getOrNull() ?: continue
                            if (j.optBoolean("done")) return null.also { close() }
                            val a = j.optString("audio").takeIf { it.isNotEmpty() } ?: continue
                            val b = runCatching { Base64.decode(a, Base64.DEFAULT) }.getOrNull() ?: continue
                            val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            return ShortArray(bb.remaining()).also { bb.get(it) }
                        }
                    }
                    override fun close() = r.close()
                }
            }
            val bytes = body.bytes()
            r.close()
            if ("audio/" in type) return JSONObject().put("voice", r.header("X-Voice").orEmpty()) to
                Wav.read(bytes).let { (pcm, rate) -> VoiceProvider.Speech.of(pcm, rate) }
            val j = JSONObject(String(bytes))
            val wav = j.optString("audio").takeIf { it.isNotEmpty() }?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
            j.remove("audio")
            val speech = wav?.let { runCatching { Wav.read(it) }.getOrNull() }?.let { (pcm, rate) -> VoiceProvider.Speech.of(pcm, rate) }
            return j to speech
        } catch (e: Throwable) {
            r.close()
            throw e
        }
    }

    /** The server's [path] with the panel's name, and the room, the context, the voice and speaker where set. */
    private fun url(cfg: VoiceAssistant.Config, panel: String, path: String) = (cfg.server + path).toHttpUrl().newBuilder()
        .addQueryParameter("panel", panel)
        .addQueryParameter("stream", "1")
        .apply { if (cfg.room.isNotEmpty()) addQueryParameter("room", cfg.room) }
        .apply { if (cfg.context.isNotEmpty()) addQueryParameter("context", cfg.context.take(VoiceAssistant.MAX_CONTEXT)) }
        .apply { if (cfg.voice.isNotEmpty()) addQueryParameter("voice", cfg.voice) }
        .apply { if (cfg.voice.isNotEmpty() && cfg.speaker.isNotEmpty()) addQueryParameter("speaker", cfg.speaker) }
        .apply { if (cfg.voices.isNotEmpty()) addQueryParameter("voices", cfg.voices) }
        .apply { if (cfg.persona.isNotEmpty()) addQueryParameter("persona", cfg.persona) }
        .build()
}
