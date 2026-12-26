package net.bruestel.ohpanel.spotify

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Entry
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Played

/**
 * What each account played last, as the panel saw it: what Spotify tells (the last 50 titles only) and what was started
 * on the panel -- on Sonos speakers another account plays, Spotify does not count it for this one. It orders the page's
 * lists as Spotify's app does.
 */
class SpotifyHistory(private val load: () -> String?, private val save: (String?) -> Unit) {
    companion object {
        const val MOST = 60
        private const val DAYS_MS = 7L * 24 * 3600 * 1000
        private val json = Json { ignoreUnknownKeys = true }
        private val FORM = MapSerializer(String.serializer(), ListSerializer(Row.serializer()))
        @Volatile private var one: SpotifyHistory? = null
        /** All of [account], its kept playlists too, of every one where it is null: as it is taken from the panel. */
        fun clear(context: Context, account: String?) {
            if (account == null) { of(context).reset(); SpotifyKept.of(context).reset(); prefs(context).edit().clear().apply() }
            else { of(context).forget(account); SpotifyKept.of(context).forget(account); prefs(context).edit().remove("sent:$account").apply() }
        }
        internal fun prefs(context: Context) = context.applicationContext.getSharedPreferences("spotify_history", Context.MODE_PRIVATE)
        fun of(context: Context): SpotifyHistory = one ?: synchronized(this) {
            val prefs = prefs(context)
            // ("played": before others' playlists were looked up, each of their titles an album there)
            one ?: SpotifyHistory({ prefs.getString("lists", null) }, { prefs.edit().remove("played").putString("lists", it).apply() }).also { one = it }
        }
    }

    @Serializable
    private data class Row(val uri: String, val name: String, val by: String, val cover: String, val count: Int, val at: Long)

    private var kept: Map<String, List<Row>> =
        load()?.let { runCatching { json.decodeFromString(FORM, it) }.getOrNull() } ?: emptyMap()

    /** The last played first; without podcasts, which the page does not play. */
    @Synchronized
    fun list(account: String): List<Played> = kept[account].orEmpty().filter { !it.uri.startsWith("spotify:show:") }.map { Played(Entry(it.uri, it.name, it.by, it.cover, it.count), it.at) }

    @Synchronized
    fun add(account: String, played: List<Played>) {
        if (played.isEmpty()) return
        val all = LinkedHashMap<String, Played>()
        // (the new ones first: their names and covers are the current ones)
        for (p in played + list(account)) all.merge(p.entry.uri, p) { a, b -> a.copy(at = maxOf(a.at, b.at)) }
        val rows = all.values.sortedByDescending { it.at }.take(MOST).map { Row(it.entry.uri, it.entry.name, it.entry.by, it.entry.cover, it.entry.count, it.at) }
        if (rows == kept[account]) return
        keep(kept + (account to rows))
    }

    /** What was played in the last seven days; nothing then: in the seven up to when something was played last. */
    fun lately(account: String, now: Long): List<Entry> {
        val all = list(account)
        val until = minOf(now, all.firstOrNull()?.at ?: return emptyList())
        val since = if (now - until < DAYS_MS) now - DAYS_MS else until - DAYS_MS
        return all.filter { it.at >= since }.map { it.entry }
    }

    /** [entries], those played lately first (the last one first), the others after them in their order. */
    fun order(account: String, entries: List<Entry>): List<Entry> {
        val at = list(account).associate { it.entry.uri to it.at }
        return entries.sortedByDescending { at[it.uri] ?: 0L }
    }

    @Synchronized
    fun forget(account: String) { if (account in kept) keep(kept - account) }
    @Synchronized
    fun reset() = keep(emptyMap())

    private fun keep(all: Map<String, List<Row>>) {
        kept = all
        save(if (all.isEmpty()) null else json.encodeToString(FORM, all))
    }
}
