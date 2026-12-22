package net.bruestel.ohpanel.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.num
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val SLIDE_MS = 300L
private val SLIDER_OFF = Color(0xFF3C423C)

/** "h,s,b" of a Color item. */
private fun hsb(state: String?): Triple<Double, Double, Double>? {
    val p = state?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() } ?: return null
    return if (p.size == 3) Triple(p[0], p[1], p[2]) else null
}

private fun hsv(h: Double, s: Double): Color = Color.hsv(((h % 360) + 360).toFloat() % 360, (s / 100).toFloat().coerceIn(0f, 1f), 1f)

/** A tile at the side (the light's views, its on / off): the button pages' drawn smaller, lit when chosen. */
@Composable
fun BoxScope.SideTile(c: Ctx, x: Float, y: Float, size: Float, glyph: String, label: String, active: Boolean, onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "side")
    val bg by animateColorAsState((if (active) t.tileOn else t.tile).color(), tween(220), label = "side")
    val ink by animateColorAsState((if (active) t.litIcon(t.accent) else t.dim).color(), tween(220), label = "side")
    val text by animateColorAsState((if (active) t.tileOnText else t.tileDim).color(), tween(220), label = "side")
    val radius = g.dp(18f)
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(size), g.dpOf(size)).scale(scale)
        .clip(RoundedCornerShape(radius)).background(bg)
        .then(if (t.ring && active) Modifier.border(g.dp(3f), t.accent.color(), RoundedCornerShape(radius)) else Modifier)
        .clickable(press, null) { ScreenItems.touched(); onClick() }) {
        IconAt(glyph, size / 2, size * 0.40f, Fonts.ICON32, ink)
        // a label too wide for its tile a size smaller first, as the ESP32 fits a text to its field
        val em = if (measure(label, Fonts.TEXT[1]) <= size - g.px(8f)) Fonts.TEXT[1] else fitEm(label, Fonts.TEXT[0], size - g.px(8f))
        TextMid(label, size / 2, size * 0.75f, em, text, Align.CENTER, maxWidth = size - g.px(8f))
    }
}

/**
 * The light page (Engine::draw_light, EngineLight.cpp): its icon and value on the left, a slider upright in the
 * middle -- the brightness, the colour temperature on a warm-to-cold track -- or the colour wheel, the views as tiles
 * on the right, on / off bottom left (in the colour view: the colour chosen there).
 */
@Composable
fun LightPage(c: Ctx, page: JsonObject) {
    val g = LocalGeo.current
    val t = c.theme
    val bright = obj(page, "brightness"); val ct = obj(page, "color_temperature"); val colour = obj(page, "color"); val sw = obj(page, "switch")
    val ctItem = str(ct, "item")
    LaunchedEffect(ctItem) { if (ctItem.isNotEmpty()) ScreenItems.askMeta(ctItem, "") }
    val views = listOf(true, ct != null, colour != null)
    var view by remember(str(page, "id")) { mutableIntStateOf(0) }
    if (!views[view]) view = 0
    val bri = c.stateOf(bright)
    val col = hsb(c.stateOf(colour)?.state)
    // a colour picked while the light was off: it is switched on, the colour follows at the brightness it comes back with
    var afterOn by remember(str(page, "id")) { mutableStateOf<Triple<Int, Int, Long>?>(null) }
    val level = bri?.numeric?.roundToInt() ?: col?.third?.roundToInt() ?: 0
    val lit = if (sw != null) c.on(sw) else (bri?.numeric ?: 0.0) > 0
    LaunchedEffect(lit, level, col?.third, afterOn) {
        val (hue, sat, until) = afterOn ?: return@LaunchedEffect
        val b = col?.third?.takeIf { it > 0 }?.roundToInt() ?: level
        if (lit && b > 0) {
            afterOn = null
            str(colour, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, "$hue,$sat,$b") }
        } else { kotlinx.coroutines.delay((until - System.currentTimeMillis()).coerceAtLeast(0)); afterOn = null }   // it did not come on
    }
    // the colour temperature's unit and ends (Engine::colour_temp)
    val cts = c.stateOf(ct)
    val unit = str(page, "unit").takeIf { it in listOf("kelvin", "mired", "percent") } ?: if (cts?.unit == "K") "kelvin" else "percent"
    val limits = ScreenItems.metas["$ctItem|"]
    val lo = num(page, "min") ?: limits?.min ?: when (unit) { "kelvin" -> 2000.0; "mired" -> 153.0; else -> 0.0 }
    val hi = num(page, "max") ?: limits?.max ?: when (unit) { "kelvin" -> 6500.0; "mired" -> 500.0; else -> 100.0 }
    val warmHigh = (unit == "mired") != flag(page, "reverse")
    fun tempSlider(): Int {
        val n = cts?.numeric ?: return 0
        val v = (((n - lo) / maxOf(1e-9, hi - lo)) * 100).roundToInt().coerceIn(0, 100)
        return if (warmHigh) 100 - v else v
    }
    fun tempAt(v: Int): Pair<String, String> {
        val share = (if (warmHigh) 100 - v else v) / 100.0
        val x = Math.round(lo + (hi - lo) * share)
        return when (unit) {
            "kelvin" -> "$x K" to "$x${if (cts?.unit == "K") " K" else ""}"
            "mired" -> "${if (x > 0) Math.round(1e6 / x / 10) * 10 else 0} K" to "$x"
            else -> "$x %" to "$x"
        }
    }
    // the finger's value while it is on a slider (and a moment after): the item's echo does not move it back
    var held by remember { mutableIntStateOf(-1) }
    var heldUntil by remember { mutableLongStateOf(0L) }
    var sentAt by remember { mutableLongStateOf(0L) }
    val now = System.currentTimeMillis()
    val holding = held >= 0 && (heldUntil == Long.MAX_VALUE || now < heldUntil)
    val sliderValue = if (holding) held else if (view == 0) level.coerceIn(0, 100) else tempSlider()
    val value = when (view) {
        0 -> if (bri?.numeric != null && !bri.undefined || col != null) "$sliderValue %" else c.lang.undefined
        1 -> if (cts != null) tempAt(sliderValue).first else ""
        else -> ""
    }
    fun send(v: Int, done: Boolean) {
        val tnow = System.currentTimeMillis()
        if (!done && (!(page["live"] as? JsonPrimitive)?.content.let { it == null || it == "true" } || tnow - sentAt < SLIDE_MS)) return
        sentAt = tnow
        if (view == 0) str(bright, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, v.toString()) }
        else ctItem.takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, tempAt(v).second) }
    }
    fun power() {
        val item = str(if (sw != null) sw else bright, "item")
        if (item.isNotEmpty()) ScreenItems.command(item, if (lit) "OFF" else "ON")
    }
    // no taller than 280 design px (the ESP32's 258; the Gen2's square screen without home's buttons: not its whole
    // height), the block then in the middle of the room under the title; the views beside the slider a tile's gap apart
    // upright (the ESP32's US design): the icon and the value at the top left, the slider in the middle up to 300 px
    // tall, a row of tiles at the bottom -- on / off, then the views -- centred
    val up = g.upright
    val tile = if (up) minOf(g.px(82f), (g.w - g.px(24f) - 3 * g.px(10f)) / 4) else g.px(82f)
    val tilesY = g.h - g.px(20f) - tile
    val room0 = g.px(48f); val room1 = if (up) tilesY - g.px(20f) else g.h - g.px(14f)
    val tall = minOf(room1 - room0, g.px(if (up) 300f else 280f))
    val top = room0 + (room1 - room0 - tall) / 2; val bottom = top + tall
    val sideX = g.w - g.px(12f) - tile
    val gapY = ((bottom - top) - 3 * tile) / 2
    val anyView = views[1] || views[2]
    // upright: the tiles' row (on / off first), centred, 10 px apart
    val rowN = 1 + (if (anyView) (0 until 3).count { views[it] } else 0)
    val rowX0 = (g.w - rowN * tile - (rowN - 1) * g.px(10f)) / 2
    fun rowX(k: Int) = rowX0 + k * (tile + g.px(10f))
    Box(Modifier.fillMaxSize()) {
        // the icon and the value on the left, the on / off tile under them
        val cx = g.px(12f) + g.px(82f) / 2
        val iconY = if (up) g.px(48f) + g.px(30f) else top + tile / 2
        IconAt(c.design.glyph(str(page, "icon", "lightbulb")), cx, iconY, Fonts.ICON32, (if (lit) t.accent else t.dim).color())
        if (value.isNotEmpty()) TextMid(value, cx, iconY + g.px(38f), Fonts.TEXT[3], t.text.color(), Align.CENTER, maxWidth = g.px(102f))
        val powerX = if (up) rowX(0) else g.px(12f)
        val powerY = if (up) tilesY else bottom - tile
        if (view != 2) SideTile(c, powerX, powerY, tile, c.design.glyph("power"), if (lit) c.lang.on else c.lang.off, lit) { power() }
        else col?.let { (h, s, _) ->
            val r = g.px(26f)
            Box(Modifier.offset { IntOffset((powerX + tile / 2 - r).roundToInt(), (powerY + tile / 2 - r).roundToInt()) }.size(g.dpOf(2 * r), g.dpOf(2 * r))
                .background(Color.White, CircleShape).padding(g.dp(2f)).background(hsv(h, s), CircleShape))
        }
        // the views on the right (upright: in the row after on / off), with more than the brightness to choose from
        if (anyView) {
            val icons = listOf("brightness-6", "thermometer", "palette")
            val names = c.lang.list("light_views").ifEmpty { listOf("Bright", "Warmth", "Colour") }
            var n = 0
            for (k in 0 until 3) if (views[k]) {
                n++
                if (up) SideTile(c, rowX(n), tilesY, tile, c.design.glyph(icons[k]), names.getOrElse(k) { "" }, k == view) { view = k; held = -1 }
                else SideTile(c, sideX, top + k * (tile + gapY), tile, c.design.glyph(icons[k]), names.getOrElse(k) { "" }, k == view) { view = k; held = -1 }
            }
        }
        // the slider in the middle, or the colour wheel
        val sw2 = g.px(if (up) 120f else 110f)
        val sx = g.w / 2 - sw2 / 2
        if (view == 2) {
            val d = if (up) minOf(g.w - g.px(24f), bottom - top) else minOf(g.px(250f) * 1.15f, sideX - g.px(12f) - tile - g.px(24f), bottom - top)
            val wx = g.w / 2 - d / 2; val wy = (top + bottom) / 2 - d / 2
            var mark by remember { mutableStateOf<Pair<Double, Double>?>(null) }
            var markUntil by remember { mutableLongStateOf(0L) }
            val shown = if (mark != null && now < markUntil) mark else col?.let { it.first to it.second }
            fun pick(o: Offset, done: Boolean) {
                val dx = o.x - d / 2; val dy = o.y - d / 2
                val r = sqrt(dx * dx + dy * dy) / (d / 2)
                if (r > 1.05f) return
                val hue = ((Math.toDegrees(atan2(-dy, dx).toDouble()) + 360) % 360).roundToInt() % 360
                val sat = (minOf(r, 1f) * 100).roundToInt()
                mark = hue.toDouble() to sat.toDouble(); markUntil = System.currentTimeMillis() + 1500
                val item = str(colour, "item").ifEmpty { return }
                val b = col?.third ?: 0.0
                if (!lit || b <= 0) {
                    if (done) {
                        val asked = afterOn != null
                        afterOn = Triple(hue, sat, System.currentTimeMillis() + 5000)
                        if (!asked && !lit) power()
                    }
                    return
                }
                val tnow = System.currentTimeMillis()
                if (done || tnow - sentAt >= SLIDE_MS) { sentAt = tnow; ScreenItems.command(item, "$hue,$sat,${b.roundToInt()}") }
            }
            // the gestures run on while the light changes: with what is known now, not as the view opened
            val pickNow by rememberUpdatedState(::pick)
            val last = remember { arrayOf(Offset.Zero) }
            Canvas(Modifier.offset { IntOffset(wx.roundToInt(), wy.roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
                .pointerInput(Unit) { detectTapGestures { pickNow(it, true) } }
                .pointerInput(Unit) { detectDragGestures(onDragStart = { last[0] = it }, onDragEnd = { pickNow(last[0], true) }) { ch, _ -> last[0] = ch.position; pickNow(ch.position, false) } }) {
                // the hue around (0 deg to the right, counter-clockwise), the saturation from the middle outwards
                val hues = (0..12).map { hsv(-it * 30.0, 100.0) }
                drawCircle(Brush.sweepGradient(hues), radius = size.minDimension / 2)
                drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f))), radius = size.minDimension / 2)
                shown?.let { (h, s) ->
                    val reach = size.minDimension / 2 - 12 * g.s
                    val a = Math.toRadians(h)
                    val p = Offset((size.width / 2 + cos(a) * reach * s / 100).toFloat(), (size.height / 2 - sin(a) * reach * s / 100).toFloat())
                    drawCircle(Color(0xFF202020), 11 * g.s, p)
                    drawCircle(Color.White, 9 * g.s, p)
                    drawCircle(hsv(h, s), 6 * g.s, p)
                }
            }
        } else {
            val track = if (view == 0) Brush.verticalGradient(listOf(SLIDER_OFF, SLIDER_OFF))
                else Brush.verticalGradient(listOf(Color(200, 220, 255), Color(255, 236, 210), Color(255, 147, 41)))
            val fill = if (lit) t.accent.color() else Color(0xFF7A7A7A)
            val shownValue by animateFloatAsState(sliderValue / 100f, tween(if (holding) 0 else 250), label = "slider")
            val h = bottom - top
            val sendNow by rememberUpdatedState(::send)
            fun at(y: Float) = ((1 - (y / h)) * 100).roundToInt().coerceIn(0, 100)
            Box(Modifier.offset { IntOffset(sx.roundToInt(), top.roundToInt()) }.size(g.dpOf(sw2), g.dpOf(h))
                .background(track)
                .pointerInput(view) {
                    detectDragGestures(
                        onDragStart = { o -> held = at(o.y); heldUntil = Long.MAX_VALUE },
                        onDragEnd = { sendNow(held, true); heldUntil = System.currentTimeMillis() + 2500 },
                        onDragCancel = { heldUntil = 0 },
                    ) { ch, _ -> held = at(ch.position.y); sendNow(held, false) }
                }
                .pointerInput(view) { detectTapGestures { o -> held = at(o.y); heldUntil = System.currentTimeMillis() + 2500; sendNow(held, true) } }) {
                val handle = g.px(14f)
                val y = h * (1 - shownValue)
                if (view == 0) Box(Modifier.offset { IntOffset(0, y.roundToInt()) }.size(g.dpOf(sw2), g.dpOf(h - y)).background(fill))
                Box(Modifier.offset { IntOffset(0, (y - handle / 2).roundToInt().coerceIn(0, (h - handle).roundToInt())) }.size(g.dpOf(sw2), g.dpOf(handle)).background(Color.White))
            }
        }
    }
}

