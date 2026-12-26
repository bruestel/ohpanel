package net.bruestel.ohpanel.spotify

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SonosTest {
    private val asked = ArrayList<Pair<String, String>>()   // the action, its body
    private val answers = HashMap<String, (String) -> String>()   // an element's text, or "!code"
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val action = r.header("SOAPACTION")!!.substringAfter('#').trim('"')
        val body = Buffer().also { r.body!!.writeTo(it) }.readUtf8()
        asked += action to body
        val a = answers[action]?.invoke(body).orEmpty()
        val bad = a.startsWith("!")
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(if (bad) 500 else 200).message("x")
            .body((if (bad) "<errorCode>${a.drop(1)}</errorCode>" else "<s:Body>$a</s:Body>").toResponseBody("text/xml".toMediaType())).build()
    }.build()
    private val sonos = Sonos(http, 1)
    private val study = Sonos.Group("R1", "10.0.0.5", listOf(Sonos.Room("R1", "Study", "10.0.0.5")))
    private val actions get() = asked.map { it.first }

    @Test fun `the groups - a pair one room, a bridge none, the coordinator first`() {
        fun member(id: String, name: String, ip: String, more: String = "") = """<ZoneGroupMember UUID="$id" Location="http://$ip:1400/xml/d.xml" ZoneName="$name"$more/>"""
        val state = "<ZoneGroupState><ZoneGroups>" +
            """<ZoneGroup Coordinator="K" ID="K:1">${member("B", "Bath", "10.0.0.2")}${member("K", "Kitchen &amp; Bar", "10.0.0.1")}</ZoneGroup>""" +
            """<ZoneGroup Coordinator="A" ID="A:1">${member("A", "Attic", "10.0.0.3")}${member("A2", "Attic", "10.0.0.4", " Invisible=\"1\"")}</ZoneGroup>""" +
            """<ZoneGroup Coordinator="X" ID="X:1">${member("X", "BRIDGE", "10.0.0.9", " Invisible=\"1\"")}</ZoneGroup></ZoneGroups></ZoneGroupState>"""
        answers["GetZoneGroupState"] = { "<ZoneGroupState>${Sonos.escape(state)}</ZoneGroupState>" }
        val g = sonos.groups("10.0.0.1")
        assertEquals(listOf("Attic", "Kitchen & Bar + Bath"), g.map { it.name })
        assertEquals("10.0.0.1", g[1].ip)
    }

    @Test fun `what plays`() {
        answers["GetTransportInfo"] = { "<CurrentTransportState>PLAYING</CurrentTransportState>" }
        val meta = """<DIDL-Lite><item><upnp:albumArtURI>/getaa?s=1&amp;u=x</upnp:albumArtURI><dc:title>Salt &amp; Pepper</dc:title><dc:creator>X</dc:creator><upnp:album>Y</upnp:album></item></DIDL-Lite>"""
        answers["GetPositionInfo"] = { "<TrackMetaData>${Sonos.escape(meta)}</TrackMetaData>" }
        answers["GetGroupVolume"] = { "<CurrentVolume>21</CurrentVolume>" }
        answers["GetGroupMute"] = { "!801" }
        assertEquals(Playing(true, "Salt & Pepper", "X", "Y", "http://10.0.0.5:1400/getaa?s=1&u=x", 21, false), sonos.now(study))
    }

    @Test fun `an album in place of the queue, the old one kept until it is in`() {
        answers["Browse"] = { "<TotalMatches>4</TotalMatches>" }
        answers["AddURIToQueue"] = { "<NumTracksAdded>17</NumTracksAdded>" }
        sonos.play(study, "spotify:album:abc", false) { error("not asked for") }
        assertEquals(listOf("GetTransportSettings", "Browse", "AddURIToQueue", "RemoveTrackRangeFromQueue", "SetAVTransportURI", "SetPlayMode", "Seek", "Play"), actions)
        assertTrue("x-rincon-cpcontainer:1004206cspotify%3aalbum%3aabc<" in asked[2].second)
        assertTrue("<StartingIndex>1</StartingIndex><NumberOfTracks>4</NumberOfTracks>" in asked[3].second)
        assertTrue("x-rincon-queue:R1#0" in asked[4].second)
    }

    @Test fun `a list the speakers may not open - its titles, the sound after the first of them`() {
        answers["Browse"] = { "<TotalMatches>0</TotalMatches>" }
        answers["AddURIToQueue"] = { "!800" }
        answers["AddMultipleURIsToQueue"] = { "<NumTracksAdded>16</NumTracksAdded>" }
        val more = sonos.play(study, "spotify:playlist:abc", true) { List(10) { "spotify:track:t$it" } + "spotify:local:x" }!!
        assertEquals("Play", actions.last())   // back once it sounds, the rest by and by
        assertTrue(more.send())
        assertFalse(more.send())
        assertEquals(listOf("GetTransportSettings", "Browse", "AddURIToQueue", "AddMultipleURIsToQueue", "SetAVTransportURI", "SetPlayMode", "Seek", "Play",
            "AddMultipleURIsToQueue", "AddMultipleURIsToQueue"), actions)
        assertTrue("<NumberOfURIs>2</NumberOfURIs>" in asked.last().second)
        assertTrue("SHUFFLE_NOREPEAT" in asked[5].second)
    }

    @Test fun `shuffled before - in order while the new list comes in, as before where none does`() {
        answers["GetTransportSettings"] = { "<PlayMode>SHUFFLE</PlayMode>" }
        answers["AddURIToQueue"] = { "<NumTracksAdded>17</NumTracksAdded>" }
        fun modes() = asked.filter { it.first == "SetPlayMode" }.map { Regex("<NewPlayMode>(.*?)<").find(it.second)!!.groupValues[1] }
        sonos.play(study, "spotify:album:abc", false) { error("not asked for") }
        assertTrue(actions.indexOf("SetPlayMode") < actions.indexOf("AddURIToQueue"))
        assertEquals(listOf("NORMAL", "NORMAL"), modes())
        asked.clear(); answers["AddURIToQueue"] = { "!800" }
        assertThrows(IOException::class.java) { sonos.play(study, "spotify:album:abc", false) { emptyList() } }
        assertEquals(listOf("NORMAL", "SHUFFLE"), modes())
    }

    @Test fun `titles one by one shuffled - all of them, not only the first few sent`() {
        answers["AddURIToQueue"] = { "!800" }
        answers["AddMultipleURIsToQueue"] = { "<NumTracksAdded>16</NumTracksAdded>" }
        val list = List(200) { "spotify:track:t$it" }
        val more = sonos.play(study, "spotify:playlist:abc", true) { list }!!
        while (more.send()) Unit
        val sent = asked.filter { it.first == "AddMultipleURIsToQueue" }.flatMap { Regex("<EnqueuedURIs>(.*?)<").find(it.second)!!.groupValues[1].split(' ') }.map { it.replace("%3a", ":") }
        assertEquals(list.toSet(), sent.toSet()); assertEquals(200, sent.size)
        assertTrue(sent.take(16).any { it !in list.take(16) })
        assertEquals(1, target())
    }

    private fun target() = Regex("<Target>(\\d+)<").find(asked.last { it.first == "Seek" }.second)!!.groupValues[1].toInt()
    @Test fun `from a title on - found in the queue, where some before it are left out`() {
        val sixth = SpotifyLibrary.Title(5, "spotify:track:t5", "Six", "X", "")
        answers["AddURIToQueue"] = { "<NumTracksAdded>9</NumTracksAdded>" }
        answers["Browse"] = { "<Result>${Sonos.escape(listOf("t0", "t2", "t3", "t5", "t6").joinToString("") { "<item id=\"x\"><res>x-sonos-spotify:spotify%3atrack%3a$it?sid=9</res></item>" })}</Result><TotalMatches>0</TotalMatches>" }
        sonos.play(study, "spotify:playlist:abc", false, sixth) { error("not asked for") }
        assertEquals(4, target())
        answers["Browse"] = { "<TotalMatches>0</TotalMatches>" }   // not found: its place in the list
        sonos.play(study, "spotify:playlist:abc", false, sixth) { error("not asked for") }
        assertEquals(6, target())
        answers["AddURIToQueue"] = { "!800" }   // title by title: they begin with it
        answers["AddMultipleURIsToQueue"] = { "<NumTracksAdded>1</NumTracksAdded>" }
        sonos.play(study, "spotify:playlist:abc", false, sixth) { listOf("spotify:track:t5") }
        assertEquals(1, target())
    }

    @Test fun `Spotify's app plays on it - no queue here, on title by title`() {
        answers["GetMediaInfo"] = { "<CurrentURI>x-sonos-vli:R1:2,spotify:abc</CurrentURI>" }
        assertEquals(SpotifyLibrary.Queue(emptyList(), 0, null), sonos.queue(study))
        sonos.jump(study, SpotifyLibrary.Title(3, "spotify:track:x", "X", "", ""), 3)
        assertEquals(3, actions.count { it == "Next" })
        assertTrue("Seek" !in actions)
    }

    @Test fun `the queue - what was played, the title that plays, more of it`() {
        answers["GetMediaInfo"] = { "<CurrentURI>x-rincon-queue:R1#0</CurrentURI>" }
        answers["GetPositionInfo"] = { "<Track>3</Track>" }
        val item = """<item id="Q:0/1"><res duration="1">x-sonos-spotify:spotify%3atrack%3aabc?sid=9&amp;sn=3</res><upnp:albumArtURI>/getaa?s=1&amp;u=x</upnp:albumArtURI><dc:title>Salt &amp; Pepper</dc:title><dc:creator>X</dc:creator></item>"""
        var update = 7
        answers["Browse"] = { "<Result>${Sonos.escape("<DIDL-Lite>${item.repeat(4)}</DIDL-Lite>")}</Result><TotalMatches>5</TotalMatches><UpdateID>$update</UpdateID>" }
        val a = sonos.queue(study)
        assertEquals(SpotifyLibrary.Title(0, "spotify:track:abc", "Salt & Pepper", "X", "http://10.0.0.5:1400/getaa?s=1&u=x"), a.titles!![0])
        assertEquals(2, a.at)
        assertEquals(4, a.next)
        assertEquals(SpotifyLibrary.Queue(null, 2, null, a.stamp), sonos.queue(study, a.stamp))
        update = 8
        assertEquals(4, sonos.queue(study, a.stamp).titles!!.size)
        assertEquals(4, sonos.more(study, 4).titles[0].at)
        assertTrue("<StartingIndex>4<" in asked.last().second)
        sonos.jump(study, a.titles!![1], -1)
        assertEquals(2, target())
        answers["GetPositionInfo"] = { "<Track>301</Track>" }   // far down: not all of what was played
        sonos.queue(study)
        assertTrue("<StartingIndex>200</StartingIndex><RequestedCount>150<" in asked.last().second)
        answers["GetMediaInfo"] = { "<CurrentURI>x-rincon-mp3radio://x</CurrentURI>" }
        assertEquals(0, sonos.queue(study).titles!!.size)
    }

    @Test fun `nothing to play - what is there stays`() {
        answers["Browse"] = { "<TotalMatches>4</TotalMatches>" }
        answers["AddURIToQueue"] = { "!800" }
        assertThrows(IOException::class.java) { sonos.play(study, "spotify:playlist:abc", false) { emptyList() } }
        answers["AddMultipleURIsToQueue"] = { "!800" }
        assertThrows(IOException::class.java) { sonos.play(study, "spotify:playlist:abc", false) { listOf("spotify:track:a") } }
        assertTrue(actions.none { it.startsWith("Remove") || it.startsWith("Set") })
    }

    @Test fun `no title after the last, the first from its start`() {
        answers["Next"] = { "!711" }; answers["Previous"] = { "!711" }
        sonos.next(study); sonos.previous(study)
        assertEquals(listOf("Next", "Previous", "Seek"), actions)
        answers["Next"] = { "!501" }
        assertThrows(Sonos.Fault::class.java) { sonos.next(study) }
    }

    private val bath = Sonos.Group("R2", "10.0.0.6", listOf(Sonos.Room("R2", "Bath", "10.0.0.6")))
    @Test fun `grouped meanwhile - the group's coordinator is told to play`() {
        answers["GetZoneGroupState"] = { "<ZoneGroupState>${Sonos.escape("""<ZoneGroup Coordinator="R1" ID="x"><ZoneGroupMember UUID="R1" Location="http://10.0.0.5:1400/x" ZoneName="S"/><ZoneGroupMember UUID="R2" Location="http://10.0.0.6:1400/x" ZoneName="B"/></ZoneGroup>""")}</ZoneGroupState>" }
        assertEquals("R1", sonos.fresh(bath).id)
    }

    /** Two rooms, grouped only after some looks once told to be. */
    private fun house(together: Boolean, slow: Int) {
        var now = together; var next = together; var left = 0
        fun member(i: Int) = """<ZoneGroupMember UUID="R$i" Location="http://10.0.0.${i + 4}:1400/x" ZoneName="R$i"/>"""
        answers["GetZoneGroupState"] = {
            if (left > 0) left-- else now = next
            "<ZoneGroupState>${Sonos.escape(if (now) """<ZoneGroup Coordinator="R1" ID="x">${member(1)}${member(2)}</ZoneGroup>"""
                else """<ZoneGroup Coordinator="R1" ID="x">${member(1)}</ZoneGroup><ZoneGroup Coordinator="R2" ID="y">${member(2)}</ZoneGroup>""")}</ZoneGroupState>"
        }
        answers["SetAVTransportURI"] = { next = true; left = slow; "" }
        answers["BecomeCoordinatorOfStandaloneGroup"] = { next = false; left = slow; "" }
    }

    @Test fun `a room taken along and out again - back once it is so`() {
        house(false, 4)
        sonos.join(bath.rooms[0], study)
        assertTrue("x-rincon:R1<" in asked[0].second)
        assertEquals("R1 + R2", sonos.groups("10.0.0.5").single().name)
        sonos.join(bath.rooms[0], sonos.fresh(study))   // there already: nothing told
        assertEquals(1, actions.count { it == "SetAVTransportURI" })
        sonos.leave(study.rooms[0], sonos.fresh(study))   // the coordinator may go as well
        assertEquals(2, sonos.groups("10.0.0.6").size)
    }

    @Test fun `a room that does not come along is told`() {
        house(false, 1000)
        assertThrows(IOException::class.java) { sonos.join(bath.rooms[0], study) }
    }
}
