package net.bruestel.ohpanel.screen

import net.bruestel.ohpanel.voice.ServerTrust
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * A camera's TLS connection for rtsps:// (RTSP and the video both in it): its certificate checked as a browser would, or
 * not at all (the page's "tls_verify": false -- most cameras made theirs themselves).
 */
class CameraTls(private val verify: Boolean) : SocketFactory() {
    companion object {
        private const val TIMEOUT_MS = 8000
        /** Takes any certificate. */
        val any: SSLContext by lazy { SSLContext.getInstance("TLS").apply { init(null, arrayOf(ServerTrust.trustAll()), null) } }
    }

    override fun createSocket(host: String, port: Int): Socket {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            plain.soTimeout = TIMEOUT_MS   // a server that speaks no TLS answers nothing
            val s = (if (verify) SSLContext.getDefault() else any).socketFactory.createSocket(plain, host, port, true) as SSLSocket
            s.startHandshake()
            if (verify && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) throw IOException("the certificate is for another name")
            s.soTimeout = 0
            return s
        } catch (e: Exception) { runCatching { plain.close() }; throw e }
    }

    override fun createSocket(host: InetAddress, port: Int): Socket = createSocket(host.hostAddress!!, port)
    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = createSocket(host, port)
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = createSocket(address, port)
}
