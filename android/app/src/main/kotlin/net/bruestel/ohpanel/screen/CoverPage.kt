package net.bruestel.ohpanel.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.num
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.abs
import kotlin.math.roundToInt

private val STYLES = listOf("shutter", "screen", "awning", "curtain", "garage", "gate")
private val ICONS = listOf(
    listOf("arrow-up", "stop", "arrow-down"), listOf("arrow-up", "stop", "arrow-down"), listOf("arrow-up", "stop", "arrow-down"),
    listOf("arrow-expand-horizontal", "stop", "arrow-collapse-horizontal"), listOf("arrow-up", "stop", "arrow-down"),
    listOf("arrow-right", "stop", "arrow-left"),
)
private const val MOVING_MS = 3000L
private const val SETTLE_MS = 2500L

/** A cover's look (Engine::CoverLook): the page's own, else its item's metadata, else a shutter. */
data class CoverLook(val style: String, val reverse: Boolean, val fromLeft: Boolean, val presets: List<Pair<String, Int>>,
                     val label: String, val moving: String, val commandItem: String)

private fun presetsOf(text: String): List<Pair<String, Int>> = text.split(',').mapNotNull { part ->
    val eq = part.lastIndexOf('=').takeIf { it > 0 } ?: return@mapNotNull null
    val label = part.substring(0, eq).trim(); val v = part.substring(eq + 1).trim().toIntOrNull()
    if (label.isNotEmpty() && v != null && v in 0..100) label to v else null
}.take(3)

private fun icon(style: Int, k: Int, fromLeft: Boolean) =
    if (style == 5 && fromLeft && k != 1) (if (k == 0) "arrow-left" else "arrow-right") else ICONS[style][k]

/** What a cover does over time (Engine's Motion, Settle): which way it moves, a jump held back a moment. */
private class Motion {
    var last = -1
    var dir = 0
    var until = 0L
    var commandedUntil = 0L
    var shown = -1
    var pending = -1
    var since = 0L
    /** a position sent while the finger moves ("live") */
    var liveAt = 0L
    /** drawn with a time in it that is not over: the arrow lit, a jump held back (CoverClock) */
    var due = 0L
}

/** Turned when such a time is over: what [settled] and [direction] say is asked again. */
private val beat = mutableIntStateOf(0)

@Composable
private fun CoverClock() {
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(250)
            val now = System.currentTimeMillis()
            val over = motions.values.filter { it.due in 1..now }
            if (over.isNotEmpty()) { over.forEach { it.due = 0L }; beat.intValue++ }
        }
    }
}

private const val LIVE_MS = 300L

/** "live": the position under the finger sent while it moves, every [LIVE_MS] at most. */
private fun commandLive(c: Ctx, item: String, which: String, look: CoverLook, commands: JsonObject?) {
    val m = motion(item)
    val now = System.currentTimeMillis()
    if (now - m.liveAt < LIVE_MS) return
    m.liveAt = now
    command(c, item, which, look, commands)
}

private val motions = HashMap<String, Motion>()
private fun motion(item: String) = motions.getOrPut(item) { Motion() }

/** The position in the item's terms, settled: a jump of more than 10 points shows once it has lasted 2.5 s. */
private fun settled(c: Ctx, item: String): Int {
    beat.intValue
    val n = c.stateOf(item)?.numeric ?: return -1
    var p = Math.round(n).toInt().coerceIn(0, 100)
    if (p <= 1) p = 0
    if (p >= 99) p = 100
    val m = motion(item)
    val now = System.currentTimeMillis()
    val jump = m.shown >= 0 && abs(p - m.shown) > 10
    if (!jump) { m.shown = p; m.pending = -1 }
    else if (m.pending != p) { m.pending = p; m.since = now }
    else if (now - m.since >= SETTLE_MS) { m.shown = p; m.pending = -1 }
    if (m.pending >= 0) m.due = m.since + SETTLE_MS
    return m.shown
}

/** Which way it moves now: as seen (or sent), or as its "moving" item says; +1 closing in the item's terms. */
private fun direction(c: Ctx, item: String, p: Int, moving: String): Int {
    val m = motion(item)
    val now = System.currentTimeMillis()
    if (p >= 0) {
        if (m.last >= 0 && p != m.last) {
            val seen = if (p > m.last) 1 else -1
            val against = m.dir != 0 && seen != m.dir && (now < m.commandedUntil || abs(p - m.last) <= 1)
            if (!against) m.dir = seen
            m.until = now + if (p == 0 || p == 100) 500 else MOVING_MS
        }
        m.last = p
    }
    beat.intValue
    var dir = if (now < m.until) m.dir else 0
    if (dir != 0 && (m.due == 0L || m.due > m.until)) m.due = m.until
    if (moving.isNotEmpty()) c.stateOf(moving)?.let { mv ->
        val said = when (mv.state) { "UP" -> -1; "DOWN" -> 1; else -> 0 }
        if (said != 0 || now >= m.commandedUntil) dir = said
    }
    if (p >= 0 && ((p == 0 && dir < 0) || (p == 100 && dir > 0) || ((p == 0 || p == 100) && now >= m.commandedUntil))) dir = 0
    return dir
}

/** A command to a cover (Engine::cover_command): open / stop / close, or a position as shown. */
private fun command(c: Ctx, item: String, which: String, look: CoverLook, commands: JsonObject?) {
    if (item.isEmpty()) return
    val m = motion(item)
    val now = System.currentTimeMillis()
    val to = look.commandItem.ifEmpty { item }
    when (which) {
        "stop" -> { ScreenItems.command(to, str(commands, "stop", "STOP")); m.until = 0 }
        "open", "close" -> {
            val up = (which == "open") != look.reverse
            val open = if (look.commandItem.isEmpty()) up else which == "open"
            ScreenItems.command(to, if (open) str(commands, "open", "UP") else str(commands, "close", "DOWN"))
            m.dir = if (up) -1 else 1; m.until = now + MOVING_MS; m.commandedUntil = now + 4000
        }
        else -> {
            val shown = which.toIntOrNull()?.coerceIn(0, 100) ?: return
            val p = if (look.reverse) 100 - shown else shown
            ScreenItems.command(item, p.toString())
            if (m.last >= 0 && p != m.last) { m.dir = if (p > m.last) 1 else -1; m.until = now + MOVING_MS; m.commandedUntil = now + 4000 }
        }
    }
}

private fun lookOf(page: JsonObject?, meta: ScreenItems.Member?, label: String = ""): CoverLook {
    fun conf(k: String) = meta?.meta?.get(k).orEmpty()
    val style = str(page, "style").ifEmpty { conf("style") }.takeIf { it in STYLES } ?: "shutter"
    val presets = (page?.get("presets") as? JsonArray)?.mapNotNull { e -> (e as? JsonObject)?.let { str(it, "label") to (num(it, "position") ?: 0.0).roundToInt().coerceIn(0, 100) } }?.take(3)
        ?: presetsOf(conf("presets"))
    return CoverLook(
        style,
        if (page?.containsKey("reverse") == true) flag(page, "reverse") else conf("reverse") == "true",
        str(page, "from").ifEmpty { conf("from") } == "left",
        presets,
        conf("label").ifEmpty { label },
        str(obj(page, "moving"), "item").ifEmpty { conf("moving") },
        str(obj(page, "commands"), "item").ifEmpty { conf("command_item") },
    )
}

private object Art {
    fun c(hex: Long) = Color(hex or 0xFF000000)
    val frame = c(0x4a4450); val skyTop = c(0x8fc0ea); val skyLow = c(0xc3def4)
    val slat = c(0xcfc8d6); val slatGap = c(0x9d95a8); val bar = c(0x6d6577)
    val fabric = c(0xa39886); val fabricLine = c(0x8a7e6e); val fabricBar = c(0x5a5048)
    val wall = c(0x5a5262); val deck = c(0x3a3440); val deckLine = c(0x433c4a); val cloth = c(0xefe7f5)
    val curtain = c(0xb9a3c9); val curtainFold = c(0x9e86b0)
    val door = c(0xa59bb2); val doorSeam = c(0x7d738a); val garageDark = c(0x1d1a22)
    val gate = c(0xb8aec6); val ground = c(0x3c3644)
}

/**
 * The cover in its style (Engine::draw_cover_art): a window with its shutter or screen coming down, an awning seen
 * from above, a curtain from both sides, a garage door, a sliding gate -- closed this far (0..100); the grip in the
 * accent on the moving edge (not on the small drawing).
 */
private fun DrawScope.coverArt(style: String, closedIn: Int, accent: Color, fromLeft: Boolean, k: Float) {
    val w = size.width; val h = size.height
    val mini = w < 60 * k
    val closed = closedIn.coerceIn(0, 100)
    fun fill(x: Float, y: Float, fw: Float, fh: Float, col: Color) { if (fw > 0 && fh > 0) drawRect(col, Offset(x, y), Size(fw, fh)) }
    fun rows(fx: Float, fy: Float, fw: Float, fh: Float, pitch: Float, line: Float, a: Color, b: Color) {
        var yy = 0f
        while (yy < fh) { val body = minOf(pitch - line, fh - yy); fill(fx, fy + yy, fw, body, a); fill(fx, fy + yy + body, fw, minOf(line, fh - yy - body), b); yy += pitch }
    }
    fun cols(fx: Float, fy: Float, fw: Float, fh: Float, pitch: Float, line: Float, a: Color, b: Color) {
        var xx = 0f
        while (xx < fw) { val body = minOf(pitch - line, fw - xx); fill(fx + xx, fy, body, fh, a); fill(fx + xx + body, fy, minOf(line, fw - xx - body), fh, b); xx += pitch }
    }
    fun frame(b: Float, col: Color) { fill(0f, 0f, w, b, col); fill(0f, h - b, w, b, col); fill(0f, b, b, h - 2 * b, col); fill(w - b, b, b, h - 2 * b, col) }
    fun sky(fx: Float, fy: Float, fw: Float, fh: Float, top: Float, height: Float) {
        val a = (top + height / 2 - fy).coerceIn(0f, fh); fill(fx, fy, fw, a, Art.skyTop); fill(fx, fy + a, fw, fh - a, Art.skyLow)
    }
    fun grip(cx: Float, cy: Float, across: Boolean) {
        if (mini) return
        val len = 44 * k; val thick = 14 * k
        val gw = if (across) len else thick; val gh = if (across) thick else len
        drawRoundRect(accent, Offset(cx - gw / 2, cy - gh / 2), Size(gw, gh), CornerRadius(thick / 2))
        for (d in listOf(-3f, 2f)) {
            if (across) fill(cx - 9 * k, cy + d * k, 18 * k, 1.2f * k, Color.White) else fill(cx + d * k, cy - 9 * k, 1.2f * k, 18 * k, Color.White)
        }
    }
    val b = (if (mini) 2 else 4) * k
    val ix = b; val iy = b; val iw = w - 2 * b; val ih = h - 2 * b
    fun s(v: Int) = v * k
    when (style) {
        "awning" -> {
            val wall = s(if (mini) 4 else 12); val side = s(if (mini) 2 else 8); val bar = s(if (mini) 2 else 6)
            fill(0f, 0f, w, wall, Art.wall)
            val room = h - wall; val out = room * closed / 100
            if (out > 0) {
                fill(0f, wall, side, out, Art.deck); fill(w - side, wall, side, out, Art.deck)
                cols(side, wall, w - 2 * side, maxOf(0f, out - bar), s(if (mini) 6 else 26), s(if (mini) 3 else 13), accent, Art.cloth)
                fill(side / 2, wall + out - bar, w - side, bar, Art.bar)
            }
            cols(0f, wall + out, w, room - out, s(if (mini) 8 else 24), s(if (mini) 1 else 2), Art.deck, Art.deckLine)
            grip(w / 2, (wall + out - bar / 2).coerceIn(wall + 8 * k, h - 8 * k), true)
        }
        "curtain" -> {
            frame(b, Art.frame)
            val each = iw * (8 + 42 * closed / 100) / 100
            val pitch = s(if (mini) 3 else 9); val line = s(if (mini) 1 else 4)
            cols(ix, iy, each, ih, pitch, line, Art.curtain, Art.curtainFold)
            sky(ix + each, iy, iw - 2 * each, ih, iy, ih)
            cols(ix + iw - each, iy, each, ih, pitch, line, Art.curtain, Art.curtainFold)
            grip(ix + each, iy + ih / 2, false); grip(ix + iw - each, iy + ih / 2, false)
        }
        "garage" -> {
            frame(b, Art.wall)
            val down = ih * closed / 100
            rows(ix, iy, iw, down, s(if (mini) 6 else 21), s(if (mini) 1 else 3), Art.door, Art.doorSeam)
            fill(ix, iy + down, iw, ih - down, Art.garageDark)
            grip(ix + iw / 2, (iy + down - 3 * k).coerceIn(iy + 8 * k, iy + ih - 8 * k), true)
        }
        "gate" -> {
            val post = s(if (mini) 3 else 12); val ground = s(if (mini) 2 else 6); val top = h / 4
            fill(0f, 0f, post, h, Art.wall); fill(w - post, 0f, post, h, Art.wall)
            val gx = post; val gw = w - 2 * post; val gh = h - ground - top
            fill(gx, h - ground, gw, ground, Art.ground)
            val inn = gw * closed / 100
            if (inn > 0) {
                val rail = s(if (mini) 2 else 6); val pitch = s(if (mini) 5 else 22); val bar = s(if (mini) 1 else 6)
                val x0 = if (fromLeft) gx else gx + gw - inn
                fill(x0, top, inn, rail, Art.gate); fill(x0, top + gh - rail, inn, rail, Art.gate)
                var xx = 0f
                while (xx < inn) { fill(x0 + xx, top + rail, minOf(bar, inn - xx), gh - 2 * rail, Art.gate); xx += pitch }
            }
            grip((if (fromLeft) gx + inn else gx + gw - inn).coerceIn(gx + 8 * k, gx + gw - 8 * k), top + gh / 2, false)
        }
        else -> {
            frame(b, Art.frame)
            val screen = style == "screen"
            val down = ih * closed / 100; val bar = s(if (mini) 2 else 6)
            if (screen) cols(ix, iy, iw, maxOf(0f, down - bar), s(if (mini) 3 else 5), s(if (mini) 1 else 2), Art.fabric, Art.fabricLine)
            else rows(ix, iy, iw, maxOf(0f, down - bar), s(if (mini) 4 else 11), s(if (mini) 1 else 2), Art.slat, Art.slatGap)
            if (down > 0) fill(ix, iy + maxOf(0f, down - bar), iw, minOf(bar, down), if (screen) Art.fabricBar else Art.bar)
            sky(ix, iy + down, iw, ih - down, iy, ih)
            grip(ix + iw / 2, (iy + down - bar / 2).coerceIn(iy + 8 * k, iy + ih - 8 * k), true)
        }
    }
}

/** A rounded square to press: lit (the way it moves) in the tile's "on" colour. */
@Composable
private fun BoxScope.Key(c: Ctx, x: Float, y: Float, w: Float, h: Float, glyph: String, lit: Boolean, em: Float, radius: Float, fill: Int = c.theme.tile, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.93f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "key")
    val bg by animateColorAsState((if (lit) c.theme.tileOn else fill).color(), tween(200), label = "key")
    val ink by animateColorAsState((if (lit) c.theme.litIcon(c.theme.accent) else c.theme.dim).color(), tween(200), label = "ink")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .background(bg, RoundedCornerShape(g.dp(radius))).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        IconAt(glyph, w / 2, h / 2, em, ink)
    }
}

/** A pill with its label (a preset): in the accent while the cover is at it. */
@Composable
fun BoxScope.LabelPill(c: Ctx, x: Float, y: Float, w: Float, h: Float, label: String, on: Boolean, em: Float = Fonts.TEXT[2], onClick: () -> Unit) {
    val g = LocalGeo.current
    val bg by animateColorAsState((if (on) c.theme.accent else c.theme.tile).color(), tween(200), label = "pill")
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f), label = "pill")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .background(bg, RoundedCornerShape(50)).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        TextMid(label, w / 2, h / 2, em, (if (on) Color.White else c.theme.tileDim.color()), Align.CENTER, maxWidth = w - g.px(12f))
    }
}

/**
 * A cover page (Engine::draw_cover): the cover drawn on the left -- dragging on it sets the position --, on the right
 * the position large, the state in words and which way it moves, up / stop / down, the presets. With a group: the
 * whole group at the top, a row per member (a tap opens it as a page of its own).
 */
@Composable
fun CoverPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, openCover: (JsonObject) -> Unit) {
    CoverClock()
    val ns = str(page, "metadata", "cover")
    val group = str(page, "group")
    if (group.isNotEmpty()) return CoverGroup(c, page, ns, titleOf, sheetDots, openCover)
    // two covers side by side: exactly two (the schema says so; a configuration not checked shows the first alone)
    (page["pair"] as? JsonArray)?.let { pair ->
        if (pair.size == 2) return CoverPair(c, page, ns, titleOf)
        val first = str(pair.firstOrNull() as? JsonObject, "item")
        if (first.isNotEmpty()) {
            LaunchedEffect(first) { ScreenItems.askMeta(first, ns) }
            val look = lookOf(page, ScreenItems.metas["$first|$ns"])
            titleOf(str(page, "title").ifEmpty { look.label })
            return CoverSingle(c, page, first, look)
        }
        titleOf(str(page, "title"))
        return
    }
    val item = str(page, "item")
    LaunchedEffect(item) { ScreenItems.askMeta(item, ns) }
    val look = lookOf(page, ScreenItems.metas["$item|$ns"])
    titleOf(str(page, "title").ifEmpty { look.label })
    CoverSingle(c, page, item, look)
}

/** The drawing's height on a cover's page: down to 30 px above the foot, no taller than 260 (the Gen2's square
 *  screen without home's buttons: not over its whole height). */
private fun artHeight(g: Geo) = minOf(g.h - g.px(44f) - g.px(30f), g.px(260f))

/** How far the whole page (drawing, values, keys) moves down: the room the 260 px cap leaves, halved, so the block
 *  stands in the middle of the height between the title and the foot. */
private fun artDown(g: Geo) = (g.h - g.px(44f) - g.px(30f) - artHeight(g)) / 2

@Composable
private fun CoverSingle(c: Ctx, page: JsonObject, item: String, look: CoverLook) {
    val g = LocalGeo.current
    val si = STYLES.indexOf(look.style)
    val words = c.lang.list("cover_words", si)
    val commands = obj(page, "commands")
    var drag by remember { mutableIntStateOf(-1) }
    var dragUntil by remember { mutableLongStateOf(0L) }
    // the finger's value shown a while after it let go, then the item's again (drawn anew when the while is over)
    LaunchedEffect(dragUntil) { if (dragUntil in 1 until Long.MAX_VALUE) { kotlinx.coroutines.delay(dragUntil - System.currentTimeMillis() + 50); drag = -1 } }
    var tapped by remember { mutableIntStateOf(-1) }
    var tappedUntil by remember { mutableLongStateOf(0L) }
    val now = System.currentTimeMillis()
    val raw = settled(c, item)
    val p = raw
    val dir = direction(c, item, p, look.moving)
    var closed = if (p < 0) -1 else if (look.reverse) 100 - p else p
    val shownDir = if (look.reverse) -dir else dir
    val dragging = drag >= 0 && (dragUntil == Long.MAX_VALUE || now < dragUntil)
    if (dragging) closed = drag
    // upright (the ESP32's US design): up / stop / down under the drawing across the page, the presets under them;
    // the whole in the middle of the height
    val up = g.upright
    val keysRoom = if (up) g.px(32f + 64f) + (if (look.presets.isEmpty()) 0f else g.px(14f + 34f)) else 0f
    val artH = if (up) minOf(g.h - g.px(44f) - g.px(30f) - keysRoom, g.px(260f)) else artHeight(g)
    val down = if (up) (g.h - g.px(44f) - g.px(30f) - keysRoom - artH) / 2 else artDown(g)
    val artTop = g.px(44f) + down
    Box(Modifier.fillMaxSize()) {
        // the drawing: over the page's height on the left; dragging on it sets the position
        if (!flag(page, "hide_slider")) {
            val x0 = g.px(14f); val y0 = artTop; val w = g.px(150f); val h = artH
            fun share(o: Offset): Int {
                val s = when (look.style) {
                    "curtain" -> 1 - abs(o.x - w / 2) / (w / 2)
                    "gate" -> if (look.fromLeft) o.x / w else (w - o.x) / w
                    "awning" -> (o.y - g.px(12f)) / (h - g.px(12f))
                    else -> o.y / h
                }
                var v = Math.round(s.coerceIn(0f, 1f) * 100)
                if (v <= 3) v = 0
                if (v >= 97) v = 100
                return v
            }
            Canvas(Modifier.offset { IntOffset(x0.roundToInt(), y0.roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
                .pointerInput(look) {
                    detectDragGestures(
                        onDragStart = { o -> drag = share(o); dragUntil = Long.MAX_VALUE },
                        onDragEnd = { command(c, item, drag.toString(), look, commands); dragUntil = System.currentTimeMillis() + 3000 },
                        onDragCancel = { dragUntil = 0 },
                    ) { change, _ ->
                        drag = share(change.position)
                        if (flag(page, "live")) commandLive(c, item, drag.toString(), look, commands)
                    }
                }
                .pointerInput(look) {
                    detectTapGestures { o -> drag = share(o); dragUntil = System.currentTimeMillis() + 3000; command(c, item, drag.toString(), look, commands) }
                }) {
                coverArt(look.style, if (closed < 0) 0 else closed, c.theme.accent.color(), look.fromLeft, g.s)
            }
        }
        val rx = g.px(188f)
        val a = 40f
        fun y(v: Float) = if (up) artTop + g.px(v - 44f) else a * g.sy + (v - a) * g.s + artDown(g)
        val shownValue = if (closed >= 0) "$closed %" else c.valueOf(page)
        TextMid(shownValue, rx, y(68f), fitEm(shownValue, Fonts.TEXT[5], g.w - rx - g.px(12f)), c.theme.text.color(), maxWidth = g.w - rx - g.px(12f))
        if (closed >= 0) TextMid(words.getOrElse(if (closed == 0) 0 else 1) { "" }, rx + g.px(2f), y(108f), Fonts.TEXT[2], c.theme.dim.color())
        if (shownDir != 0 && !dragging) {
            IconAt(c.design.glyph(icon(si, if (shownDir > 0) 2 else 0, look.fromLeft)), rx + g.px(14f), y(134f), Fonts.ICON24, c.theme.accent.color())
            TextMid(words.getOrElse(if (shownDir > 0) 3 else 2) { "" }, rx + g.px(30f), y(133f), Fonts.TEXT[2], c.theme.accent.color())
        }
        // the keys and the presets flush with the drawing's foot (the ESP32's 154 on its own 320 px)
        val by = if (up) artTop + artH + g.px(32f)
            else g.px(44f) + artDown(g) + artHeight(g) - g.px(64f) - (if (look.presets.isEmpty()) 0f else g.px(14f + 34f))
        val kx = if (up) g.px(12f) else rx
        val bw = (g.w - g.px(12f) - kx - 2 * g.px(8f)) / 3
        for (k in 0 until 3) {
            val lit = (k == 0 && shownDir < 0) || (k == 2 && shownDir > 0)
            Key(c, kx + k * (bw + g.px(8f)), by, bw, g.px(64f), c.design.glyph(icon(si, k, look.fromLeft)), lit, Fonts.ICON32, 12f) {
                command(c, item, listOf("open", "stop", "close")[k], look, commands)
            }
        }
        look.presets.forEachIndexed { k, (label, pos) ->
            val at = (closed >= 0 && abs(closed - pos) <= 1) || (tapped == k && now < tappedUntil)
            LabelPill(c, kx + k * (bw + g.px(8f)), by + g.px(64f) + g.px(14f), bw, g.px(34f), label, at) {
                command(c, item, pos.toString(), look, commands); tapped = k; tappedUntil = System.currentTimeMillis() + 3000
            }
        }
    }
}

@Composable
private fun CoverGroup(c: Ctx, page: JsonObject, ns: String, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, openCover: (JsonObject) -> Unit) {
    val g = LocalGeo.current
    val group = str(page, "group")
    LaunchedEffect(group) { ScreenItems.askGroup(group, ns); ScreenItems.askMeta(group, ns) }
    titleOf(str(page, "title"))
    val members = ScreenItems.groups["$group|$ns"].orEmpty().filter { it.meta["hidden"] != "true" }
    val groupLook = lookOf(page, ScreenItems.metas["$group|$ns"])
    val commands = obj(page, "commands")
    val margin = g.px(12f)
    val right = g.w - margin
    val allH = g.px(58f)
    // the rows spread a little with the height (the ESP32's); upright 50 px apart, as many as fit
    // (upright: each member in two lines, as the ESP32's US design -- the name across, under it its position and
    // up / stop / down)
    val rowH = g.px(if (g.upright) 70f else 42f)
    val rows0 = g.px(104f); val step = if (g.upright) g.px(78f) else g.px(46f) * g.sy / g.s * 0.8f + g.px(46f) * 0.2f
    val presets = groupLook.presets
    val first = if (presets.isNotEmpty()) 1 else 0
    val perSheet = (((g.h - g.px(30f)) - rows0) / step).toInt().coerceAtLeast(1) - first
    val sheets = ((members.size + perSheet - 1) / perSheet).coerceAtLeast(1)
    // on one sheet the whole block ("All", the presets, the rows) in the middle of the height under the title
    val used = rows0 - g.px(40f) + (first + minOf(members.size, perSheet)) * step - (step - rowH)
    val down = if (sheets == 1) ((g.h - g.px(14f) - g.px(40f) - used) / 2).coerceAtLeast(0f) else 0f
    val allY = g.px(40f) + down
    // the whole group at the top: its drawing, "All", up / stop / down large
    Box(Modifier.offset { IntOffset(margin.roundToInt(), allY.roundToInt()) }.size(g.dpOf(right - margin), g.dpOf(allH))
        .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(12f))))
    Box(Modifier.fillMaxSize()) {
        val gp = settled(c, group)
        val gc = if (gp < 0) 0 else if (groupLook.reverse) 100 - gp else gp
        Canvas(Modifier.offset { IntOffset((margin + g.px(10f)).roundToInt(), (allY + g.px(12f)).roundToInt()) }.size(g.dp(26f), g.dp(34f))) {
            coverArt(groupLook.style, gc, c.theme.accent.color(), groupLook.fromLeft, g.s)
        }
        TextMid(c.lang.t("cover_all", "All"), margin + g.px(46f), allY + allH / 2, Fonts.TEXT[3], c.theme.text.color(), maxWidth = g.px(80f))
        val rowsY = rows0 + down
        val pager = rememberPagerState(LocalPreviewSheet.current.coerceIn(0, (sheets - 1).coerceAtLeast(0))) { sheets }
        LocalParts.current?.put("sheets", floatArrayOf(sheets.coerceAtLeast(1).toFloat()))
        sheetDots(if (sheets > 1) pager.currentPage to sheets else null)
        TellPager(pager)
        HorizontalPager(pager, Modifier.fillMaxSize()) { sheet ->
            Box(Modifier.fillMaxSize()) {
                for (r in 0 until perSheet) {
                    val m = members.getOrNull(sheet * perSheet + r) ?: continue
                    val look = lookOf(null, m, m.label).let { if (str(page, "style").isNotEmpty() && m.meta["style"] == null) it.copy(style = str(page, "style")) else it }
                    val y = rowsY + (r + first) * step
                    val h = rowH
                    val up = g.upright
                    Box(Modifier.offset { IntOffset(margin.roundToInt(), y.roundToInt()) }.size(g.dpOf(right - margin), g.dpOf(h))
                        .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(10f)))
                        .clickable(remember { MutableInteractionSource() }, null) {
                            ScreenItems.touched()
                            openCover(JsonObject(mapOf("id" to JsonPrimitive("cover-" + m.name), "type" to JsonPrimitive("cover"),
                                "item" to JsonPrimitive(m.name), "title" to JsonPrimitive(look.label), "metadata" to JsonPrimitive(ns)) +
                                listOfNotNull(page["commands"]?.let { "commands" to it }).toMap()))
                        })
                    val p = settled(c, m.name)
                    val closed = if (p < 0) -1 else if (look.reverse) 100 - p else p
                    Canvas(Modifier.offset { IntOffset((margin + g.px(10f)).roundToInt(), (y + g.px(if (up) 20f else 6f)).roundToInt()) }.size(g.dp(26f), g.dp(30f))) {
                        coverArt(look.style, if (closed < 0) 0 else closed, c.theme.accent.color(), look.fromLeft, g.s)
                    }
                    val kb = g.px(34f); val gap = g.px(8f)
                    val buttonsX = right - g.px(8f) - 3 * kb - 2 * gap
                    if (up) {
                        TextMid(look.label, margin + g.px(46f), y + g.px(19f), Fonts.TEXT[2], c.theme.text.color(), maxWidth = right - margin - g.px(54f))
                        TextMid(if (closed >= 0) "$closed %" else "", margin + g.px(46f), y + h - g.px(8f) - kb / 2, Fonts.TEXT[2], c.theme.dim.color())
                    } else {
                        TextMid(look.label, margin + g.px(46f), y + h / 2, Fonts.TEXT[2], c.theme.text.color(), maxWidth = buttonsX - g.px(66f) - margin - g.px(46f))
                        TextMid(if (closed >= 0) "$closed %" else "", buttonsX - g.px(8f), y + h / 2, Fonts.TEXT[2], c.theme.dim.color(), Align.END)
                    }
                    for (k in 0 until 3) {
                        Key(c, buttonsX + k * (kb + gap), if (up) y + h - g.px(6f) - kb else y + (h - kb) / 2, kb, kb, c.design.glyph(icon(STYLES.indexOf(look.style), k, look.fromLeft)), false, Fonts.ICON24, 8f, fill = 0xFF3A3A40.toInt()) {
                            command(c, m.name, listOf("open", "stop", "close")[k], look, commands)
                        }
                    }
                }
            }
        }
        // over the members' pager (it covers the whole page and takes every touch that reaches it): the whole group's
        // keys and the presets on top, else a tap on them never came through
        val bw = if (g.upright) g.px(52f) else g.px(92f) * (g.w / g.px(450f)); val bh = g.px(46f)
        for (k in 0 until 3) {
            val x = right - g.px(8f) - (3 - k) * bw - (2 - k) * g.px(8f)
            Key(c, x, allY + (allH - bh) / 2, bw, bh, c.design.glyph(icon(STYLES.indexOf(groupLook.style), k, groupLook.fromLeft)), false, Fonts.ICON32, 12f, fill = 0xFF3A3A40.toInt()) {
                val which = listOf("open", "stop", "close")[k]
                // members with a command item of their own: each on its own; else the group
                if (members.any { it.meta["command_item"]?.isNotEmpty() == true })
                    members.forEach { m -> command(c, m.name, which, lookOf(null, m, m.label).copy(reverse = groupLook.reverse), commands) }
                else command(c, group, which, groupLook, commands)
            }
        }
        if (presets.isNotEmpty()) {
            val pw = (right - margin - 2 * g.px(8f)) / 3
            presets.forEachIndexed { k, (label, pos) ->
                LabelPill(c, margin + k * (pw + g.px(8f)), rowsY, pw, g.px(42f), label, gp >= 0 && abs(gc - pos) <= 1) { command(c, group, pos.toString(), groupLook, commands) }
            }
        }
    }
}


/**
 * Two covers side by side (a cover page with "pair", the ESP32 0.28.0's cover2 page; layout COVER2_*): each drawn large
 * with its position over it, a finger on one setting that one; three pills -- the first, both, the second (both as
 * the page opens) -- choosing what up / stop / down move, a button lit while a chosen one moves its way. Each cover's
 * style, moving and command item from its metadata, the page's style, reverse, from, live and the words of commands
 * for both.
 */
@Composable
private fun CoverPair(c: Ctx, page: JsonObject, ns: String, titleOf: (String) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    titleOf(str(page, "title"))
    val entries = (page["pair"] as JsonArray).map { it as? JsonObject }
    val items = entries.map { str(it, "item") }
    LaunchedEffect(items) { items.filter { it.isNotEmpty() }.forEach { ScreenItems.askMeta(it, ns); ScreenItems.askInfo(3600) } }
    val looks = items.map { lookOf(page, ScreenItems.metas["$it|$ns"]) }
    val commands = obj(page, "commands")
    fun label(k: Int): String = str(entries.getOrNull(k), "label").ifEmpty { looks[k].label }
        .ifEmpty { c.infoOf(items[k])?.label.orEmpty() }.ifEmpty { "${k + 1}" }
    // what up / stop / down move: 0 the first, 1 both, 2 the second
    var pick by remember(str(page, "id")) { mutableIntStateOf(1) }
    var held by remember { mutableIntStateOf(-1) }
    var drag by remember { mutableIntStateOf(-1) }
    var dragUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragUntil) { if (dragUntil in 1 until Long.MAX_VALUE) { kotlinx.coroutines.delay(dragUntil - System.currentTimeMillis() + 50); drag = -1 } }
    val now = System.currentTimeMillis()
    val closed = items.indices.map { k ->
        val p = settled(c, items[k])
        if (p < 0) -1 else if (looks[k].reverse) 100 - p else p
    }
    var wayUp = false; var wayDown = false
    items.indices.forEach { k ->
        val p = closed[k].let { if (it < 0) -1 else if (looks[k].reverse) 100 - it else it }
        val dir = direction(c, items[k], p, looks[k].moving)
        val shown = if (looks[k].reverse) -dir else dir
        if (pick == 1 || pick == 2 * k) { wayUp = wayUp || shown < 0; wayDown = wayDown || shown > 0 }
    }
    // the buttons' arrows: the style both have, else the page's
    val same = looks[0].style == looks[1].style && looks[0].fromLeft == looks[1].fromLeft
    val si = STYLES.indexOf(if (same) looks[0].style else str(page, "style", "shutter")).coerceAtLeast(0)
    val fromLeft = if (same) looks[0].fromLeft else str(page, "from") == "left"
    Box(Modifier.fillMaxSize()) {
        // upright: the two over the whole width, up / stop / down in a row under them (the drawings up to 300 px
        // tall), the whole in the middle of the height
        val up = g.upright
        val left = g.px(if (up) 12f else 20f)
        val bx = if (up) g.w + g.px(4f) else g.w - g.px(12f) - g.px(116f)
        val colW = (bx - g.px(16f) - left - g.px(16f)) / 2
        val upArt = if (up) minOf(g.h - g.px(48f + 34f + 48f) - g.px(16f + 64f) - g.px(14f), g.px(300f)) else 0f
        val top = if (up) g.px(48f) + (g.h - g.px(48f + 34f + 48f) - upArt - g.px(16f + 64f) - g.px(14f)) / 2 else g.px(48f)
        // the pills: the first, both, the second
        val pw = (bx - g.px(16f) - left - 2 * g.px(8f)) / 3
        for (k in 0 until 3) LabelPill(c, left + k * (pw + g.px(8f)), top, pw, g.px(34f),
            if (k == 1) c.lang.t("cover_both", "Both") else label(k / 2), pick == k) { pick = k }
        for (k in 0 until 2) {
            val x = left + k * (colW + g.px(16f))
            val shownClosed = if (held == k && drag >= 0 && (dragUntil == Long.MAX_VALUE || now < dragUntil)) drag else closed[k]
            TextMid(if (shownClosed >= 0) "$shownClosed %" else c.lang.undefined, x + colW / 2, top + g.px(34f) + g.px(26f), Fonts.TEXT[4], t.text.color(), Align.CENTER)
            if (flag(page, "hide_slider")) continue
            val dy = top + g.px(34f) + g.px(48f)
            val h = if (up) upArt else g.h - dy - g.px(14f)
            val look = looks[k]
            fun share(o: Offset): Int {
                val sh = when (look.style) {
                    "curtain" -> 1 - abs(o.x - colW / 2) / (colW / 2)
                    "gate" -> if (look.fromLeft) o.x / colW else (colW - o.x) / colW
                    "awning" -> (o.y - g.px(12f)) / (h - g.px(12f))
                    else -> o.y / h
                }
                var v = Math.round(sh.coerceIn(0f, 1f) * 100)
                if (v <= 3) v = 0
                if (v >= 97) v = 100
                return v
            }
            Canvas(Modifier.offset { IntOffset(x.roundToInt(), dy.roundToInt()) }.size(g.dpOf(colW), g.dpOf(h))
                .pointerInput(look, k, items[k], commands, page) {
                    detectDragGestures(
                        onDragStart = { o -> held = k; drag = share(o); dragUntil = Long.MAX_VALUE },
                        onDragEnd = { command(c, items[k], drag.toString(), look, commands); dragUntil = System.currentTimeMillis() + 3000 },
                        onDragCancel = { dragUntil = 0 },
                    ) { ch, _ ->
                        drag = share(ch.position)
                        if (flag(page, "live")) commandLive(c, items[k], drag.toString(), look, commands)
                    }
                }
                .pointerInput(look, k, items[k], commands, page) {
                    detectTapGestures { o -> held = k; drag = share(o); dragUntil = System.currentTimeMillis() + 3000; command(c, items[k], drag.toString(), look, commands) }
                }) {
                coverArt(look.style, if (shownClosed < 0) 0 else shownClosed, t.accent.color(), look.fromLeft, g.s)
            }
        }
        // up / stop / down in a column on the right, to the chosen ones
        val bh = (g.h - top - g.px(14f) - 2 * g.px(12f)) / 3
        val rowW = (g.w - 2 * left - 2 * g.px(8f)) / 3
        val rowY = top + g.px(34f + 48f) + upArt + g.px(16f)
        for (k in 0 until 3) {
            val lit = (k == 0 && wayUp) || (k == 2 && wayDown)
            Key(c, if (up) left + k * (rowW + g.px(8f)) else bx, if (up) rowY else top + k * (bh + g.px(12f)),
                if (up) rowW else g.px(116f), if (up) g.px(64f) else bh, c.design.glyph(icon(si, k, fromLeft)), lit, Fonts.ICON32, 12f) {
                val which = listOf("open", "stop", "close")[k]
                for (j in 0 until 2) if (pick == 1 || pick == 2 * j) command(c, items[j], which, looks[j], commands)
            }
        }
    }
}
