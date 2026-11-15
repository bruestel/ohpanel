package net.bruestel.ohpanel.openhab

import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.SSLEngine
import java.net.Socket

/**
 * How the panel reaches openHAB with one set of TLS settings: one TLS context -- its session cache, so a new
 * connection resumes the session of the last full handshake (a fraction of its time, the certificate not checked
 * again) -- and one HTTP client on it, whose connections stay open between requests (keep-alive; openHAB's server
 * closes one idle for 30 s, so they are kept 25 s). Every request to openHAB goes through one of these; settings that
 * change the TLS make a new one. Over https openHAB speaks HTTP/2: the state stream and every request then share one
 * connection, which the stream keeps open (openHAB's "alive" every 10 s) -- a command needs no handshake at all; the
 * TLS session counts when that connection is made anew.
 *
 * A server forgets a session a while after its full handshake, however often it was resumed since (openHAB's Jetty:
 * a day -- its ticket lifetime hint is 86400 s --, a proxy before it maybe sooner). Android does not hand an app that
 * hint, so the age of the session is tracked here: [OpenhabClient] makes it anew (a new transport, a full handshake)
 * while nothing waits, before [renewAfterMs]; a full handshake where a resumed one was due says the server forgot it
 * sooner, and from then on it is renewed sooner. A request that fails on a kept connection or on a resumed session is
 * tried once more on a new connection or with a full handshake ([OpenhabHttp.execute]).
 */
class OpenhabTransport(val key: Key) {
    data class Key(val tls: String, val ca: String, val checkName: Boolean) {
        companion object { fun of(c: OpenhabConfig.Cfg) = Key(c.tls, c.ca, c.checkName) }
    }

    @Serializable
    data class Tls(
        val protocol: String = "",
        @SerialName("full_handshakes") val fullHandshakes: Int = 0,
        @SerialName("resumed") val resumed: Int = 0,
        @SerialName("reused") val reused: Int = 0,
        @SerialName("session_age_s") val sessionAgeS: Long? = null,
        @SerialName("renew_after_s") val renewAfterS: Long = 0,
    )

    /** What happened on one call: its connection kept from before, or made with a TLS handshake, which ended or not. */
    class CallInfo {
        @Volatile var pooled = false
        @Volatile var handshakeStarted = false
        @Volatile var handshakeDone = false
    }

    /** Certificate checks so far: one per full handshake -- a resumed one checks none (the only sure sign of it:
     *  under TLS 1.3 Android gives a session neither an id nor the time of its full handshake). */
    private val checks = AtomicInteger()
    private val trust: X509TrustManager = Counting(when (key.tls) {
        "insecure" -> TrustAll
        "custom" -> trustOf(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            parsePem(key.ca).forEachIndexed { i, cert -> setCertificateEntry("ca$i", cert) }
        })
        else -> trustOf(null)
    }, checks)
    private val ssl: SSLContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(trust), SecureRandom())
        // a day, as openHAB's Jetty keeps it (0 here would be: expired at once, never resumed); renewed sooner below
        clientSessionContext.sessionTimeout = 24 * 3600
    }

    // ---- the session (https only)
    @Volatile private var protocol = ""
    @Volatile private var checksSeen = 0
    @Volatile private var lastHandshakeMs = 0L
    /** The HTTP version of the last connection used ("HTTP/2", "HTTP/1.1"); "" none yet. */
    @Volatile var http = ""
        private set
    /** When the session every resumed connection goes back to was made (its full handshake); 0 none yet. */
    @Volatile var sessionMadeAt = 0L
        private set
    private val fulls = AtomicInteger()
    private val resumes = AtomicInteger()
    private val reuses = AtomicInteger()
    /** Called when the server made a full handshake where a resumed one was due: how old the session was then. */
    @Volatile var onForgotten: ((ageMs: Long) -> Unit)? = null
    @Volatile var renewAfterMs = 0L

    val hasSession: Boolean get() = sessionMadeAt > 0

    fun tls(now: Long = System.currentTimeMillis()) = Tls(
        protocol, fulls.get(), resumes.get(), reuses.get(),
        sessionMadeAt.takeIf { it > 0 }?.let { (now - it) / 1000 }, renewAfterMs / 1000)

    private val listener = EventListener.Factory { call ->
        val info = call.request().tag(CallInfo::class.java)
        object : EventListener() {
            private var connecting = false
            override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) { connecting = true }
            private var tlsStart = 0L
            override fun secureConnectStart(call: Call) { info?.handshakeStarted = true; tlsStart = System.nanoTime() }
            override fun secureConnectEnd(call: Call, handshake: Handshake?) {
                info?.handshakeDone = true
                lastHandshakeMs = (System.nanoTime() - tlsStart) / 1_000_000
            }
            override fun connectionAcquired(call: Call, connection: Connection) {
                val tlsSocket = connection.socket() as? SSLSocket
                http = when (connection.protocol()) {
                    okhttp3.Protocol.HTTP_2 -> "HTTP/2"
                    okhttp3.Protocol.HTTP_1_0 -> "HTTP/1.0"
                    else -> "HTTP/1.1"
                }
                if (!connecting) {   // one kept open from before
                    info?.pooled = true
                    if (tlsSocket != null) reuses.incrementAndGet()
                    return
                }
                tlsSocket?.session?.let { handshook(it) }
            }
        }
    }

    /** A new connection's TLS session: the one before again (resumed: no certificate checked) or a new one. */
    private fun handshook(s: javax.net.ssl.SSLSession) {
        val now = System.currentTimeMillis()
        val n = checks.get()
        val resumed = sessionMadeAt > 0 && n == checksSeen
        checksSeen = n
        protocol = s.protocol ?: ""
        if (resumed) {
            resumes.incrementAndGet()
        } else {
            val before = sessionMadeAt
            fulls.incrementAndGet()
            // a minute at least: two connections made at once, before either had a session, are two full handshakes
            if (before > 0 && now - before >= 60_000L) {
                Log.i(TAG, "full TLS handshake where the session of ${(now - before) / 1000} s ago was due ($protocol)")
                onForgotten?.invoke(now - before)
            }
            sessionMadeAt = now
        }
        Log.d(TAG, "TLS $protocol ${if (resumed) "resumed (session ${(now - sessionMadeAt) / 1000} s old)" else "full handshake"}, $lastHandshakeMs ms")
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .sslSocketFactory(ssl.socketFactory, trust)
        .apply { if (key.tls == "insecure" || !key.checkName) hostnameVerifier(HostnameVerifier { _, _ -> true }) }
        .connectionPool(ConnectionPool(4, KEEP_MS, TimeUnit.MILLISECONDS))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)   // tried again in OpenhabHttp.execute, never a command twice on its own
        .eventListenerFactory(listener)
        .build()

    /** The state stream's client: the same TLS context and connections, read without a time limit of its own (the
     *  stream's watchdog: openHAB's "alive" every 10 s). */
    val stream: OkHttpClient = client.newBuilder().readTimeout(SILENCE_MS, TimeUnit.MILLISECONDS).build()

    fun close() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    companion object {
        private const val TAG = "OHpanel.Openhab"
        /** openHAB's server (Jetty) closes a connection idle for 30 s: one idle longer than this is not used again. */
        const val KEEP_MS = 25_000L
        /** openHAB sends "alive" every 10 s: three missed, the stream is dead even where TCP has not noticed. */
        const val SILENCE_MS = 30_000L

        private fun trustOf(ks: KeyStore?): X509TrustManager =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** `inner`, each server certificate check counted; the socket-aware checks handed on where `inner` has them. */
    private class Counting(private val inner: X509TrustManager, private val n: AtomicInteger) : X509ExtendedTrustManager() {
        private val ext = inner as? X509ExtendedTrustManager
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = inner.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            ext?.checkClientTrusted(chain, authType, socket) ?: inner.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            ext?.checkClientTrusted(chain, authType, engine) ?: inner.checkClientTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            n.incrementAndGet(); inner.checkServerTrusted(chain, authType)
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            n.incrementAndGet(); ext?.checkServerTrusted(chain, authType, socket) ?: inner.checkServerTrusted(chain, authType)
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            n.incrementAndGet(); ext?.checkServerTrusted(chain, authType, engine) ?: inner.checkServerTrusted(chain, authType)
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = inner.acceptedIssuers
    }

    object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

/** The transports, one per set of TLS settings in use (the settings, a test of others, a scan's addresses). */
object Transports {
    private val all = LinkedHashMap<OpenhabTransport.Key, OpenhabTransport>()
    /** What a server forgot its session after, per TLS settings: kept across a transport made anew. */
    private val learned = HashMap<OpenhabTransport.Key, Long>()
    /** Renewed this long after the full handshake unless the server forgets sooner (openHAB's Jetty: a day). */
    const val RENEW_MS = 3600_000L
    private const val MIN_RENEW_MS = 60_000L

    @Synchronized fun of(c: OpenhabConfig.Cfg): OpenhabTransport = of(OpenhabTransport.Key.of(c))

    @Synchronized private fun of(k: OpenhabTransport.Key): OpenhabTransport =
        all[k] ?: make(k).also { all[k] = it; trim() }

    /** A new one in place of the one for `c` (its session cache and connections gone): the next request, a full handshake. */
    @Synchronized fun renew(c: OpenhabConfig.Cfg): OpenhabTransport {
        val k = OpenhabTransport.Key.of(c)
        all.remove(k)?.close()
        return of(k)
    }

    private fun make(k: OpenhabTransport.Key) = OpenhabTransport(k).apply {
        renewAfterMs = learned[k] ?: RENEW_MS
        onForgotten = { age ->
            if (age < renewAfterMs) {
                val next = maxOf(MIN_RENEW_MS, age * 3 / 4)
                synchronized(this@Transports) { learned[k] = next }
                renewAfterMs = next
                Log.i("OHpanel.Openhab", "the server forgot the TLS session after ${age / 1000} s: renewed after ${next / 1000} s from now on")
            }
        }
    }

    private fun trim() {
        while (all.size > 6) {
            val first = all.keys.first()
            all.remove(first)?.close()
        }
    }
}
