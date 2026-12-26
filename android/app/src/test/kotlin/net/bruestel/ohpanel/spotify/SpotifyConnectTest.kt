package net.bruestel.ohpanel.spotify

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyConnectTest {
    private val asked = ArrayList<String>()
    private var answer: (Request) -> Pair<Int, String> = { 204 to "" }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        asked += r.method + " " + r.url.encodedPath.substringAfter("/me/player") + "?" + r.url.encodedQuery.orEmpty() +
            r.body?.let { b -> " " + Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
        val (code, body) = answer(r)
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val connect = SpotifyConnect(SpotifyApi({ _, _ -> "T" }, http))
    private val pc = SpotifyConnect.Device("D1", "PC", "computer", true)
    private val list = SpotifyLibrary.Entry("spotify:album:a", "A", "B", "", 5)
    private fun no(code: Int, says: String) = code to """{"error":{"status":$code,"message":"$says"}}"""

    @Test fun `the devices - by name, none that may not be controlled`() {
        answer = { 200 to """{"devices":[{"id":"D2","name":"Phone","type":"Smartphone","is_restricted":false,"supports_volume":false},
            {"id":"D3","name":"Sonos","type":"Speaker","is_restricted":true},{"id":null,"name":"x"},
            {"id":"D1","name":"PC","type":"Computer","is_restricted":false,"supports_volume":true}]}""" }
        assertEquals(listOf(pc, SpotifyConnect.Device("D2", "Phone", "smartphone", false)), connect.devices("1"))
    }

    @Test fun `what plays there, nothing where it plays elsewhere`() {
        answer = { 200 to """{"device":{"id":"D1","volume_percent":40},"is_playing":true,"item":{"name":"T","artists":[{"name":"X"},{"name":"Y"}],
            "album":{"name":"L","images":[{"url":"https://i/1","width":300}]}}}""" }
        assertEquals(Playing(true, "T", "X, Y", "L", "https://i/1", 40, false), connect.now("1", pc))
        assertEquals("", connect.now("1", pc.copy(id = "D2")).title)
        answer = { 204 to "" }
        assertEquals(false, connect.now("1", pc).playing)
    }

    @Test fun `a list in its order and shuffled`() {
        connect.play("1", pc, list, false)
        assertEquals(listOf("PUT /shuffle?state=false&device_id=D1 ", """PUT /play?device_id=D1 {"context_uri":"spotify:album:a"}"""), asked)
        asked.clear()
        connect.play("1", pc, list, true)
        assertTrue(Regex(""".*"offset":\{"position":[0-4]}}""").matches(asked[1]))
    }

    @Test fun `a device not in use yet - shuffled once it plays`() {
        var plays = false
        answer = { r -> if (r.url.encodedPath.endsWith("/play")) { plays = true; 204 to "" } else if (plays) 204 to "" else no(404, "No active device found") }
        connect.play("1", pc, list, true)
        assertEquals(listOf("shuffle", "play", "shuffle"), asked.map { it.substringAfter('/').substringBefore('?') })
    }

    @Test fun `no title after the last is no error, no Premium is one`() {
        answer = { no(403, "Player command failed: Restriction violated") }
        connect.next("1", pc)
        answer = { no(403, "Player command failed: Premium required") }
        assertThrows(SpotifyApi.No::class.java) { connect.next("1", pc) }
    }

    @Test fun `the list that plays - an artist is none`() {
        fun plays(context: String) { answer = { 200 to """{"device":{"id":"D1"},"is_playing":true,"context":$context,"item":{"uri":"spotify:track:9","name":"T"}}""" } }
        plays("""{"type":"playlist","uri":"spotify:playlist:p"}"""); assertEquals("spotify:playlist:p", connect.now("1", pc).list)
        plays("""{"type":"collection","uri":"spotify:user:x:collection"}"""); assertEquals(SpotifyLibrary.LIKED.uri, connect.now("1", pc).list)
        plays("""{"type":"artist","uri":"spotify:artist:a"}"""); assertEquals("", connect.now("1", pc).list)
        plays("null"); assertEquals("", connect.now("1", pc).list)
    }

    @Test fun `what comes next - none where Spotify only repeats what plays`() {
        fun t(i: Int) = """{"uri":"spotify:track:$i","name":"T$i","artists":[{"name":"X"}]}"""
        answer = { 200 to """{"currently_playing":${t(1)},"queue":[${t(2)},${t(1)}]}""" }
        assertEquals(listOf("T1", "T2", "T1"), connect.queue("1").titles!!.map { it.name })
        assertEquals(listOf(0, 1, 2), connect.queue("1").titles!!.map { it.at })
        answer = { 200 to """{"currently_playing":${t(1)},"queue":[${t(1)},${t(1)}]}""" }
        assertEquals(listOf("T1"), connect.queue("1").titles!!.map { it.name })
        answer = { 204 to "" }
        assertEquals(0, connect.queue("1").titles!!.size)
        Speaker.OfConnect(connect, "1", pc).jump(SpotifyLibrary.Title(2, "", "", "", ""), 2)
        assertEquals(2, asked.count { it.startsWith("POST /next") })
    }

    private val third = SpotifyLibrary.Title(2, "spotify:track:3", "Three", "X", "")
    @Test fun `from a title on - no other in its place`() {
        connect.play("1", pc, list, false, third)
        assertEquals("""PUT /play?device_id=D1 {"context_uri":"spotify:album:a","offset":{"position":2}}""", asked[1])
        answer = { no(404, "Not found") }
        assertThrows(SpotifyApi.No::class.java) { connect.play("1", pc, list, false, third) }
        assertEquals(1, asked.drop(2).count { "/play" in it })
    }

    @Test fun `the liked songs by their titles`() {
        connect.play("1", pc, SpotifyLibrary.LIKED, false) { listOf("spotify:track:1", "spotify:local:x", "spotify:track:2") }
        assertEquals("""PUT /play?device_id=D1 {"uris":["spotify:track:1","spotify:track:2"]}""", asked[1])
    }
}
