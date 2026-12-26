package net.bruestel.ohpanel.spotify

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.cover
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.int
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.names
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.obj
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.objects
import net.bruestel.ohpanel.spotify.SpotifyApi.Companion.str

/**
 * What an account has at Spotify, for the Spotify page: its playlists, its saved albums, what it played last. Asks the
 * network (never on the main thread); throws [SpotifyAccounts.LoginNeeded] where only a new login helps, IOException,
 * in words for the page, where trying later may.
 */
class SpotifyLibrary(private val api: SpotifyApi) {
    enum class Shelf { RECENT, PLAYLISTS, ALBUMS }

    /** A playlist or an album: what starts it, its name, whose it is, its cover (https, or empty), how many titles (0: not told). */
    data class Entry(val uri: String, val name: String, val by: String, val cover: String, val count: Int = 0,
                     /** a playlist's owner (a user's id, "spotify"); empty: not known, or an album */
                     val owner: String = "") {
        /** Spotify's app has these as "by you" and "by Spotify"; the others are someone else's, followed */
        fun byYouOrSpotify(you: Set<String>) = owner in you || bySpotify
        /** made by Spotify, for all or for one listener (by its address where nothing else is told) */
        val bySpotify get() = uri.startsWith("spotify:playlist:") && (owner == "spotify" || by == "Spotify" || uri.startsWith("spotify:playlist:37i9dQZ"))
    }

    /** A title of a list or of what is to play: its place there (from 0), what starts it, its name, whose it is, its cover (empty: the list's own, an album's). */
    data class Title(val at: Int, val uri: String, val name: String, val by: String, val cover: String) {
        /** a file of someone's computer, no title of Spotify's: nothing here can play it */
        val local get() = !uri.startsWith("spotify:track:") && !uri.startsWith("spotify:episode:")
    }

    /** Some of a list's titles, and the place the next ones begin at; null: these were the last. */
    data class Titles(val titles: List<Title>, val next: Int?)

    /**
     * What a speaker has to play, in the order it plays: the title at the place [at] is the one that plays, or would; those before it have
     * been played, [next] is where more begin (null: no more). [titles] null: as they were at the [stamp] asked with, [at] alone may be new.
     */
    data class Queue(val titles: List<Title>?, val at: Int, val next: Int?, val stamp: String = "")

    /** The [titles] (addresses) of the list [entry] sent to a speaker one by one: Spotify takes each for one of its album's. */
    class Sent(val entry: Entry, val titles: Set<String>)

    /** What the search looks for: Spotify's name for it, and for where the answer has it. */
    enum class Kind(val type: String, val key: String) { SONGS("track", "tracks"), ALBUMS("album", "albums"), PLAYLISTS("playlist", "playlists") }

    /** Something found: an album or playlist, or a song ([title]) and its album; the title's place there is -1 where Spotify does not tell it. */
    data class Found(val entry: Entry, val title: Title? = null) { val uri get() = title?.uri ?: entry.uri }
    data class Some(val found: List<Found>, val next: Int?)

    /** An entry and when it was played, ms. */
    data class Played(val entry: Entry, val at: Long)

    companion object {
        /** the account's liked songs, as a list to start; its name is the page's */
        val LIKED = Entry("spotify:collection", "", "", "")
        /** how many Spotify is asked for at once, and how many a shelf holds at most */
        const val STEP = 50
        const val MOST = 500
        /** the most Spotify tells of a search at once, and what is shown of one at most */
        const val SEARCH = 10
        const val SEARCH_MOST = 100

        internal fun title(at: Int, o: JsonObject): Title {
            val album = obj(o, "album") ?: obj(o, "show")
            return Title(at, str(o, "uri"), str(o, "name"), names(o, "artists").ifEmpty { str(album, "name") }, cover(album))
        }
    }

    /** The ids [account] goes by: the one the panel keeps may be another than the one its playlists' owner has. */
    fun ids(account: String): Set<String> = api.get(account, "me").let { setOf(account, str(it, "id"), str(it, "account_id")) } - ""

    /** All of a shelf, in Spotify's order; [Shelf.RECENT]: what was played last. */
    fun shelf(account: String, shelf: Shelf): List<Entry> = when (shelf) {
        Shelf.PLAYLISTS -> all(account, "me/playlists") { playlist(it) }
        Shelf.ALBUMS -> all(account, "me/albums") { album(obj(it, "album")) }
        Shelf.RECENT -> recent(account).map { it.entry }
    }.distinctBy { it.uri }

    private fun all(account: String, path: String, read: (JsonObject) -> Entry?): List<Entry> {
        val out = ArrayList<Entry>()
        var offset = 0
        while (offset < MOST) {
            val a = api.get(account, path, "limit" to "$STEP", "offset" to "$offset")
            val items = a["items"] as? JsonArray ?: break
            // (a playlist taken away is null in the list)
            items.forEach { (it as? JsonObject)?.let(read)?.let(out::add) }
            offset += STEP
            if (str(a, "next").isEmpty()) break
        }
        return out
    }

    /** What Spotify finds for [q], [SEARCH] of each kind from the place [from] on. */
    fun search(account: String, q: String, kinds: List<Kind>, from: Int): Map<Kind, Some> {
        val a = api.get(account, "search", "q" to q.take(250), "type" to kinds.joinToString(",") { it.type }, "limit" to "$SEARCH", "offset" to "$from")
        return kinds.associateWith { k ->
            val page = obj(a, k.key)
            // (a playlist not to be shown is null in the list)
            val found = objects(page, "items").mapNotNull { o -> when (k) {
                Kind.SONGS -> album(obj(o, "album"))?.let { Found(it, title(if ((int(o, "disc_number") ?: 1) > 1) -1 else (int(o, "track_number") ?: 0) - 1, o)) }
                Kind.ALBUMS -> album(o)?.let { Found(it) }
                Kind.PLAYLISTS -> playlist(o)?.let { Found(it) }
            } }.distinctBy { it.uri }
            Some(found, (from + SEARCH).takeIf { str(page, "next").isNotEmpty() && it < SEARCH_MOST })
        }
    }

    /** The song [f] with its place in its album: on a second disc the titles are counted anew. */
    fun placed(account: String, f: Found): Title {
        val t = f.title!!
        if (t.at >= 0) return t
        var from: Int? = 0
        while (from != null && from < MOST) titles(account, f.entry.uri, from).let { some -> some.titles.firstOrNull { it.uri == t.uri }?.let { return t.copy(at = it.at) }; from = some.next }
        throw java.io.IOException("Spotify: this title is not in its album")
    }

    /** Up to [STEP] of a list's titles from the place [from] on. One made by Spotify itself keeps them to itself: [SpotifyApi.No], 403 or 404. */
    fun titles(account: String, uri: String, from: Int): Titles {
        val (kind, id) = uri.split(':').let { it.getOrElse(1) { "" } to it.getOrElse(2) { "" } }
        val a = api.get(account, if (uri == LIKED.uri) "me/tracks" else if (kind == "album") "albums/$id/tracks" else "playlists/$id/items", "limit" to "$STEP", "offset" to "$from")
        val titles = (a["items"] as? JsonArray).orEmpty().mapIndexedNotNull { i, one ->
            // a playlist's title is in "item" ("track" before 2026), an album's the entry itself
            val o = (one as? JsonObject).let { obj(it, "item") ?: obj(it, "track") ?: it }
            if (o == null || str(o, "uri").isEmpty()) null else title(from + i, o)
        }
        return Titles(titles, if (str(a, "next").isEmpty()) null else from + STEP)
    }

    /** The addresses of a list's titles from the place [from] on, for a player that cannot open the list itself. */
    fun addresses(account: String, uri: String, from: Int = 0): List<String> {
        val out = ArrayList<String>()
        var at: Int? = from
        while (at != null && at < from + MOST) titles(account, uri, at).let { t -> t.titles.mapTo(out) { it.uri }; at = t.next }
        return out
    }

    /**
     * The playlists and albums played last, the last one first, and when. Spotify lists the titles: each with the list it came from, of which it
     * tells the address only -- its name and cover are looked up, unless it is among those [known]; one made by Spotify itself
     * tells neither: without a name then, with the cover of its title played last. A title from no list (a radio, an artist) counts as its album,
     * one of those [sent] by the panel as their list, else one of the [liked] songs as those: started one by one Spotify names no list.
     */
    fun recent(account: String, known: List<Entry> = emptyList(), sent: Sent? = null, liked: () -> Set<String> = { emptySet() }): List<Played> {
        val played = objects(api.get(account, "me/player/recently-played", "limit" to "$STEP"), "items")
        val lists = known.associateByTo(HashMap()) { it.uri }
        fun list(p: JsonObject) = str(obj(p, "context"), "uri").takeIf { it.startsWith("spotify:playlist:") }
        if (played.any { p -> list(p)?.let { it !in lists } == true }) shelf(account, Shelf.PLAYLISTS).associateByTo(lists) { it.uri }
        val secret = HashMap<String, Entry>()
        val songs by lazy(liked)   // (asked for only where there is such a title)
        return played.mapNotNull { p ->
            val track = obj(p, "track")
            val album = album(obj(track, "album"))
            val uri = list(p)
            val e = when {
                uri != null -> secret[uri] ?: lists[uri]?.takeIf { it.name.isNotEmpty() } ?: run {
                    // (known without a name: asked before, in vain)
                    val e = if (uri in lists) null else try { playlist(account, uri) } catch (no: SpotifyApi.No) { if (no.status == 403 || no.status == 404) null else throw no }
                    if (e != null && e.name.isNotEmpty()) e.also { lists[uri] = it } else Entry(uri, "", "", album?.cover.orEmpty()).also { secret[uri] = it }
                }
                str(obj(p, "context"), "type") == "collection" -> LIKED
                sent != null && uris(track).any { it in sent.titles } -> sent.entry
                obj(p, "context") == null && uris(track).any { it in songs } -> LIKED
                else -> album
            }
            e?.let { Played(it, runCatching { java.time.Instant.parse(str(p, "played_at")).toEpochMilli() }.getOrDefault(0L)) }
        }.distinctBy { it.entry.uri }
    }

    /** a title's address, and the one it was asked for by where Spotify gave another in its place */
    private fun uris(track: JsonObject?) = listOf(str(track, "uri"), str(obj(track, "linked_from"), "uri")).filter { it.isNotEmpty() }

    /** A playlist by its address, whoever's it is. */
    fun playlist(account: String, uri: String): Entry? = playlist(api.get(account, "playlists/" + uri.substringAfterLast(':')))

    private fun playlist(o: JsonObject): Entry? = entry(o, str(obj(o, "owner"), "display_name"),
        int(obj(o, "items") ?: obj(o, "tracks"), "total"))   // ("tracks" before 2026)
        ?.copy(owner = str(obj(o, "owner"), "id"))

    private fun album(o: JsonObject?): Entry? = o?.let { entry(it, names(it, "artists"), int(it, "total_tracks")) }

    private fun entry(o: JsonObject, by: String, count: Int?): Entry? {
        val uri = str(o, "uri")
        if (!uri.startsWith("spotify:")) return null
        return Entry(uri, str(o, "name"), by, cover(o), count ?: 0)
    }
}
