package net.bruestel.ohpanel.spotify

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64

/** The logins against a Spotify played here: begun, answered, refreshed, ended. */
class SpotifyAccountsTest {
    private val client = "0123456789abcdef0123456789abcdef"
    private var clock = 1_800_000_000_000L
    private var saved: String? = null
    private val asked = mutableListOf<Map<String, String>>()
    private var tokenAnswer: () -> Pair<Int, String> = { 200 to """{"access_token":"A1","refresh_token":"R1","expires_in":3600}""" }
    private var meAnswer = 200 to """{"account_id":"acc1","id":"anna","display_name":"Anna","images":[{"url":"https://i/big"},{"url":"https://i/small"}]}"""

    private val store = object : SpotifyAccounts.Store {
        override fun load() = saved
        override fun save(text: String?): Boolean { saved = text; return true }
        override fun encrypt(plain: String) = "enc:" + plain.reversed()
        override fun decrypt(stored: String) = stored.removePrefix("enc:").reversed()
    }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val (code, body) = if (r.url.encodedPath == "/api/token") {
            val f = r.body as FormBody
            asked += (0 until f.size).associate { f.name(it) to f.value(it) }
            tokenAnswer()
        } else meAnswer
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun panel() = SpotifyAccounts(store, http) { clock }
    private fun SpotifyAccounts.login(): SpotifyAccounts.Account =
        finish(begin("https://10.0.0.5:8443").toHttpUrl().queryParameter("state")!!, "CODE")

    @Test fun begins() {
        val s = panel()
        assertThrows(SpotifyAccounts.Refused::class.java) { s.begin("https://10.0.0.5") }   // no client ID yet
        s.setClient(client)
        val u = s.begin("https://10.0.0.5:8443").toHttpUrl()
        assertEquals("accounts.spotify.com", u.host)
        assertEquals(SpotifyAccounts.REDIRECT, u.queryParameter("redirect_uri"))
        assertEquals("https://10.0.0.5:8443", String(Base64.getUrlDecoder().decode(u.queryParameter("state")!!.substringAfter('.'))))
        s.finish(u.queryParameter("state")!!, "CODE")
        assertEquals("CODE", asked.single()["code"])
        assertEquals(u.queryParameter("code_challenge"), SpotifyAccounts.challenge(asked.single()["code_verifier"]!!))
        assertFalse(asked.single().containsKey("client_secret"))
    }

    /** RFC 7636, appendix B */
    @Test fun challengeAsInTheStandard() =
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", SpotifyAccounts.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    @Test fun onlyAnOrigin() {
        for (bad in listOf("", "javascript:alert(1)", "ftp://x", "https://a@b", "https://x/path", "https://x?q", "nonsense")) assertEquals(bad, null, SpotifyAccounts.origin(bad))
        for (good in listOf("http://panel.local", "https://10.0.0.5:8443", "https://[fd00::1]:8443")) assertEquals(good, SpotifyAccounts.origin(good))
    }

    @Test fun keptAcrossARestartWithoutTheTokenInTheView() {
        panel().apply { setClient(client) }.login()
        val s = panel()
        val a = s.view()["accounts"]!!.jsonArray.single().jsonObject
        assertEquals("Anna", a["name"]!!.jsonPrimitive.content)
        assertEquals("https://i/small", a["image"]!!.jsonPrimitive.content)
        assertEquals("false", a["login_needed"]!!.jsonPrimitive.content)
        assertFalse(s.view().toString().contains("R1") || s.view().toString().contains("1R"))
        assertFalse(saved!!.contains("A1"))
        clock += SpotifyAccounts.LOGIN_MS
        assertEquals("true", s.view()["accounts"]!!.jsonArray.single().jsonObject["login_needed"]!!.jsonPrimitive.content)
    }

    @Test fun aStateCountsOnceAndNotForLong() {
        val s = panel().apply { setClient(client) }
        val state = s.begin("https://p").toHttpUrl().queryParameter("state")!!
        assertThrows(SpotifyAccounts.Refused::class.java) { s.finish("other", "CODE") }
        s.finish(state, "CODE")
        assertThrows(SpotifyAccounts.Refused::class.java) { s.finish(state, "CODE") }
        val late = s.begin("https://p").toHttpUrl().queryParameter("state")!!
        assertNotEquals(state, late)
        clock += 31 * 60_000
        assertThrows(SpotifyAccounts.Refused::class.java) { s.finish(late, "CODE") }
    }

    @Test fun refusedAtSpotify() {
        val s = panel().apply { setClient(client) }
        val state = s.begin("https://p").toHttpUrl().queryParameter("state")!!
        assertTrue(assertThrows(SpotifyAccounts.Refused::class.java) { s.finish(state, "", "access_denied") }.message!!.contains("cancelled"))
        meAnswer = 403 to "User not registered"
        assertTrue(assertThrows(SpotifyAccounts.Refused::class.java) { s.login() }.message!!.contains("User Management"))
        assertTrue(s.accounts.isEmpty())
    }

    @Test fun refreshedOnlyWhenDueAndTheNewTokenKept() {
        val s = panel().apply { setClient(client) }
        s.login()
        assertEquals("A1", s.token("acc1"))
        assertEquals(1, asked.size)
        clock += 3600_000
        tokenAnswer = { 200 to """{"access_token":"A2","refresh_token":"R2","expires_in":3600}""" }
        assertEquals("A2", s.token("acc1"))
        assertEquals("R1", asked.last()["refresh_token"])
        // none in the answer: the one kept stays; refused by the API: asked anew at once; a restart: from the store
        tokenAnswer = { 200 to """{"access_token":"A3","expires_in":3600}""" }
        assertEquals("A3", s.token("acc1", not = "A2"))
        assertEquals("R2", asked.last()["refresh_token"])
        panel().token("acc1")
        assertEquals("R2", asked.last()["refresh_token"])
        // the login's end does not move with it
        assertEquals(1_800_000_000_000L + SpotifyAccounts.LOGIN_MS, s.accounts.single().expires)
    }

    @Test fun troubleKeepsTheLoginAnEndDoesNot() {
        val s = panel().apply { setClient(client) }
        s.login()
        clock += 3600_000
        tokenAnswer = { 503 to "" }
        assertThrows(IOException::class.java) { s.token("acc1") }
        assertFalse(s.accounts.single().lost)
        tokenAnswer = { 400 to """{"error":"invalid_grant"}""" }
        assertThrows(SpotifyAccounts.LoginNeeded::class.java) { s.token("acc1") }
        assertTrue(s.accounts.single().lost)
        val n = asked.size
        assertThrows(SpotifyAccounts.LoginNeeded::class.java) { s.token("acc1") }
        assertEquals(n, asked.size)   // not asked over and over
        // logged in again: the same account, not a second one
        tokenAnswer = { 200 to """{"access_token":"A4","refresh_token":"R4","expires_in":3600}""" }
        s.login()
        assertFalse(s.accounts.single().lost)
        assertEquals("A4", s.token("acc1"))
    }

    @Test fun anotherClientEndsTheLoginsRemovedIsGone() {
        val s = panel().apply { setClient(client) }
        s.login()
        assertThrows(SpotifyAccounts.Refused::class.java) { s.setClient("short") }
        s.setClient(client.reversed())
        assertTrue(s.accounts.single().lost)
        assertTrue(s.remove("acc1"))
        assertFalse(s.remove("acc1"))
        assertFalse(saved!!.contains("Anna"))
    }
}
