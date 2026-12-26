package net.bruestel.ohpanel.spotify

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.cover
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.int
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.names
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.obj
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.objects
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.str
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.yes
import java.io.IOException

/**
 * An account's Spotify Connect devices (a phone, a computer, a television, a speaker logged in at Spotify now), told by
 * Spotify itself what to play. An account plays on one of them at a time. Those Spotify lets nobody control (Sonos)
 * are left out. Blocks; throws as [SpotifyApi].
 */
class SpotifyConnect(private val api: SpotifyApi) {
    companion object {
        /** how many single titles it is given at once */
        private const val MOST_TITLES = 100
    }

    /** [volume]: whether its volume can be set (a phone's often not) */
    data class Device(val id: String, val name: String, val type: String, val volume: Boolean)

    fun devices(account: String): List<Device> = objects(api.get(account, "me/player/devices"), "devices")
        .filter { !yes(it, "is_restricted") && str(it, "id").isNotEmpty() }
        .map { Device(str(it, "id"), str(it, "name"), str(it, "type").lowercase(), yes(it, "supports_volume")) }
        .sortedBy { it.name.lowercase() }

    /** What the account plays on [d]; nothing where it plays on another one. */
    fun now(account: String, d: Device): Playing {
        val a = api.get(account, "me/player", "additional_types" to "track,episode")
        val at = obj(a, "device")
        val item = obj(a, "item")
        if (item == null || str(at, "id") != d.id) return Playing(false, "", "", "", "", -1, false)
        val album = obj(item, "album") ?: obj(item, "show")
        return Playing(yes(a, "is_playing"), str(item, "name"), names(item, "artists").ifEmpty { str(album, "name") },
            if (obj(item, "album") != null) str(album, "name") else "", cover(album).ifEmpty { cover(item) },
            if (d.volume) int(at, "volume_percent") ?: -1 else -1, false, list(obj(a, "context")))
    }

    private fun list(context: JsonObject?): String = when (str(context, "type")) {
        "playlist", "album" -> str(context, "uri")
        "collection" -> SpotifyLibrary.LIKED.uri
        else -> ""   // (an artist, or single titles)
    }

    /** What the account plays and what comes after it, as far as Spotify tells (some twenty titles). */
    fun queue(account: String): SpotifyLibrary.Queue {
        val a = api.get(account, "me/player/queue")
        val now = obj(a, "currently_playing") ?: return SpotifyLibrary.Queue(emptyList(), 0, null)
        val after = objects(a, "queue")
        // (nothing after it: Spotify fills the list up with the one that plays)
        val all = listOf(now) + if (after.all { str(it, "uri") == str(now, "uri") }) emptyList() else after
        return SpotifyLibrary.Queue(all.mapIndexed { i, o -> SpotifyLibrary.title(i, o) }, 0, null)
    }

    /** [e] from its first title or from [first] on, or shuffled from any; the liked songs, no list for Spotify, by their [titles] (from [first] on). */
    fun play(account: String, d: Device, e: SpotifyLibrary.Entry, shuffle: Boolean, first: SpotifyLibrary.Title? = null, titles: () -> List<String> = { emptyList() }) {
        // before it, so that the second title is as asked for; a device not in use yet takes it only once it plays
        val set = shuffle(account, d, shuffle)
        if (e.uri == SpotifyLibrary.LIKED.uri) {
            val all = titles().filter { it.startsWith("spotify:track:") }
            if (all.isEmpty()) throw IOException("Spotify: nothing to play")
            val some = (if (shuffle) all.shuffled() else all).take(MOST_TITLES)
            api.call(account, "PUT", "me/player/play", buildJsonObject { putJsonArray("uris") { some.forEach { add(JsonPrimitive(it)) } } }, "device_id" to d.id)
            if (!set) shuffle(account, d, shuffle)
            return
        }
        val from = first?.at ?: if (shuffle && e.count > 1) (0 until e.count).random() else null
        try { start(account, d, e.uri, from) } catch (no: SpotifyApi.No) {
            // the title there not to be had (one chosen: told, no other in its place)
            if (first != null || from == null || no.status != 400 && no.status != 404) throw no
            start(account, d, e.uri, null)
        }
        if (!set) shuffle(account, d, shuffle)
    }

    private fun start(account: String, d: Device, uri: String, from: Int?) {
        api.call(account, "PUT", "me/player/play", buildJsonObject {
            put("context_uri", uri)
            if (from != null) putJsonObject("offset") { put("position", from) }
        }, "device_id" to d.id)
    }

    private fun shuffle(account: String, d: Device, on: Boolean): Boolean =
        try { api.call(account, "PUT", "me/player/shuffle", null, "state" to "$on", "device_id" to d.id); true } catch (e: SpotifyApi.No) { false }

    fun resume(account: String, d: Device) = tell(account, d, "PUT", "play")
    fun pause(account: String, d: Device) = tell(account, d, "PUT", "pause")
    fun next(account: String, d: Device) = tell(account, d, "POST", "next")
    fun previous(account: String, d: Device) = tell(account, d, "POST", "previous")
    fun volume(account: String, d: Device, percent: Int) = tell(account, d, "PUT", "volume", "volume_percent" to "${percent.coerceIn(0, 100)}")

    private fun tell(account: String, d: Device, method: String, what: String, vararg more: Pair<String, String>) {
        try { api.call(account, method, "me/player/$what", null, *more, "device_id" to d.id) } catch (e: SpotifyApi.No) {
            // it does so already, or there is no title before or after
            if (e.status != 403 || "restriction" !in e.message.orEmpty().lowercase()) throw e
        }
    }
}
