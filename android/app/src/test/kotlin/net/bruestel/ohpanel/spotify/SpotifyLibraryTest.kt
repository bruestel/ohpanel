package net.bruestel.ohpanel.spotify

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SpotifyLibraryTest {
    private val asked = ArrayList<String>()
    private var time = 1_000_000L
    private var good = "T1"
    private var answer: (Request) -> Triple<Int, String, String?> = { Triple(200, """{"items":[],"next":null}""", null) }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        asked += r.url.encodedPath + "?" + r.url.encodedQuery
        val (code, body, retry) = if (r.header("Authorization") != "Bearer $good") Triple(401, """{"error":{"status":401,"message":"The access token expired"}}""", null) else answer(r)
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .apply { if (retry != null) header("Retry-After", retry) }.body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val lib = SpotifyLibrary(SpotifyApi({ _, not -> if (not == null) "T1" else "T2" }, http) { time })
    private fun list(id: String, images: String = "null") =
        """{"uri":"spotify:playlist:$id","name":"List $id","owner":{"display_name":"Anna"},"images":$images}"""

    @Test fun `all sheets of the playlists, a missing one left out`() {
        answer = { r ->
            if (r.url.queryParameter("offset") == "0") Triple(200, """{"items":[${list("a")},null,${list("b")}],"next":"https://x"}""", null)
            else Triple(200, """{"items":[${list("c")}],"next":null}""", null)
        }
        assertEquals(listOf("List a", "List b", "List c"), lib.shelf("1", SpotifyLibrary.Shelf.PLAYLISTS).map { it.name })
        assertEquals(2, asked.size)
    }

    @Test fun `playlists - by you, by Spotify, by others`() {
        fun by(id: String) = """{"uri":"spotify:playlist:$id","name":"$id","owner":{"id":"$id","display_name":"N"},"images":null}"""
        answer = { Triple(200, """{"items":[${by("me1")},${by("spotify")},${by("friend")}],"next":null}""", null) }
        answer = answer.let { a -> { r -> if (r.url.encodedPath.endsWith("/me")) Triple(200, """{"id":"me1","account_id":"long"}""", null) else a(r) } }
        val ids = lib.ids("long")
        assertEquals(setOf("long", "me1"), ids)
        assertEquals(listOf("me1", "spotify"), lib.shelf("1", SpotifyLibrary.Shelf.PLAYLISTS).filter { it.byYouOrSpotify(ids) }.map { it.name })
    }

    @Test fun `the smallest cover that is large enough`() {
        val images = """[{"url":"https://i/640","width":640},{"url":"https://i/300","width":300},{"url":"https://i/64","width":64}]"""
        answer = { Triple(200, """{"items":[${list("a", images)},${list("b", """[{"url":"https://i/own","width":null}]""")},${list("c")}],"next":null}""", null) }
        assertEquals(listOf("https://i/300", "https://i/own", ""), lib.shelf("1", SpotifyLibrary.Shelf.PLAYLISTS).map { it.cover })
    }

    @Test fun `played last - a list by its name, else the album, each once`() {
        val album = """{"uri":"spotify:album:z","name":"Album z","artists":[{"name":"X"},{"name":"Y"}],"images":[]}"""
        fun played(context: String) = """{"track":{"album":$album},"context":$context}"""
        answer = { r ->
            if (r.url.encodedPath.endsWith("recently-played")) Triple(200, """{"items":[
                ${played("""{"type":"playlist","uri":"spotify:playlist:a"}""")},${played("null")},
                ${played("""{"type":"artist","uri":"spotify:artist:x"}""")},
                ${played("""{"type":"playlist","uri":"spotify:playlist:a"}""")}]}""", null)
            else Triple(200, """{"items":[${list("a")}],"next":null}""", null)
        }
        val r = lib.shelf("1", SpotifyLibrary.Shelf.RECENT)
        assertEquals(listOf("List a", "Album z"), r.map { it.name })
        assertEquals("X, Y", r[1].by)
    }

    @Test fun `played last - others' playlists looked up once, Spotify's own without a name`() {
        fun played(list: String, cover: String) = """{"played_at":"2026-12-26T10:00:00Z","track":{"album":{"uri":"spotify:album:z","name":"Z","images":[{"url":"https://i/$cover","width":300}]}},"context":{"type":"playlist","uri":"spotify:playlist:$list"}}"""
        answer = { r -> r.url.encodedPath.let { p -> when {
            p.endsWith("recently-played") -> Triple(200, """{"items":[${played("made", "1")},${played("other", "2")},${played("made", "3")},${played("other", "4")}]}""", null)
            p.endsWith("playlists/other") -> Triple(200, list("other", """[{"url":"https://i/o","width":300}]"""), null)
            p.endsWith("playlists/made") -> Triple(404, """{"error":{"status":404,"message":"Resource not found"}}""", null)
            else -> Triple(200, """{"items":[],"next":null}""", null)
        } } }
        val r = lib.recent("1").map { it.entry }
        assertEquals(listOf("" to "https://i/1", "List other" to "https://i/o"), r.map { it.name to it.cover })
        assertEquals(4, asked.size)
        assertEquals(r, lib.recent("1", r).map { it.entry })   // known: not asked for again
        assertEquals(5, asked.size)
        answer = { q -> if (q.url.encodedPath.endsWith("recently-played")) Triple(200, """{"items":[${played("other", "2")}]}""", null) else if ("me/" in q.url.encodedPath) Triple(200, """{"items":[]}""", null) else Triple(500, "", null) }
        assertThrows(IOException::class.java) { lib.recent("1") }   // no answer: no guess
    }

    @Test fun `played last - titles sent one by one count as their list`() {
        fun played(track: String) = """{"track":{"uri":"spotify:track:$track","album":{"uri":"spotify:album:$track","name":"A$track"}},"context":null}"""
        answer = { Triple(200, """{"items":[${played("1")},${played("2")},${played("3")}]}""", null) }
        val r = lib.recent("1", sent = SpotifyLibrary.Sent(SpotifyLibrary.LIKED, setOf("spotify:track:1", "spotify:track:3")))
        assertEquals(listOf(SpotifyLibrary.LIKED.uri, "spotify:album:2"), r.map { it.entry.uri })
        assertEquals(listOf("spotify:album:1", SpotifyLibrary.LIKED.uri), lib.recent("1") { setOf("spotify:track:2", "spotify:track:3") }.map { it.entry.uri })
    }

    @Test fun `kept - Spotify's own once played, others by hand, removed for good`() {
        var saved: String? = null
        val k = SpotifyKept({ saved }, { saved = it })
        fun e(id: String, by: String = "N", name: String = id) = SpotifyLibrary.Entry("spotify:playlist:$id", name, by, "")
        k.learn("1", listOf(e("made", "Spotify"), e("37i9dQZEVXc", "", ""), e("other"), SpotifyLibrary.LIKED))
        assertEquals(listOf("made", ""), k.list("1").map { it.name })
        k.learn("1", listOf(e("37i9dQZEVXc", "Spotify", "Weekly")))
        k.learn("1", listOf(e("37i9dQZEVXc", "", "")))   // a name told once stays
        assertEquals(listOf("made", "Weekly"), k.list("1").map { it.name })
        assertTrue(k.add("1", e("other")))
        assertTrue(k.remove("1", "spotify:playlist:made"))
        assertFalse(k.remove("1", "spotify:playlist:made"))
        k.learn("1", listOf(e("made", "Spotify")))   // played again: stays away
        assertEquals(listOf("other", "Weekly"), SpotifyKept({ saved }, { }).list("1").map { it.name })
        k.add("1", e("made", "Spotify"))
        assertEquals(listOf("made", "other", "Weekly"), k.list("1").map { it.name })
        assertEquals(0, k.list("2").size)
        k.forget("1")
        assertEquals(null, saved)
    }

    @Test fun `search - songs with their place in the album, no null playlists, more`() {
        fun song(id: String, disc: Int, n: Int) = """{"uri":"spotify:track:$id","name":"$id","disc_number":$disc,"track_number":$n,"artists":[{"name":"A"}],"album":{"uri":"spotify:album:al","name":"Al","artists":[{"name":"A"}],"images":[{"url":"https://i/1","width":300}]}}"""
        var q = emptyList<String?>()
        answer = { r -> if (r.url.encodedPath.endsWith("/search")) { q = listOf(r.url.queryParameter("q"), r.url.queryParameter("type"))
             Triple(200, """{"tracks":{"next":"x","items":[${song("a", 1, 3)},${song("b", 2, 1)}]},"albums":{"next":null,"items":[]},"playlists":{"next":null,"items":[null,${list("p", "null")}]}}""", null) }
            else Triple(200, """{"next":null,"items":[{"uri":"spotify:track:a","name":"a"},{"uri":"spotify:track:b","name":"b"}]}""", null) }
        val r = lib.search("1", "ö & x", SpotifyLibrary.Kind.entries, 0)
        assertEquals("ö & x", q[0])
        assertEquals("track,album,playlist", q[1])
        val songs = r.getValue(SpotifyLibrary.Kind.SONGS)
        assertEquals(listOf(2, -1), songs.found.map { it.title!!.at })
        assertEquals("https://i/1", songs.found[0].title!!.cover)
        assertEquals(10, songs.next)
        assertEquals(1, r.getValue(SpotifyLibrary.Kind.PLAYLISTS).found.size)
        assertEquals(null, r.getValue(SpotifyLibrary.Kind.PLAYLISTS).next)
        assertEquals(1, lib.placed("1", songs.found[1]).at)
        assertEquals(null, lib.search("1", "x", listOf(SpotifyLibrary.Kind.SONGS), 90).getValue(SpotifyLibrary.Kind.SONGS).next)
    }

    @Test fun `kept - a playlist's link`() {
        val id = "37i9dQZEVXcABCDEFGHIJK"
        for (l in listOf("https://open.spotify.com/playlist/$id?si=x", " open.spotify.com/intl-de/playlist/$id ", "spotify:playlist:$id"))
            assertEquals("spotify:playlist:$id", SpotifyKept.address(l))
        for (l in listOf("", "https://open.spotify.com/album/$id", "https://open.spotify.com/playlist/${id}X", "https://open.spotify.com/playlist/../me", "https://evil.example/open.spotify.com/playlist/$id"))
            assertEquals(null, SpotifyKept.address(l))
    }

    @Test fun `lately - seven days, or those up to the last time`() {
        val day = 24L * 3600 * 1000
        val h = SpotifyHistory({ null }, { })
        fun p(id: String, d: Int) = SpotifyLibrary.Played(SpotifyLibrary.Entry("spotify:playlist:$id", id, "", ""), d * day)
        assertEquals(0, h.lately("1", 100 * day).size)
        h.add("1", listOf(p("a", 100), p("b", 95), p("c", 80), p("d", 74), p("e", 70)))
        assertEquals(listOf("a", "b"), h.lately("1", 101 * day).map { it.name })
        assertEquals(listOf("a"), h.lately("1", 106 * day).map { it.name })
        assertEquals(listOf("a", "b"), h.lately("1", 150 * day).map { it.name })
    }

    @Test fun `a token run out is replaced once`() {
        good = "T2"
        lib.shelf("1", SpotifyLibrary.Shelf.ALBUMS)
        assertEquals(2, asked.size)
        good = "none"
        assertThrows(IOException::class.java) { lib.shelf("1", SpotifyLibrary.Shelf.ALBUMS) }
        assertEquals(4, asked.size)
    }

    @Test fun `too many requests - not asked again before its time`() {
        answer = { Triple(429, "", "20") }
        repeat(2) { assertThrows(IOException::class.java) { lib.shelf("1", SpotifyLibrary.Shelf.ALBUMS) } }
        assertEquals(1, asked.size)
        time += 21_000
        answer = { Triple(200, """{"items":[],"next":null}""", null) }
        assertTrue(lib.shelf("1", SpotifyLibrary.Shelf.ALBUMS).isEmpty())
    }

    @Test fun `the liked songs - played last, and their titles`() {
        answer = { r ->
            if (r.url.encodedPath.endsWith("recently-played")) Triple(200, """{"items":[{"played_at":"2026-12-23T10:00:00.000Z","track":{},"context":{"type":"collection","uri":"spotify:user:x:collection"}}]}""", null)
            else Triple(200, """{"items":[{"track":{"uri":"spotify:track:1"}}],"next":null}""", null)
        }
        assertEquals(listOf(SpotifyLibrary.Played(SpotifyLibrary.LIKED, 1_798_020_000_000L)), lib.recent("1"))
        assertEquals(listOf("spotify:track:1"), lib.addresses("1", SpotifyLibrary.LIKED.uri))
        assertTrue(asked.last().startsWith("/v1/me/tracks?"))
    }

    @Test fun `a list's titles - their places kept where one is missing, an album's without a cover`() {
        answer = { r ->
            if ("albums" in r.url.encodedPath) Triple(200, """{"items":[{"uri":"spotify:track:9","name":"N","artists":[{"name":"X"}]}],"next":null}""", null)
            else Triple(200, """{"items":[{"item":null},{"item":{"uri":"spotify:track:1","name":"One","artists":[{"name":"X"},{"name":"Y"}],
                "album":{"images":[{"url":"https://i/300","width":300}]}}},{"item":{"uri":"spotify:local:a","name":"File"}}],"next":"https://x"}""", null)
        }
        val a = lib.titles("1", "spotify:playlist:p", 50)
        assertEquals(SpotifyLibrary.Title(51, "spotify:track:1", "One", "X, Y", "https://i/300"), a.titles[0])
        assertEquals(listOf(false, true), a.titles.map { it.local })
        assertEquals(100, a.next)
        assertEquals(SpotifyLibrary.Titles(listOf(SpotifyLibrary.Title(0, "spotify:track:9", "N", "X", "")), null), lib.titles("1", "spotify:album:b", 0))
    }

    @Test fun `the history - the last first, each once, kept, forgotten with its account`() {
        var text: String? = null
        fun e(id: String, name: String = id) = SpotifyLibrary.Entry("spotify:playlist:$id", name, "", "")
        fun p(id: String, at: Long, name: String = id) = SpotifyLibrary.Played(e(id, name), at)
        val h = SpotifyHistory({ text }, { text = it })
        h.add("1", listOf(p("a", 10), p("b", 20)))
        h.add("1", listOf(p("a", 5, "A new")))   // an older play of it: its time stays, its name is the new one
        h.add("1", listOf(p("c", 15)))
        val again = SpotifyHistory({ text }, { text = it })
        assertEquals(listOf("b", "c", "A new"), again.list("1").map { it.entry.name })
        assertEquals(listOf("b", "a", "x", "y"), again.order("1", listOf(e("x"), e("a"), e("y"), e("b"))).map { it.name })
        h.add("1", List(100) { p("n$it", 100L + it) })
        assertEquals(SpotifyHistory.MOST, h.list("1").size)
        h.forget("1")
        assertEquals(null, text)
    }
}
