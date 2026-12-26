package net.bruestel.ohpanel.spotify

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Long lists sent to the speakers while something else happens to them. */
class SonosRestsTest {
    /** what was sent: the speaker's address, the title's first letter (its list) */
    private val sent = CopyOnWriteArrayList<Pair<String, Char>>()
    private var leads = mapOf("K" to listOf("K"), "S" to listOf("S"))   // the coordinators and their rooms
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val body = Buffer().also { r.body!!.writeTo(it) }.readUtf8()
        val a = when (r.header("SOAPACTION")!!.substringAfter('#').trim('"')) {
            "AddMultipleURIsToQueue" -> {
                Thread.sleep(2)
                Regex("<EnqueuedURIs>(.*?)<").find(body)!!.groupValues[1].split(' ').forEach { sent += r.url.host to it.substringAfterLast("%3a")[0] }
                "<NumTracksAdded>16</NumTracksAdded>"
            }
            "GetZoneGroupState" -> "<ZoneGroupState>" + Sonos.escape(leads.entries.joinToString("") { (c, rooms) ->
                "<ZoneGroup Coordinator=\"$c\">" + rooms.joinToString("") { "<ZoneGroupMember UUID=\"$it\" Location=\"http://${ip(it)}:1400/x\" ZoneName=\"$it\"/>" } + "</ZoneGroup>" }) + "</ZoneGroupState>"
            else -> ""
        }
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("x").body("<x>$a</x>".toResponseBody("text/xml".toMediaType())).build()
    }.build()
    private val sonos = Sonos(http, 1)
    private val rests = SonosRests(0, 0)
    private fun ip(id: String) = if (id == "K") "10.0.0.1" else "10.0.0.2"
    private fun room(id: String) = Sonos.Room(id, id, ip(id))
    private fun group(vararg ids: String) = Sonos.Group(ids[0], ip(ids[0]), ids.map(::room))

    /** [n] titles of the list [name] started in [g]. */
    private suspend fun CoroutineScope.start(g: Sonos.Group, name: Char, n: Int) {
        rests.play(g.rooms, this, { throw it }) { sonos.play(g, SpotifyLibrary.LIKED.uri, false) { List(n) { "spotify:track:$name$it" } } }.getOrThrow()
    }
    private fun count(ip: String, list: Char) = sent.count { it == ip to list }
    private fun test(what: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000) { what() } }

    @Test fun `a list started elsewhere - the first one comes in whole`() {
        test { start(group("K"), 'a', 100); start(group("S"), 'b', 50) }
        assertEquals(100, count("10.0.0.1", 'a')); assertEquals(50, count("10.0.0.2", 'b'))
    }

    @Test fun `another list in the same room - no more of the first one behind it`() {
        test {
            start(group("K"), 'a', 500)
            start(group("K"), 'b', 100)
        }
        val b = sent.indexOfFirst { it.second == 'b' }
        assertTrue(sent.drop(b).none { it.second == 'a' })
        assertEquals(100, count("10.0.0.1", 'b'))
    }

    @Test fun `a room taken along while titles are sent - at once, and all of them come in`() = test {
        start(group("K"), 'a', 500)
        var after = -1
        rests.regroup(sonos, group("K"), listOf(room("S"))) { after = sent.size; leads = mapOf("K" to listOf("K", "S")) }.getOrThrow()
        assertTrue("$after", after in 4..400)
        while (sent.size < 500) delay(5)
        assertEquals(500, count("10.0.0.1", 'a'))
    }

    @Test fun `the room that leads leaves - the rest goes to the one that leads now`() = test {
        leads = mapOf("K" to listOf("K", "S"))
        start(group("K", "S"), 'a', 100)
        rests.regroup(sonos, group("K", "S"), listOf(room("K"))) { leads = mapOf("K" to listOf("K"), "S" to listOf("S")) }.getOrThrow()
        val before = count("10.0.0.1", 'a')
        while (sent.size < 100) delay(5)
        assertEquals(before, count("10.0.0.1", 'a')); assertEquals(100 - before, count("10.0.0.2", 'a'))
    }

    @Test fun `a room with a list of its own joins another - its list ends`() = test {
        start(group("S"), 'b', 500)
        rests.regroup(sonos, group("K"), listOf(room("S"))) { leads = mapOf("K" to listOf("K", "S")) }.getOrThrow()
        val before = sent.size
        delay(200)
        assertEquals(before, sent.size)
    }
}
