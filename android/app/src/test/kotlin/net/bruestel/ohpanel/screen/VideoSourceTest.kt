package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException

class VideoSourceTest {
    @Test fun `how an address is sent`() {
        assertEquals(VideoSource.Kind.RTSP, VideoSource.kind("rtsp://cam:8554/door"))
        assertEquals(VideoSource.Kind.HLS, VideoSource.kind("http://cam/live/index.M3U8?x=1.mp4"))
        assertEquals(VideoSource.Kind.FILE, VideoSource.kind("/static/clip.mp4"))
        assertEquals(VideoSource.Kind.ASK, VideoSource.kind("http://cam:1984/api/stream.mjpeg?src=door"))
        assertEquals(VideoSource.Kind.HLS, VideoSource.kindOf("application/vnd.apple.mpegurl"))
        assertEquals(VideoSource.Kind.RTSP, VideoSource.kind("rtsps://nvr:7441/door"))
        assertTrue(VideoSource.playable("rtsps://nvr:7441/door"))
        assertFalse(VideoSource.playable("//cam/x.mp4"))
        assertFalse(VideoSource.playable("NULL"))
    }

    @Test fun `the login kept apart and out of the log`() {
        assertEquals("rtsp://cam:554/s?a=b" to ("me" to "p@s:s"), VideoSource.login("rtsp://me:p%40s:s@cam:554/s?a=b"))
        assertEquals("http://cam/a@b" to null, VideoSource.login("http://cam/a@b"))
        assertEquals("http://cam/live", VideoSource.shown("http://me:secret@cam/live?token=abc"))
    }

    @Test fun `rtsps' own port where none is named`() {
        assertEquals("rtsps://nvr:7441/x", VideoSource.withPort("rtsps://nvr:7441/x"))
        assertEquals("rtsps://me:12@nvr:322/x?a=1:2", VideoSource.withPort("rtsps://me:12@nvr/x?a=1:2"))
        assertEquals("rtsps://nvr:322", VideoSource.withPort("rtsps://nvr"))
        assertEquals("rtsp://cam/x", VideoSource.withPort("rtsp://cam/x"))
    }

    @Test fun `the page's own login put in and out again as it was typed`() {
        val a = VideoSource.withLogin("rtsps://nvr/x", "me@home", "p@s/s:ö +%")
        assertEquals("rtsps://nvr/x" to ("me@home" to "p@s/s:ö +%"), VideoSource.login(a))
        assertEquals("rtsps://nvr:322/x", VideoSource.login(VideoSource.withPort(a)).first)
        assertEquals("rtsp://a:b@nvr/x", VideoSource.withLogin("rtsp://a:b@nvr/x", "me", "x"))   // the address' own first
        assertEquals("/static/a.mp4", VideoSource.withLogin("/static/a.mp4", "me", "x"))
        assertEquals("rtsp://nvr/x", VideoSource.withLogin("rtsp://nvr/x", "", ""))
    }

    @Test fun `a backup without passwords has no camera's`() {
        val c = Json.parseToJsonElement("""{"version":1,"pages":[{"id":"a","type":"video","url":"rtsp://me:x@cam/s?a=1","user":"me","password":"geheim"},
            {"id":"b","type":"buttons","buttons":[]}]}""") as JsonObject
        val out = VideoSource.withoutPasswords(c).toString()
        assertFalse(out, "geheim" in out || "me:x@" in out)
        assertTrue(out, "rtsp://cam/s?a=1" in out && "\"user\":\"me\"" in out && "\"id\":\"b\"" in out)
    }

    @Test fun `openHAB's token to openHAB alone`() {
        assertTrue(VideoSource.sameServer("http://oh:8080/static/a.mp4", "http://oh:8080"))
        assertTrue(VideoSource.sameServer("https://oh/static/a.mp4", "https://oh:443/"))
        assertFalse(VideoSource.sameServer("http://oh:80800/a.mp4", "http://oh:8080"))
        assertFalse(VideoSource.sameServer("http://oh:8080@evil/a.mp4", "http://oh:8080"))
        assertFalse(VideoSource.sameServer("http://oh:8080.evil/a.mp4", "http://oh:8080"))
    }

    private fun stream(vararg parts: ByteArray) = parts.reduce { a, b -> a + b }.inputStream()
    private val one = byteArrayOf(-1, -40, 13, 10, 45, 45, 98, 1, -1, -39)     // with "\r\n--b" in it, not the boundary
    private val two = byteArrayOf(-1, -40, 13, 13, 10, 2, -1, -39)

    @Test fun `a camera's pictures by their length`() {
        assertEquals("frame", VideoSource.boundary("multipart/x-mixed-replace; boundary=\"--frame\""))
        assertNull(VideoSource.boundary("video/mp4"))
        val r = MjpegReader(stream("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${one.size}\r\n\r\n".toByteArray(), one,
            "\r\n--frame\r\ncontent-length: ${two.size}\r\n\r\n".toByteArray(), two), "frame")
        assertArrayEquals(one, r.next()); assertArrayEquals(two, r.next())
        assertTrue(runCatching { r.next() }.exceptionOrNull() is EOFException)
    }

    @Test fun `and without one, up to the boundary`() {
        val r = MjpegReader(stream("--bnd\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray(), one, "\r\n--bnd\r\n\r\n".toByteArray(), two,
            "\r\n--bnd\r\n\r\n".toByteArray()), "bnd")
        assertArrayEquals(one, r.next()); assertArrayEquals(two, r.next())
    }
}
