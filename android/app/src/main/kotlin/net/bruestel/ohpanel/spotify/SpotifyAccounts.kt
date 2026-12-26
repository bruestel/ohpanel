package net.bruestel.ohpanel.spotify

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import net.bruestel.ohpanel.system.Secrets
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * The Spotify accounts of the panel (Settings → Spotify): the household's own Spotify app (its client ID, made once in
 * Spotify's developer dashboard, no secret) and the accounts logged in with it, each with its refresh token.
 *
 * A login (Authorization Code with PKCE): [begin] gives Spotify's address for the browser; Spotify comes back to
 * [REDIRECT], as it takes no address of a home network; that page (site/spotify/index.html) reads the panel's from the
 * state and goes on to the panel's web interface, which hands the answer to [finish].
 *
 * A login lasts [LOGIN_MS] from the authorization, however often it is refreshed; then, or when the access was taken
 * away at Spotify, the account stays here as "to log in again" ([Account.lost]) with its tokens gone. Not in a backup:
 * a refresh replaces the token, two panels with the same one would log each other out.
 */
class SpotifyAccounts(
    private val store: Store,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val REDIRECT = "https://bruestel.github.io/ohpanel/spotify/"
        /** how long a login lasts: 180 days */
        const val LOGIN_MS = 180L * 24 * 3600 * 1000
        /** a login begun in the browser: how long its answer is waited for */
        private const val PENDING_MS = 30L * 60 * 1000
        private const val MAX_PENDING = 8
        private const val ACCOUNTS = "https://accounts.spotify.com"
        private const val API = "https://api.spotify.com/v1"
        /** what the page needs: the playlists, the library (read, and "add"), recently played, the players */
        val SCOPES = listOf("playlist-read-private", "playlist-read-collaborative", "user-library-read", "user-library-modify",
            "user-read-recently-played", "user-read-playback-state", "user-modify-playback-state", "user-read-currently-playing")
        private val CLIENT_ID = Regex("[0-9a-zA-Z]{32}")
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        @Volatile private var one: SpotifyAccounts? = null

        /** The panel's accounts: one for the web interface and the screen, as a refresh replaces the token. */
        fun of(context: Context): SpotifyAccounts = one ?: synchronized(this) { one ?: make(context).also { one = it } }

        private fun make(context: Context) = SpotifyAccounts(object : Store {
            private val prefs = context.applicationContext.getSharedPreferences("spotify", Context.MODE_PRIVATE)
            private val secrets = Secrets("ohpanel-spotify", "OHpanel.Spotify")
            override fun load() = prefs.getString("accounts", null)
            override fun save(text: String?) = prefs.edit().putString("accounts", text).commit()
            override fun encrypt(plain: String) = secrets.encrypt(plain)
            override fun decrypt(stored: String) = secrets.decrypt(stored)
        })

        private val base64 = Base64.getUrlEncoder().withoutPadding()
        private fun random(bytes: Int) = base64.encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
        internal fun challenge(verifier: String): String =
            base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        /** The origin (scheme://host[:port]) the web interface was opened at, or null where it is none. */
        internal fun origin(text: String): String? = runCatching {
            val u = java.net.URI(text)
            if (u.scheme !in setOf("http", "https") || u.host.isNullOrEmpty() || u.userInfo != null ||
                !u.path.isNullOrEmpty() || u.query != null || u.fragment != null) null else text
        }.getOrNull()
    }

    /** Where the accounts are kept: one text, the tokens in it encrypted. */
    interface Store {
        fun load(): String?
        fun save(text: String?): Boolean
        fun encrypt(plain: String): String
        fun decrypt(stored: String): String?
    }

    @Serializable
    data class Account(
        val id: String,
        val name: String,
        val image: String = "",
        /** the authorization, ms: the login ends LOGIN_MS after it */
        val login: Long,
        /** the refresh token, encrypted; empty: to log in again */
        val refresh: String = "",
    ) {
        val lost: Boolean get() = refresh.isEmpty()
        val expires: Long get() = login + LOGIN_MS
    }

    @Serializable
    private data class Kept(val client: String = "", val accounts: List<Account> = emptyList())

    private class Pending(val state: String, val verifier: String, val client: String, val at: Long)
    private class Access(val token: String, val until: Long)

    /** An answer that says no, in words for the page. */
    class Refused(message: String) : Exception(message)
    /** The account has to be logged in again. */
    class LoginNeeded(val account: String) : Exception("the Spotify login has ended: log in again")

    private var kept: Kept = store.load()?.let { runCatching { json.decodeFromString(Kept.serializer(), it) }.getOrNull() } ?: Kept()
    private val pending = ArrayDeque<Pending>()
    private val access = HashMap<String, Access>()
    /** one refresh at a time: each may replace the refresh token */
    private val refreshing = Any()

    val clientId: String @Synchronized get() = kept.client
    val accounts: List<Account> @Synchronized get() = kept.accounts

    private fun keep(k: Kept) {
        if (!store.save(json.encodeToString(Kept.serializer(), k))) throw IOException("the Spotify accounts could not be stored")
        kept = k
    }

    /** The client ID: another one ends the accounts' logins (a token belongs to the app it was made for). */
    @Synchronized
    fun setClient(id: String) {
        val c = id.trim()
        if (c.isNotEmpty() && !CLIENT_ID.matches(c)) throw Refused("a client ID has 32 letters and digits")
        if (c == kept.client) return
        keep(Kept(c, if (c.isEmpty()) emptyList() else kept.accounts.map { it.copy(refresh = "") }))
        access.clear()
        pending.clear()
    }

    /** A login begun from the web interface opened at [origin]: Spotify's address to open. */
    @Synchronized
    fun begin(origin: String): String {
        val back = origin(origin) ?: throw Refused("not the panel's address")
        if (kept.client.isEmpty()) throw Refused("no client ID set")
        pending.removeAll { now() - it.at > PENDING_MS }
        while (pending.size >= MAX_PENDING) pending.removeFirst()
        val p = Pending(random(18) + "." + base64.encodeToString(back.toByteArray()), random(48), kept.client, now())
        pending.addLast(p)
        return "$ACCOUNTS/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", p.client)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("state", p.state)
            .addQueryParameter("scope", SCOPES.joinToString(" "))
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge(p.verifier))
            // asked each time: the browser may be logged in as someone else
            .addQueryParameter("show_dialog", "true")
            .build().toString()
    }

    /** Spotify's answer to a login: the account, added or logged in again. Each state counts once. */
    fun finish(state: String, code: String, error: String = ""): Account {
        val p = synchronized(this) {
            pending.firstOrNull { it.state == state && now() - it.at <= PENDING_MS }?.also { pending.remove(it) }
        } ?: throw Refused("this login was not begun here, or too long ago: start it again")
        if (error.isNotEmpty() || code.isEmpty())
            throw Refused(if (error == "access_denied") "the login was cancelled at Spotify" else "Spotify: ${error.ifEmpty { "no answer" }}")
        val at = now()
        val (status, t) = token("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT,
            "client_id" to p.client, "code_verifier" to p.verifier)
        val bearer = str(t, "access_token"); val refresh = str(t, "refresh_token")
        if (status != 200 || bearer.isEmpty() || refresh.isEmpty()) throw Refused(problem(status, t))
        val (meStatus, me) = send(Request.Builder().url("$API/me").header("Authorization", "Bearer $bearer").build())
        // an account not entered under the app's "User Management" gets this far and no further
        if (meStatus == 403) throw Refused("Spotify does not let this account use your app: add it in the dashboard under User Management (the app's owner needs Premium)")
        val id = str(me, "account_id").ifEmpty { str(me, "id") }
        if (meStatus != 200 || id.isEmpty()) throw Refused(problem(meStatus, me))
        val image = (me["images"] as? JsonArray)?.mapNotNull { str(it as? JsonObject, "url").takeIf { u -> u.startsWith("https://") } }?.lastOrNull().orEmpty()
        val a = Account(id, str(me, "display_name").ifEmpty { str(me, "id").ifEmpty { id } }, image, at, store.encrypt(refresh))
        synchronized(this) {
            if (kept.client != p.client) throw Refused("the client ID was changed meanwhile: start it again")
            // logged in again: in its old place
            val known = kept.accounts.any { it.id == id }
            keep(kept.copy(accounts = if (known) kept.accounts.map { if (it.id == id) a else it } else kept.accounts + a))
            access[id] = Access(bearer, until(t))
        }
        return a
    }

    /** The account and all that is kept of it. False where there is none. */
    @Synchronized
    fun remove(id: String): Boolean {
        if (kept.accounts.none { it.id == id }) return false
        keep(kept.copy(accounts = kept.accounts.filter { it.id != id }))
        access.remove(id)
        return true
    }

    @Synchronized
    fun reset(): Boolean {
        kept = Kept(); access.clear(); pending.clear()
        return store.save(null)
    }

    /**
     * A token for Spotify's API, refreshed where it has run out ([not]: one the API just refused). Asks the network;
     * throws [LoginNeeded] where only a new login helps, IOException where trying later may.
     */
    fun token(id: String, not: String? = null): String = synchronized(refreshing) {
        val (a, client) = synchronized(this) {
            access[id]?.let { if (it.token != not && it.until > now()) return it.token }
            (kept.accounts.firstOrNull { it.id == id } ?: throw LoginNeeded(id)) to kept.client
        }
        if (a.lost) throw LoginNeeded(id)
        val refresh = store.decrypt(a.refresh) ?: run { lose(a); throw LoginNeeded(id) }
        val (status, t) = token("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to client)
        if (status == 400 && str(t, "error") == "invalid_grant") { lose(a); throw LoginNeeded(id) }
        val bearer = str(t, "access_token")
        if (status != 200 || bearer.isEmpty()) throw IOException(problem(status, t))
        // the new one before anything else: the old one is worth nothing any more
        val next = str(t, "refresh_token").takeIf { it.isNotEmpty() && it != refresh }?.let { store.encrypt(it) }
        synchronized(this) {
            // (removed or logged in anew meanwhile: that stays)
            if (kept.client == client && kept.accounts.any { it == a }) {
                if (next != null) keep(kept.copy(accounts = kept.accounts.map { if (it == a) it.copy(refresh = next) else it }))
                access[id] = Access(bearer, until(t))
            }
        }
        bearer
    }

    @Synchronized
    private fun lose(a: Account) {
        if (kept.accounts.none { it == a }) return
        keep(kept.copy(accounts = kept.accounts.map { if (it == a) it.copy(refresh = "") else it }))
        access.remove(a.id)
    }

    /** For the web interface: everything but the tokens. */
    @Synchronized
    fun view(): JsonObject = buildJsonObject {
        put("client_id", kept.client)
        put("redirect_uri", REDIRECT)
        putJsonArray("accounts") {
            kept.accounts.forEach { a ->
                add(buildJsonObject {
                    put("id", a.id); put("name", a.name); put("image", a.image)
                    put("expires", a.expires)
                    put("login_needed", a.lost || a.expires <= now())
                })
            }
        }
    }

    private fun until(t: JsonObject) = now() + (((t["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600L) - 60) * 1000

    private fun token(vararg fields: Pair<String, String>) =
        send(Request.Builder().url("$ACCOUNTS/api/token").post(FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()).build())

    private fun send(r: Request): Pair<Int, JsonObject> = http.newCall(r).execute().use { a ->
        a.code to (runCatching { json.parseToJsonElement(a.body?.string().orEmpty()) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap()))
    }

    /** What an answer that says no says: {"error": "...", "error_description"} or {"error": {"message"}}. */
    private fun problem(status: Int, a: JsonObject): String {
        val e = str(a, "error").ifEmpty { str(a["error"] as? JsonObject, "message") }
        if (e == "invalid_client") return "Spotify does not know this client ID"
        return "Spotify: " + str(a, "error_description").ifEmpty { e.ifEmpty { "HTTP $status" } }
    }

    private fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
}
