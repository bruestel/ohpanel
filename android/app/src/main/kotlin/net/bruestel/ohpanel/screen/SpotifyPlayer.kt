package net.bruestel.ohpanel.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bruestel.ohpanel.spotify.Playing
import net.bruestel.ohpanel.spotify.Sonos
import net.bruestel.ohpanel.spotify.SonosRests
import net.bruestel.ohpanel.spotify.Speaker
import net.bruestel.ohpanel.spotify.SpotifyAccounts
import net.bruestel.ohpanel.spotify.SpotifyLibrary
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Entry
import net.bruestel.ohpanel.spotify.SpotifySpeakers
import kotlin.math.roundToInt

/**
 * What a Spotify page ([page]: its id) plays on and what plays there: the speakers -- Sonos' and the account's Connect
 * devices --, the one chosen, its title and volume, asked while the page shows ([follow]). Its state is for the main
 * thread; what it does goes on where the page closes.
 */
internal class SpotifyPlayer private constructor(private val page: String) {
    companion object {
        private const val ASK_MS = 1500L
        /** Spotify's own API less often: it counts */
        private const val ASK_CONNECT_MS = 3000L
        private const val GROUPS_MS = 15_000L
        private const val DEVICES_MS = 20_000L
        /** ... with the list of speakers open */
        private const val DEVICES_SOON_MS = 5000L
        /** what a touch asked for shown this long before the speaker's own word counts again */
        private const val HELD_MS = 2000L
        /** how long Spotify takes to tell what it was told */
        private const val CONNECT_LAG_MS = 700L
        /** with the screen off: only whether it plays still (home_after) */
        private const val DARK_MS = 60_000L
        private val rests = SonosRests()

        private val all = HashMap<String, SpotifyPlayer>()
        fun of(page: String): SpotifyPlayer = all.getOrPut(page) { SpotifyPlayer(page) }

        private val previews = HashMap<String, SpotifyPlayer>()
        /** The one the web interface's preview draws: begins as the page's own, which it leaves alone (its settings are not saved). */
        fun preview(page: String): SpotifyPlayer = previews.getOrPut(page) {
            val own = of(page)
            SpotifyPlayer(page).apply { rooms = own.rooms; devices = own.devices; chosen = own.chosen; now = own.now; account = own.account }
        }
    }

    /** null: not known yet */
    private var rooms by mutableStateOf<List<Speaker.OfSonos>?>(null)
    private var devices by mutableStateOf<List<Speaker.OfConnect>?>(null)
    /** Sonos first; null: not known yet */
    val speakers: List<Speaker>? get() = rooms.orEmpty() + devices.orEmpty().ifEmpty { if (rooms.isNullOrEmpty() && (rooms == null || devices == null)) return null else emptyList() }
    var chosen by mutableStateOf<Speaker?>(null); private set
    /** null: not known (yet) */
    var now by mutableStateOf<Playing?>(null); private set
    /** a list just started, until the speaker tells its first title */
    var starting by mutableStateOf<Entry?>(null); private set
    /** what went wrong, in words, for some seconds */
    var problem by mutableStateOf(""); private set
    /** rooms just now being taken into the group or out of it: their ids */
    var grouping by mutableStateOf<Set<String>>(emptySet()); private set

    /** when something played here last (System.currentTimeMillis): a look that got no answer does not end it */
    var heardAt = 0L; private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** one thing at a time to the speakers */
    private val turn = Mutex()
    private var heldUntil = 0L
    /** the account whose devices are asked for; null: none */
    private var account: String? = null
    private var roomsAt = 0L
    private var devicesAt = 0L
    private var dark = false
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** Asks the speakers as long as it is not cancelled (the page shows), and Spotify for [account]'s devices; seldom while nobody sees it ([life]). */
    suspend fun follow(context: Context, account: String?, life: Lifecycle) {
        if (account != this.account) { this.account = account; devices = null; devicesAt = 0 }
        roomsAt = 0
        while (true) {
            // (the network off the main thread; what is left as the page closes comes to nothing)
            dark = !life.seen
            turn.withLock { look(context) }
            if (dark) { if (withTimeoutOrNull(DARK_MS) { life.untilSeen() } != null) roomsAt = 0 }
            else delay(when { speakers.isNullOrEmpty() -> 5000; chosen is Speaker.OfConnect -> ASK_CONNECT_MS; else -> ASK_MS })
        }
    }

    /** The speakers anew for as long as it is not cancelled (their list is open). */
    suspend fun followList(context: Context, life: Lifecycle) {
        while (true) { life.untilSeen(); find(context, DEVICES_SOON_MS); delay(DEVICES_SOON_MS) }
    }

    private suspend fun look(context: Context) {
        // (Spotify's answer or a search for Sonos may take its time: the speaker chosen does not wait for it, nor does a touch)
        if (chosen != null) scope.launch { find(context) } else find(context)
        val s = chosen ?: run { now = null; return }
        val p = withContext(Dispatchers.IO) { runCatching { s.now() } }.getOrNull()
        if (s.key != chosen?.key || clock() < heldUntil) return
        now = p
        if (p?.playing == true) heardAt = System.currentTimeMillis()
        if (p == null) { if (s is Speaker.OfSonos) roomsAt = 0 }   // gone, or grouped otherwise: looked for anew
        else if (p.playing && p.title.isNotEmpty()) starting = null
    }

    /** The speakers and devices, where what is known of them is old. */
    private suspend fun find(context: Context, devicesMs: Long = DEVICES_MS): Unit = coroutineScope {
        val speakers = SpotifySpeakers.of(context)
        if (roomsAt == 0L || clock() - roomsAt > GROUPS_MS) launch {
            roomsAt = clock()
            rooms = withContext(Dispatchers.IO) { speakers.groups() }.map { Speaker.OfSonos(speakers.sonos, it) }
            pick(speakers)
        }
        val a = account
        if (a == null) { if (devices == null) { devices = emptyList(); pick(speakers) } }
        else if (!dark && (devicesAt == 0L || clock() - devicesAt > devicesMs)) launch {
            devicesAt = clock()
            val connect = SpotifyShelves.connect(context)
            val r = withContext(Dispatchers.IO) { runCatching { connect.devices(a) } }
            if (a != account) return@launch
            r.onFailure { android.util.Log.w("OHpanel.Spotify", "devices: ${it.message}") }
            // (Spotify not reached: those known stay)
            devices = r.getOrNull()?.map { Speaker.OfConnect(connect, a, it) } ?: devices ?: emptyList()
            pick(speakers)
        }
    }

    /** the speaker the page's configuration names: a room, or a Spotify Connect device; it counts until one is chosen on the page */
    var wanted = ""

    /** The one chosen on this page as it is now, else the [wanted]: a room wherever it is grouped; the only one there is needs no choosing. */
    private fun pick(speakers: SpotifySpeakers) {
        val kept = speakers.chosen(page)
        val to: Speaker? = if (kept.startsWith(Speaker.OfConnect.KEPT)) {
            val list = devices ?: return
            list.firstOrNull { it.kept == kept } ?: list.firstOrNull { it.kept.substringBefore('\n') == kept.substringBefore('\n') }
                ?: list.firstOrNull { it.name == kept.substringAfter('\n') }
        } else {
            rooms?.firstOrNull { r -> r.group.rooms.any { if (kept.isEmpty()) wanted.isNotEmpty() && it.name.equals(wanted, true) else it.id == kept } }
                ?: devices?.firstOrNull { kept.isEmpty() && wanted.isNotEmpty() && it.name.equals(wanted, true) }
                ?: if (rooms != null && devices != null) (rooms.orEmpty() + devices.orEmpty()).singleOrNull() else null
        }
        if (to?.key != chosen?.key) now = null
        chosen = to
    }

    private fun act(context: Context, what: suspend (Speaker) -> Unit) {
        val s = chosen ?: return
        heldUntil = clock() + HELD_MS
        scope.launch {
            turn.withLock {
                val r = withContext(Dispatchers.IO) { runCatching { what(s) } }
                r.onFailure { fail(it); heldUntil = 0 }
                if (s is Speaker.OfConnect) delay(CONNECT_LAG_MS)
                if (r.isFailure || s is Speaker.OfConnect) look(context)
            }
        }
    }

    private fun fail(e: Throwable) {
        android.util.Log.w("OHpanel.Spotify", "speaker: ${e.message}")
        starting = null
        val says = e.message.orEmpty().let { if (it.startsWith("Sonos") || it.startsWith("Spotify")) it else if (chosen is Speaker.OfConnect) "Spotify: –" else "Sonos: –" }
        problem = says
        scope.launch { delay(8000); if (problem == says) problem = "" }
    }

    fun toggle(context: Context) {
        val p = now ?: return
        heardAt = System.currentTimeMillis()
        now = p.copy(playing = !p.playing)
        act(context) { if (p.playing) it.pause() else it.resume() }
    }
    /** [s] silent, whatever is chosen by now. */
    fun pause(s: Speaker) {
        scope.launch { turn.withLock { withContext(Dispatchers.IO) { runCatching { s.pause() } }.onFailure { fail(it) } } }
    }
    fun next(context: Context) { act(context) { it.next() }; heldUntil = clock() + 400 }
    fun previous(context: Context) { act(context) { it.previous() }; heldUntil = clock() + 400 }
    fun mute(context: Context, on: Boolean) {
        now = now?.copy(muted = on)
        act(context) { it.mute(on) }
    }

    /** by the speaker's key: the volume set last, its turn still to come */
    private val volumeTo = HashMap<String, Int>()
    fun volume(context: Context, percent: Int) {
        val key = chosen?.key ?: return
        now = now?.copy(volume = percent)
        val waiting = volumeTo.put(key, percent) != null
        heldUntil = clock() + HELD_MS
        // a slider moving: only the last of what waits for its turn
        if (!waiting) act(context) { s -> withContext(Dispatchers.Main.immediate) { volumeTo.remove(key) }?.let { s.volume(it) } }
    }

    /** [e] played at the speaker chosen, from [first] on where given; [titles]: its titles (from there), for a speaker that may not open it. */
    fun play(context: Context, e: Entry, shuffle: Boolean, first: SpotifyLibrary.Title?, titles: () -> List<String>) {
        val s = chosen ?: return
        problem = ""
        val shown = if (first == null) e else e.copy(name = first.name, by = first.by, cover = first.cover.ifEmpty { e.cover })
        starting = shown
        now = now?.copy(playing = true)
        heldUntil = clock() + HELD_MS
        scope.launch {
            turn.withLock {
                // (the rest of a long list beside it: what plays is asked for meanwhile)
                val r = if (s is Speaker.OfSonos) rests.play(s.group.rooms, scope, ::fail) { s.play(e, shuffle, first, titles) }
                    else withContext(Dispatchers.IO) { runCatching { s.play(e, shuffle, first, titles) } }
                r.onFailure { fail(it) }
                if (s is Speaker.OfConnect) delay(CONNECT_LAG_MS)
                heldUntil = 0
                look(context)
            }
        }
        scope.launch { delay(20_000); if (starting === shown) starting = null }
    }

    /** What there is to play at the speaker chosen, and more of it; null: no answer. */
    suspend fun queue(context: Context, known: String?): SpotifyLibrary.Queue? {
        val s = chosen
        val q = asked { it.queue(known) } ?: return null
        if (s !is Speaker.OfSonos || q.titles?.isEmpty() != true) return q
        // started in Spotify's app: the queue is Spotify's, told for the account that plays. Another title there: another
        // speaker's, or Spotify is late
        val who = SpotifyAccounts.of(context).accounts.filter { !it.lost }.map { it.id }.sortedByDescending { it == account }
        repeat(3) { round ->
            if (round > 0) delay(1500)
            for (a in who) {
                val theirs = asked { SpotifyShelves.connect(context).queue(a) } ?: continue
                if (s.key != chosen?.key) return null
                if (theirs.titles?.firstOrNull()?.let { now.isOf(it) } == true) return theirs
            }
        }
        return q
    }
    suspend fun more(from: Int): SpotifyLibrary.Titles? = asked { it.more(from) }
    private suspend fun <T> asked(what: (Speaker) -> T): T? {
        val s = chosen ?: return null
        return withContext(Dispatchers.IO) { runCatching { what(s) } }.onFailure { android.util.Log.w("OHpanel.Spotify", "queue: ${it.message}") }.getOrNull()
    }

    /** On to [t], [steps] titles after the one that plays (or before it). */
    fun jump(context: Context, t: SpotifyLibrary.Title, steps: Int) {
        val shown = Entry(t.uri, t.name, t.by, t.cover)
        problem = ""
        starting = shown
        now = now?.copy(playing = true)
        act(context) { it.jump(t, steps) }
        heldUntil = clock() + 1000
        scope.launch { delay(20_000); if (starting === shown) starting = null }
    }

    /** Another speaker to show and to control: what plays there and at the one before stays as it is. */
    fun choose(context: Context, s: Speaker) {
        SpotifySpeakers.of(context).choose(page, s.kept)
        if (chosen?.key == s.key) return
        chosen = s
        now = null; starting = null; heldUntil = 0
        scope.launch { turn.withLock { look(context) } }
    }

    /** [who] to play along with the room or rooms chosen. */
    fun join(context: Context, who: List<Sonos.Room>) = regroup(context, who) { sonos, g -> who.forEach { sonos.join(it, g) } }

    /** [room] out of the rooms chosen; they play on, and stay the page's choice. */
    fun leave(context: Context, room: Sonos.Room) {
        val g = (chosen as? Speaker.OfSonos)?.group ?: return
        val stays = g.rooms.firstOrNull { it.id != room.id } ?: return
        SpotifySpeakers.of(context).choose(page, stays.id)
        regroup(context, listOf(room)) { sonos, now -> sonos.leave(room, now) }
    }

    private fun regroup(context: Context, who: List<Sonos.Room>, what: (Sonos, Sonos.Group) -> Unit) {
        val g = (chosen as? Speaker.OfSonos)?.group ?: return
        val ids = who.map { it.id }.toSet()
        if (ids.any { it in grouping }) return
        grouping = grouping + ids
        val sonos = SpotifySpeakers.of(context).sonos
        scope.launch {
            try {
                turn.withLock {
                    rests.regroup(sonos, g, who) { what(sonos, sonos.fresh(g)) }.onFailure { fail(it) }
                    roomsAt = 0
                    find(context)
                    look(context)
                }
            } finally { grouping = grouping - ids }
        }
    }
}

/** Whether the panel's screen is on and OHpanel the app in front (no state of the composition: that stands still meanwhile). */
internal val Lifecycle.seen get() = currentState.isAtLeast(Lifecycle.State.STARTED)
internal suspend fun Lifecycle.untilSeen() { currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) } }

/** Whether [one] is what plays: the speakers tell no address, so by its name and whose it is. */
internal fun Playing?.isOf(one: SpotifyLibrary.Title) = this != null && title.isNotEmpty() && title == one.name &&
    (artist.isEmpty() || one.by.startsWith(artist) || artist.startsWith(one.by))

/** ... and from [list], as far as that is known: the same title in another list is one to start. */
internal fun Playing?.isOf(one: SpotifyLibrary.Title, list: String) = isOf(one) && this!!.list.let { it.isEmpty() || it == list }

/** Whether what plays at the speaker left ([to] chosen instead) goes on is asked. */
internal fun asksToPause(from: Speaker?, now: Playing?, to: Speaker) = from != null && from.key != to.key && now?.playing == true

/** [says], and under it to let it play on or to pause it. */
@Composable
internal fun BoxScope.PauseQuestion(c: Ctx, cw: Float, says: String, on: String, pause: String, done: (Boolean) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val pad = g.px(18f)
    val em = Fonts.TEXT[3]
    val (one, two) = twoLines(says, em, cw - 2 * pad)
    TextMid(one, cw / 2, g.px(if (two.isEmpty()) 46f else 32f), em, t.tileText.color(), Align.CENTER, maxWidth = cw - 2 * pad)
    if (two.isNotEmpty()) TextMid(two, cw / 2, g.px(60f), em, t.tileText.color(), Align.CENTER, maxWidth = cw - 2 * pad)
    val bw = (cw - 3 * pad) / 2
    val h = g.px(48f)
    Pill(pad, g.px(92f), bw, h, t.pill, t.tileText, on) { ScreenItems.touched(); done(false) }
    Pill(2 * pad + bw, g.px(92f), bw, h, t.accent, 0xFFFFFFFF.toInt(), pause) { ScreenItems.touched(); done(true) }
}

/** The speaker chosen, as a field to touch: at ([x], [y]), [h] high, no wider than [room]; a high one with larger words. */
@Composable
internal fun BoxScope.SpeakerField(c: Ctx, name: String, x: Float, y: Float, h: Float, room: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val large = h >= g.px(34f)
    val em = Fonts.TEXT[if (large) 2 else 1]
    val k = if (large) 1.35f else 1f
    val icon = g.px(26f * k); val end = g.px(24f * k)
    val w = minOf(room, measure(name, em) + 1f + icon + end + g.px(8f))
    Box(Modifier.offset { IntOffset(x.roundToInt(), (y - g.px(5f)).roundToInt()) }.size(g.dpOf(w), g.dpOf(h + g.px(10f)))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); onClick() }) {
        Box(Modifier.offset { IntOffset(0, g.px(5f).roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).background(t.pill.color(), RoundedCornerShape(50)))
        val cy = g.px(5f) + h / 2
        IconAt(c.design.glyph("speaker"), g.px(16f * k), cy, 16f * k, t.accent.color())
        TextMid(name, icon + g.px(2f), cy, fitEm(name, em, w - icon - end), t.text.color(), maxWidth = w - icon - end)
        IconAt(c.design.glyph("chevron-down"), w - g.px(14f * k), cy, 16f * k, t.dim.color())
    }
}

/** What [PickField] needs beside its words. */
internal const val PICK_PAD = 50f

/** The way from the player to the lists: [says] on a field as the speaker's. */
@Composable
internal fun BoxScope.PickField(c: Ctx, says: String, x: Float, y: Float, w: Float, h: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    Box(Modifier.offset { IntOffset(x.roundToInt(), (y - g.px(5f)).roundToInt()) }.size(g.dpOf(w), g.dpOf(h + g.px(10f)))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); onClick() }) {
        Box(Modifier.offset { IntOffset(0, g.px(5f).roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).background(t.pill.color(), RoundedCornerShape(50)))
        val cy = g.px(5f) + h / 2
        val room = w - g.px(PICK_PAD) + 1f
        IconAt(c.design.glyph("playlist-music"), g.px(22f), cy, 21f, t.accent.color())
        TextMid(says, g.px(37f), cy, fitEm(says, Fonts.TEXT[2], room), t.text.color(), maxWidth = room)
    }
}

/** Under the lists: what plays and where, to be paused there; touched elsewhere it opens the player. */
@Composable
internal fun BoxScope.MiniPlayer(c: Ctx, player: SpotifyPlayer, x: Float, y: Float, w: Float, h: Float, nothing: String, speaker: String, open: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val p = player.now
    val e = player.starting
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).background(t.tile.color(), RoundedCornerShape(g.dp(14f)))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); open() }) {
        val pad = g.px(6f)
        val side = h - 2 * pad
        Cover(c, e?.cover ?: p?.cover.orEmpty(), pad, pad, side, e?.uri == net.bruestel.ohpanel.spotify.SpotifyLibrary.LIKED.uri)
        val title = e?.name ?: p?.title.orEmpty().ifEmpty { nothing }
        val by = player.problem.ifEmpty { listOf(e?.by ?: p?.artist.orEmpty(), speaker).filter { it.isNotEmpty() }.joinToString(" · ") }
        val tx = pad + side + g.px(10f)
        val room = w - tx - side - g.px(16f)
        TextMid(title, tx, h * 0.32f, Fonts.TEXT[2], t.tileText.color(), maxWidth = room)
        TextMid(by, tx, h * 0.72f, Fonts.TEXT[0], t.tileDim.color(), maxWidth = room)
        if (p != null) PlayDisc(c, w - pad - side / 2, h / 2, side, if (p.playing) "pause" else "play") { player.toggle(context) }
    }
}

/** A line of the speakers' list: a speaker, or one [room] of the group chosen; [others]: rooms to be taken along. */
internal class SpeakerLine(val speaker: Speaker, val room: Sonos.Room? = null, val others: List<Sonos.Room> = emptyList())

/** The speakers' list: the rooms of a group chosen one by one, to be taken out again; beside a Sonos chosen the other rooms to take along. */
internal fun speakerLines(all: List<Speaker>, chosen: Speaker?): List<SpeakerLine> = all.flatMap { s ->
    val rooms = (s as? Speaker.OfSonos)?.group?.rooms.orEmpty()
    when {
        s.key == chosen?.key && rooms.size > 1 -> rooms.map { SpeakerLine(s, it) }
        s.key != chosen?.key && chosen is Speaker.OfSonos -> listOf(SpeakerLine(s, null, rooms))
        else -> listOf(SpeakerLine(s))
    }
}

/** The speakers to choose from, on a card [cw] x [ch]; more than fit by moving them. */
@Composable
internal fun BoxScope.SpeakerList(c: Ctx, player: SpotifyPlayer, cw: Float, ch: Float, rowH: Float, none: String, choose: (Speaker) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val all = player.speakers
    if (all.isNullOrEmpty()) {
        TextMid(if (all == null) c.lang.t("feed_loading", "Loading...") else none, cw / 2, ch / 2, Fonts.TEXT[2], t.tileDim.color(), Align.CENTER, maxWidth = cw - g.px(24f))
        return
    }
    val lines = speakerLines(all, player.chosen)
    val pad = g.px(10f)
    val d = g.px(34f)
    val scroll = rememberScrollState()
    val view = ch - 2 * pad; val whole = rowH * lines.size
    // more than is shown: how far down it is, on the right
    if (whole > view + 1f) {
        val bar = view * view / whole
        Box(Modifier.offset { IntOffset((cw - g.px(7f)).roundToInt(), (pad + scroll.value * view / whole).roundToInt()) }
            .size(g.dp(3f), g.dpOf(bar)).background(t.tileDim.color().copy(alpha = 0.6f), RoundedCornerShape(50)))
    }
    Box(Modifier.offset { IntOffset(0, pad.roundToInt()) }.size(g.dpOf(cw), g.dpOf(ch - 2 * pad)).verticalScroll(scroll)) {
        Box(Modifier.size(g.dpOf(cw), g.dpOf(rowH * lines.size))) {
            lines.forEachIndexed { i, l ->
                val on = l.speaker.key == player.chosen?.key
                Box(Modifier.offset { IntOffset(0, (i * rowH).roundToInt()) }.size(g.dpOf(cw), g.dpOf(rowH))
                    .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); choose(l.speaker) }) {
                    IconAt(c.design.glyph(if (l.room != null) "speaker" else l.speaker.icon), g.px(30f), rowH / 2, Fonts.ICON24, (if (on) t.accent else t.tileDim).color())
                    TextMid(l.room?.name ?: l.speaker.name, g.px(56f), rowH / 2, Fonts.TEXT[2], (if (on) t.accent else t.tileText).color(), maxWidth = cw - g.px(56f + 56f))
                    val x = cw - g.px(28f) - d / 2; val y = (rowH - d) / 2
                    val busy = (l.others + listOfNotNull(l.room)).any { it.id in player.grouping }
                    when {
                        busy -> IconAt(c.design.glyph("dots-horizontal"), cw - g.px(28f), rowH / 2, Fonts.ICON24, t.tileDim.color())
                        l.room != null -> Disc(c, x, y, d, c.design.glyph("minus"), t.text.color()) { player.leave(context, l.room) }
                        l.others.isNotEmpty() -> Disc(c, x, y, d, c.design.glyph("plus"), t.text.color()) { player.join(context, l.others) }
                        on -> IconAt(c.design.glyph("check"), cw - g.px(28f), rowH / 2, Fonts.ICON24, t.accent.color())
                    }
                }
            }
        }
    }
}

/**
 * The Spotify page's player, laid out as the media page: the cover beside (upright: over) the title, artist and album;
 * previous, play/pause and next, on the left what leads to what comes [next] (null: nothing there), the volume on the right. What plays and how loud
 * comes from the speaker itself or from Spotify, not from openHAB.
 */
@Composable
internal fun BoxScope.PlayerView(c: Ctx, player: SpotifyPlayer, top: Float, nothing: String, next: (() -> Unit)?, volume: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val p = player.now
    val e = player.starting
    // all of it from the bottom up; what is left over lies under the speaker's field
    val disc = g.px(84f)
    val ctrlCy = g.h - g.px(12f) - disc / 2
    val bottom = ctrlCy - disc / 2 - g.px(14f)
    val up = g.upright
    val texts = g.px(16f + 106f)
    val side = if (up) minOf(g.w - g.px(48f), bottom - top - texts - g.px(36f)).coerceAtLeast(g.px(80f))
        else minOf(g.px(200f), bottom - top, g.w * 0.45f).coerceAtLeast(g.px(80f))
    val x = if (up) (g.w - side) / 2 else g.px(12f)
    val y = if (up) bottom - side - texts - g.px(36f) else bottom - side
    Cover(c, e?.cover ?: p?.cover.orEmpty(), x, y, side, e?.uri == net.bruestel.ohpanel.spotify.SpotifyLibrary.LIKED.uri)
    val title = e?.name ?: p?.title.orEmpty().ifEmpty { if (p != null) nothing else "" }
    val artist = player.problem.ifEmpty { e?.by ?: p?.artist.orEmpty() }
    val album = if (e != null || player.problem.isNotEmpty()) "" else p?.album.orEmpty()
    val tx = if (up) g.w / 2f else x + side + g.px(20f)
    val tw = if (up) g.w - g.px(24f) else g.w - g.px(12f) - tx
    val al = if (up) Align.CENTER else Align.START
    // a long title smaller where it is cut else, or where two large lines have no room under the speaker's field (a wide screen)
    val large = fitEm(title, Fonts.TEXT[4], tw)
    val at = twoLines(title, large, tw)
    val low = !up && bottom - top < g.px(146f)
    val small = at.second.isNotEmpty() && (low || measure(at.second, large) > tw)
    val em = if (small) Fonts.TEXT[3] else large
    val (one, two) = if (small) twoLines(title, em, tw) else at
    val more = if (two.isEmpty()) 0f else g.px(if (small) 28f else 36f)
    // from the bottom up
    val tight = small && low
    val foot = if (up) y + side + g.px(16f + 106f) + more else bottom
    val albumY = foot - g.px(if (tight) 11f else 13f)
    val artistY = albumY - g.px(if (tight) 25f else 33f)
    val titleY = artistY - g.px(if (tight) 29f else 38f)
    if (two.isNotEmpty()) Line(two, tx, titleY, em, t.text, tw, al)
    Line(one, tx, titleY - more, em, t.text, tw, al)
    Line(artist, tx, artistY, Fonts.TEXT[if (tight) 2 else 3], t.text, tw, al)
    Line(album, tx, albumY, Fonts.TEXT[if (tight) 1 else 2], t.text, tw, al)

    val cx = g.w / 2f
    val step = g.px(if (up) 70f else 95f)
    IconKey(c.design.glyph("skip-previous"), cx - step, ctrlCy, g.px(72f), 54f, t.dim.color()) { player.previous(context) }
    IconKey(c.design.glyph("skip-next"), cx + step, ctrlCy, g.px(72f), 54f, t.dim.color()) { player.next(context) }
    PlayDisc(c, cx, ctrlCy, disc, if (p?.playing == true) "pause" else "play") { player.toggle(context) }
    val d = g.px(48f)
    if (next != null) Disc(c, g.px(12f), ctrlCy - d / 2, d, c.design.glyph("format-list-bulleted"), t.text.color(), next)
    // a device whose volume cannot be set (a phone): no key for it
    if (player.chosen?.hasVolume != false) Disc(c, g.w - g.px(12f) - d, ctrlCy - d / 2, d, c.design.glyph(if (p?.muted == true) "volume-off" else "volume-high"), t.text.color(), volume)
}
