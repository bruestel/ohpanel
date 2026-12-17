package net.bruestel.ohpanel.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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

/** A frame of an animation of [n] frames, each [interval] ms: the composable asking is drawn again as it turns. */
@Composable
fun frameNow(n: Int, interval: Int): Int {
    val v by produceState(0, n, interval) {
        while (true) { delay(interval.toLong()); value = (value + 1) % n }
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
 * dots), a page opened from a tile or a shortcut over it (the close cross back to the start page), home_after.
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
    // the time as a state of its own, handed on (Ctx.now): read only where it is shown
    val now = produceState(ZonedDateTime.now()) {
        while (true) { value = ZonedDateTime.now(); delay(1000L - System.currentTimeMillis() % 1000) }
    }
    val display = obj(config, "display")
    val background = str(display, "background", d.defaultBackground).let { if (it in d.themes) it else d.defaultBackground }
    val theme = remember(background, display) { d.theme(background).with(display) }
    val lang = d.lang(str(display, "language", "en"))
    val formats = remember(lang, display) {
        Formats(lang, str(display, "date_format", lang.date), str(display, "time_format", "%H:%M"))
    }
    val (density, fontScale) = LocalDensity.current.let { it.density to it.fontScale }
    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        val w = constraints.maxWidth; val h = constraints.maxHeight
        val geo = remember(w, h, density, fontScale) { Geo(w, h, density, fontScale) }
        val bg = remember(background, w, h) { d.background(background, w, h) }
        WithGeo(geo, d) {
            if (bg != null) Image(bg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            // the same as long as the configuration and the look stay: a page is drawn anew only for what it reads
            val c = remember(config, d, theme, formats) { Ctx(config, d, theme, formats, now, ScreenItems.states, ScreenItems.info) }
            Pages(c, config, display)
        }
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
    val pager = rememberPagerState(initialPage = ROUND / 2 * row.size + startAt) { if (row.size > 1) ROUND * row.size else 1 }
    // the pages opened over the row, the last on top: the close cross goes back one (to the start page from the first)
    var stack by remember { mutableStateOf(listOf<String>()) }
    val opened = stack.lastOrNull()
    var ask by remember { mutableStateOf<Ask?>(null) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val homeAfter = (int(display, "home_after") ?: 60).coerceIn(0, 3600)
    fun toStart() {
        stack = emptyList()
        scope.launch { pager.scrollToPage(pager.currentPage - Math.floorMod(pager.currentPage, row.size) + startAt) }
    }
    // the start page changed while the panel shows the one before: the new one at once
    var startBefore by remember { mutableStateOf(startAt) }
    LaunchedEffect(startAt) {
        if (startAt != startBefore && stack.isEmpty() && Math.floorMod(pager.currentPage, row.size) == startBefore) toStart()
        startBefore = startAt
    }
    // back to the start page after home_after without a touch
    LaunchedEffect(lastTouch, homeAfter, row, startAt) {
        if (homeAfter == 0) return@LaunchedEffect
        delay(homeAfter * 1000L)
        // a keypad with "stay" stays (the alarm waiting for its code)
        val shownId = stack.lastOrNull() ?: row[Math.floorMod(pager.currentPage, row.size)]
        c.page(shownId)?.let { p -> if (str(p, "type") == "keypad" && Format.flag(p, "stay")) return@LaunchedEffect }
        if (stack.isNotEmpty() || Math.floorMod(pager.currentPage, row.size) != startAt) toStart()
    }
    val open: (String) -> Unit = { id ->
        ScreenItems.touched()
        val inRow = row.indexOf(id)
        if (inRow >= 0) { stack = emptyList(); scope.launch { pager.animateScrollToPage(pager.currentPage - Math.floorMod(pager.currentPage, row.size) + inRow) } }
        // a page opened already: back to it (the player a favourite was chosen for), else on top
        else if (id in stack) stack = stack.subList(0, stack.indexOf(id) + 1)
        else if (id == HOME || c.page(id) != null) stack = stack + id
    }
    val act: (Ask?, String?) -> Unit = { a, page ->
        if (page != null) open(page)
        else if (a != null) {
            ScreenItems.touched()
            if (asks(a)) ask = a else ScreenItems.command(a.item, a.command)
        }
    }
    // display.open_page: a page id set on the item opens it, then the item is NULL again (a state from before the
    // panel started opens nothing); display.current_page: each page that opens sent to its item
    val openItem = str(obj(display, "open_page"), "item")
    val asked = c.stateOf(openItem)?.takeIf { !it.undefined }?.state
    val since = remember { System.currentTimeMillis() }
    LaunchedEffect(asked) {
        if (asked == null || openItem.isEmpty()) return@LaunchedEffect
        // what the item held as the panel started (its first state, coming with the subscription): set while the panel
        // was away, opens nothing
        if (System.currentTimeMillis() - since < 5000) { ScreenItems.update(openItem, "NULL"); return@LaunchedEffect }
        if (asked == HOME || c.page(asked) != null || row.contains(asked)) {
            if (asked == HOME) toStart() else open(asked)
            ScreenItems.update(openItem, "NULL")
        }
    }
    val currentItem = str(obj(display, "current_page"), "item")
    val shownNow = stack.lastOrNull() ?: row[Math.floorMod(pager.settledPage, row.size)]
    LaunchedEffect(shownNow, currentItem) { if (currentItem.isNotEmpty()) ScreenItems.command(currentItem, shownNow) }
    // the swipe row's next page or the one before (a relay button's "open": "next" / "previous")
    val step: (Int) -> Unit = { d -> stack = emptyList(); scope.launch { pager.animateScrollToPage(pager.currentPage + d) } }
    val relayPressed: (Int, Press) -> Unit = { i, p -> relayPress(c, i, p, open, step) }
    val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) else toStart() }
    val openMade: (JsonObject) -> Unit = { p -> val id = str(p, "id"); madePages[id] = p; stack = stack + id }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); lastTouch = System.currentTimeMillis() } }
    }) {
        // the neighbours kept composed: without them (composed ahead in idle time instead) a swipe's frames took
        // twice as long to compose, on both generations
        HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { p ->
            val id = row[Math.floorMod(p, row.size)]
            Page(c, id, start = Math.floorMod(p, row.size) == startAt, dots = if (row.size > 1) Math.floorMod(p, row.size) to row.size else null,
                open = open, act = act, relayPressed = relayPressed, close = ::toStart, openMade = openMade)
        }
        // a page opened over the row
        AnimatedVisibility(opened != null, enter = fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.97f),
            exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.97f)) {
            val id = remember { mutableStateOf("") }
            opened?.let { id.value = it }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                LocalDesign.current?.background(c.theme.id, g.w, g.h)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Page(c, id.value, start = false, dots = null, open = open, act = act, relayPressed = relayPressed, close = back, openMade = openMade)
            }
        }
        ask?.let { a -> ConfirmCard(c, a) { yes -> ask = null; ScreenItems.touched(); if (yes) ScreenItems.command(a.item, a.command) } }
        Notification(c, display)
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
    if (p == Press.CLEAR) return
    ScreenItems.touched()
    val gesture = when (p) { Press.DOUBLE -> "double"; Press.TRIPLE -> "triple"; Press.HOLD -> "hold"; else -> "" }
    val act = if (gesture.isEmpty()) null else obj(r, gesture)
    if (act == null) return press(c, i, r, open, step, when (p) { Press.DOUBLE -> 2; Press.TRIPLE -> 3; else -> 1 })
    when {
        act.containsKey("relay") -> {
            // the button's relay: an item of its own switches it (only that item does), else it is switched here
            val own = r["relay"] as? JsonObject
            if (own != null) str(own, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, c.toggleCommand(own)) }
            else switchRelay(c, i, r, tellItem = (r["relay"] as? JsonPrimitive)?.content != "false")
        }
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
    val own = relay is JsonObject || (relay as? JsonPrimitive)?.content == "false"
    if (own) {   // the relay alone (an item of its own, or left alone): the button acts on its item only
        if (item.isNotEmpty()) ScreenItems.command(item, c.toggleCommand(r))
        return
    }
    switchRelay(c, i, r)
}

/** The relay switched at once; its item told where it is the relay's ([tellItem]). */
private fun switchRelay(c: Ctx, i: Int, r: JsonObject, tellItem: Boolean = true) {
    val to = !(ScreenItems.relays.value.getOrElse(i) { false })
    Thread { ScreenItems.relay(i + 1, to) }.start()
    if (tellItem) str(r, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, if (to) "ON" else "OFF") }
}

@Composable
private fun Page(
    c: Ctx, id: String, start: Boolean, dots: Pair<Int, Int>?, open: (String) -> Unit, act: (Ask?, String?) -> Unit,
    relayPressed: (Int, Press) -> Unit, close: () -> Unit, openMade: (JsonObject) -> Unit,
) {
    val g = LocalGeo.current
    Box(Modifier.fillMaxSize()) {
        if (id == HOME) {
            HomePage(c, ScreenItems.relays.value, open, relayPressed)
            return@Box
        }
        val page = c.page(id) ?: return@Box
        // a page may name itself otherwise (a feed's own title), and have sheets of its own (their dots then)
        var title by remember(id) { mutableStateOf(str(page, "title")) }
        var sheets by remember(id) { mutableStateOf<Pair<Int, Int>?>(null) }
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
            "thermostat" -> ThermostatPage(c, page, { title = it }, { sheets = it }, open)
            "keypad" -> KeypadPage(c, page, { title = it }, { sheets = it }, open)
            "media" -> MediaPage(c, page, { title = it }, { sheets = it }, open)
            "media_favorites" -> FavoritesPage(c, page, { title = it }, { sheets = it }, open)
            "settings" -> SettingsPage(c, page) { title = it }
            else -> TextMid("“${str(page, "type")}” pages come later on the NSPanel Pro", g.w / 2f, g.h / 2f, Fonts.TEXT[1],
                c.theme.dim.color(), Align.CENTER, maxWidth = g.w - g.px(40f))
        }
        TextAt(title, g.px(12f), g.px(24f), Fonts.TEXT[3], c.theme.text.color(), maxWidth = g.w - g.px(70f))
        val s = sheets
        if (s != null) SheetDots(s.first, s.second) else if (dots != null) Dots(c, dots.first, dots.second)
        if (!start) CloseCross(c, close)
    }
}

/** The page dots under the grid: where the page sits in the swipe row, the one shown larger. */
@Composable
private fun BoxScope.Dots(c: Ctx, at: Int, n: Int) {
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

/** The close cross at the top right: a dark disc with a light cross (layout CLOSE_ICON), to the start page. */
@Composable
private fun BoxScope.CloseCross(c: Ctx, close: () -> Unit) {
    val g = LocalGeo.current
    val d = g.px(30f)
    val x = g.w - g.px(12f) - d
    val y = g.px(6f)
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
        .background(Color(0x99303030), CircleShape)) {
        IconAt(c.design.glyph("close"), d / 2, d / 2, Fonts.ICON24, Color(0xFFE0E0E0))
    }
    Hotspot(g.w - g.px(110f), 0f, g.px(110f), g.px(48f)) { ScreenItems.touched(); close() }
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
    val since = remember { System.currentTimeMillis() }
    val value = c.stateOf(item)?.let { if (it.undefined) "" else it.state }
    var note by remember { mutableStateOf<Note?>(null) }
    LaunchedEffect(value) {
        if (value == null) return@LaunchedEffect
        if (System.currentTimeMillis() - since < 5000) return@LaunchedEffect   // from before the panel started
        if (value.isEmpty()) { note = null; return@LaunchedEffect }
        val n = parseNote(value)
        note = n
        val rank = listOf("info", "warning", "alert")
        val wakeFrom = rank.indexOf(str(cfg, "wake_and_keep_on", "never"))
        ScreenItems.panel?.notifyTone(n.level)
        // woken and kept on while it shows, from its level on
        if (wakeFrom >= 0 && rank.indexOf(n.level) >= wakeFrom) while (note == n) { ScreenItems.panel?.wake(); delay(15_000) }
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
