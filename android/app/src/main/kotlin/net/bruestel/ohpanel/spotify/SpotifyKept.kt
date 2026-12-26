package net.bruestel.ohpanel.spotify

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Entry

/**
 * The playlists an account has on its page beside its own: Spotify does not list those it makes itself to other apps.
 * They come here once they were played, or by their link in the web interface (anyone's then), and stay until they are
 * removed there; one of Spotify's removed does not come back by being played.
 */
class SpotifyKept(private val load: () -> String?, private val save: (String?) -> Unit) {
    companion object {
        const val MOST = 100
        private val json = Json { ignoreUnknownKeys = true }
        private val FORM = MapSerializer(String.serializer(), Account.serializer())
        @Volatile private var one: SpotifyKept? = null
        fun of(context: Context): SpotifyKept = one ?: synchronized(this) {
            val prefs = context.applicationContext.getSharedPreferences("spotify_playlists", Context.MODE_PRIVATE)
            one ?: SpotifyKept({ prefs.getString("lists", null) }, { prefs.edit().putString("lists", it).apply() }).also { one = it }
        }

        private val LINK = Regex("""(?:^spotify:playlist:|^(?:https?://)?open\.spotify\.com/(?:intl-[a-z-]+/)?(?:embed/)?playlist/)([A-Za-z0-9]{22})(?![A-Za-z0-9])""")
        /** The address of the playlist a link of Spotify's app leads to; null: it is none. */
        fun address(link: String): String? = LINK.find(link.trim())?.let { "spotify:playlist:" + it.groupValues[1] }
    }

    @Serializable
    private data class Row(val uri: String, val name: String, val by: String, val cover: String, val count: Int = 0)
    @Serializable
    private data class Account(val lists: List<Row> = emptyList(), val removed: Set<String> = emptySet())

    private var kept: Map<String, Account> =
        load()?.let { runCatching { json.decodeFromString(FORM, it) }.getOrNull() } ?: emptyMap()

    @Synchronized
    fun list(account: String): List<Entry> = kept[account]?.lists.orEmpty().map { Entry(it.uri, it.name, it.by, it.cover, it.count) }

    /** [played] some time: Spotify's own among them stay, and have the name and cover they have now. */
    @Synchronized
    fun learn(account: String, played: List<Entry>) {
        val a = kept[account] ?: Account()
        val lists = a.lists.associateByTo(LinkedHashMap()) { it.uri }
        for (e in played) {
            if (e.uri !in lists && (!e.bySpotify || e.uri in a.removed || lists.size >= MOST)) continue
            // (a name told once is better than none)
            if (e.name.isNotEmpty() || e.uri !in lists) lists[e.uri] = row(e)
        }
        keep(account, a.copy(lists = lists.values.toList()))
    }

    /** By hand; false: there are too many. */
    @Synchronized
    fun add(account: String, e: Entry): Boolean {
        val a = kept[account] ?: Account()
        val others = a.lists.filter { it.uri != e.uri }
        if (others.size >= MOST) return false
        keep(account, Account(listOf(row(e)) + others, a.removed - e.uri))
        return true
    }

    /** False: it is not there. */
    @Synchronized
    fun remove(account: String, uri: String): Boolean {
        val a = kept[account] ?: return false
        if (a.lists.none { it.uri == uri }) return false
        keep(account, Account(a.lists.filter { it.uri != uri }, a.removed + uri))
        return true
    }

    @Synchronized
    fun forget(account: String) { if (account in kept) write(kept - account) }
    @Synchronized
    fun reset() = write(emptyMap())

    private fun row(e: Entry) = Row(e.uri, e.name, e.by, e.cover, e.count)
    private fun keep(account: String, a: Account) { if (a != (kept[account] ?: Account())) write(kept + (account to a)) }
    private fun write(all: Map<String, Account>) {
        kept = all
        save(if (all.isEmpty()) null else json.encodeToString(FORM, all))
    }
}
