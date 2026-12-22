package net.bruestel.ohpanel.voice

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.bruestel.ohpanel.settings.DeviceSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

/**
 * The panel's token at its voice server (ohpanel-voice, API.md "Panels and their token"): sent as
 * "Authorization: Bearer" on every /v1/ call. Got by pairing ([pair]): POST /v1/register answers with a request and a
 * 4-digit code, shown on the web page; approved in the voice server's web interface (Settings → Panels, the same code)
 * GET /v1/register/{request} brings the token, given only this once. Kept in prefs "voice" encrypted with a key that
 * never leaves Android's keystore (Android 8.1: as it is, see [encrypt]), together with the server it is for (another server: none). Not in a backup: a panel
 * restored pairs anew.
 *
 * Never asked for by itself (each request would wait for someone to approve it): only by the web page's "Pair".
 *
 * [status]: "none" (none yet, or the server needs none), "ok", "pending" (waiting for approval: [pairing]),
 * "rejected", "expired" (not decided within 10 minutes, or replaced), "revoked" (the token removed on the server).
 */
object VoiceToken {
    private const val TAG = "OHpanel.VoiceToken"
    private const val PREFS = "voice"
    private const val PLAIN = "plain:"
    private const val KEY_ALIAS = "ohpanel-voice-token"
    /** a GET's wait for the decision, s (the server: at most 55) */
    private const val WAIT_S = 25

    @Volatile private var app: Context? = null
    @Volatile private var cached: Pair<String, String>? = null   // server to token

    private val _status = MutableStateFlow("none")
    val status: StateFlow<String> = _status

    /** A request waiting for approval: its code, and when it is gone (the panel's clock, ms). */
    data class Pairing(val server: String, val code: String, val expires: Long)
    @Volatile var pairing: Pairing? = null; private set
    @Volatile private var pairGen = 0

    fun init(context: Context) { if (app == null) app = context.applicationContext }

    /** The token for [server], or null. */
    fun get(server: String): String? {
        cached?.let { (s, t) -> if (s == server) return t }
        val p = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return null
        if (p.getString("server_token_for", null) != server) return null
        val t = p.getString("server_token", null)?.let { decrypt(it) } ?: return null
        cached = server to t
        // stored by a version before: kept in the way that outlasts a restart, while it can still be read
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && p.getString("server_token", "")?.startsWith(PLAIN) == false)
            p.edit().putString("server_token", encrypt(t)).commit()
        if (_status.value == "none") _status.value = "ok"
        return t
    }

    private fun store(server: String, token: String) {
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putString("server_token", encrypt(token))?.putString("server_token_for", server)?.commit()
        cached = server to token
        _status.value = "ok"
    }

    /** Forgotten (the server's address changed, the voice settings wiped); a pairing given up. */
    fun forget() {
        cancelPair()
        cached = null
        _status.value = "none"
    }

    /**
     * Pairing with [server] (the web page's "Pair"): a request (POST /v1/register with the panel's name), then waiting
     * for its approval (GET /v1/register/{request}, long polled) in the background -- [status] "pending" with
     * [pairing]'s code meanwhile. Approved: the token kept, [onPaired]. One at a time: a new one replaces the one
     * waiting (as the server does). Returns once the request is made: its status.
     */
    fun pair(http: OkHttpClient, server: String, onPaired: () -> Unit): String {
        val ctx = app ?: return _status.value
        val gen = synchronized(this) { ++pairGen }
        pairing = null
        val name = DeviceSettings(ctx).name
        val body = JSONObject().put("panel", name).put("name", name).toString().toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url("$server/v1/register").post(body).build()).execute().use { r ->
            val j = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject())
            when {
                // a server from before approval: the token at once
                r.code == 200 && j.optString("token").isNotEmpty() -> {
                    store(server, j.optString("token")); Log.i(TAG, "registered as $name"); onPaired(); return _status.value
                }
                r.code == 403 -> { _status.value = "rejected"; return _status.value }
                r.code != 202 || j.optString("request").isEmpty() -> throw IllegalStateException("voice server: register: HTTP ${r.code}")
            }
            val request = j.getString("request")
            // the server's clock to the panel's (its Date): what is left counted here
            val skew = r.headers.getDate("Date")?.time?.let { it - System.currentTimeMillis() } ?: 0L
            pairing = Pairing(server, j.optString("code"), (j.optDouble("expires", 0.0) * 1000).toLong() - skew)
            _status.value = "pending"
            Log.i(TAG, "pairing: code ${pairing?.code}, waiting for approval")
            thread(name = "OHpanel.VoicePair", isDaemon = true) { await(http, server, request, gen, onPaired) }
        }
        return _status.value
    }

    private fun await(http: OkHttpClient, server: String, request: String, gen: Int, onPaired: () -> Unit) {
        val client = http.newBuilder().readTimeout((WAIT_S + 10).toLong(), TimeUnit.SECONDS).build()
        val url = "$server/v1/register/" + java.net.URLEncoder.encode(request, "UTF-8") + "?wait=$WAIT_S"
        fun done(status: String) { if (gen == pairGen) { pairing = null; _status.value = status } }
        while (gen == pairGen) {
            try {
                client.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                    if (gen != pairGen) return
                    when (r.code) {
                        200 -> {
                            val token = runCatching { JSONObject(r.body?.string().orEmpty()).optString("token") }.getOrDefault("")
                            if (token.isEmpty()) throw IllegalStateException("approved, no token")
                            store(server, token); pairing = null
                            Log.i(TAG, "paired")
                            runCatching(onPaired).onFailure { Log.w(TAG, "after pairing", it) }
                            return
                        }
                        202 -> {}
                        403 -> { Log.i(TAG, "pairing rejected"); done("rejected"); return }
                        404 -> { Log.i(TAG, "pairing request gone"); done("expired"); return }
                        else -> throw IllegalStateException("HTTP ${r.code}")
                    }
                }
            } catch (e: Exception) {
                if (gen != pairGen) return
                Log.w(TAG, "pairing: ${e.message}")
                // not reachable a while: asked again until the request is gone
                if (System.currentTimeMillis() > (pairing?.expires ?: 0L)) { done("expired"); return }
                Thread.sleep(3000)
            }
        }
    }

    /** The web page's "Cancel": the waiting given up (the request on the server expires by itself). */
    fun cancelPair() {
        synchronized(this) { pairGen++ }
        if (pairing != null || _status.value == "pending") { pairing = null; _status.value = "none" }
    }

    /** A 401 ("register": the token missing or not taken): [hadToken] -- its token was removed on the server. */
    fun denied(hadToken: Boolean) {
        if (hadToken) { cached = null; app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove("server_token")?.remove("server_token_for")?.commit() }
        if (_status.value != "pending") _status.value = if (hadToken) "revoked" else "none"
    }

    // ---- encrypted with a key that never leaves Android's keystore

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    /** On the first generation (Android 8.1) as it is, in the app's own storage: its keystore's keys do not outlast a
     *  restart (OpenhabConfig.encrypt), the panel would have to be paired again after each. */
    private fun encrypt(plain: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return PLAIN + Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        if (stored.startsWith(PLAIN)) return@runCatching String(Base64.decode(stored.removePrefix(PLAIN), Base64.NO_WRAP))
        val (iv, data) = stored.split(':', limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
    }.onFailure { Log.w(TAG, "the stored token cannot be read", it) }.getOrNull()
}
