package net.bruestel.ohpanel.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.slot
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

/**
 * The button page's grid of [rows] x [cols]: its left margin, the gap across, a tile's size, the gap down, the first
 * row's top, how many rows and how many across; [per] tiles to a sheet.
 */
data class TileGrid(val margin: Float, val gap: Float, val tw: Float, val th: Float, val rowGap: Float, val top: Float, val rows: Int, val cols: Int = 4) {
    val per get() = cols * rows
}

/**
 * The grid between the title and the dots, its rows a gap apart, the tiles square (the ESP32's are 1.2 times as tall
 * as wide): three rows where they fit as wide as four across allow (the Gen2's square screen without home's buttons
 * on every page), else two. On a screen wider than the design (the first generation's 16:9) the height decides: the
 * tiles keep their shape -- five or six across where they fit with the gap down between them (its tiles small under
 * home's buttons on every page), the grid in the middle. The grid a little nearer the title than the dots, where
 * there is room to spare.
 */
fun tileGrid(g: Geo): TileGrid = grid(g, 3)

/**
 * The scale inside a tile: the design's tile is 96 px; one larger (a wide screen's, few stations on a square one) has
 * its icon, its texts and their margins grow with it, as on the ESP32. A smaller one keeps the screen's scale.
 */
fun Geo.inTile(tw: Float, th: Float): Geo = part(scale = maxOf(s, minOf(tw, th) / 96f))

private fun grid(g: Geo, uprightCols: Int): TileGrid {
    val margin = g.px(12f)
    val gap = g.px(14f)
    // below the close cross (to 36) with a gap: on the first generation's 16:9 the height decides the tiles' size
    val top0 = g.px(46f)
    val bottom0 = g.h - g.px(34f)
    // upright: [uprightCols] across (the buttons three, the stations two), as wide as the screen allows; as many
    // rows as fit with the tiles at least 0.85 as tall as wide (square where there is room), the grid in the middle
    // of the height
    if (g.upright) {
        val tw = (g.w - 2 * margin - (uprightCols - 1) * gap) / uprightCols
        val room = bottom0 - top0
        val rows = ((room + gap) / (tw * 0.85f + gap)).toInt().coerceIn(1, 6)
        val th = minOf(tw, (room - (rows - 1) * gap) / rows)
        val spare = room - (rows * th + (rows - 1) * gap)
        return TileGrid(margin, gap, tw, th, gap, top0 + spare / 2, rows, uprightCols)
    }
    val wide = (g.w - 2 * margin - 3 * gap) / 4
    val rows = if (3 * wide + 2 * gap <= bottom0 - top0) 3 else 2
    val th = minOf(wide, (bottom0 - top0 - (rows - 1) * gap) / rows)
    val tw = th
    // as many across as fit with the gap down between them (up to six: the first generation under home's buttons),
    // the gap across then no more than twice that, the grid in the middle
    val cols = (6 downTo 4).first { it == 4 || it * tw + (it - 1) * gap <= g.w - 2 * margin }
    val across = minOf((g.w - 2 * margin - cols * tw) / (cols - 1), 2 * gap)
    val left = (g.w - cols * tw - (cols - 1) * across) / 2
    val spare = (bottom0 - top0) - (rows * th + (rows - 1) * gap)
    return TileGrid(left, across, tw, th, gap, top0 + maxOf(0f, spare / 2 - g.px(8f)), rows, cols)
}

/**
 * The grid for [count] tiles that fit on one sheet (a short list of stations): the rows and columns (three to five
 * across) that give the largest tiles, the fewest places left empty where they are as large; the grid as for the
 * button page else. On a wide screen four across, however many.
 */
fun tileGrid(g: Geo, count: Int): TileGrid {
    val base = grid(g, 2)
    // a wide screen (the first generation across, with home's buttons or without): always four across, as on its
    // button page -- the height decides the tiles' size, as large with three; a station more moves none of the others
    if (g.wide) {
        val across = minOf((g.w - 2 * g.px(12f) - 4 * base.tw) / 3, 2 * base.rowGap)
        val left = (g.w - 4 * base.tw - 3 * across) / 2
        // up to four: their one row in the middle of the two rows' height
        val one = count in 1..4
        val top = if (one) base.top + (base.rows - 1) * (base.th + base.rowGap) / 2 else base.top
        return base.copy(margin = left, gap = across, top = top, rows = if (one) 1 else base.rows, cols = 4)
    }
    if (count <= 0 || count > base.per || g.upright) return base
    val margin = g.px(12f)
    val gap = g.px(14f)
    val top0 = g.px(46f)
    val room = g.h - g.px(34f) - top0
    var best = base
    for (cols in 3..5) {
        val rows = (count + cols - 1) / cols
        if (rows > 3) continue
        val t = minOf((g.w - 2 * margin - (cols - 1) * gap) / cols, (room - (rows - 1) * gap) / rows)
        val empty = rows * cols - count
        val bestEmpty = best.rows * best.cols - count
        if (t < best.tw - 0.5f || (t < best.tw + 0.5f && empty >= bestEmpty)) continue
        val spare = room - (rows * t + (rows - 1) * gap)
        // across no more than twice the gap down, the grid in the middle
        val across = minOf((g.w - 2 * margin - cols * t) / (cols - 1), 2 * gap)
        val left = (g.w - cols * t - (cols - 1) * across) / 2
        best = TileGrid(left, across, t, t, gap, top0 + maxOf(0f, spare / 2 - g.px(8f)), rows, cols)
    }
    return best
}

/** Whether a tile or a shortcut may switch relay [i]: the panel has it, and its home button does not leave it alone. */
fun relaySwitchable(c: Ctx, i: Int): Boolean = ScreenItems.hasRelays && i in 0 until ScreenItems.relayCount &&
    (slot(obj(c.config, "home"), "relays", i)?.get("relay") as? JsonPrimitive)?.content != "false"

/** A button page's own buttons at most (docs/panel-config.schema.json; the ESP32 shows the first 8). */
const val MAX_BUTTONS = 12

/** What a tile wants done, asked first where it has "confirm": a command to its item, or ([relay] 1 or 2) the relay switched. */
data class Ask(val page: JsonObject, val button: JsonObject, val item: String, val command: String, val relay: Int = 0)

/**
 * A button page (Engine::draw_buttons, EngineLists.cpp): its title, up to 12 tiles in rows of four (three where they
 * fit, else two to a sheet, the rest on the next; the ESP32 shows the first 8) -- each an icon,
 * its state and its name, a bar for a value in % (layout "corner"), or its icon large in the middle (layout
 * "center") -- the page dots under them. A tile's colours follow its state, softly; a touch presses it in.
 */
@Composable
fun ButtonsPage(c: Ctx, page: JsonObject, act: (Ask?, String?) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit) {
    val g = LocalGeo.current
    val grid = tileGrid(g)
    val (margin, gap, tw, th, rowGap, top) = grid
    val per = grid.per
    // its own buttons, or a group's members a sheet's worth to a sheet (EngineLists.cpp button_raw)
    val group = str(page, "group")
    androidx.compose.runtime.LaunchedEffect(str(page, "id")) {
        ScreenItems.askInfo(60)
        if (group.isNotEmpty()) ScreenItems.askGroup(group, str(page, "metadata"))
    }
    val seenOn = remember(group, inView()) { mutableSetOf<String>() }
    val tiles: List<JsonObject?> = if (group.isEmpty()) (0 until MAX_BUTTONS).map { slot(page, "buttons", it) }
        else groupRows(c, page, ScreenItems.groups["$group|${str(page, "metadata")}"], seenOn)
    // its own: as many sheets as its last button needs (two rows: the ninth on to a second)
    val count = if (group.isEmpty()) tiles.indexOfLast { it != null } + 1 else tiles.size
    // the preview's edit mode: a sheet more where the last is full and there is room for more (the ninth added there)
    val more = LocalPreviewEdit.current && group.isEmpty() && count > 0 && count % per == 0 && count < MAX_BUTTONS
    val sheets = ((count + per - 1) / per + if (more) 1 else 0).coerceAtLeast(1)
    val pager = androidx.compose.foundation.pager.rememberPagerState(LocalPreviewSheet.current.coerceIn(0, sheets - 1)) { sheets }
    sheetDots(if (sheets > 1) pager.currentPage to sheets else null)
    TellPager(pager)
    // the preview's places: every tile of the sheet shown (an empty one adds), its own buttons only (a group's are its
    // members)
    val shownSheet = LocalPreviewSheet.current.coerceIn(0, sheets - 1)
    if (group.isEmpty()) for (k in 0 until per) {
        val i = shownSheet * per + k
        if (i < MAX_BUTTONS) Part("tile:$i", margin + (k % grid.cols) * (tw + gap), top + (k / grid.cols) * (th + rowGap), tw, th)
    }
    LocalParts.current?.put("sheets", floatArrayOf(sheets.toFloat()))
    androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.fillMaxSize()) { sheet ->
        Box(Modifier.fillMaxSize()) {
            for (i in 0 until per) {
                val b = tiles.getOrNull(sheet * per + i) ?: continue
                if (!c.visible(b)) continue
                val x = margin + (i % grid.cols) * (tw + gap)
                val y = top + (i / grid.cols) * (th + rowGap)
                CompositionLocalProvider(LocalGeo provides g.inTile(tw, th)) { Tile(c, page, b, x, y, tw, th, act) }
            }
        }
    }
}

@Composable
private fun BoxScope.Tile(c: Ctx, page: JsonObject, b: JsonObject, x: Float, y: Float, w: Float, h: Float, act: (Ask?, String?) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val style = c.styleOf(b)
    val center = if (style.layout.isNotEmpty()) style.layout == "center" else str(b, "layout") == "center"
    val action = str(b, "action", if (has(b, "open")) "open" else if (has(b, "item")) "toggle" else "none")
    // a relay's tile (the Gen2's): lit while the relay is on, its state line on / off; without the relay: off
    val relay = if (action == "relay") (int(b, "relay") ?: 0) else 0
    // (the preview's: as its home buttons show them, one on, one off)
    val relayOn = relay > 0 && (LocalPreviewRelays.current ?: ScreenItems.relays.value).getOrElse(relay - 1) { false }
    val st = c.stateOf(b)
    val type = st?.type.orEmpty()
    val value = str(b, "value", when {
        relay > 0 && !has(b, "item") -> "on_off"
        type == "Percent" -> "percent"
        type == "OnOff" || type == "OpenClosed" -> "on_off"
        type.isEmpty() && action == "toggle" -> "on_off"
        else -> "none"
    })
    val active = flag(b, "always_active") ||
        (if (style.active >= 0) style.active == 1 else if (relay > 0 && !has(b, "item")) relayOn else c.on(b))
    val ring = t.ring && active && (has(b, "item") || relay > 0 || flag(b, "always_active") || style.active == 1)
    val anim = tween<Color>(220)
    val bg by animateColorAsState((if (active) t.tileOn else t.tile).color(), anim, label = "tile")
    val fg by animateColorAsState((if (active) t.tileOnText else t.tileDim).color(), anim, label = "name")
    val iconColour by animateColorAsState((style.color ?: if (active) c.color(b, "color", t.litIcon(t.accent)) else t.dim).color(), anim, label = "icon")
    val stateColour by animateColorAsState((style.color ?: if (active) t.stateOn else t.state).color(), anim, label = "state")
    var text = ""
    var percent = -1
    if (value == "on_off") text = if (active) c.lang.on else c.lang.off
    else if (value == "percent") {
        val n = st?.numeric?.takeIf { !st.undefined }
        if (n != null) percent = Math.round(n).toInt().coerceIn(0, 100)
        text = if (n != null) "$percent %" else c.lang.undefined
    }
    val blinkOff = style.blink > 0 && frameNow(2, style.blink.coerceIn(200, 2000)) == 1
    val icon = if (style.icon.isNotEmpty()) c.design.glyph(style.icon) else c.glyph(b)
    // an app's tile without an icon of its own: the app's (not tinted by the state; muted while the tile is not on)
    val appIcon = if (action == "app" && style.icon.isEmpty() && !has(b, "icon")) str(b, "app") else ""
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "press")
    val radius = g.dp(20f * 96f / 100f)
    Box(
        Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
            .clip(RoundedCornerShape(radius)).background(bg)
            .then(if (ring) Modifier.border(g.dp(3f), t.accent.color(), RoundedCornerShape(radius)) else Modifier)
            .clickable(press, indication = null) {
                when (action) {
                    "open" -> act(null, str(b, "open"))
                    "app" -> str(b, "app").takeIf { it.isNotEmpty() }?.let { act(null, APP + it) }
                    // asked first where it says so, as a toggle: "Switch on?" while off
                    // not one this panel cannot switch (none on the first generation; its button leaves it alone:
                    // "relay": false) -- as the ESP32's relay_to_switch: nothing asked then either
                    "relay" -> if (relay > 0 && relaySwitchable(c, relay - 1)) act(Ask(page, b, "", if (relayOn) "OFF" else "ON", relay), null)
                    "toggle", "command" -> {
                        val item = str(b, "item")
                        if (item.isEmpty()) return@clickable
                        val command = if (action == "toggle") c.toggleCommand(b) else str(b, "command")
                        if (command.isNotEmpty()) act(Ask(page, b, item, command), null)
                    }
                }
            },
    ) {
        if (center) {
            if (appIcon.isNotEmpty()) AppIconAt(appIcon, w / 2, h * 0.40f, Fonts.ICON48, muted = !active)
            else if (!blinkOff) IconAt(icon, w / 2, h * 0.40f, Fonts.ICON48, iconColour)
            val label = str(b, "label")
            TextMid(label, w / 2, h - g.px(17f), fitEm(label, Fonts.TEXT[0], w - g.px(12f)), fg, Align.CENTER, maxWidth = w - g.px(12f))
        } else {
            if (appIcon.isNotEmpty()) AppIconAt(appIcon, g.px(21.5f), g.px(23.5f), Fonts.ICON32, muted = !active)
            else if (!blinkOff) IconAt(icon, g.px(21.5f), g.px(23.5f), Fonts.ICON32, iconColour)
            val pad = g.px(8f)
            if (text.isNotEmpty()) TextMid(text, pad, h - g.px(44f), Fonts.TEXT[0], stateColour, maxWidth = w - 2 * pad)
            val label = str(b, "label")
            TextMid(label, pad, h - g.px(26f), fitEm(label, Fonts.TEXT[1], w - 2 * pad), fg, maxWidth = w - 2 * pad)
            if (percent >= 0) {
                val track by animateColorAsState((if (active) t.trackOn else t.track).color(), anim, label = "track")
                val fill = (style.color ?: t.accent).color()
                val bw = w - 2 * pad
                val p by animateFloatAsState(percent / 100f, tween(300), label = "bar")
                Box(Modifier.offset { IntOffset(pad.roundToInt(), (h - g.px(14f)).roundToInt()) }.size(g.dpOf(bw), g.dp(4f)).background(track))
                Box(Modifier.offset { IntOffset(pad.roundToInt(), (h - g.px(14f)).roundToInt()) }.size(g.dpOf(bw * p), g.dp(4f)).background(fill))
            }
        }
    }
}

/**
 * The question before a tile switches (EngineConfirm.cpp): the title, an icon, the question, Cancel and Yes; no answer
 * within its timeout (default 30 s) goes back without switching. "{label}" and "{to}" in its texts filled in.
 */
@Composable
fun ConfirmCard(c: Ctx, ask: Ask, done: (Boolean) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val own = (ask.button["confirm"] ?: ask.page["confirm"]) as? JsonObject
    val on = ask.command == "ON"; val off = ask.command == "OFF"
    val to = if (on) c.lang.on else if (off) c.lang.off else ask.command
    val label = str(ask.button, "label", str(ask.page, "title"))
    fun fill(s: String) = s.replace("{label}", label).replace("{to}", to)
    val title = fill(str(own, "title", label))
    val text = if (has(own, "text")) fill(str(own, "text")) else if (on) c.lang.confirmOn else if (off) c.lang.confirmOff else c.lang.confirmDo
    val yes = obj(own, "yes"); val no = obj(own, "no")
    val timeout = (int(own, "timeout") ?: 30).coerceIn(5, 120)
    LaunchedEffect(ask) { delay(timeout * 1000L); done(false) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)).pointerInput(Unit) { detectTapGestures { } }) {
        val cw = g.w - 2 * g.px(20f)
        val ch = g.px(230f)
        val cx = (g.w - cw) / 2; val cy = (g.h - ch) / 2
        Box(Modifier.offset { IntOffset(cx.roundToInt(), cy.roundToInt()) }.size(g.dpOf(cw), g.dpOf(ch))
            .background(t.tile.color(), RoundedCornerShape(g.dp(18f)))) {
            TextMid(title, g.px(18f), g.px(28f), Fonts.TEXT[3], t.tileText.color(), maxWidth = cw - g.px(36f))
            val icon = str(own, "icon")
            var y = g.px(if (icon.isEmpty()) 90f else 82f)
            if (icon.isNotEmpty()) { IconAt(c.design.glyph(icon), cw / 2, y, Fonts.ICON48, c.color(own, "icon_color", t.text).color()); y += g.px(48f) }
            TextMid(text, cw / 2, y, Fonts.TEXT[2], t.tileText.color(), Align.CENTER, maxWidth = cw - g.px(36f))
            val bw = (cw - g.px(18f) * 3) / 2
            val by = ch - g.px(18f) - g.px(44f)
            Pill(g.px(18f), by, bw, g.px(44f), t.pill, t.tileText, str(no, "label", c.lang.confirmNo)) { done(false) }
            Pill(g.px(18f) * 2 + bw, by, bw, g.px(44f), c.color(yes, "color", t.accent), 0xFFFFFFFF.toInt(), str(yes, "label", c.lang.confirmYes)) { done(true) }
        }
    }
}

@Composable
internal fun BoxScope.Pill(x: Float, y: Float, w: Float, h: Float, fill: Int, ink: Int, label: String, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, spring(dampingRatio = 0.6f), label = "pill")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .background(fill.color(), RoundedCornerShape(50)).clickable(press, indication = null, onClick = onClick)) {
        TextMid(label, w / 2, h / 2, fitEm(label, Fonts.TEXT[2], w - h), ink.color(), Align.CENTER, maxWidth = w - h)
    }
}

/** Whether it asks before switching: its own "confirm", else its page's; false or none: no. */
fun asks(ask: Ask): Boolean {
    val v = ask.button["confirm"] ?: ask.page["confirm"] ?: return false
    return v is JsonObject || (v as? JsonPrimitive)?.content == "true"
}
