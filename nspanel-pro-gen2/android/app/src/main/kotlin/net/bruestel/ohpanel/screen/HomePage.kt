package net.bruestel.ohpanel.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.slot
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

/**
 * Home (Engine::draw_home, EngineHome.cpp; its places boards/nspanel/nextion/layout_eu.py): the status icons along
 * the top; on the left the weather -- its picture, the temperature outside, today's low and high --, two value rows,
 * two info lines; on the right the clock, the date, the shortcuts in three rows of four; the relays' labels at the
 * bottom (a panel with relays). Each block as the design has it, the blocks spread down a taller screen.
 */
@Composable
fun HomePage(c: Ctx, relays: List<Boolean>, open: (String) -> Unit, relayPressed: (Int, Press) -> Unit) {
    val g = LocalGeo.current
    val h = obj(c.config, "home")
    val t = c.theme
    // x and y as the ESP32's design has them, scaled; the room a taller screen has besides goes, in three equal
    // parts, between the status row and the weather and clock, between those and the values, info lines and
    // shortcuts, and between those and the relays at the bottom -- each group stays as the design draws it
    // the room the relays take at the bottom by how they show (home.relay_style): the ESP32's label and bar keep
    // its design's (the whole 320 px); buttons their height and a margin; none (or no relays) nothing -- what is above
    // ends that much higher, the rest spread between the parts above as before
    val style = str(h, "relay_style", "label")
    val shownRelays = relays.isNotEmpty() && style != "none"
    val extra = when {
        !shownRelays && style == "none" || relays.isEmpty() -> g.h - g.px(12f) - g.px(280f)
        style == "label" -> g.h - 320f * g.s
        else -> g.h - relayBand(style, g) - g.px(280f)
    }.coerceAtLeast(0f)
    // a screen wider than the design (the first generation's 16:9): the left column stays left, the right one goes to
    // the right edge, the middle to the middle -- as y() spreads the blocks down a taller one
    val extraX = (g.w - g.px(450f)).coerceAtLeast(0f)
    fun x(v: Float) = g.px(v) + when {
        v < 150f -> 0f
        v <= 300f -> extraX / 2
        else -> extraX
    }
    fun y(anchor: Float, inside: Float = anchor) = inside * g.s + when {
        anchor < 30f -> 0f
        anchor < 155f -> extra / 3
        else -> extra * 2 / 3
    }
    if (str(h, "style") == "clock") return Box(Modifier.fillMaxSize()) {
        StatusRow(c, h)
        ClockStyle(c, h, ::x, ::y, open)
        if (relays.isNotEmpty()) Relays(c, h, relays, relayPressed)
    }
    Box(Modifier.fillMaxSize()) {
        StatusRow(c, h)
        Weather(c, h, ::x, ::y, open)
        Clock(c, h, ::x, ::y, open)
        ValueRows(c, h, ::x, ::y)
        InfoLines(c, h, ::x, ::y)
        Shortcuts(c, h, ::x, ::y, open)
        if (relays.isNotEmpty()) Relays(c, h, relays, relayPressed)
    }
}

/** A touch area at screen px. */
@Composable
fun BoxScope.Hotspot(left: Float, top: Float, w: Float, h: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick))
}

@Composable
private fun BoxScope.StatusRow(c: Ctx, h: JsonObject?) {
    val g = LocalGeo.current
    for (i in 0 until 10) {
        val s = slot(h, "status_icons", i) ?: continue
        if (!c.shown(s)) continue
        Indicator(c, s, g.px(13f + 29 * i + 12.5f), g.px(17.5f), Fonts.ICON24, c.color(s, "color", c.theme.text))
    }
}

/** An indicator's icon: its frames in turn, blinking, its rule's colour (Engine::show_icon). */
@Composable
fun BoxScope.Indicator(c: Ctx, ref: JsonObject, cx: Float, cy: Float, em: Float, colour: Int) {
    val style = c.styleOf(ref)
    val (frames, interval) = c.frames(ref, style)
    val frame = if (frames.size < 2) 0 else frameNow(frames.size, interval)
    IconAt(frames.getOrElse(frame) { "" }, cx, cy, em, (style.color ?: colour).color())
}

@Composable
private fun BoxScope.Weather(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit) {
    val g = LocalGeo.current
    val a = 36f   // the block from the weather picture down to today's low and high
    val weather = obj(h, "weather_icon")
    if (weather != null && has(weather, "item")) {
        val name = c.design.weatherIcon(str(weather, "codes"), c.stateOf(weather)?.takeIf { !it.undefined }?.state)
        // as the ESP32's: cut to what it draws, filling the 116 px place, standing on its bottom 2 px above the edge
        WeatherIcon(c, name, x(12f), y(a, a), g.px(116f), g.px(116f), g.px(2f), bottom = true)
        val page = str(h, "weather_page")
        if (page.isNotEmpty()) Hotspot(x(12f), y(a, a), g.px(116f), g.px(116f)) { open(page) }
    }
    // the temperature outside, large beside the picture: "17°" as weather apps write it, another unit small after it
    obj(h, "outdoor_temperature")?.takeIf { has(it, "item") }?.let { ref ->
        val (number, unit) = c.numberAndUnit(ref)
        val text = if (unit.startsWith("°")) "$number°" else number
        TextAt(text, x(142f), y(a, 121f), Fonts.TEXT[5], c.theme.text.color())
        if (unit.isNotEmpty() && !unit.startsWith("°")) {
            val w = measure(text, Fonts.TEXT[5])
            TextAt(unit, x(142f) + w + g.px(2f), y(a, 121f) - g.px(Fonts.TEXT[5] * Fonts.CAP) + g.px(Fonts.TEXT[2] * Fonts.CAP), Fonts.TEXT[2], c.theme.dim.color())
        }
    }
    // today's high and low under it, the high first as on the weather page (ESP32 0.28.0, forum #182): "↑22° ↓9°",
    // the thin arrows; a low alone in front
    val lo = obj(h, "outdoor_low")?.takeIf { has(it, "item") }
    val hi = obj(h, "outdoor_high")?.takeIf { has(it, "item") }
    fun deg(ref: JsonObject): String { val (n, u) = c.numberAndUnit(ref); return n + if (u.startsWith("°")) "°" else if (u.isEmpty()) "" else " $u" }
    var at = x(138f)
    val base = y(a, 150f)
    val arrowCy = y(a, 142f)
    for ((ref, arrow) in listOf(hi to "arrow-up-thin", lo to "arrow-down-thin")) {
        ref ?: continue
        IconAt(c.design.glyph(arrow).ifEmpty { c.design.glyph(arrow.removeSuffix("-thin")) }, at + g.px(12f), arrowCy, Fonts.ICON24, c.theme.dim.color())
        at += g.px(24f)
        val text = deg(ref)
        TextAt(text, at, base, Fonts.TEXT[2], c.theme.dim.color())
        at += measure(text, Fonts.TEXT[2]) + g.px(4f)
    }
}

@Composable
private fun BoxScope.Clock(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit) {
    val g = LocalGeo.current
    val a = 39f
    val right = x(438f)
    val ampm = "%p" in c.formats.timeFormat
    val time = Format.time(c.formats.timeFormat.replace("%p", "").trimEnd(), c.now, c.lang)
    TextAt(time, right, y(a, 99f), Fonts.TEXT[6], c.theme.text.color(), Align.END)
    if (ampm) TextAt(Format.time("%p", c.now, c.lang), right, y(a, 47f), Fonts.TEXT[2], c.theme.text.color(), Align.END)
    // the date in 26 px, else 22 or 18 to fit its 165 px, else cut
    val date = Format.time(c.formats.dateFormat, c.now, c.lang)
    val em = listOf(Fonts.TEXT[3], Fonts.TEXT[2], Fonts.TEXT[1]).firstOrNull { measure(date, it) <= g.px(165f) } ?: Fonts.TEXT[1]
    TextAt(date, right, y(a, 128f), em, c.theme.dim.color(), Align.END, maxWidth = g.px(165f))
    val page = str(h, "clock_page")
    if (page.isNotEmpty()) Hotspot(right - g.px(165f), y(a, a), g.px(165f), y(a, 134f) - y(a, a)) { open(page) }
}

@Composable
private fun BoxScope.ValueRows(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 160f
    for (i in 0 until 2) {
        var v = slot(h, "values", i)
        val legacy = v == null && i == 0 && has(h, "indoor_temperature")
        if (legacy) v = obj(h, "indoor_temperature")
        v ?: continue
        val cy = y(a, if (i == 0) 174f else 203f)
        val style = c.styleOf(v)
        val iconColour = style.iconColor ?: if (has(v, "color")) c.color(v, "color", c.theme.dim) else c.theme.dim
        val icon = when { style.icon.isNotEmpty() -> c.design.glyph(style.icon); legacy -> c.design.glyph("home-thermometer-outline"); else -> c.glyph(v) }
        val blinkOff = style.blink > 0 && frameNow(2, style.blink.coerceIn(200, 2000)) == 1
        if (!blinkOff) IconAt(icon, x(23.5f), cy, Fonts.ICON32, iconColour.color())
        val (number, unit) = c.numberAndUnit(v, style)
        if (!blinkOff) {
            TextMid(number, x(40f), cy, Fonts.TEXT[3], (style.color ?: c.theme.text).color())
            if (unit.isNotEmpty()) {
                val capTop = cy - g.px(Fonts.TEXT[3] * Fonts.CAP) / 2
                TextAt(unit, x(40f) + measure(number, Fonts.TEXT[3]) + g.px(3f), capTop + g.px(Fonts.TEXT[1] * Fonts.CAP), Fonts.TEXT[1], (style.color ?: c.theme.dim).color())
            }
        }
    }
}

@Composable
private fun BoxScope.InfoLines(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 230f
    for (line in 0 until 2) {
        val l = slot(h, "info", line) ?: continue
        val cy = y(a, if (line == 0) 240.5f else 264.5f)
        val left = obj(l, "left"); val main = obj(l, "main"); val right = obj(l, "right")
        // the left field: a text or an icon, on a badge (a rounded box in its colour) when it has one
        if (left != null) {
            val style = c.styleOf(left)
            val icon = has(left, "icon")
            val value = if (icon) c.glyph(left) else c.valueOf(left, style)
            if (value.isNotEmpty()) {
                val bg = c.theme.color(str(left, "bg").ifEmpty { null })
                if (bg != null) Box(Modifier.offset { IntOffset(x(12f).roundToInt(), (cy - g.px(11f)).roundToInt()) }
                    .size(g.dp(26f), g.dp(22f)).background(bg.color(), RoundedCornerShape(g.dp(5f))))
                val fg = style.color ?: if (has(left, "color")) c.color(left, "color", c.theme.text) else if (bg != null) 0xFFFFFFFF.toInt() else c.theme.text
                if (icon) IconAt(value, x(25f), cy, Fonts.ICON24, fg.color())
                else TextMid(value, x(25f), cy, Fonts.TEXT[1], fg.color(), Align.CENTER, maxWidth = g.px(if (bg != null) 24f else 30f))
            }
        }
        val rightStyle = c.styleOf(right)
        val rightValue = c.valueOf(right, rightStyle)
        val mainStyle = c.styleOf(main)
        val mainValue = c.valueOf(main, mainStyle)
        val mainEnd = if (rightValue.isEmpty()) 256f else 174f
        TextMid(mainValue, x(44f), cy, Fonts.TEXT[1], (mainStyle.color ?: c.color(main, "color", c.theme.text)).color(), maxWidth = x(mainEnd) - x(44f))
        if (rightValue.isNotEmpty())
            TextMid(rightValue, x(219f), cy, Fonts.TEXT[1], (rightStyle.color ?: c.color(right, "color", c.theme.dim)).color(), Align.CENTER, maxWidth = g.px(74f))
    }
}

@Composable
private fun BoxScope.Shortcuts(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit) {
    val g = LocalGeo.current
    val a = 152f
    for (i in 0 until 12) {
        val s = slot(h, "shortcuts", i) ?: continue
        if (!c.shown(s)) continue
        val row = i / 4; val col = i % 4
        val left = 439f - 35f - (3 - col) * 47f
        val top = y(160f, 152f + 44f * row)
        Indicator(c, s, x(left + 17.5f), top + g.px(17.5f), Fonts.ICON32, c.color(s, "color", c.theme.text))
        val page = str(s, "open")
        if (page.isNotEmpty()) Hotspot(x(left) - g.px(6f), top - g.px(4f), g.px(47f), g.px(44f)) { open(page) }
    }
}

/**
 * Home's clock style (home.style "clock", ohpanel_hmi.py home_clock_page, layout CLOCK_BIG*): the clock large across
 * the width, AM/PM after it; under it the date ending left of the middle, the weather icon and the temperature right
 * of it; a row of shortcuts under that, centred (the first ones configured, 7 at most).
 */
@Composable
private fun BoxScope.ClockStyle(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit) {
    val g = LocalGeo.current
    val mid = x(225f)
    val ampm = "%p" in c.formats.timeFormat
    val time = Format.time(c.formats.timeFormat.replace("%p", "").trimEnd(), c.now, c.lang)
    // Ubuntu at 144 px, its baseline 106 px into its 110 px cell at y 32
    TextAt(time, mid, y(36f, 138f), 144f, c.theme.text.color(), Align.CENTER)
    if (ampm) TextAt(Format.time("%p", c.now, c.lang), mid + measure(time, 144f) / 2 + g.px(6f), y(36f, 66f), Fonts.TEXT[2], c.theme.text.color())
    val date = Format.time(c.formats.dateFormat, c.now, c.lang)
    TextMid(date, mid - g.px(8f), y(36f, 165f), Fonts.TEXT[3], c.theme.dim.color(), Align.END, maxWidth = mid - g.px(20f))
    val page = str(h, "clock_page")
    if (page.isNotEmpty()) Hotspot(x(12f), y(36f, 32f), g.w - x(24f), y(36f, 180f) - y(36f, 32f)) { open(page) }
    obj(h, "weather_icon")?.takeIf { has(it, "item") }?.let { w ->
        val name = c.design.weatherIcon(str(w, "codes"), c.stateOf(w)?.takeIf { !it.undefined }?.state)
        IconAt(c.design.glyph(weatherGlyph(name)), mid + g.px(16f + 17.5f), y(36f, 164.5f), Fonts.ICON32, c.theme.text.color())
    }
    obj(h, "outdoor_temperature")?.takeIf { has(it, "item") }?.let { ref ->
        val (n, u) = c.numberAndUnit(ref)
        TextMid(if (u.startsWith("°")) "$n°" else if (u.isEmpty()) n else "$n $u", mid + g.px(56f), y(36f, 165f), Fonts.TEXT[3], c.theme.text.color(), maxWidth = g.px(96f) * 1.2f)
    }
    // the shortcuts in one row: the first ones configured, centred, 56 px apart
    val shown = (0 until 12).mapNotNull { i -> slot(h, "shortcuts", i)?.let { i to it } }.take(7)
    shown.forEachIndexed { k, (_, s) ->
        if (!c.shown(s)) return@forEachIndexed
        val cx = mid + (k - (shown.size - 1) / 2f) * g.px(56f)
        val cy = y(160f, 206f + 17.5f)
        Indicator(c, s, cx, cy, Fonts.ICON32, c.color(s, "color", c.theme.text))
        val p = str(s, "open")
        if (p.isNotEmpty()) Hotspot(cx - g.px(26f), cy - g.px(24f), g.px(52f), g.px(48f)) { open(p) }
    }
}

/** A Meteocons name as an MDI weather icon (Engine::weather_glyph): the clock style's small icon. */
fun weatherGlyph(name: String): String {
    fun has(p: String) = p in name
    val night = has("night"); val partly = has("partly")
    return when {
        name.isEmpty() || name == "not-available" -> "weather-cloudy-alert"
        has("thunderstorms") -> if (has("rain")) "weather-lightning-rainy" else "weather-lightning"
        has("tornado") -> "weather-tornado"
        has("hurricane") -> "weather-hurricane"
        has("hail") -> "weather-hail"
        has("sleet") -> "weather-snowy-rainy"
        has("snow") -> if (partly) "weather-partly-snowy" else "weather-snowy"
        has("rain") -> if (partly) "weather-partly-rainy" else "weather-pouring"
        has("drizzle") -> if (partly) "weather-partly-rainy" else "weather-rainy"
        has("fog") || has("mist") -> "weather-fog"
        has("haze") || has("smoke") -> "weather-hazy"
        has("dust") -> "weather-dust"
        has("wind") -> "weather-windy"
        partly -> if (night) "weather-night-partly-cloudy" else "weather-partly-cloudy"
        has("cloudy") || has("overcast") -> "weather-cloudy"
        has("clear") -> if (night) "weather-night" else "weather-sunny"
        else -> "weather-cloudy"
    }
}

/** The relays' labels and their bars at the bottom (the accent while on): touched, as the ESP32's buttons pressed. */
@Composable
private fun BoxScope.Relays(c: Ctx, h: JsonObject?, relays: List<Boolean>, pressed: (Int, Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    // how they show (home.relay_style, the NSPanel Pro's own): the ESP32's label and bar, or buttons to touch, or nothing
    val style = str(h, "relay_style", "label")
    if (style == "none") return
    for (i in 0 until minOf(2, relays.size)) {
        // a relay without an entry: shown only as a button (a label and a bar for nothing configured mean nothing)
        val r = slot(h, "relays", i) ?: if (style == "label") continue else JsonObject(emptyMap())
        if (flag(r, "hidden")) continue
        val own = obj(r, "relay") != null || (r["relay"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "false"
        val actual = if (has(r, "item") && own) c.on(r) else relays.getOrElse(i) { false }
        // what a press asked for, at once: until the relay or its item says so, or for EXPECT_MS at most
        val expect = ScreenItems.expected[i]
        LaunchedEffect(expect.value, actual) {
            val e = expect.value ?: return@LaunchedEffect
            if (e != actual) delay(ScreenItems.EXPECT_MS)
            expect.value = null
        }
        val on = expect.value ?: actual
        // its label: from an item's state where it has one (ESP32 0.28.0 "text"), else its own
        val fixed = str(r, "label").ifEmpty { if (style == "label") "" else "${i + 1}" }
        val textRef = obj(r, "text")
        val label = c.stateOf(textRef)?.takeIf { !it.undefined && it.state.isNotEmpty() }?.let { c.valueOf(textRef) }?.ifEmpty { null } ?: fixed
        // taps counted where a double or triple does something, or is told (events: DOUBLE, TRIPLE)
        val wantsMore = has(r, "double") || has(r, "triple") || has(r, "events")
        if (style == "label") {
            val cx = g.px(if (i == 0) 107f else 348f)
            val top = g.h - g.px(37f)
            TextMid(label, cx, top + g.px(10f), Fonts.TEXT[1], (if (i == 0) t.text else t.dim).color(), Align.CENTER, maxWidth = g.px(120f))
            val bar by animateColorAsState((if (on) t.accent else t.tile).color(), tween(250), label = "relay")
            Box(Modifier.offset { IntOffset((cx - g.px(60f)).roundToInt(), (top + g.px(24f)).roundToInt()) }.size(g.dp(120f), g.dp(3f)).background(bar))
            Box(Modifier.offset { IntOffset((cx - g.px(70f)).roundToInt(), (top - g.px(14f)).roundToInt()) }.size(g.dp(140f), g.dp(48f))
                .buttonPresses(wantsMore, remember { MutableInteractionSource() }) { pressed(i, it) })
            continue
        }
        val margin = g.px(12f); val gap = g.px(12f)
        val w = (g.w - 2 * margin - gap) / 2
        val bh = relayButtonHeight(style, g)
        val x = margin + i * (w + gap)
        val y = g.h - g.px(12f) - bh
        RelayButton(c, style, x, y, w, bh, label, c.design.glyph(str(r, "icon", "power")), on, wantsMore) { pressed(i, it) }
    }
}

/** A relay button's height by its look (pills and switches 60 design px, tiles 72). */
private fun relayButtonHeight(style: String, g: Geo) = g.px(if (style == "tiles") 72f else 60f)

/** What the relay buttons take at the bottom: their height and the margins round them. */
private fun relayBand(style: String, g: Geo) = relayButtonHeight(style, g) + 2 * g.px(12f)

/** A relay as a button on home: a pill, a tile (its state under its name) or a row with a switch; lit while on. */
@Composable
private fun BoxScope.RelayButton(c: Ctx, style: String, x: Float, y: Float, w: Float, h: Float, label: String, glyph: String, on: Boolean,
                                  wantsMore: Boolean, pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press = remember { MutableInteractionSource() }
    val held by press.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (held) 0.95f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 600f), label = "relay")
    val anim = tween<Color>(220)
    val bg by animateColorAsState(when {
        style == "pills" && on -> t.accent.color()
        style == "tiles" && on -> t.tileOn.color()
        else -> t.tile.color().copy(alpha = 0.92f)
    }, anim, label = "relay")
    val ink by animateColorAsState(when {
        style == "pills" && on -> Color.White
        style == "tiles" && on -> t.tileOnText.color()
        else -> t.tileText.color()
    }, anim, label = "relay")
    val iconInk by animateColorAsState(when {
        style == "pills" && on -> Color.White
        on -> t.litIcon(t.accent).color()
        else -> t.dim.color()
    }, anim, label = "relay")
    val shape = if (style == "pills") RoundedCornerShape(50) else RoundedCornerShape(g.dp(14f))
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .clip(shape).background(bg)
        .then(if (t.ring && on && style != "pills") Modifier.border(g.dp(3f), t.accent.color(), shape) else Modifier)
        .buttonPresses(wantsMore, press, pressed)) {
        when (style) {
            "pills" -> {
                // the icon and the label together in the middle, inside the round ends (their radius each side)
                val room = w - h - g.px(32f)
                // a size smaller where it does not fit, only then cut (as the ESP32 fits a pill's label)
                val em = if (measure(label, Fonts.TEXT[3]) <= room) Fonts.TEXT[3] else Fonts.TEXT[2]
                val lw = measure(label, em).coerceAtMost(room)
                val x0 = (w - (g.px(32f) + lw)) / 2
                IconAt(glyph, x0 + g.px(13f), h / 2, Fonts.ICON32, iconInk)
                TextMid(label, x0 + g.px(32f), h / 2, em, ink, maxWidth = room)
            }
            "tiles" -> {
                IconAt(glyph, g.px(32f), h / 2, Fonts.ICON48, iconInk)
                TextMid(if (on) c.lang.on else c.lang.off, g.px(62f), h / 2 - g.px(12f), Fonts.TEXT[1], ink.copy(alpha = 0.7f), maxWidth = w - g.px(64f))
                TextMid(label, g.px(62f), h / 2 + g.px(11f), Fonts.TEXT[3], ink, maxWidth = w - g.px(64f))
            }
            else -> {   // a row: the icon, the name, a switch at its end
                IconAt(glyph, g.px(26f), h / 2, Fonts.ICON32, iconInk)
                val sw = g.px(52f); val sh = g.px(30f)
                TextMid(label, g.px(50f), h / 2, Fonts.TEXT[3], ink, maxWidth = w - g.px(50f) - sw - g.px(16f))
                val knob by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f,
                    androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 500f), label = "knob")
                val track by animateColorAsState(if (on) t.accent.color() else t.track.color(), anim, label = "track")
                val sx = w - g.px(12f) - sw; val sy = (h - sh) / 2
                Box(Modifier.offset { IntOffset(sx.roundToInt(), sy.roundToInt()) }.size(g.dpOf(sw), g.dpOf(sh)).background(track, RoundedCornerShape(50)))
                val k = sh - g.px(6f)
                Box(Modifier.offset { IntOffset((sx + g.px(3f) + (sw - k - g.px(6f)) * knob).roundToInt(), (sy + g.px(3f)).roundToInt()) }
                    .size(g.dpOf(k), g.dpOf(k)).background(Color.White, CircleShape))
            }
        }
    }
}

/** A text's width in screen px at a font's em. */
@Composable
fun measure(text: String, em: Float): Float {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return 0f
    val m: TextMeasurer = rememberTextMeasurer(16)
    return m.measure(text, TextStyle(fontSize = g.sp(em), fontFamily = design.ubuntu), softWrap = false, maxLines = 1).size.width.toFloat()
}

