package net.bruestel.ohpanel.spotify

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException

/**
 * The Sonos speakers for the Spotify pages, and which speaker each page plays on: found in the panel's own network by themselves, else by the address
 * of any one of them (Settings → Spotify), which names all others. Blocks: never on the main thread.
 */
class SpotifySpeakers private constructor(context: Context) {
    companion object {
        @Volatile private var one: SpotifySpeakers? = null
        fun of(context: Context): SpotifySpeakers = one ?: synchronized(this) { one ?: SpotifySpeakers(context.applicationContext).also { one = it } }
        private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
        private const val SEARCH_AGAIN_MS = 60_000L
    }

    private val prefs = context.getSharedPreferences("spotify_speakers", Context.MODE_PRIVATE)
    val sonos = Sonos()

    /** the address set by hand; empty: found by themselves */
    val address: String get() = prefs.getString("address", "").orEmpty()
    /** the speaker chosen on a [page] ([Speaker.kept]); one never chosen on: empty */
    fun chosen(page: String): String = prefs.getString("on:$page", "").orEmpty()
    fun choose(page: String, kept: String) = prefs.edit().putString("on:$page", kept).apply()

    /** a speaker that answered last: asked first (after the address set by hand), no search needed */
    @Volatile private var known = prefs.getString("known", "").orEmpty()
    private var searched = 0L

    fun setAddress(text: String) {
        val a = text.trim()
        if (a.isNotEmpty() && !HOST.matches(a)) throw SpotifyAccounts.Refused("an IP address or a name, without http:// and port")
        synchronized(this) {
            // another one: nothing of the speakers found before, they may be another household's
            if (a != address) { known = ""; prefs.edit().putString("address", a).remove("known").apply() }
            searched = 0
        }
    }

    fun reset() { prefs.edit().clear().apply(); known = "" }

    /** The speakers as they are grouped now; empty where none answers. */
    @Synchronized
    fun groups(): List<Sonos.Group> {
        for (ip in listOf(address, known).filter { it.isNotEmpty() }.distinct()) ask(ip)?.let { return it }
        val now = android.os.SystemClock.elapsedRealtime()
        if (searched != 0L && now - searched < SEARCH_AGAIN_MS) return emptyList()
        searched = now
        for (ip in runCatching { Sonos.search() }.getOrDefault(emptyList())) ask(ip)?.let { return it }
        return emptyList()
    }

    private fun ask(ip: String): List<Sonos.Group>? = try {
        sonos.groups(ip).takeIf { it.isNotEmpty() }?.also {
            searched = 0
            if (known != ip) { known = ip; prefs.edit().putString("known", ip).apply() }
        }
    } catch (e: IOException) { null } catch (e: IllegalArgumentException) { null }

    /** For the web interface: the address set, the rooms found. */
    fun view(): JsonObject = buildJsonObject {
        put("address", address)
        putJsonArray("rooms") { groups().flatMap { it.rooms }.map { it.name }.distinct().sorted().forEach { add(JsonPrimitive(it)) } }
    }
}
