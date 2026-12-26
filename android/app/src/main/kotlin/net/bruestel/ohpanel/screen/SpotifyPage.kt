package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.str
import net.bruestel.ohpanel.spotify.Speaker
import net.bruestel.ohpanel.spotify.SpotifyAccounts
import net.bruestel.ohpanel.spotify.SpotifyApi
import net.bruestel.ohpanel.spotify.SpotifyConnect
import net.bruestel.ohpanel.spotify.SpotifyHistory
import net.bruestel.ohpanel.spotify.SpotifyKept
import net.bruestel.ohpanel.spotify.SpotifyLibrary
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Entry
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Shelf
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Title
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

private const val SOON_MS = 14L * 24 * 3600 * 1000   // a login ending within: told on the page, as in the web interface

/** What is asked of Spotify goes on to its end where the page is left meanwhile: there when it opens again. */
private object SpotifyWork {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
    private val running = HashMap<Any, kotlinx.coroutines.Deferred<*>>()

    /** [what] done once at a time for a [key]; whoever asks meanwhile waits for the same. On the main thread. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> once(key: Any, what: suspend () -> T): T {
        val d = running[key] ?: scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { what() } finally { running.remove(key) }
        }.also { running[key] = it }
        return d.await() as T
    }
}

/** What the lists are chosen by: [needs] of the account; what was played last orders them all. */
internal enum class View(vararg val needs: Shelf) {
    RECENT(Shelf.RECENT, Shelf.PLAYLISTS), PLAYLISTS(Shelf.PLAYLISTS, Shelf.RECENT), ALBUMS(Shelf.ALBUMS, Shelf.RECENT)
}

/** What the Spotify pages show, kept while the app runs: a page opened again shows it at once and asks anew. */
internal object SpotifyShelves {
    private const val FRESH_MS = 5 * 60_000L
    private const val FRESH_RECENT_MS = 30_000L
    private const val LIKED_MS = 3600_000L

    val lists = mutableStateMapOf<Pair<String, Shelf>, List<Entry>>()
    /** why a shelf did not come, in words */
    val failed = mutableStateMapOf<Pair<String, Shelf>, String>()
    private val at = java.util.concurrent.ConcurrentHashMap<Pair<String, Shelf>, Long>()
    @Volatile private var api: SpotifyApi? = null
    @Synchronized
    private fun api(accounts: SpotifyAccounts) = api ?: SpotifyApi(accounts::token).also { api = it }

    private var connect: SpotifyConnect? = null
    @Synchronized
    fun connect(context: Context) = connect ?: SpotifyConnect(api(SpotifyAccounts.of(context))).also { connect = it }

    /** The addresses of a list's titles from the place [from] on, for a speaker that may not open the list. Blocks. */
    fun addresses(accounts: SpotifyAccounts, account: String, uri: String, from: Int): List<String> =
        SpotifyLibrary(api(accounts)).addresses(account, uri, from)

    suspend fun search(accounts: SpotifyAccounts, account: String, q: String, kinds: List<SpotifyLibrary.Kind>, from: Int): Result<Map<SpotifyLibrary.Kind, SpotifyLibrary.Some>> =
        withContext(Dispatchers.IO) { runCatching { SpotifyLibrary(api(accounts)).search(account, q, kinds, from) } }
            .onFailure { android.util.Log.w("OHpanel.Spotify", "search: ${it.message}") }

    /** The song found with its place in its album; null: not to be had now. */
    suspend fun placed(accounts: SpotifyAccounts, account: String, f: SpotifyLibrary.Found): Title? = if (f.title!!.at >= 0) f.title else
        withContext(Dispatchers.IO) { runCatching { SpotifyLibrary(api(accounts)).placed(account, f) } }.onFailure { android.util.Log.w("OHpanel.Spotify", "search: ${it.message}") }.getOrNull()

    /** A list opened: its titles as far as they were asked for. */
    class Open(private val key: Pair<String, String>) {
        internal val at = android.os.SystemClock.elapsedRealtime()
        val titles = androidx.compose.runtime.mutableStateListOf<Title>()
        /** where it was left: there again when one comes back from the player */
        val state = LazyListState()
        /** the place the next ones begin at; null: these are all */
        var next by mutableStateOf<Int?>(0); private set
        /** Spotify does not tell this list's titles */
        var secret by mutableStateOf(false); private set
        var failed by mutableStateOf(""); private set

        /** The next titles; false: to be tried again later. */
        suspend fun more(accounts: SpotifyAccounts): Boolean = SpotifyWork.once(this) {
            val from = next ?: return@once true
            val r = withContext(Dispatchers.IO) { runCatching { SpotifyLibrary(api(accounts)).titles(key.first, key.second, from) } }
            r.onSuccess { titles += it.titles; next = it.next; failed = "" }
            r.onFailure {
                android.util.Log.w("OHpanel.Spotify", "titles: ${it.message}")
                if (it is SpotifyApi.No && (it.status == 403 || it.status == 404)) { secret = true; next = null }
                else failed = (it.message ?: "").takeIf { m -> m.startsWith("Spotify") } ?: "Spotify: –"
            }
            r.isSuccess || secret
        }
    }

    /** the lists opened last, on the main thread */
    private val opened = object : LinkedHashMap<Pair<String, String>, Open>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Open>?) = size > 6
    }

    fun open(account: String, uri: String): Open {
        val key = account to uri
        return opened[key]?.takeIf { android.os.SystemClock.elapsedRealtime() - it.at < FRESH_MS } ?: Open(key).also { opened[key] = it }
    }

    /** What [view] needs asked for where what is known of it is old; false: to be tried again later. */
    suspend fun ask(context: Context, accounts: SpotifyAccounts, account: String, view: View): Boolean {
        val history = SpotifyHistory.of(context)
        var all = true
        for (shelf in view.needs) {
            if (!SpotifyWork.once(account to shelf) { fetch(context, history, accounts, account, shelf) }) all = false
            changes++
        }
        return all
    }

    /** counts what may have changed the order of the shelves */
    var changes by androidx.compose.runtime.mutableIntStateOf(0); private set

    /** [e] started on the panel. */
    fun played(context: Context, account: String, e: Entry) {
        // (a name Spotify did not tell is the page's word)
        val secret = SpotifyHistory.of(context).list(account).any { it.entry.uri == e.uri && it.entry.name.isEmpty() }
        SpotifyHistory.of(context).add(account, listOf(SpotifyLibrary.Played(if (secret) e.copy(name = "") else e, System.currentTimeMillis())))
        changes++
    }

    /**
     * The lists, what was played last first; the playlists, the account's own and those kept beside them
     * ([SpotifyKept]), have the liked songs on top. [liked]: their name, [secret]: that of
     * a playlist Spotify does not name. Null: not known yet.
     */
    fun shown(context: Context, account: String, view: View, liked: String, secret: String): List<Entry>? {
        val history = SpotifyHistory.of(context)
        val playlists = lists[account to Shelf.PLAYLISTS]
        val list = when (view) {
            View.RECENT -> {
                // (an own playlist's cover changes: the current one, where it is known)
                val own = (playlists.orEmpty() + lists[account to Shelf.ALBUMS].orEmpty()).associateBy { it.uri }
                val played = history.lately(account, System.currentTimeMillis()).map { own[it.uri] ?: it }
                if (played.isEmpty() && lists[account to Shelf.RECENT] == null) return null
                played
            }
            View.PLAYLISTS -> {
                val now = (playlists ?: return null).associateBy { it.uri }
                val own = playlists.filter { it.byYouOrSpotify(ids[account].orEmpty()) }
                // (one kept that the account follows too: as it is now)
                listOf(SpotifyLibrary.LIKED) + history.order(account, (kept(context, account).map { now[it.uri] ?: it } + own).distinctBy { it.uri })
            }
            View.ALBUMS -> history.order(account, lists[account to Shelf.ALBUMS] ?: return null)
        }
        return list.map { if (it.uri == SpotifyLibrary.LIKED.uri) it.copy(name = liked) else if (it.name.isEmpty()) it.copy(name = secret) else it }
    }

    /** The playlists [account] has here beside its own; those of Spotify's it played are among them. */
    fun kept(context: Context, account: String): List<Entry> =
        SpotifyKept.of(context).apply { learn(account, SpotifyHistory.of(context).list(account).map { it.entry }) }.list(account)

    /** The playlist [link] leads to, from now on among those of [account]. Blocks; throws [SpotifyAccounts.Refused] in words for the web interface. */
    fun keep(context: Context, accounts: SpotifyAccounts, account: String, link: String): Entry {
        if (accounts.accounts.none { it.id == account }) throw SpotifyAccounts.Refused("no such account")
        val uri = SpotifyKept.address(link) ?: throw SpotifyAccounts.Refused("this is no link to a playlist: in Spotify, Share → Copy link to playlist (https://open.spotify.com/playlist/…)")
        val e = try { SpotifyLibrary(api(accounts)).playlist(account, uri) }
            catch (e: SpotifyAccounts.LoginNeeded) { throw SpotifyAccounts.Refused(e.message!!) }
            catch (e: SpotifyApi.No) { if (e.status in setOf(400, 403, 404)) null else throw e }
        if (e == null || e.name.isEmpty()) throw SpotifyAccounts.Refused("Spotify does not show this playlist to the panel. If Spotify made it, play it once: it is added by itself then")
        // (under the address asked for: Spotify may name another)
        if (!SpotifyKept.of(context).add(account, e.copy(uri = uri))) throw SpotifyAccounts.Refused("there are ${SpotifyKept.MOST} playlists already: remove one first")
        changes++
        return e
    }

    fun drop(context: Context, account: String, uri: String) {
        kept(context, account)
        if (!SpotifyKept.of(context).remove(account, uri)) throw SpotifyAccounts.Refused("no such playlist")
        changes++
    }

    /** The [titles] of [e] sent one by one, kept over a restart: they play on. */
    fun sent(context: Context, account: String, e: Entry, titles: List<String>) =
        SpotifyHistory.prefs(context).edit().putString("sent:$account", (listOf(e.uri) + titles).joinToString(" ")).apply()

    private fun sent(context: Context, account: String): SpotifyLibrary.Sent? {
        val all = SpotifyHistory.prefs(context).getString("sent:$account", null)?.split(' ') ?: return null
        val e = if (all[0] == SpotifyLibrary.LIKED.uri) SpotifyLibrary.LIKED else SpotifyHistory.of(context).list(account).firstOrNull { it.entry.uri == all[0] }?.entry
        return e?.let { SpotifyLibrary.Sent(it, all.drop(1).toSet()) }
    }

    /** the ids an account's own playlists have as their owner; there before its playlists are */
    private val ids = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** the liked songs' addresses by account, and when they were asked for */
    private val songs = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Set<String>>>()
    private fun liked(lib: SpotifyLibrary, account: String): Set<String> {
        val now = android.os.SystemClock.elapsedRealtime()
        songs[account]?.let { (at, all) -> if (now - at < LIKED_MS) return all }
        return lib.addresses(account, SpotifyLibrary.LIKED.uri).toSet().also { songs[account] = now to it }
    }

    private suspend fun fetch(context: Context, history: SpotifyHistory, accounts: SpotifyAccounts, account: String, shelf: Shelf): Boolean {
        val key = account to shelf
        val now = android.os.SystemClock.elapsedRealtime()
        if (key in lists && now - (at[key] ?: 0) < (if (shelf == Shelf.RECENT) FRESH_RECENT_MS else FRESH_MS)) return true
        val lib = SpotifyLibrary(api(accounts))
        val r = withContext(Dispatchers.IO) { runCatching {
            if (shelf == Shelf.PLAYLISTS && !ids.containsKey(account)) ids[account] = lib.ids(account)
            if (shelf == Shelf.RECENT) lib.recent(account, history.list(account).map { it.entry } + SpotifyKept.of(context).list(account).filter { it.name.isNotEmpty() }, sent(context, account)) { liked(lib, account) }.also { history.add(account, it); kept(context, account) }.map { it.entry } else lib.shelf(account, shelf)
        } }
        if (shelf == Shelf.PLAYLISTS) r.onSuccess { l -> android.util.Log.i("OHpanel.Spotify", "playlists: ${l.count { it.owner in ids[account].orEmpty() }} own, ${l.count { it.owner == "spotify" }} Spotify's, ${l.size} in all") }
        r.onSuccess { at[key] = now; lists[key] = it; failed.remove(key) }
        r.onFailure {
            android.util.Log.w("OHpanel.Spotify", "$shelf: ${it.message}")
            if (it !is SpotifyAccounts.LoginNeeded) failed[key] = (it.message ?: "").takeIf { m -> m.startsWith("Spotify") } ?: "Spotify: –"
        }
        return r.isSuccess
    }
}

/** The covers: the last ones shown as pictures, more of them as files. */
private object SpotifyCovers {
    private val cache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 64
    }
    private var http: okhttp3.OkHttpClient? = null
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val four = Dispatchers.IO.limitedParallelism(4)

    /** a list's small ones are kept apart from the large ones: one of them would be blurred there */
    private fun key(url: String, side: Int) = if (side <= SMALL) "s:$url" else url
    private const val SMALL = 110

    fun cached(url: String, side: Int): ImageBitmap? = synchronized(cache) { cache[url] ?: cache[key(url, side)] }

    @Synchronized
    private fun client(context: Context) = http ?: okhttp3.OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .cache(okhttp3.Cache(File(context.cacheDir, "spotify"), 24L * 1024 * 1024)).build().also { http = it }

    /** The cover, no larger than [side] px needs; null where it did not come. */
    suspend fun load(context: Context, url: String, side: Int): ImageBitmap? =
        cached(url, side) ?: SpotifyWork.once(key(url, side)) { fetch(context, url, side) }

    private suspend fun fetch(context: Context, url: String, side: Int): ImageBitmap? = withContext(four) {
        runCatching {
            client(context).newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful || (r.body?.contentLength() ?: 0) > 4 * 1024 * 1024) return@use null
                val bytes = r.body?.bytes() ?: return@use null
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var sample = 1
                while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }
        }.getOrNull()?.also { synchronized(cache) { cache[key(url, side)] = it } }
    }
}

/** The grid of covers: the largest that leave at least six to a sheet, as many across as fit then. */
internal class CoverGrid(val cols: Int, val rows: Int, val side: Float, val left: Float, val across: Float, val step: Float) {
    val per get() = cols * rows

    companion object {
        /** In [w] x [h] px: [gap] between them at least, [name] px under each for its name. */
        fun of(w: Float, h: Float, gap: Float, name: Float): CoverGrid {
            var best: Triple<Int, Int, Float>? = null
            for (rows in 1..4) for (cols in 2..8) {
                if (rows * cols < 6) continue
                val side = minOf((w - (cols - 1) * gap) / cols, (h - (rows - 1) * gap) / rows - name)
                val b = best
                if (b == null || side > b.third + 0.5f || (side > b.third - 0.5f && rows * cols > b.first * b.second)) best = Triple(cols, rows, side)
            }
            val (cols, rows, side) = best!!
            // across no more than three times the gap, the grid in the middle
            val across = minOf((w - cols * side) / (cols - 1), 3 * gap)
            return CoverGrid(cols, rows, side, (w - cols * side - (cols - 1) * across) / 2, across, side + name + gap)
        }

        /** One row of them, two at least, as large as the height allows. */
        fun row(w: Float, h: Float, gap: Float, name: Float): CoverGrid {
            val cols = (2..12).firstOrNull { (w - (it - 1) * gap) / it <= h - name } ?: 12
            val side = minOf((w - (cols - 1) * gap) / cols, h - name)
            return CoverGrid(cols, 1, side, (w - cols * side - (cols - 1) * gap) / 2, gap, side + name + gap)
        }
    }
}

/**
 * The Spotify page, the NSPanel Pro's own: a player ([PlayerView]) on a speaker of the house, and an account's lists: what was played lately, playlists and albums, a sheet of
 * them by swiping; a touch opens one with its titles. The account is the page's own ("account"), none is taken by itself. None
 * set, a login that has ended, or none yet: a QR code that opens the panel's web interface on a phone. The covers whole
 * and with nothing on them, as Spotify asks for.
 */
@Composable
fun SpotifyPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, closes: (() -> Boolean) -> Unit) =
    Box(Modifier.fillMaxSize()) { key(str(page, "id"), str(page, "account")) { Shelves(c, page, titleOf, sheetDots, closes) } }

@Composable
private fun BoxScope.Shelves(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, closes: (() -> Boolean) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val context = LocalContext.current.applicationContext
    val all = remember { SpotifyAccounts.of(context) }
    val prefs = remember { context.getSharedPreferences("spotify_page", Context.MODE_PRIVATE) }
    val words = c.lang.list("spotify")
    fun word(i: Int, en: String) = words.getOrNull(i) ?: en
    // the accounts as they are now: one may be added in the web interface while the page is open
    val id = str(page, "id")
    val own = str(page, "account")
    var accounts by remember { mutableStateOf(all.accounts) }
    // what the page was left at
    var shelf by remember { mutableStateOf(runCatching { View.valueOf(prefs.getString("shelf:$id", null)!!) }.getOrDefault(View.RECENT)) }
    LaunchedEffect(Unit) { while (isActive) { accounts = all.accounts; delay(2000) } }
    val account = accounts.firstOrNull { it.id == own }
    val now = System.currentTimeMillis()
    val ended = account != null && (account.lost || account.expires <= now)

    var opened by remember { mutableStateOf<Entry?>(null) }   // the list whose titles are shown
    var searching by remember { mutableStateOf(false) }   // the search is shown, under a list opened from it
    var upNext by remember { mutableStateOf(false) }   // what comes next is shown, opened from the player
    var card by remember { mutableStateOf("") }   // "login", "speakers", "pause", "volume"
    // opened: the player where something plays, else the lists; from then on as touched
    val previewing = LocalParts.current != null
    val on = remember { if (previewing) SpotifyPlayer.preview(id) else SpotifyPlayer.of(id) }
    val life = LocalLifecycleOwner.current.lifecycle
    on.wanted = str(page, "speaker")
    var player by remember { mutableStateOf(on.now?.playing == true) }
    var touched by remember { mutableStateOf(false) }
    val asks = account?.id?.takeIf { !ended }
    val search = remember(account?.id) { SpotifySearch() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(asks) { on.follow(context, asks, life) }
    LaunchedEffect(card == "speakers") { if (card == "speakers") on.followList(context, life) }
    val sounds = on.now?.playing == true
    LaunchedEffect(sounds) { if (sounds && !touched) player = true }
    // a list to start once a speaker is chosen
    var waiting by remember { mutableStateOf<Triple<Entry, Boolean, Title?>?>(null) }
    fun start(e: Entry, shuffle: Boolean, first: Title? = null) {
        val who = account?.id ?: return
        if (on.chosen == null) { waiting = Triple(e, shuffle, first); card = "speakers"; return }
        waiting = null; card = ""; touched = true; player = true
        SpotifyShelves.played(context, who, e)
        on.play(context, e, shuffle, first) { SpotifyShelves.addresses(all, who, e.uri, first?.at ?: 0).also { SpotifyShelves.sent(context, who, e, it) } }
    }
    // the speaker left while it played: asked whether to pause it
    var left by remember { mutableStateOf<Speaker?>(null) }
    fun chosenNow() {
        val w = waiting
        if (w != null) start(w.first, w.second, w.third) else card = ""
    }
    // the page's cross: what is open on top first -- a card, what comes next, a list's titles, the search --, then the page
    androidx.compose.runtime.SideEffect { closes {
        when {
            card == "pause" -> chosenNow()   // (it plays on, as with a touch beside the card)
            card.isNotEmpty() -> card = ""
            player -> return@closes false
            upNext -> player = true
            account == null || ended -> return@closes false
            opened != null -> opened = null
            searching -> searching = false
            else -> return@closes false
        }
        true
    } }
    val speaker = on.chosen?.short ?: word(8, "Speakers")
    val list = opened
    titleOf(if (!player && upNext) word(17, "Next up") else (if (!player && account != null && !ended) list?.name ?: word(19, "Search").takeIf { searching } else null) ?: str(page, "title").ifEmpty { "Spotify" })
    if (player) {
        sheetDots(null)
        val fieldH = g.px(40f)
        val left = g.px(12f); val y = g.px(44f); val whole = g.w - 2 * left
        // the way to the lists in words, on the right beside the speaker; upright under it
        val pick = word(15, "Choose music")
        val pickW = minOf(measure(pick, Fonts.TEXT[2]) + 1f + g.px(PICK_PAD), if (g.upright) whole else whole * 0.48f)
        SpeakerField(c, speaker, left, y, fieldH, if (g.upright) whole else whole - pickW - g.px(8f)) { waiting = null; card = "speakers" }
        PickField(c, pick, if (g.upright) left else g.w - left - pickW, if (g.upright) y + fieldH + g.px(10f) else y, pickW, fieldH) { touched = true; opened = null; searching = false; upNext = false; player = false }
        PlayerView(c, on, y + g.px(16f) + fieldH + (if (g.upright) fieldH + g.px(10f) else 0f), word(10, "Nothing is playing"),
            if (on.now?.title.isNullOrEmpty()) null else ({ touched = true; upNext = true; player = false })) { card = "volume" }
    } else if (upNext) {
        sheetDots(null)
        UpNext(c, on, speaker, g.px(44f), g.h - g.px(4f), word(10, "Nothing is playing"), word(16, "Titles cannot be shown"), { player = true }, { waiting = null; card = "speakers" }) { one, steps ->
            // the one that plays: on to the player, not from its start again
            if (steps != 0) on.jump(context, one, steps) else if (on.now?.playing == false) on.toggle(context)
            player = true
        }
    } else if (account == null || ended) {
        sheetDots(null)
        if (account == null && own.isEmpty() && accounts.isNotEmpty())
            LoginCode(c, word(22, "No account set for this page"), word(23, "Scan to open the settings"), g.px(44f), g.h - g.px(12f), g.w.toFloat(), "panel")
        else LoginCode(c, if (account == null) word(4, "No account yet") else account.name + ": " + word(5, "Log in again"), word(7, "Scan to log in"),
            g.px(44f), g.h - g.px(12f), g.w.toFloat())
    } else if (list != null) {
        sheetDots(null)
        // (without the bar of what plays: the room is the titles')
        TitleList(c, all, account.id, list, on, speaker, g.px(44f), g.h - g.px(4f), word(16, "Titles cannot be shown"), { opened = null },
            { waiting = null; card = "speakers" }) { shuffle, first ->
            // the title that plays: on to the player, not from its start again (paused: on from where it is)
            if (first != null && on.now.isOf(first, list.uri)) { touched = true; player = true; if (on.now?.playing == false) on.toggle(context) }
            else start(list, shuffle, first)
        }
    } else if (searching) {
        sheetDots(null)
        SearchView(c, search, all, account.id, on, g.px(44f), g.h - g.px(4f), ::word, { searching = false }, { touched = true; opened = it }) { one ->
            touched = true
            if (on.now.isOf(one.title!!)) { player = true; if (on.now?.playing == false) on.toggle(context) }
            else scope.launch { SpotifyShelves.placed(all, account.id, one)?.let { start(one.entry, false, it) } }
        }
    } else {
        val key = account.id to shelf
        LaunchedEffect(key) { while (isActive) { life.untilSeen(); delay(if (SpotifyShelves.ask(context, all, account.id, shelf)) 60_000 else 20_000) } }
        val liked = word(11, "Liked Songs")
        val list = remember(key, SpotifyShelves.changes) { SpotifyShelves.shown(context, account.id, shelf, liked, word(18, "Spotify playlist")) }
        val tabY = g.px(44f); val tabH = g.px(32f)
        val top = tabY + tabH + g.px(8f)
        val name = g.px(20f)
        // under the covers the sheets' dots, then what plays
        val barH = g.px(52f); val barY = g.h - g.px(10f) - barH
        val dotsY = barY - g.px(9f)
        val bottom = dotsY - g.px(7f)
        sheetDots(null)
        if (list.isNullOrEmpty()) {
            val says = shelf.needs.firstNotNullOfOrNull { SpotifyShelves.failed[account.id to it] } ?: if (list == null) c.lang.t("feed_loading", "Loading...") else word(3, "Nothing here yet")
            TextMid(says, g.w / 2f, (top + bottom) / 2, Fonts.TEXT[2], t.dim.color(), Align.CENTER, maxWidth = g.w - g.px(24f))
        } else key(key) {
            val margin = g.px(12f)
            // in one row of large covers, where the screen is no higher than wide
            val row = !g.upright
            val under = if (row) g.px(42f) else name
            val grid = remember(g.w, g.h, g.s, under) {
                if (row) CoverGrid.row(g.w - 2 * margin, bottom - top, g.px(10f), under) else CoverGrid.of(g.w - 2 * margin, bottom - top, g.px(10f), under)
            }
            val per = grid.per
            val sheets = (list.size + per - 1) / per
            val pager = rememberPagerState(LocalPreviewSheet.current.coerceIn(0, sheets - 1)) { sheets }
            LocalParts.current?.put("sheets", floatArrayOf(sheets.toFloat()))
            TellPager(pager)
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { sheet ->
                Box(Modifier.fillMaxSize()) {
                    for (i in 0 until per) {
                        val e = list.getOrNull(sheet * per + i) ?: continue
                        CoverTile(c, e, margin + grid.left + (i % grid.cols) * (grid.side + grid.across), top + (i / grid.cols) * grid.step,
                            grid.side, under) { touched = true; opened = e }
                    }
                }
            }
            if (sheets > 1) SheetDots(pager.currentPage, sheets, pager, dotsY)
        }

        // the views, moved where they are wider than the screen:
        // over the sheets, which take every touch under them
        val soon = account.expires - now < SOON_MS
        val names = listOf(word(2, "Recent"), word(0, "Playlists"), word(1, "Albums"))   // as View
        val at = shelf.ordinal
        val em = Fonts.TEXT[1]
        val gap = g.px(6f)
        // the search on the right, before it a login that ends soon
        val findX = g.w - g.px(12f) - tabH
        Disc(c, findX, tabY, tabH, c.design.glyph("magnify"), t.text.color()) { touched = true; searching = true; search.typing = search.found.isEmpty() }
        val to = findX - gap - (if (soon) tabH + gap else 0f)
        if (soon) Disc(c, findX - gap - tabH, tabY, tabH, c.design.glyph("account-clock"), t.accent.color()) { card = "login" }
        val wide = names.map { measure(it, em) + 1f + g.px(24f) }
        val lead = g.px(12f)
        val along = rememberScrollState()
        LaunchedEffect(shelf, to) {
            // the one chosen in sight
            val x = lead + wide.take(at).sum() + at * gap
            val room = to
            if (x < along.value) along.animateScrollTo((x - lead).roundToInt())
            else if (x + wide[at] > along.value + room) along.animateScrollTo((x + wide[at] + g.px(12f) - room).roundToInt())
        }
        Box(Modifier.offset { IntOffset(0, (tabY - g.px(5f)).roundToInt()) }.size(g.dpOf(to), g.dpOf(tabH + g.px(10f))).horizontalScroll(along)) {
            Box(Modifier.size(g.dpOf(lead + wide.sum() + gap * (names.size - 1) + g.px(12f)), g.dpOf(tabH + g.px(10f)))) {
                var x = lead
                View.entries.forEachIndexed { i, s ->
                    Tab(c, names[i], x, g.px(5f), wide[i], tabH, em, s == shelf) { shelf = s; prefs.edit().putString("shelf:$id", s.name).apply() }
                    x += wide[i] + gap
                }
            }
        }
        MiniPlayer(c, on, g.px(8f), barY, g.w - g.px(16f), barH, word(10, "Nothing is playing"), speaker) { touched = true; player = true }
    }

    val speakers = speakerLines(on.speakers.orEmpty(), on.chosen).size.coerceAtLeast(2)
    // whole lines, none cut, as high as the room allows; the others by moving them
    val roomH = g.h - g.px(56f + 20f)
    val lines = minOf(speakers, (roomH / g.px(49f)).toInt().coerceAtLeast(1))
    val lineH = minOf(roomH / lines, g.px(56f))
    val listH = g.px(20f) + lines * lineH
    BottomCard(c, listH, card == "speakers", { card = "" }) { cw ->
        SpeakerList(c, on, cw, listH, lineH, word(9, "No speaker found")) { s ->
            left = on.chosen?.takeIf { asksToPause(it, on.now, s) }
            on.choose(context, s)
            if (left != null) card = "pause" else chosenNow()
        }
    }
    // (touched beside it: it plays on)
    BottomCard(c, g.px(158f), card == "pause", { chosenNow() }) { cw ->
        PauseQuestion(c, cw, word(12, "Pause {name}?").replace("{name}", left?.name.orEmpty()), word(13, "Keep playing"), word(14, "Pause")) { pause ->
            if (card == "pause") { if (pause) left?.let { on.pause(it) }; chosenNow() }
        }
    }
    BottomCard(c, g.px(262f), card == "volume", { card = "" }) { cw ->
        val p = on.now
        VolumeContent(c, cw, p?.volume?.takeIf { it >= 0 }, if (on.chosen?.hasMute == false) null else p?.muted, true, { on.volume(context, it) }, { on.mute(context, it) }) { card = "" }
    }
    val loginH = minOf(g.px(262f), g.h - g.px(16f))
    BottomCard(c, loginH, card == "login", { card = "" }) { cw ->
        LoginCode(c, (account?.name?.plus(": ") ?: "") + word(5, "Log in again"), word(7, "Scan to log in"), g.px(10f), loginH - g.px(8f), cw)
    }
}

/** A name on a rounded field, lit in the accent where chosen. */
@Composable
internal fun BoxScope.Tab(c: Ctx, name: String, x: Float, y: Float, w: Float, h: Float, em: Float, on: Boolean, onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    // the touch higher than the field
    Box(Modifier.offset { IntOffset(x.roundToInt(), (y - g.px(5f)).roundToInt()) }.size(g.dpOf(w), g.dpOf(h + g.px(10f)))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); onClick() }) {
        Box(Modifier.offset { IntOffset(0, g.px(5f).roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
            .background(if (on) t.accent.color() else t.pill.color(), RoundedCornerShape(50)))
        TextMid(name, w / 2, g.px(5f) + h / 2, em, if (on) Color(20, 24, 28) else t.text.color(), Align.CENTER)
    }
}

/** The liked songs' cover, as Spotify's own */
private val LIKED = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF4A14EB), Color(0xFF8C8EE6), Color(0xFFC2EBDB)))

/** A cover as it is, its corners 4 px round (Spotify's guidelines), or an icon on a tile while there is none. */
@Composable
internal fun BoxScope.Cover(c: Ctx, url: String, x: Float, y: Float, side: Float, liked: Boolean = false) {
    val g = LocalGeo.current
    val context = LocalContext.current.applicationContext
    var pic by remember(url) { mutableStateOf(if (url.isEmpty()) null else SpotifyCovers.cached(url, side.roundToInt())) }
    LaunchedEffect(url) {
        var wait = 5000L
        while (pic == null && url.isNotEmpty()) { pic = SpotifyCovers.load(context, url, side.roundToInt()); if (pic == null) { delay(wait); wait = minOf(wait * 2, 60_000L) } }
    }
    val at = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(side), g.dpOf(side)).clip(RoundedCornerShape(g.dp(4f)))
    val p = pic
    if (p != null) Image(p, null, at, contentScale = ContentScale.Fit)
    else if (liked) Box(at.background(LIKED)) { IconAt(c.design.glyph("heart"), side / 2, side / 2, minOf(Fonts.ICON48, side / g.s * 0.5f), Color.White) }
    else Box(at.background(c.theme.tile.color())) { IconAt(c.design.glyph("music"), side / 2, side / 2, Fonts.ICON48, c.theme.tileDim.color()) }
}

@Composable
private fun BoxScope.CoverTile(c: Ctx, e: Entry, x: Float, y: Float, side: Float, name: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "cover")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(side), g.dpOf(side + name)).scale(scale)
        .clickable(press, null) { ScreenItems.touched(); onClick() }) {
        Cover(c, e.cover, 0f, 0f, side, e.uri == SpotifyLibrary.LIKED.uri)
        if (name > g.px(30f)) {
            TextMid(e.name, 0f, side + g.px(14f), Fonts.TEXT[1], c.theme.text.color(), maxWidth = side)
            TextMid(e.by, 0f, side + g.px(32f), Fonts.TEXT[0], c.theme.dim.color(), maxWidth = side)
        } else TextMid(e.name, 0f, side + name * 0.6f, Fonts.TEXT[0], c.theme.text.color(), maxWidth = side)
    }
}

/**
 * A playlist or album opened, between [top] and [bottom]: the way back, the speaker, shuffled and played from its first
 * title on; under them its titles, one of which plays the list from there on. More of them are asked for as they are moved.
 */
@Composable
private fun BoxScope.TitleList(c: Ctx, accounts: SpotifyAccounts, account: String, e: Entry, player: SpotifyPlayer, speaker: String, top: Float, bottom: Float,
                               secret: String, back: () -> Unit, choose: () -> Unit, start: (Boolean, Title?) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val open = remember(account, e.uri) { SpotifyShelves.open(account, e.uri) }
    val margin = g.px(12f)
    val d = g.px(38f); val cy = top + d / 2
    Disc(c, margin, cy - d / 2, d, c.design.glyph("chevron-left"), t.text.color(), back)
    PlayDisc(c, g.w - margin - d / 2, cy, d, "play") { start(false, null) }
    val shuffleX = g.w - margin - 2 * d - g.px(12f)
    Disc(c, shuffleX, cy - d / 2, d, c.design.glyph("shuffle"), t.text.color()) { start(true, null) }
    val fieldX = margin + d + g.px(12f)
    SpeakerField(c, speaker, fieldX, cy - d / 2, d, shuffleX - g.px(12f) - fieldX, choose)

    val y = top + d + g.px(6f)
    if (open.titles.isEmpty()) {
        val says = if (open.secret) secret else open.failed.ifEmpty { if (open.next != null) c.lang.t("feed_loading", "Loading...") else "–" }
        TextMid(says, g.w / 2f, (y + bottom) / 2, Fonts.TEXT[2], t.dim.color(), Align.CENTER, maxWidth = g.w - 2 * margin)
    }
    val state = open.state
    LaunchedEffect(open) {
        while (open.next != null) {
            // the next ones well before the last one is in sight
            snapshotFlow { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= open.titles.size - SpotifyLibrary.STEP / 2 }.first { it }
            if (!open.more(accounts)) delay(20_000)
        }
    }
    val rowH = g.px(50f)
    LazyColumn(Modifier.offset { IntOffset(0, y.roundToInt()) }.size(g.dpOf(g.w.toFloat()), g.dpOf(bottom - y)), state) {
        items(open.titles.size) { i ->
            val one = open.titles[i]
            TitleRow(c, one, player.now.isOf(one), margin, rowH) { start(false, one) }
        }
    }
}

/** What plays and what comes after it, over it what was played, as the speaker has it: a touch on one goes on there ([play]: the title, how many after the one that plays). */
@Composable
private fun BoxScope.UpNext(c: Ctx, player: SpotifyPlayer, speaker: String, top: Float, bottom: Float, none: String, secret: String, back: () -> Unit, choose: () -> Unit, play: (Title, Int) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val margin = g.px(12f)
    val d = g.px(38f); val cy = top + d / 2
    Disc(c, margin, cy - d / 2, d, c.design.glyph("chevron-left"), t.text.color(), back)
    val fieldX = margin + d + g.px(12f)
    SpeakerField(c, speaker, fieldX, cy - d / 2, d, g.w - margin - fieldX, choose)

    val y = top + d + g.px(6f)
    val rowH = g.px(50f)
    val key = player.chosen?.key
    val context = LocalContext.current.applicationContext
    var titles by remember(key) { mutableStateOf<List<Title>?>(null) }
    var at by remember(key) { mutableStateOf(0) }
    var next by remember(key) { mutableStateOf<Int?>(null) }
    // anew with each title, soon once more (Spotify is late to tell), then now and then: someone may add to it
    val life = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(key, player.now?.title) {
        var wait = 2_500L
        var stamp: String? = null
        while (isActive) {
            life.untilSeen()
            var r = player.queue(context, stamp)
            if (r != null && r.titles == null && titles.orEmpty().none { it.at == r!!.at }) r = player.queue(context, null)
            if (r != null) {
                val some = r.titles
                // (the same as before: what was asked for further down stays)
                if (some != null && (some.isEmpty() || titles?.dropWhile { it.at < some[0].at }?.take(some.size) != some)) { titles = some; next = r.next }
                at = r.at; stamp = r.stamp
            }
            delay(wait); wait = 20_000L
        }
    }
    val all = titles
    if (all.isNullOrEmpty()) {
        TextMid(if (all == null) c.lang.t("feed_loading", "Loading...") else if (player.now?.playing == true) secret else none, g.w / 2f, (y + bottom) / 2, Fonts.TEXT[2], t.dim.color(), Align.CENTER, maxWidth = g.w - 2 * margin)
        return
    }
    // the one that plays on top, the one before it in part: there is more above. Moved by hand it stays there for a while
    val current = all.indexOfFirst { it.at == at }.coerceAtLeast(0)
    val first = (current - 1).coerceAtLeast(0); val cutOff = if (current > 0) (rowH * 0.55f).roundToInt() else 0
    val state = remember(key) { LazyListState(first, cutOff) }
    val moved = remember(key) { longArrayOf(0L) }
    val dragged by state.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged || moved[0] != 0L) moved[0] = android.os.SystemClock.elapsedRealtime() }
    LaunchedEffect(key, current, all.first().at) {
        if (!dragged && (moved[0] == 0L || android.os.SystemClock.elapsedRealtime() - moved[0] > 10_000)) state.scrollToItem(first, cutOff)
    }
    LaunchedEffect(key, next) {
        val from = next ?: return@LaunchedEffect
        snapshotFlow { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= titles.orEmpty().size - SpotifyLibrary.STEP / 2 }.first { it }
        while (isActive) {
            val r = player.more(from)
            if (r != null) { titles = titles.orEmpty() + r.titles; next = r.next; break }
            delay(20_000)
        }
    }
    LazyColumn(Modifier.offset { IntOffset(0, y.roundToInt()) }.size(g.dpOf(g.w.toFloat()), g.dpOf(bottom - y)), state) {
        items(all.size) { i -> Box(Modifier.alpha(if (i < current) 0.5f else 1f)) { TitleRow(c, all[i], i == current, margin, rowH, true) { play(all[i], i - current) } } }
    }
}

/** A title: its cover (an album's: its number), its name, whose it is, and a triangle; lit where it plays. [able]: whether it can be played. */
@Composable
internal fun TitleRow(c: Ctx, one: Title, on: Boolean, margin: Float, h: Float, able: Boolean = !one.local, icon: String = "play", onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    Box(Modifier.size(g.dpOf(g.w.toFloat()), g.dpOf(h)).background(if (pressed) t.pill.color().copy(alpha = 0.6f) else Color.Transparent)
        .let { m -> if (!able) m.alpha(0.4f) else m.clickable(press, null) { ScreenItems.touched(); onClick() } }) {
        val side = g.px(40f)
        if (one.cover.isNotEmpty()) Cover(c, one.cover, margin, (h - side) / 2, side)
        else TextMid("${one.at + 1}", margin + side / 2, h / 2, Fonts.TEXT[2], t.dim.color(), Align.CENTER)
        val tx = margin + side + g.px(12f)
        val tw = g.w - tx - margin - g.px(34f)
        val ink = (if (on) t.accent else t.text).color()
        TextMid(one.name, tx, h * (if (one.by.isEmpty()) 0.5f else 0.32f), Fonts.TEXT[2], ink, maxWidth = tw)
        TextMid(one.by, tx, h * 0.72f, Fonts.TEXT[0], t.dim.color(), maxWidth = tw)
        if (able) IconAt(c.design.glyph(icon), g.w - margin - g.px(12f), h / 2, Fonts.ICON24, if (on) ink else t.dim.color())
    }
}

/** What to do in words, and the QR code of a page of the web interface ([where]): [top] to [bottom], [w] wide. */
@Composable
private fun BoxScope.LoginCode(c: Ctx, says: String, scan: String, top: Float, bottom: Float, w: Float, where: String = "spotify") {
    val g = LocalGeo.current
    val ip = remember { net.bruestel.ohpanel.ipv4() }
    val address = if (ip == null) "" else "https://$ip:8443/#/$where"
    val code = remember(address) { qrCode(address, "medium") }
    val line = g.px(24f)
    TextMid(says, w / 2, top + line / 2, Fonts.TEXT[2], c.theme.text.color(), Align.CENTER, maxWidth = w - g.px(24f))
    if (code == null) return
    val pad = g.px(8f).roundToInt()
    val room = minOf(bottom - top - 2 * line - g.px(8f), w - g.px(24f), g.px(230f))
    val m = max(1, ((room - 2 * pad) / code.size).toInt())
    val card = code.size * m + 2 * pad
    val y = top + line + g.px(4f) + (room - card).coerceAtLeast(0f) / 2
    Canvas(Modifier.offset { IntOffset(((w - card) / 2).roundToInt(), y.roundToInt()) }.size(g.dpOf(card.toFloat()), g.dpOf(card.toFloat()))) {
        drawRoundRect(Color.White, cornerRadius = androidx.compose.ui.geometry.CornerRadius(g.px(6f)))
        for (cy in 0 until code.size) for (cx in 0 until code.size)
            if (code.dark(cx, cy)) drawRect(Color(20, 24, 28), Offset((pad + cx * m).toFloat(), (pad + cy * m).toFloat()), Size(m.toFloat(), m.toFloat()))
    }
    TextMid(scan, w / 2, y + card + g.px(4f) + line / 2, Fonts.TEXT[1], c.theme.dim.color(), Align.CENTER, maxWidth = w - g.px(24f))
}
