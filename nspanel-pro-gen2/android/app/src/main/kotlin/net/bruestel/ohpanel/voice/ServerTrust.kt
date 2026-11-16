package net.bruestel.ohpanel.voice

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Trusting one's own voice server over https: its certificate comes from its own CA (as the panel's own does), which
 * no device knows. Paired once (Settings → Voice assistant): the CA fetched from the server's handshake, its SHA-256
 * fingerprint shown to be compared with the one on the voice server's settings page, then kept (prefs "voice":
 * server_ca) and trusted for the voice server's calls -- beside the system's CAs, for a certificate from Let's
 * Encrypt and the like. The host name is checked as ever.
 */
object ServerTrust {
    class Ca(val pem: String, val sha256: String, val subject: String, val notAfter: Long)

    fun parse(pem: String): X509Certificate? = runCatching {
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.trim().toByteArray())) as X509Certificate
    }.getOrNull()

    fun sha256(c: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }

    fun describe(pem: String): Ca? = parse(pem)?.let { Ca(pem.trim(), sha256(it), it.subjectX500Principal.name, it.notAfter.time) }

    private fun pem(c: X509Certificate): String =
        "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(c.encoded) + "\n-----END CERTIFICATE-----\n"

    /**
     * The CA the https server at [server] shows in its handshake (the last of its chain, a CA certificate where there
     * is one), read without trusting it -- for its fingerprint to be confirmed, never used before that.
     */
    fun fetch(server: String): Ca {
        val u = server.toHttpUrl()
        require(u.isHttps) { "only for an https address" }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll()), null) }
        val sock = ctx.socketFactory.createSocket() as SSLSocket
        sock.use { s ->
            s.connect(InetSocketAddress(u.host, u.port), 4000)
            s.soTimeout = 4000
            s.startHandshake()
            val chain = s.session.peerCertificates.filterIsInstance<X509Certificate>()
            val ca = chain.lastOrNull { it.basicConstraints >= 0 } ?: chain.lastOrNull() ?: throw IllegalStateException("no certificate")
            return Ca(pem(ca), sha256(ca), ca.subjectX500Principal.name, ca.notAfter.time)
        }
    }

    /** Every certificate taken: for reading one before trusting it, and for "accept all". */
    fun trustAll(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** The system's CAs and [caPem] (none: null, the system's alone). */
    fun trustManager(caPem: String): X509TrustManager? {
        val ca = caPem.takeIf { it.isNotBlank() }?.let { parse(it) } ?: return null
        fun tmOf(ks: KeyStore?) = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(ks) }.trustManagers.filterIsInstance<X509TrustManager>().first()
        val system = tmOf(null)
        val own = tmOf(KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("voice", ca) })
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try { system.checkServerTrusted(chain, authType) } catch (e: java.security.cert.CertificateException) { own.checkServerTrusted(chain, authType) }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers + own.acceptedIssuers
        }
    }
}
