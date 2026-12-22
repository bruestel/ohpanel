package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.EOFException
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder

/** What a video page plays (VideoPage), apart from what plays it: its address, how it is sent, a camera's pictures. */
object VideoSource {
    enum class Kind { RTSP, HLS, FILE, ASK }

    /** An address the page can play: a camera's rtsp(s)://, http(s)://, a path on openHAB. */
    fun playable(t: String) = t.startsWith("rtsp://") || t.startsWith("rtsps://") || t.startsWith("http://") || t.startsWith("https://") ||
        (t.length > 1 && t[0] == '/' && t[1] != '/')

    /** How it is sent, by its address; [Kind.ASK] where only the server's answer tells ([kindOf] its content type). */
    fun kind(address: String): Kind {
        if (address.startsWith("rtsp://") || address.startsWith("rtsps://")) return Kind.RTSP
        val path = address.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> Kind.HLS
            listOf(".mp4", ".m4v", ".mov", ".webm", ".mkv", ".ts").any { path.endsWith(it) } -> Kind.FILE
            else -> Kind.ASK
        }
    }

    fun kindOf(contentType: String): Kind =
        if (contentType.contains("mpegurl", ignoreCase = true)) Kind.HLS else Kind.FILE

    /** "multipart/x-mixed-replace; boundary=...": a camera's pictures one after the other (MJPEG); its boundary, else null. */
    fun boundary(contentType: String): String? {
        if (!contentType.trim().startsWith("multipart/", ignoreCase = true)) return null
        val given = contentType.split(';').map { it.trim() }.firstOrNull { it.startsWith("boundary=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"', ' ').orEmpty()
        return given.removePrefix("--")
    }

    /** An address without its user and password ("http://user:pass@cam/x"), and those: a header's or a player's to say. */
    fun login(address: String): Pair<String, Pair<String, String>?> {
        val at = address.indexOf("://").takeIf { it > 0 } ?: return address to null
        val host = address.substring(at + 3).substringBefore('/').substringBefore('?')
        val end = host.lastIndexOf('@').takeIf { it >= 0 } ?: return address to null
        fun plain(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
        val who = host.substring(0, end)
        return address.substring(0, at + 3) + address.substring(at + 3 + end + 1) to
            (plain(who.substringBefore(':')) to plain(who.substringAfter(':', "")))
    }

    /** An address with the login of the page's own fields in it, where it has none; a path on openHAB needs none. */
    fun withLogin(address: String, user: String, password: String): String {
        val at = address.indexOf("://")
        if (user.isEmpty() || at < 0 || login(address).second != null) return address
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return address.substring(0, at + 3) + enc(user) + ":" + enc(password) + "@" + address.substring(at + 3)
    }

    /** An rtsps address with its port: 322 where it names none (the player takes 554, plain RTSP's). */
    fun withPort(address: String): String {
        if (!address.startsWith("rtsps://")) return address
        val rest = address.removePrefix("rtsps://")
        val host = rest.takeWhile { it != '/' && it != '?' }
        return if (Regex(":\\d+$").containsMatchIn(host.substringAfterLast('@'))) address else "rtsps://$host:322${rest.drop(host.length)}"
    }

    /** A panel configuration without its cameras' passwords (a backup without them): the pages' "password", a login in an address. */
    fun withoutPasswords(config: JsonObject): JsonObject {
        val pages = config["pages"] as? JsonArray ?: return config
        return JsonObject(config + ("pages" to JsonArray(pages.map { p ->
            if (p !is JsonObject) return@map p
            val url = (p["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            JsonObject((p - "password") + if (url == null) emptyMap() else mapOf("url" to JsonPrimitive(login(url).first)))
        })))
    }

    /** [config] (a backup without the passwords) with those of [had] for the same page at the same address. */
    fun keepPasswords(config: JsonObject, had: JsonObject): JsonObject {
        fun url(p: JsonObject) = (p["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val pages = config["pages"] as? JsonArray ?: return config
        val before = (had["pages"] as? JsonArray)?.filterIsInstance<JsonObject>()?.associateBy { it["id"] } ?: return config
        return JsonObject(config + ("pages" to JsonArray(pages.map { p ->
            val old = (p as? JsonObject)?.let { before[it["id"]] } ?: return@map p
            val now = url(p); val then = url(old)
            if (now == null || then == null || login(then).first != now) return@map p
            JsonObject(p + (if ("password" !in p && "password" in old) mapOf("password" to old.getValue("password")) else emptyMap()) +
                ("url" to JsonPrimitive(then)))
        })))
    }

    /** For the log and the preview: no login, no query (a token may be in it). */
    fun shown(address: String): String = login(address).first.substringBefore('?').take(80)

    /** Whether an address is on the server at [base] (openHAB's), which its token may go to. */
    fun sameServer(address: String, base: String): Boolean = runCatching {
        val a = URI(login(address).first.substringBefore('?')); val b = URI(base)
        fun port(u: URI) = if (u.port >= 0) u.port else if (u.scheme.equals("https", true)) 443 else 80
        a.host != null && a.scheme.equals(b.scheme, true) && a.host.equals(b.host, true) && port(a) == port(b)
    }.getOrDefault(false)
}

/** The pictures of an MJPEG stream, one after the other: each part's bytes, by its Content-Length or up to the next boundary. */
class MjpegReader(input: InputStream, boundary: String) {
    companion object { private const val MAX = 8 * 1024 * 1024 }

    private val from = input.buffered(32 * 1024)
    private val mark = "--$boundary".toByteArray(Charsets.ISO_8859_1)
    /** the boundary before the next part read already (it ended the last one) */
    private var atPart = false

    private fun line(): String {
        val s = StringBuilder()
        while (true) {
            val c = from.read()
            if (c < 0) throw EOFException("the stream ended")
            if (c == '\n'.code) return s.toString().trimEnd('\r')
            if (s.length < 1024) s.append(c.toChar())
        }
    }

    /** The next picture's bytes; an [EOFException] when the stream ends. */
    fun next(): ByteArray {
        while (true) {
            if (!atPart) while (!line().startsWith("--")) { /* up to the part's boundary */ }
            atPart = false
            var length = -1
            while (true) {
                val h = line()
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) length = h.substringAfter(':').trim().toIntOrNull() ?: -1
            }
            if (length > MAX) throw java.io.IOException("a picture larger than $MAX bytes")
            val part = if (length > 0) exactly(length) else untilMark()
            if (part.isNotEmpty()) return part
        }
    }

    private fun exactly(n: Int): ByteArray {
        val b = ByteArray(n)
        var at = 0
        while (at < n) { val r = from.read(b, at, n - at); if (r < 0) throw EOFException("the stream ended"); at += r }
        return b
    }

    private fun untilMark(): ByteArray {
        val out = java.io.ByteArrayOutputStream(64 * 1024)
        // the boundary at a line's start: what looked like it and was not goes into the picture
        val end = "\r\n".toByteArray() + mark
        var hit = 0
        while (true) {
            val c = from.read()
            if (c < 0) throw EOFException("the stream ended")
            if (c == end[hit].toInt() and 0xFF) { if (++hit == end.size) { line(); atPart = true; return out.toByteArray() }; continue }
            if (hit > 0) { out.write(end, 0, hit); hit = 0 }
            if (c == end[0].toInt() and 0xFF) hit = 1 else out.write(c)
            if (out.size() > MAX) throw java.io.IOException("a picture larger than $MAX bytes")
        }
    }
}
