package net.bruestel.ohpanel.openhab

import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager

/**
 * Requests to openHAB as the settings say: the token as a bearer token; over https the certificate checked by
 * Android's public CAs ("bundle"), by the CA or self-signed certificate stored on the openHAB page ("custom": its own
 * trust store, made from that PEM -- nothing installed in Android), or not at all ("insecure"); the host name checked
 * unless switched off. Each goes through the transport of its TLS settings ([OpenhabTransport]): a kept connection
 * or a resumed TLS session where there is one.
 */
object OpenhabHttp {
    /**
     * Who sends what OHpanel sends to openHAB (X-OpenHAB-Source), as the ESP32 0.28.1 (GitHub #12): the panel's
     * name, so rules can tell the panels apart ("source: kitchen=>..."); "ohpanel" until the service has set it. Read
     * once as the service starts: a new name counts from the next start.
     */
    @Volatile var source: String = "ohpanel"

    private const val TAG = "OHpanel.Openhab"
    data class Response(val status: Int, val body: String, val error: String? = null)

    fun get(cfg: OpenhabConfig.Cfg, path: String, timeoutMs: Int = 5000, maxBytes: Int = 256 * 1024): Response =
        send(cfg, "GET", path, null, null, timeoutMs, maxBytes)

    /**
     * One request; its HTTP status, or 0 and why when it did not get through. One that fails at once on a connection
     * kept from before (the server closed it meanwhile) is sent once more on a new one; one whose TLS handshake failed
     * at once while a session was there to resume (a server or proxy that does not take it back) once more with a
     * full handshake, on a new transport, which stays. Not after a time-out: openHAB away, a second one would only wait
     * as long again.
     */
    fun send(cfg: OpenhabConfig.Cfg, method: String, path: String, contentType: String?, body: String?,
             timeoutMs: Int = 5000, maxBytes: Int = 256 * 1024): Response {
        var t = Transports.of(cfg)
        var last: Throwable? = null
        for (attempt in 0 until 3) {
            val info = OpenhabTransport.CallInfo()
            val began = System.currentTimeMillis()
            try {
                return call(t, cfg, method, path, contentType, body, timeoutMs, maxBytes, info)
            } catch (e: IOException) {
                last = e
                val quick = System.currentTimeMillis() - began < timeoutMs / 2 && e !is java.net.SocketTimeoutException
                when {
                    !quick -> break
                    info.pooled -> {
                        Log.d(TAG, "$method $path: the kept connection was closed, once more on a new one")
                        t.client.connectionPool.evictAll()
                    }
                    info.handshakeStarted && !info.handshakeDone && t.hasSession && e !is javax.net.ssl.SSLPeerUnverifiedException -> {
                        Log.w(TAG, "$method $path: no connection on the resumed TLS session (${e.message}), once more with a full handshake")
                        t = Transports.renew(cfg)
                    }
                    else -> break
                }
            } catch (e: Exception) {
                last = e
                break
            }
        }
        return Response(0, "", why(last ?: IOException("failed")))
    }

    private fun call(t: OpenhabTransport, cfg: OpenhabConfig.Cfg, method: String, path: String, contentType: String?,
                     body: String?, timeoutMs: Int, maxBytes: Int, info: OpenhabTransport.CallInfo): Response {
        val rb = body?.toRequestBody((contentType ?: "text/plain").toMediaType())
        val req = Request.Builder().url(cfg.url + path)
            .method(method, rb ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody() else null)
            .header("Accept", "application/json")
            .header("X-OpenHAB-Source", source)
            .apply { if (cfg.token.isNotEmpty()) header("Authorization", "Bearer ${cfg.token}") }
            .tag(OpenhabTransport.CallInfo::class.java, info)
            .build()
        val c = if (timeoutMs == 5000) t.client else t.client.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS).readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS).build()
        c.newCall(req).execute().use { r ->
            val text = r.body?.byteStream()?.use { String(it.readNBytesCompat(maxBytes)) } ?: ""
            return Response(r.code, text)
        }
    }

    /** What went wrong, in the page's words (Android's own are Java's). */
    private fun why(e: Throwable): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            e is javax.net.ssl.SSLPeerUnverifiedException || m.startsWith("Hostname ") ->
                "the certificate is not issued for this address (its host name check)"
            m.contains("Trust anchor") || m.contains("CertPathValidator") ->
                "its certificate is not trusted (a self-signed one or one of your own CA: choose \"My own CA\" and add it)"
            e is java.security.cert.CertificateExpiredException || m.contains("expired", ignoreCase = true) -> "its certificate has expired"
            e is java.net.SocketTimeoutException -> "server not reachable (no answer in time)"
            e is java.net.ConnectException -> "server not reachable (${m.substringAfter("): ", m)})"
            e is java.net.UnknownHostException -> "server not reachable (the name is not known)"
            e is javax.net.ssl.SSLException -> "https failed: $m"
            else -> m
        }
    }

    private fun trustAll(): SSLContext =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(OpenhabTransport.TrustAll), SecureRandom()) }

    /** The certificate chain `host:port` presents (unchecked), leaf first; empty when no TLS answers there. */
    fun chainOf(host: String, port: Int, timeoutMs: Int = 4000): List<X509Certificate> = runCatching {
        val f: SSLSocketFactory = trustAll().socketFactory
        val raw = java.net.Socket().apply { connect(InetSocketAddress(host.trim('[', ']'), port), timeoutMs); soTimeout = timeoutMs }
        (f.createSocket(raw, host.trim('[', ']'), port, true) as SSLSocket).use { s ->
            s.startHandshake()
            s.session.peerCertificates.filterIsInstance<X509Certificate>()
        }
    }.getOrDefault(emptyList())

    /** "AB:CD:..." of the SHA-256 of `der`, as the ESP32's page shows it. */
    fun fingerprint(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }

    fun pem(der: ByteArray): String =
        "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(der, Base64.NO_WRAP).chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"

    /** A JSON object of a body, null when it is none. */
    fun json(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()

    fun str(o: JsonObject?, k: String): String = runCatching { o?.get(k)?.jsonPrimitive?.contentOrNull }.getOrNull() ?: ""

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
