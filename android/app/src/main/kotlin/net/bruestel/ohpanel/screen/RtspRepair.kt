package net.bruestel.ohpanel.screen

import android.util.Log
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * What a camera says of its stream (the SDP it answers DESCRIBE with), made such that ExoPlayer takes it. It wants the
 * picture's parameter sets (sprop-...) in there, which many cameras leave out and send in the stream alone (RFC 6184
 * allows it): general ones are put in, and the decoder goes by those in the stream as they come. A sound it could not
 * read for the same reason is left out, not the picture with it.
 */
object RtspRepair {
    // 1920 x 1080, 25 a second: only to start with, but large enough for the buffers made by them
    private const val H264 = "sprop-parameter-sets=Z2QAKKyyAPAET8uAiAAAAwAIAAADAZB4wZJA,aOvDyyLA"
    private const val H265 = "sprop-vps=QAEMAf//AWAAAAMAkAAAAwAAAwB4lZgJ;sprop-sps=QgEBAWAAAAMAkAAAAwAAAwB4oAPAgBDlllZpJMrwFoCAAAADAIAAAAyE;sprop-pps=RAHBcrRiQA=="

    fun sdp(text: String): String {
        val lines = text.split('\n').map { it.trimEnd('\r') }.dropLastWhile { it.isEmpty() }
        val sections = mutableListOf(mutableListOf<String>())
        for (l in lines) { if (l.startsWith("m=")) sections.add(mutableListOf()); sections.last() += l }
        return (sections.take(1) + sections.drop(1).mapNotNull(::media)).flatten().joinToString("\r\n", postfix = "\r\n")
    }

    /** One stream's lines; null: left out. */
    private fun media(all: List<String>): List<String>? {
        val offer = all[0].trim().split(' ')
        val type = offer.getOrNull(3) ?: return all
        // the first format it offers alone: ExoPlayer goes by the last one described, offered or not
        val other = Regex("a=(rtpmap|fmtp):(?!${Regex.escape(type)} ).*", RegexOption.IGNORE_CASE)
        val lines = listOf(offer.take(4).joinToString(" ")) + all.drop(1).filterNot { other.matches(it) }
        val codec = lines.firstOrNull { it.startsWith("a=rtpmap:$type ", ignoreCase = true) }
            ?.substringAfter(' ')?.trim()?.substringBefore('/')?.uppercase() ?: return lines
        val at = lines.indexOfFirst { it.startsWith("a=fmtp:$type ", ignoreCase = true) }
        val given = if (at < 0) "" else lines[at].substringAfter(' ').trim().trimEnd(';')
        fun has(k: String) = given.split(';').any { it.trim().startsWith("$k=", ignoreCase = true) && it.substringAfter('=').isNotBlank() }
        fun value(k: String) = given.split(';').map { it.trim() }.firstOrNull { it.startsWith("$k=", ignoreCase = true) }?.substringAfter('=').orEmpty()
        fun with(more: String): List<String> {
            // one of them given empty is taken out: named twice, ExoPlayer takes neither
            val names = more.split(';').map { it.substringBefore('=') }
            val rest = given.split(';').map { it.trim() }.filter { p -> p.isNotEmpty() && names.none { p.substringBefore('=').equals(it, ignoreCase = true) } }
            val line = "a=fmtp:$type " + (rest + more).joinToString(";")
            return if (at < 0) lines + line else lines.toMutableList().also { it[at] = line }
        }
        return when (codec) {
            "H264" -> {
                // exactly one of each kind is taken: the first ones, of a camera that names several
                val sets = value("sprop-parameter-sets").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                fun first(nal: Int) = sets.firstOrNull { s -> runCatching { java.util.Base64.getDecoder().decode(s)[0].toInt() and 0x1F }.getOrNull() == nal }
                val sps = first(7); val pps = first(8)
                if (sps == null || pps == null) with(H264)
                else if (value("sprop-parameter-sets").trim() == "$sps,$pps") lines else with("sprop-parameter-sets=$sps,$pps")
            }
            "H265" -> if (has("sprop-vps") && has("sprop-sps") && has("sprop-pps")) lines else with(H265)
            // the sound's profile is asked for and not looked at
            "MPEG4-GENERIC" -> if (given.isEmpty()) null else if (has("profile-level-id")) lines else with("profile-level-id=1")
            "AMR", "AMR-WB" -> lines.takeIf { given.split(';').any { it.trim().startsWith("octet-align", ignoreCase = true) } && !has("interleaving") }
            "MP4A-LATM" -> lines.takeIf { has("config") }
            else -> lines
        }
    }

    /** The payload type of an AAC sound sent as MPEG4-GENERIC; -1: none. */
    internal fun aacType(sdp: String): Int = Regex("a=rtpmap:(\\d+) mpeg4-generic/", RegexOption.IGNORE_CASE).find(sdp)?.groupValues?.get(1)?.toIntOrNull() ?: -1

    /**
     * An RTP packet of [aac] sound without the ADTS header some cameras (Bosch) leave before the sound in it, where none
     * belongs: the decoder takes it for sound and gives up. Only one whose length says it is one; else as it is.
     */
    internal fun plainAac(p: ByteArray, aac: Int): ByteArray {
        fun u(i: Int) = p[i].toInt() and 0xFF
        if (p.size < 12 || u(1) and 0x7F != aac) return p
        val at = 12 + 4 * (u(0) and 0x0F)
        // one piece of sound in it (16 bits of headers: 13 its length, 3 its place), then the ADTS header
        if (u(0) and 0x10 != 0 || p.size < at + 4 + 7 || u(at) != 0 || u(at + 1) != 16) return p
        val n = (u(at + 2) shl 8 or u(at + 3)) shr 3
        val h = at + 4
        if (u(h) != 0xFF || u(h + 1) and 0xF6 != 0xF0) return p
        val said = (u(h + 3) and 3 shl 11) or (u(h + 4) shl 3) or (u(h + 5) shr 5)
        val head = if (u(h + 1) and 1 == 1) 7 else 9
        if (said != n || n <= head) return p
        val size = (n - head shl 3) or (u(at + 3) and 7)
        return p.copyOfRange(0, at + 2) + byteArrayOf((size shr 8).toByte(), size.toByte()) + p.copyOfRange(h + head, p.size)
    }

    /** What the camera sends, for the log: its streams and how they are packed. */
    fun offers(sdp: String): String = sdp.lines().map { it.trim() }
        .filter { l -> listOf("m=", "a=rtpmap:", "a=fmtp:").any { l.startsWith(it) } }.joinToString(" | ").take(900)

    /**
     * The answers as they come, the SDP among them repaired; after it all goes through as it is -- but with an AAC sound
     * among the streams, whose packets (between the answers: "$", the channel, the length) are looked at ([plainAac]).
     */
    class Answers(input: InputStream, private val told: (String) -> Unit = {}) : FilterInputStream(input.buffered(16 * 1024)) {
        private var ready: ByteArrayInputStream? = null
        private var done = false
        private var aac = -1

        private fun exactly(n: Int): ByteArray {
            val b = ByteArray(n)
            var at = 0
            while (at < n) { val r = `in`.read(b, at, n - at); if (r < 0) return b.copyOf(at); at += r }
            return b
        }

        /** One answer or packet read whole; false: the rest is not looked at. */
        private fun fill(): Boolean {
            if ((ready?.available() ?: 0) > 0) return true
            ready = null
            if (done) return false
            `in`.mark(1)
            val first = `in`.read()
            `in`.reset()
            if (first == '$'.code && aac >= 0) {
                val head = exactly(4)
                val packet = if (head.size < 4) ByteArray(0) else plainAac(exactly((head[2].toInt() and 0xFF shl 8) or (head[3].toInt() and 0xFF)), aac)
                if (head.size == 4) { head[2] = (packet.size shr 8).toByte(); head[3] = packet.size.toByte() }
                ready = ByteArrayInputStream(head + packet)
                return true
            }
            if (first != 'R'.code) { done = true; return false }   // no answer ("RTSP/1.0 200 OK"): the end
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n") && !head.endsWith("\n\n")) {
                val c = `in`.read()
                if (c < 0) break
                head.append(c.toChar())
                if (head.length > 32 * 1024) throw IOException("an RTSP answer without an end")
            }
            val lines = head.toString().trimEnd().lines()
            fun header(k: String) = lines.firstOrNull { it.startsWith("$k:", ignoreCase = true) }?.substringAfter(':')?.trim()
            val n = header("Content-Length")?.toIntOrNull() ?: 0
            if (n > 1024 * 1024) throw IOException("an RTSP answer of $n bytes")
            var body = exactly(n)
            var top = head.toString()
            if (n > 0 && header("Content-Type")?.startsWith("application/sdp", ignoreCase = true) == true) {
                val said = String(body, Charsets.ISO_8859_1)
                told(said)
                val better = sdp(said)
                body = better.toByteArray(Charsets.ISO_8859_1)
                aac = aacType(better)
                top = lines.joinToString("\r\n", postfix = "\r\n\r\n") { if (it.startsWith("Content-Length:", ignoreCase = true)) "Content-Length: ${body.size}" else it }
                done = aac < 0
            }
            ready = ByteArrayInputStream(top.toByteArray(Charsets.ISO_8859_1) + body)
            return true
        }

        override fun read(): Int = if (fill()) ready!!.read() else super.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else if (fill()) ready!!.read(b, off, len) else super.read(b, off, len)
        override fun available(): Int = ready?.available()?.takeIf { it > 0 } ?: super.available()
        override fun markSupported() = false
    }

    /** The connections to a camera, plain or by [secure] (rtsps), their answers repaired. */
    class Sockets(private val secure: CameraTls?) : SocketFactory() {
        override fun createSocket(host: String, port: Int): Socket {
            val s = secure?.createSocket(host, port) ?: Socket().apply {
                try { connect(InetSocketAddress(host, port), 8000) } catch (e: IOException) { close(); throw e }
            }
            return Repaired(s)
        }
        override fun createSocket(host: java.net.InetAddress, port: Int) = createSocket(host.hostAddress!!, port)
        override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress?, localPort: Int) = createSocket(host, port)
        override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress?, localPort: Int) = createSocket(address, port)
    }

    /** What ExoPlayer uses of a socket: its two streams and closing it. */
    private class Repaired(private val s: Socket) : Socket() {
        private val answers by lazy { Answers(s.getInputStream()) { Log.i("OHpanel.Video", "the camera offers " + offers(it)) } }
        override fun getInputStream(): InputStream = answers
        override fun getOutputStream(): java.io.OutputStream = s.getOutputStream()
        override fun isConnected() = s.isConnected
        override fun isClosed() = s.isClosed
        override fun close() = s.close()
    }
}
