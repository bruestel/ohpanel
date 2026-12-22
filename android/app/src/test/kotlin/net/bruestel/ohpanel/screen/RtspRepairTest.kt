package net.bruestel.ohpanel.screen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtspRepairTest {
    private val head = "v=0\r\no=- 0 0 IN IP4 10.0.0.1\r\ns=x\r\nt=0 0\r\na=control:*\r\n"
    private fun video(codec: String, more: String = "") = "m=video 0 RTP/AVP 96\r\na=rtpmap:96 $codec/90000\r\n${more}a=control:trackID=1\r\n"

    @Test fun `parameter sets put in where the camera names none`() {
        val none = RtspRepair.sdp(head + video("H264"))
        assertTrue(none, Regex("(?m)^a=fmtp:96 sprop-parameter-sets=[^,;]+,[^,;\r]+").containsMatchIn(none))
        val some = RtspRepair.sdp(head + video("H264", "a=fmtp:96 packetization-mode=1; profile-level-id=640028; sprop-parameter-sets=\r\n"))
        assertTrue(some, "a=fmtp:96 packetization-mode=1;profile-level-id=640028;sprop-parameter-sets=Z2" in some)
        assertEquals(1, Regex("sprop-parameter-sets").findAll(some).count())
        val h265 = RtspRepair.sdp(head + video("H265"))
        assertTrue(h265, listOf("sprop-vps=", "sprop-sps=", "sprop-pps=").all { it in h265 })
    }

    @Test fun `a camera that says all is left as it is`() {
        val s = head + video("H264", "a=fmtp:96 packetization-mode=1; sprop-parameter-sets=Z2QAKA==,aOvD; profile-level-id=640028\r\n") +
            "m=audio 0 RTP/AVP 0\r\na=rtpmap:0 PCMU/8000\r\na=control:trackID=2\r\n"
        assertEquals(s, RtspRepair.sdp(s))
    }

    @Test fun `of several parameter sets the first of each kind`() {
        fun sets(v: String) = Regex("sprop-parameter-sets=([^;\r]*)").find(RtspRepair.sdp(head + video("H264", "a=fmtp:96 packetization-mode=1; sprop-parameter-sets=$v\r\n")))!!.groupValues[1]
        assertEquals("Z2QAKA==,aOvD", sets("Z2QAKA==,aOvD,aOvE"))
        assertEquals("Z2QAKA==,aOvD", sets("Z2QAKA==,aOvD,"))
        assertTrue(sets("Z2QAKA==,").startsWith("Z2QAKKyy"))       // no second kind: the general ones
    }

    @Test fun `a sound's description made whole or left out`() {
        fun sound(codec: String, fmtp: String) = RtspRepair.sdp(head + "m=audio 0 RTP/AVP 97\r\na=rtpmap:97 $codec\r\na=fmtp:97 $fmtp\r\n" + video("H264"))
        assertTrue("a=fmtp:97 mode=AAC-hbr;config=1408;profile-level-id=1" in sound("mpeg4-generic/16000/1", "mode=AAC-hbr; config=1408"))
        assertFalse("audio" in sound("AMR/8000", "mode-set=7"))
        assertTrue("audio" in sound("AMR/8000", "octet-align=1"))
    }

    @Test fun `of several formats the one offered first`() {
        // a Bosch camera's
        val s = RtspRepair.sdp(head + "m=video 0 RTP/AVP 35\r\na=rtpmap:35 H264/90000\r\na=rtpmap:102 H265/90000\r\na=control:v\r\n")
        assertTrue(s, "a=fmtp:35 sprop-parameter-sets=" in s && "a=control:v" in s)
        assertFalse(s, "H265" in s)
        val two = RtspRepair.sdp(head + "m=video 0 RTP/AVP 96 97\r\na=rtpmap:96 H265/90000\r\na=rtpmap:97 H264/90000\r\na=fmtp:97 packetization-mode=1\r\n")
        assertTrue(two, "m=video 0 RTP/AVP 96\r\n" in two && "a=fmtp:96 sprop-vps=" in two && "97" !in two)
    }

    @Test fun `a sound that cannot be read left out, not the picture`() {
        val s = RtspRepair.sdp(head + "m=audio 0 RTP/AVP 97\r\na=rtpmap:97 MPEG4-GENERIC/16000/1\r\na=control:trackID=2\r\n" + video("H264"))
        assertFalse(s, "audio" in s)
        assertTrue(s, "m=video" in s && "a=control:trackID=1" in s)
    }

    @Test fun `the answers go through, the SDP among them repaired, what follows untouched`() {
        val asked = "RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nContent-Length: 3\r\n\r\nno!"
        val sdp = head + video("H264")
        val told = "RTSP/1.0 200 OK\r\nCSeq: 2\r\ncontent-type: application/sdp\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp"
        val after = "RTSP/1.0 200 OK\r\nCSeq: 3\r\n\r\n".toByteArray() + byteArrayOf(36, 0, 0, 3, -1, 13, 10)
        val out = RtspRepair.Answers((asked.toByteArray() + told.toByteArray() + after).inputStream()).readBytes()
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue(text.startsWith(asked))
        val fixed = RtspRepair.sdp(sdp)
        assertTrue(text, "Content-Length: ${fixed.length}\r\n\r\n$fixed" in text)
        assertArrayEquals(after, out.copyOfRange(out.size - after.size, out.size))
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val rtp = "80e0a3eab9883c20d802e82a"                 // payload type 96
    private val sound = "01020304050607080910"
    // 17 bytes said (10 and the 7 of the ADTS header), as a Bosch camera sends them
    private val bosch = hex(rtp + "0010" + "0088" + "fff1604002" + "3ffc" + sound)

    @Test fun `an ADTS header where none belongs taken out`() {
        assertArrayEquals(hex(rtp + "0010" + "0050" + sound), RtspRepair.plainAac(bosch, 96))
        assertArrayEquals(bosch, RtspRepair.plainAac(bosch, 97))                                  // another stream's
        val plain = hex(rtp + "0010" + "0050" + sound)
        assertArrayEquals(plain, RtspRepair.plainAac(plain, 96))
        val sameStart = hex(rtp + "0010" + "0050" + "fff16040023ffc010203")                       // sound that only begins so
        assertArrayEquals(sameStart, RtspRepair.plainAac(sameStart, 96))
    }

    @Test fun `in the stream, between answers and pictures`() {
        val sdp = head + "m=audio 0 RTP/AVP 96\r\na=rtpmap:96 mpeg4-generic/16000/1\r\na=fmtp:96 profile-level-id=1; mode=AAC-hbr; config=1408\r\n"
        val told = "RTSP/1.0 200 OK\r\nContent-Type: application/sdp\r\nContent-Length: ${sdp.length}\r\n\r\n$sdp".toByteArray()
        fun packet(ch: Int, p: ByteArray) = byteArrayOf(36, ch.toByte(), 0, p.size.toByte()) + p
        val picture = packet(0, hex("80230001000000000000000124") + byteArrayOf(82, 36, 13, 10))
        val ok = "RTSP/1.0 200 OK\r\nCSeq: 9\r\n\r\n".toByteArray()
        val out = RtspRepair.Answers((told + ok + picture + packet(2, bosch) + ok + picture).inputStream()).readBytes()
        assertArrayEquals(told + ok + picture + packet(2, hex(rtp + "0010" + "0050" + sound)) + ok + picture, out)
    }
}
