package net.bruestel.ohpanel.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.animation.core.spring
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.slot
import net.bruestel.ohpanel.screen.Format.str
import java.time.ZonedDateTime
import kotlin.math.roundToInt

/**
 * A frame of an animation of [n] frames, each [interval] ms: the composable asking is drawn again as it turns -- not
 * while its page is out of view (a neighbour in the swipe row, kept composed; under a page opened over the row) or the
 * row moves: each turn drew the whole screen anew, home's indicators kept the first generation's screen busy behind
 * the page beside it (as the weather icon, WeatherIcon).
 */
@Composable
fun frameNow(n: Int, interval: Int): Int {
    val current by androidx.compose.runtime.rememberUpdatedState(LocalRowPageCurrent.current)
    val covered = LocalRowCovered.current
    val swiping = LocalSwiping.current
    val v by produceState(0, n, interval) {
        while (true) {
            delay(interval.toLong())
            // paused on its first frame: a blinking one shown ("on"), not hidden through a swipe or as it slides in
            if (!current || covered?.value == true || swiping.value) { if (value != 0) value = 0; continue }
            value = (value + 1) % n
        }
    }
    return v
}

private const val HOME = "home"

/** Pages made on the panel (a cover group's member opened as a page of its own), by their id. */
val madePages = androidx.compose.runtime.mutableStateMapOf<String, JsonObject>()
/** many pages either way: the swipe row goes round */
private const val ROUND = 10_000

/**
 * The panel's own screen as the ESP32 draws its display: its configuration (PanelConfig, the same JSON as the
 * ESP32's) drawn in the display design -- the background, the swipe row (round, its first the start page, the page
 * dots), a page opened from a tile or a shortcut over it (the close cross back to what showed before, as the
 * ESP32's history), home_after.
 * So far home and button pages; the other page types show their title and that they come later.
 */
@Composable
fun PanelScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // loaded ahead while the start screen showed (Design.preload): there at once, not a frame later
    val design by produceState(if (Design.ready) Design.get(context) else null) {
        if (value == null) value = withContext(Dispatchers.IO) { Design.get(context) }
    }
    val d = design ?: return Box(modifier.fillMaxSize().background(Color.Black))
    val config by PanelConfig.current.collectAsState()
    // the time as a state of its own, handed on (Ctx.now): read only where it is shown. To the minute (nothing shows
    // seconds): the same value all the minute, what shows it is composed anew once a minute, not each second; looked
    // at each second still, a new time set or zone shows at once
    val now = produceState(ZonedDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) {
        while (true) {
            value = ZonedDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
            delay(1000L - System.currentTimeMillis() % 1000)
        }
    }
    val display = obj(config, "display")
    val background = str(display, "background", d.defaultBackground).let { if (it in d.themes) it else d.defaultBackground }
    val theme = remember(background, display) { d.theme(background).with(display) }
    val lang = d.lang(str(display, "language", "en"))
    val formats = remember(lang, display) {
        Formats(lang, str(display, "date_format", lang.date), str(display, "time_format", "%H:%M"))
    }
    val (density, fontScale) = LocalDensity.current.let { it.density to it.fontScale }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth; val h = constraints.maxHeight
        val geo = remember(w, h, density, fontScale) { Geo(w, h, density, fontScale) }
        // one of one's own is read and made off the main thread, the one before staying until then; at the start it is
        // there already (Design.preload)
        var bg by remember { mutableStateOf(d.behindReady(display, w, h)) }
        LaunchedEffect(background, str(display, "background_picture", ""), display?.get("background_dim"), w, h) {
            bg = d.behindReady(display, w, h) ?: withContext(Dispatchers.IO) { d.behind(display, w, h) }
        }
        WithGeo(geo, d) { CompositionLocalProvider(LocalBehind provides bg) {
            // the picture alone fills the screen, nothing black under it: each fill of the whole screen costs a frame
            // as much as all a page draws (the first generation's 1334 x 750 above all)
            bg?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                ?: Box(Modifier.fillMaxSize().background(Color.Black))
            // the same as long as the configuration and the look stay: a page is drawn anew only for what it reads
            val c = remember(config, d, theme, formats) { Ctx(config, d, theme, formats, now, ScreenItems.states, ScreenItems.info) }
            Pages(c, config, display)
        } }
    }
}

@Composable
private fun BoxScope.Pages(c: Ctx, config: JsonObject, display: JsonObject?) {
    val g = LocalGeo.current
    val scope = rememberCoroutineScope()
    // the swipe row: its ids as configured (only pages there are, and home), else home alone
    val row = remember(config) {
        val ids = (config["swipe"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?.filter { it == HOME || c.page(it) != null }.orEmpty()
        ids.ifEmpty { listOf(HOME) }
    }
    /* The start page (ESP32 0.28.0, forum #183): display.start_page's item names a page of the swipe row while its
       state is one -- home_after goes back to it, it has no close cross; else the row's first. */
    val startItem = str(obj(display, "start_page"), "item")
    val named = c.stateOf(startItem)?.takeIf { !it.undefined }?.state
    val startAt = row.indexOf(named).takeIf { it >= 0 } ?: 0
    // (another number of pages, a configuration saved: made anew, its places are counted by it)
    val pager = androidx.compose.runtime.key(row.size) { rememberPagerState(initialPage = ROUND / 2 * row.size + startAt) { if (row.size > 1) ROUND * row.size else 1 } }
    // the pages opened over the row, the last on top
    var stack by remember { mutableStateOf(listOf<String>()) }
    val opened = stack.lastOrNull()
    /* Where the close cross goes back to, as the ESP32's history (Engine::open, Engine::back): each page opened by a
       touch or by openHAB adds what showed before it -- the row's page and what was open over it; a swipe adds
       nothing, the start page reached empties it; nothing in it: the start page. */
    var history by remember { mutableStateOf(listOf<Back>()) }
    LaunchedEffect(row) { history = emptyList() }
    // one open over the row that the configuration no longer has: closed
    LaunchedEffect(config) { if (stack.any { it != HOME && c.page(it) == null }) stack = stack.filter { it == HOME || c.page(it) != null } }
    LaunchedEffect(row, startAt) {
        snapshotFlow { stack.isEmpty() && Math.floorMod(pager.settledPage, row.size) == startAt }
            .collect { if (it) history = emptyList() }
    }
    var ask by remember { mutableStateOf<Ask?>(null) }
    // the last touch, not a state: set at each touch event, it would compose the whole row anew at each (a swipe's
    // frames 10 ms longer on the first generation); the wait for home_after looks at it as it ends
    val lastTouch = remember { longArrayOf(System.currentTimeMillis()) }
    val homeAfter = (int(display, "home_after") ?: 60).coerceIn(0, 3600)
    fun toStart() {
        stack = emptyList()
        history = emptyList()
        scope.launch { pager.scrollToPage(pager.currentPage - Math.floorMod(pager.currentPage, row.size) + startAt) }
    }
    /* Back to the start page after home_after: the row slides there the shorter way round (from further than a page
       or two Compose jumps near it first), a page opened over it fades as it does when closed. */
    fun slideToStart() {
        stack = emptyList()
        history = emptyList()
        scope.launch {
            val ahead = Math.floorMod(startAt - Math.floorMod(pager.currentPage, row.size), row.size)
            val by = if (ahead <= row.size / 2) ahead else ahead - row.size
            if (by != 0) pager.animateScrollToPage(pager.currentPage + by, animationSpec = tween(450, easing = FastOutSlowInEasing))
        }
    }
    // the start page changed while the panel shows the one before: the new one at once
    var startBefore by remember { mutableStateOf(startAt) }
    LaunchedEffect(startAt) {
        if (startAt != startBefore && stack.isEmpty() && Math.floorMod(pager.currentPage, row.size) == startBefore) toStart()
        startBefore = startAt
    }
    // back to the start page after home_after without a touch
    val cNow by rememberUpdatedState(c)
    LaunchedEffect(homeAfter, row, startAt) {
        if (homeAfter == 0) return@LaunchedEffect
        while (true) {
            // until home_after has passed since the last touch (a touch meanwhile: on from there)
            val left = lastTouch[0] + homeAfter * 1000L - System.currentTimeMillis()
            if (left > 0) { delay(left); continue }
            val touchedAt = lastTouch[0]
            lastTouch[0] = System.currentTimeMillis()
            // a keypad with "stay" stays (the alarm waiting for its code)
            val shownId = stack.lastOrNull() ?: row[Math.floorMod(pager.currentPage, row.size)]
            val shownPage = cNow.page(shownId)
            if (stays(shownPage)) continue
            // a player that plays stays: what plays is what one looks at (paused, it counts from then)
            if (shownPage != null && str(shownPage, "type") == "media" && cNow.stateOf(obj(shownPage, "control"))?.state == "PLAY") continue
            if (shownPage != null && str(shownPage, "type") == "spotify") {
                val on = SpotifyPlayer.of(str(shownPage, "id"))
                if (on.now?.playing == true) continue
                // (from when it was last heard, not from this look on)
                if (on.heardAt > touchedAt && System.currentTimeMillis() - on.heardAt < homeAfter * 1000L) { lastTouch[0] = on.heardAt; continue }
            }
            if (VideoPlayback.watched.value) continue   // a clip to its end, a stream with "keep_on"
            if (stack.isNotEmpty() || Math.floorMod(pager.currentPage, row.size) != startAt) slideToStart()
        }
    }
    // a video watched to its end: home_after counts from there
    LaunchedEffect(Unit) { VideoPlayback.watched.collect { lastTouch[0] = System.currentTimeMillis() } }
    val context = androidx.compose.ui.platform.LocalContext.current
    // (without the touch's tone: a relay's button had its own already, buttonPresses; the others below)
    val go: (String) -> Unit = open@{ id ->
        // a page opened (by a touch or by openHAB): home_after counts from here
        lastTouch[0] = System.currentTimeMillis()
        // not a page: an app started, a relay switched (a tile's, a shortcut's, a home button's gesture)
        if (id.startsWith(APP)) return@open startApp(context, id.removePrefix(APP))
        if (id.startsWith(RELAY)) return@open id.removePrefix(RELAY).toIntOrNull()?.let { toggleRelay(cNow, it - 1, fromTile = true) } ?: Unit
        val inRow = row.indexOf(id)
        val shown = stack.lastOrNull() ?: row[Math.floorMod(pager.currentPage, row.size)]
        if (id != shown) history = history + Back(pager.currentPage, stack)
        if (inRow >= 0) { stack = emptyList(); scope.launch { pager.animateScrollToPage(pager.currentPage - Math.floorMod(pager.currentPage, row.size) + inRow) } }
        // a page opened already: back to it (the player a favourite was chosen for), else on top
        else if (id in stack) stack = stack.subList(0, stack.indexOf(id) + 1)
        else if (id == HOME || c.page(id) != null) stack = stack + id
    }
    val open: (String) -> Unit = { id -> ScreenItems.touched(); go(id) }
    val act: (Ask?, String?) -> Unit = { a, page ->
        if (page != null) open(page)
        else if (a != null) {
            ScreenItems.touched()
            if (asks(a)) ask = a else if (a.relay > 0) go("$RELAY${a.relay}") else ScreenItems.command(a.item, a.command)
        }
    }
    // display.open_page: a page id set on the item opens it, then the item is NULL again (a state from before the
    // panel started opens nothing); display.current_page: each page that opens sent to its item
    val openItem = str(obj(display, "open_page"), "item")
    val asked = ScreenItems.asked.value
    var askedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(asked) {
        if (asked == null || openItem.isEmpty()) return@LaunchedEffect
        // (not one from long ago: another app was in front)
        if (android.os.SystemClock.elapsedRealtime() - asked.at < 15_000) {
            // (the screen woken for it: ScreenItems.wakeFor) -- not a touch: no tone, and the cross leads to the start page
            askedAt = System.currentTimeMillis()
            if (asked.id == HOME) toStart() else { go(asked.id); history = emptyList() }
        }
        ScreenItems.update(openItem, "NULL")
        ScreenItems.asked.value = null
    }
    val currentItem = str(obj(display, "current_page"), "item")
    // the screen on again: on the start page (not a keypad with "stay", nor a page openHAB opens now)
    val woken = ScreenItems.woken.intValue
    val wokenBefore = remember { intArrayOf(woken) }
    LaunchedEffect(woken) {
        if (woken == wokenBefore[0]) return@LaunchedEffect
        wokenBefore[0] = woken
        ask = null
        val shown = stack.lastOrNull() ?: row[Math.floorMod(pager.currentPage, row.size)]
        if (System.currentTimeMillis() - askedAt > 3000 && !stays(c.page(shown))) toStart()
    }
    LaunchedEffect(currentItem, row, woken) {
        if (currentItem.isEmpty()) return@LaunchedEffect
        if (woken > 0) delay(300)   // woken: the page it is on then, sent again
        // followed here, not read as the row is composed: that would compose all its pages anew as each swipe ends
        snapshotFlow { stack.lastOrNull() ?: row[Math.floorMod(pager.settledPage, row.size)] }
            .collect { ScreenItems.command(currentItem, it) }
    }
    // the swipe row's next page or the one before (a relay button's "open": "next" / "previous")
    val step: (Int) -> Unit = { d -> stack = emptyList(); scope.launch { pager.animateScrollToPage(pager.currentPage + d) } }
    val relayPressed: (Int, Press) -> Unit = { i, p -> relayPress(c, i, p, go, step) }
    val back: () -> Unit = {
        val b = history.lastOrNull()
        if (b == null) toStart()
        else {
            history = history.dropLast(1)
            stack = b.over
            // the row's page it came from: slid to when it shows, else (under a page) set at once
            if (b.page != pager.currentPage) scope.launch { if (b.over.isEmpty()) pager.animateScrollToPage(b.page) else pager.scrollToPage(b.page) }
        }
    }
    val openMade: (JsonObject) -> Unit = { p ->
        val id = str(p, "id"); madePages[id] = p
        history = history + Back(pager.currentPage, stack)
        stack = stack + id; lastTouch[0] = System.currentTimeMillis()
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); lastTouch[0] = System.currentTimeMillis(); ScreenItems.touchedAt = lastTouch[0] } }
    }) {
        // whether the row moves, for what moves by itself to wait meanwhile (the weather icon); the wake word's models
        // paused meanwhile too made no difference (measured on both panels)
        val swiping = remember(pager) { derivedStateOf { pager.isScrollInProgress } }
        /* How far a slow swipe goes before the next page comes (let go before: back): SWIPE_DP, the same way on
           each panel (a dp is about as long on both: 889 dp across the first generation's 5.2", 480 across the
           Gen2's 2.7") -- half the page, Compose's default, was 2.6" on the first generation. A quick flick turns
           the page whatever its length. */
        val threshold = (SWIPE_DP / g.dpOf(g.w.toFloat()).value).coerceIn(0.1f, 0.5f)
        CompositionLocalProvider(LocalSwiping provides swiping, LocalSwipeRow provides row, LocalRowDotsOver provides true,
            LocalRowCovered provides remember { derivedStateOf { stack.isNotEmpty() } }) {
            // the neighbours kept composed: without them (composed ahead in idle time instead) a swipe's frames took
            // twice as long to compose, on both generations. The page let go settles a little faster than Compose's
            // default (StiffnessMediumLow, 400): SNAP_STIFFNESS (StiffnessMedium, 1500, was too quick to the eye)
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1,
                flingBehavior = PagerDefaults.flingBehavior(pager, snapPositionalThreshold = threshold,
                    snapAnimationSpec = spring(stiffness = SNAP_STIFFNESS))) { p ->
                val id = row[Math.floorMod(p, row.size)]
                CompositionLocalProvider(LocalRowPageCurrent provides (p == pager.currentPage)) {
                Page(c, id, start = Math.floorMod(p, row.size) == startAt, dots = if (row.size > 1) Math.floorMod(p, row.size) to row.size else null,
                    open = open, act = act, relayPressed = relayPressed, close = back, openMade = openMade)
                }
            }
        }
        // the row's dots, standing while its pages move (not on home; gone while a page is open over the row)
        RowDotsOver(c, row, pager, shown = opened == null)
        // a page opened over the row
        AnimatedVisibility(opened != null, enter = fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.97f),
            exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.97f)) {
            val id = remember { mutableStateOf("") }
            opened?.let { id.value = it }
            // (its empty places take a touch too: else it went to the row under it, a button there unseen)
            Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }) {
                LocalBehind.current?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Page(c, id.value, start = false, dots = null, open = open, act = act, relayPressed = relayPressed, close = back, openMade = openMade)
            }
        }
        StickyButtons(c, relayPressed)
        FullVideo(c)
        ask?.let { a -> ConfirmCard(c, a) { yes ->
            ask = null; ScreenItems.touched()
            // a relay to what was asked ("Switch on?"): switched meanwhile (openHAB, its button), it stays
            if (yes) {
                if (a.relay > 0) { if (ScreenItems.relays.value.getOrElse(a.relay - 1) { false } != (a.command == "ON")) go("$RELAY${a.relay}") }
                else ScreenItems.command(a.item, a.command)
            }
        } }
        Notification(c, display)
        // the voice server's timers, over all of it
        TimerLayer(c.theme)
    }
}

/**
 * A relay's button touched as the ESP32's front button is pressed (Engine: a press opens a page, switches the relay,
 * acts on the item; ESP32 0.28.0: "double", "triple" and "hold" each do one of those, "events" gets every press as
 * SINGLE, DOUBLE, TRIPLE, HOLD and CLEAR). A double or triple not configured counts as presses one by one; a hold not
 * configured as a press.
 */
private fun relayPress(c: Ctx, i: Int, p: Press, open: (String) -> Unit, step: (Int) -> Unit) {
    val r = slot(obj(c.config, "home"), "relays", i) ?: JsonObject(emptyMap())
    str(r, "events").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, p.event) }
    if (p == Press.CLEAR) return   // (its tone: buttonPresses)
    val gesture = when (p) { Press.DOUBLE -> "double"; Press.TRIPLE -> "triple"; Press.HOLD -> "hold"; else -> "" }
    val act = if (gesture.isEmpty()) null else obj(r, gesture)
    if (act == null) return press(c, i, r, open, step, when (p) { Press.DOUBLE -> 2; Press.TRIPLE -> 3; else -> 1 })
    when {
        act.containsKey("app") -> open(APP + str(act, "app"))
        // no relay: the button's item switched (not its single press's page)
        act.containsKey("relay") && !ScreenItems.hasRelays -> str(r, "item").takeIf { it.isNotEmpty() }?.let { item ->
            ScreenItems.expected.getOrNull(i)?.value = !c.on(r)
            ScreenItems.command(item, c.toggleCommand(r))
        }
        act.containsKey("relay") -> toggleRelay(c, i)
        act.containsKey("item") -> str(act, "item").let { ScreenItems.command(it, c.toggleCommand(act)) }
        act.containsKey("open") -> openOrStep(str(act, "open"), open, step, 1)
    }
}

private fun openOrStep(page: String, open: (String) -> Unit, step: (Int) -> Unit, times: Int) = when (page) {
    "next" -> step(times)
    "previous" -> step(-times)
    else -> open(page)
}

/**
 * What a press does, [times] presses in a row (a double or triple not configured): open a page (step the row that
 * many), act on the item alone (the relay its own or left alone), or switch the relay -- switched an even number of
 * times it stays as it is.
 */
private fun press(c: Ctx, i: Int, r: JsonObject, open: (String) -> Unit, step: (Int) -> Unit, times: Int = 1) {
    val page = str(r, "open")
    if (page.isNotEmpty()) return openOrStep(page, open, step, times)
    if (times % 2 == 0) return
    val relay = r["relay"]
    val item = str(r, "item")
    // a panel without relays: its buttons act on their items only
    val own = !ScreenItems.hasRelays || relay is JsonObject || (relay as? JsonPrimitive)?.content == "false"
    if (own) {   // the relay alone (an item of its own, or left alone): the button acts on its item only
        if (item.isNotEmpty()) {
            ScreenItems.expected.getOrNull(i)?.value = !c.on(r)
            ScreenItems.command(item, c.toggleCommand(r))
        }
        return
    }
    switchRelay(c, i, r)
}

/**
 * What home's buttons show for: the relays where the panel has them; on one without (the first generation) the
 * buttons configured in home.relays (up to two), each on its item only -- off here, its item's state shows.
 */
private fun homeButtons(c: Ctx, relays: List<Boolean>): List<Boolean> {
    if (ScreenItems.hasRelays) return relays.ifEmpty { List(ScreenItems.relayCount.coerceAtMost(2)) { false } }
    val h = obj(c.config, "home")
    val n = (0 until 2).lastOrNull { slot(h, "relays", it) != null }?.plus(1) ?: 0
    return List(n) { false }
}

/** What open() takes besides a page: "app:<package>" starts the app, "relay:<1 or 2>" switches that relay. */
internal const val APP = "app:"
internal const val RELAY = "relay:"

/**
 * Relay [i] switched as its button's "relay": true does (a tile's or a shortcut's "relay" too): an item of its own
 * switches it (only that item does), else it is switched here, its item told. Nothing on a panel without relays.
 */
private fun toggleRelay(c: Ctx, i: Int, fromTile: Boolean = false) {
    if (!ScreenItems.hasRelays || i !in 0 until ScreenItems.relayCount) return
    val r = slot(obj(c.config, "home"), "relays", i) ?: JsonObject(emptyMap())
    // a tile or a shortcut leaves alone a relay its button leaves alone ("relay": false: its load must not be switched
    // at the wall); the button's own gestures switch it as configured
    if (fromTile && (r["relay"] as? JsonPrimitive)?.content == "false") return
    val own = r["relay"] as? JsonObject
    if (own != null) str(own, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, c.toggleCommand(own)) }
    else switchRelay(c, i, r, tellItem = (r["relay"] as? JsonPrimitive)?.content != "false")
}

/** An app started (as root, Apps.launch: Android lets a service bring nothing to the front); logged where it cannot. */
private fun startApp(context: android.content.Context, pkg: String) {
    if (pkg.isEmpty()) return
    Thread { net.bruestel.ohpanel.system.Apps(context.applicationContext).launch(pkg)?.let { android.util.Log.w("Screen", "app $pkg: $it") } }.start()
}

/** The relay switched at once; its item told where it is the relay's ([tellItem]). */
private fun switchRelay(c: Ctx, i: Int, r: JsonObject, tellItem: Boolean = true) {
    val to = !(ScreenItems.relays.value.getOrElse(i) { false })
    ScreenItems.expected.getOrNull(i)?.value = to
    Thread { ScreenItems.relay(i + 1, to) }.start()
    if (tellItem) str(r, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, if (to) "ON" else "OFF") }
}

@Composable
internal fun Page(
    c: Ctx, id: String, start: Boolean, dots: Pair<Int, Int>?, open: (String) -> Unit, act: (Ask?, String?) -> Unit,
    relayPressed: (Int, Press) -> Unit, close: () -> Unit, openMade: (JsonObject) -> Unit,
) = SideInset { PageInset(c, id, start, dots, open, act, relayPressed, close, openMade) }

@Composable
private fun PageInset(
    c: Ctx, id: String, start: Boolean, dots: Pair<Int, Int>?, open: (String) -> Unit, act: (Ask?, String?) -> Unit,
    relayPressed: (Int, Press) -> Unit, close: () -> Unit, openMade: (JsonObject) -> Unit,
) {
    val g = LocalGeo.current
    val relays = homeButtons(c, ScreenItems.relays.value)
    if (id == HOME) return Box(Modifier.fillMaxSize()) { HomePage(c, relays, open, relayPressed) }
    // home's buttons on every page too (home.relays_on "all"): the page above them that much smaller (the buttons
    // drawn over the row by who shows it: PanelScreen, Preview -- PageButtons)
    val room = buttonsRoom(c, relays, g)
    // an upright screen: the pages at the US design's scale, 320 px across
    if (room <= 0f) return Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalGeo provides g.uprightScale()) { PageBody(c, id, start, dots, open, act, close, openMade) }
    }
    // at the top of the screen: the pager would centre a page shorter than itself
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(g.dpOf(g.h - room))) {
            CompositionLocalProvider(LocalGeo provides g.part(h = (g.h - room).roundToInt()).uprightScale()) {
                PageBody(c, id, start, dots, open, act, close, openMade)
            }
        }
    }
}

/** Home's buttons over the pages, where they show on every page (home.relays_on "all"): standing while they move. */
@Composable
internal fun StickyButtons(c: Ctx, relayPressed: (Int, Press) -> Unit) {
    val relays = homeButtons(c, ScreenItems.relays.value)
    if (buttonsRoom(c, relays, LocalGeo.current) > 0f) SideInset { Box(Modifier.fillMaxSize()) { PageButtons(c, relays, relayPressed) } }
}

/** A page but home, as large as [LocalGeo] says: the page, its title, its dots, the cross. */
@Composable
private fun PageBody(c: Ctx, id: String, start: Boolean, dots: Pair<Int, Int>?, open: (String) -> Unit,
                     act: (Ask?, String?) -> Unit, close: () -> Unit, openMade: (JsonObject) -> Unit) {
    val g = LocalGeo.current
    Box(Modifier.fillMaxSize()) {
        val page = c.page(id) ?: return@Box
        // a page may name itself otherwise (a feed's own title), and have sheets of its own (their dots then)
        var title by remember(id) { mutableStateOf(str(page, "title")) }
        var sheets by remember(id) { mutableStateOf<Pair<Int, Int>?>(null) }
        // what the cross closes first: a card or a list open within the page (whether there was one); no state, asked at the touch
        val inside = remember(id) { arrayOf<() -> Boolean>({ false }) }
        // its sheets' pager, told by the page (TellPager): the dots follow the finger; the row's dots find it by id
        val sheetPager = remember(id) { mutableStateOf<androidx.compose.foundation.pager.PagerState?>(null) }
        if (dots != null && LocalRowDotsOver.current && LocalRowPageCurrent.current) androidx.compose.runtime.DisposableEffect(id, sheetPager) {
            SHEET_PAGER_OF[id] = sheetPager
            onDispose { if (SHEET_PAGER_OF[id] === sheetPager) SHEET_PAGER_OF.remove(id) }
        }
        CompositionLocalProvider(LocalSheetPager provides sheetPager) {
        when (str(page, "type")) {
            "buttons" -> ButtonsPage(c, page, act) { sheets = it }
            "entities" -> EntitiesPage(c, page, { title = it }) { sheets = it }
            "cover" -> CoverPage(c, page, { title = it }, { sheets = it }, openMade)
            "light" -> LightPage(c, page)
            "system" -> SystemPage(c, page, { title = it }, open)
            "network" -> NetworkPage(c) { title = it }
            "weather" -> WeatherPage(c, page, { title = it }, { sheets = it }, open)
            "qr" -> QrPage(c, page, { title = it }, { sheets = it }, open)
            "image" -> ImagePage(c, page, { title = it }, { sheets = it }, open)
            "video" -> VideoPage(c, page, { title = it }, { sheets = it })
            "thermostat" -> ThermostatPage(c, page, { title = it }, { sheets = it }, open)
            "keypad" -> KeypadPage(c, page, { title = it }, { sheets = it }, open)
            "media" -> MediaPage(c, page, { title = it }, { sheets = it }, open)
            "media_favorites" -> FavoritesPage(c, page, { title = it }, { sheets = it }, open)
            "spotify" -> SpotifyPage(c, page, { title = it }, { sheets = it }) { inside[0] = it }
            "settings" -> SettingsPage(c, page) { title = it }
            else -> TextMid("“${str(page, "type")}” pages come later on the NSPanel Pro", g.w / 2f, g.h / 2f, Fonts.TEXT[1],
                c.theme.dim.color(), Align.CENTER, maxWidth = g.w - g.px(40f))
        }
        }
        TextAt(title, g.px(12f), g.px(24f), Fonts.TEXT[3], c.theme.text.color(), maxWidth = g.w - g.px(70f))
        Part("title", g.px(8f), g.px(4f), g.w - g.px(66f), g.px(30f))
        val s = sheets
        // in the swipe row: the row's dots, a page's sheets among them (Engine::draw_dots); opened over it: its sheets
        if (dots != null) { if (LocalRowDotsOver.current) TellSheets(id, s, LocalRowPageCurrent.current) else RowDots(id, s, dots) }
        else if (s != null) SheetDots(s.first, s.second, sheetPager.value)
        // (the Spotify page has keys right under it: they are not to close the page)
        if (!start) CloseCross(c, if (str(page, "type") == "spotify") 37f else 48f) { if (!inside[0]()) close() }
    }
}

/**
 * The swipe row's dots under a page in it, as the ESP32 draws them (Engine::draw_dots): a dot for every sheet of the
 * row's pages, as one row of screens, the one shown larger -- more than fit across: a dot a page. [sheets]: the
 * page's own (the one shown, how many), null for one.
 */
@Composable
private fun BoxScope.RowDots(id: String, sheets: Pair<Int, Int>?, dots: Pair<Int, Int>) {
    val g = LocalGeo.current
    val row = LocalSwipeRow.current
    val n = sheets?.second ?: 1
    // (only read here: the preview's counts, a draft's, an edit mode's sheet more, are not the panel's own)
    val count = { k: String -> if (k == id) n else SHEETS_OF[k] ?: 1 }
    val total = row.sumOf(count)
    val fit = ((g.w - g.px(40f)) / g.px(24f)).toInt()
    if (row.isEmpty() || total > fit || dots.first !in row.indices) return Dots(dots.first, dots.second)
    val at = row.take(dots.first).sumOf(count) + (sheets?.first ?: 0)
    Dots(at, total)
}

/** A page of the row telling its sheets (the one shown, how many; null: one) to the dots the screen draws over it. */
@Composable
private fun TellSheets(id: String, sheets: Pair<Int, Int>?, current: Boolean) {
    val n = sheets?.second ?: 1
    val at = sheets?.first ?: 0
    LaunchedEffect(id, n, at, current) {
        if (SHEETS_OF[id] != n) SHEETS_OF[id] = n
        // (the one shown only: a page composed twice in a short row would tell two places)
        if (current && SHEET_AT[id] != at) SHEET_AT[id] = at
    }
}

/**
 * The swipe row's dots drawn once over its pages, where a page draws them (above home's buttons on every page): they
 * stand while the pages move, the lit one moving with the swipe (and from sheet to sheet of a page). Faded out
 * towards home, which has none, and while a page is open over the row ([shown] false). Counted as RowDots counts.
 */
@Composable
private fun BoxScope.RowDotsOver(c: Ctx, row: List<String>, pager: androidx.compose.foundation.pager.PagerState, shown: Boolean) {
    if (row.size < 2) return
    val alphaShown by androidx.compose.animation.core.animateFloatAsState(if (shown) 1f else 0f, tween(200), label = "dots")
    // the sheet of the page settled on, gliding from one to the next
    val settled = row[Math.floorMod(pager.settledPage, row.size)]
    // (anew for each page: it starts where that page is, not where the one before was)
    val sheetTo = (SHEET_AT[settled] ?: 0).toFloat()
    val glide = remember(settled) { androidx.compose.animation.core.Animatable(sheetTo) }
    LaunchedEffect(glide, sheetTo) { glide.animateTo(sheetTo, tween(220)) }
    val sheetGlide = glide.value
    SideInset {
        val g = LocalGeo.current
        val room = buttonsRoom(c, homeButtons(c, ScreenItems.relays.value), g)
        val counts = row.map { if (it == HOME) 1 else SHEETS_OF[it] ?: 1 }
        val total = counts.sum()
        val perPage = total > ((g.w - g.px(40f)) / g.px(24f)).toInt()
        val n = if (perPage) row.size else total
        val step = g.px(24f)
        val cy = g.h - room - g.px(17f)
        val dot = Color(0xFFC8CCC8)
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            // read here, as it is drawn: the swipe redraws the dots, it composes nothing
            val cur = Math.floorMod(pager.currentPage, row.size)
            val frac = pager.currentPageOffsetFraction
            val next = Math.floorMod(pager.currentPage + if (frac >= 0f) 1 else -1, row.size)
            val f = kotlin.math.abs(frac)
            // a page's sheet: as its pager stands (the finger on it), else as told (gliding on the page settled on)
            fun sheetOf(i: Int): Float = SHEET_PAGER_OF[row[i]]?.value?.takeIf { counts[i] > 1 }?.let { sheetPosition(it) }
                ?: if (row[i] == settled) sheetGlide else (SHEET_AT[row[i]] ?: 0).toFloat()
            fun at(i: Int): Float = if (perPage) i.toFloat() else counts.take(i).sum() + sheetOf(i).coerceIn(0f, counts[i] - 1f)
            val home = { i: Int -> row[i] == HOME }
            val towardsHome = when {
                home(cur) && home(next) -> 0f
                // gone by the half way to home (from either side: no jump as the page closest changes)
                home(cur) -> 0f
                home(next) -> 1f - (f * 2f).coerceAtMost(1f)
                else -> 1f
            }
            val alpha = towardsHome * alphaShown
            if (alpha <= 0f) return@Canvas
            val pos = when {
                home(cur) -> at(next)
                home(next) -> at(cur)
                else -> at(cur) + (at(next) - at(cur)) * f
            }
            val x0 = size.width / 2f - step * (n - 1) / 2
            for (k in 0 until n) drawCircle(dot.copy(alpha = alpha), g.px(3f), androidx.compose.ui.geometry.Offset(x0 + k * step, cy))
            drawCircle(dot.copy(alpha = alpha), g.px(5f), androidx.compose.ui.geometry.Offset(x0 + pos * step, cy))
        }
    }
}

/** The page dots under the grid: where the page sits in the swipe row, the one shown larger. */
@Composable
private fun BoxScope.Dots(at: Int, n: Int) {
    val g = LocalGeo.current
    val step = g.px(24f)
    val x0 = g.w / 2f - step * (n - 1) / 2
    val cy = g.h - g.px(17f)
    for (k in 0 until n) {
        val r = g.px(if (k == at) 5f else 3f)
        Box(Modifier.offset { IntOffset((x0 + k * step - r).roundToInt(), (cy - r).roundToInt()) }.size(g.dpOf(2 * r), g.dpOf(2 * r))
            .background(Color(0xFFC8CCC8), CircleShape))
    }
}

/** The close cross at the top right: a dark disc with a light cross (layout CLOSE_ICON), to the start page; [reach]: how far down a touch counts. */
@Composable
private fun BoxScope.CloseCross(c: Ctx, reach: Float, close: () -> Unit) {
    val g = LocalGeo.current
    val d = g.px(30f)
    val x = g.w - g.px(12f) - d
    val y = g.px(6f)
    Part("close", x - g.px(6f), 0f, d + g.px(12f), d + g.px(12f))
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
        .background(Color(0x99303030), CircleShape)) {
        IconAt(c.design.glyph("close"), d / 2, d / 2, Fonts.ICON24, Color(0xFFE0E0E0))
    }
    Hotspot(g.w - g.px(110f), 0f, g.px(110f), g.px(reach)) { ScreenItems.touched(); close() }
}



/** A notification as display.notifications' item has it (Format.cpp parse_notification): "level|title|text",
 *  "level|text", "title|text" or "text". */
data class Note(val level: String, val title: String, val text: String)

fun parseNote(value: String): Note {
    val parts = mutableListOf<String>()
    var from = 0
    while (parts.size < 2) { val bar = value.indexOf('|', from); if (bar < 0) break; parts += value.substring(from, bar); from = bar + 1 }
    parts += value.substring(from)
    fun level(s: String) = when (s.lowercase()) { "info", "warning", "alert" -> s.lowercase(); "warn" -> "warning"; "error", "critical" -> "alert"; else -> "" }
    if (parts.size == 3 && level(parts[0]).isEmpty()) { parts[1] = parts[1] + "|" + parts[2]; parts.removeAt(2) }
    val n = when (parts.size) {
        3 -> Note(level(parts[0]), parts[1], parts[2])
        2 -> level(parts[0]).let { l -> if (l.isNotEmpty()) Note(l, "", parts[1]) else Note("", parts[0], parts[1]) }
        else -> Note("", "", parts[0])
    }
    return n.copy(level = n.level.ifEmpty { "info" }, text = n.text.replace("\\n", "\n"))
}

/**
 * display.notifications (Engine::notify_state, draw_note): each new state of its item a card over the page until a
 * touch anywhere closes it -- the touch does nothing else, the item is set to NULL (read: a rule may send the next).
 * Its level colours the card's bar and title and picks its tone; wake_and_keep_on: from which level it wakes the
 * screen and keeps it on until closed. The state the item has as the panel starts shows nothing.
 */
@Composable
private fun BoxScope.Notification(c: Ctx, display: JsonObject?) {
    val g = LocalGeo.current
    val cfg = obj(display, "notifications")
    val item = str(cfg, "item")
    if (item.isEmpty()) return
    val value = c.stateOf(item)?.let { if (it.undefined) "" else it.state }
    var note by remember { mutableStateOf<Note?>(null) }
    LaunchedEffect(value) {
        if (value == null) return@LaunchedEffect
        if (ScreenItems.fromBefore(item)) return@LaunchedEffect   // from before the panel started
        if (value.isEmpty()) { note = null; return@LaunchedEffect }
        val n = parseNote(value)
        note = n
        ScreenItems.panel?.notifyTone(n.level)
        // woken and kept on while it shows, from its level on
        if (noteWakes(n.level, cfg)) while (note == n) { ScreenItems.panel?.wake(); delay(3_000) }
    }
    AnimatedVisibility(note != null, enter = fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.96f), exit = fadeOut(tween(160))) {
        val shown = remember { mutableStateOf(Note("info", "", "")) }
        note?.let { shown.value = it }
        val n = shown.value
        val colour = Color(c.theme.color(when (n.level) { "alert" -> "red"; "warning" -> "yellow"; else -> "blue" }) ?: 0xFF0082FF.toInt())
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) {
            detectTapGestures { note = null; ScreenItems.touched(); ScreenItems.update(item, "NULL") }
        }) {
            val x = g.px(24f); val w = g.w - 2 * x
            // as high as its text (the screen's height at most), its bar in the level's colour on the left
            Box(Modifier.offset { IntOffset(x.roundToInt(), g.px(26f).roundToInt()) }.width(g.dpOf(w))
                .heightIn(max = g.dpOf(g.h - g.px(52f))).background(colour, RoundedCornerShape(g.dp(12f)))) {
                Box(Modifier.padding(start = g.dp(14f)).background(Color(0xFF202020), RoundedCornerShape(g.dp(12f)))
                    .border(g.dp(2f), colour, RoundedCornerShape(g.dp(12f)))) {
                    val d = LocalDesign.current
                    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(horizontal = g.dp(14f), vertical = g.dp(12f))) {
                        if (n.title.isNotEmpty()) androidx.compose.foundation.text.BasicText(n.title, maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = androidx.compose.ui.text.TextStyle(color = colour, fontSize = g.sp(Fonts.TEXT[4]), fontFamily = d?.ubuntu))
                        androidx.compose.foundation.text.BasicText(n.text, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = g.sp(Fonts.TEXT[3]), fontFamily = d?.ubuntu,
                                lineHeight = g.sp(Fonts.TEXT[3] * 1.25f)))
                    }
                }
            }
        }
    }
}

/** Whether a notification of [level] wakes the screen and keeps it on (display.notifications.wake_and_keep_on: from which level). */
internal fun noteWakes(level: String, notifications: JsonObject?): Boolean {
    val rank = listOf("info", "warning", "alert")
    val from = rank.indexOf(str(notifications, "wake_and_keep_on", "never"))
    return from >= 0 && rank.indexOf(level) >= from
}

/** A keypad with "stay" stays (the alarm waiting for its code). */
private fun stays(page: JsonObject?): Boolean = page != null && str(page, "type") == "keypad" && Format.flag(page, "stay")

/** A slow swipe's way to the next page, in dp (Pages): about 1", 2.5 cm. */
private const val SWIPE_DP = 170f

/** How quickly a page let go settles (Pages): a spring's stiffness, between Compose's 400 and 1500. */
private const val SNAP_STIFFNESS = 700f

/** What showed before a page was opened (Pages' history): the row's page (the pager's) and the pages over it. */
private data class Back(val page: Int, val over: List<String>)
