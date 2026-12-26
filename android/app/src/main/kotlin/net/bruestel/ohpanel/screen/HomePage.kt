package net.bruestel.ohpanel.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.slot
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

/**
 * Home (Engine::draw_home, EngineHome.cpp; its places esp32/boards/nspanel/nextion/layout_eu.py): the status icons along
 * the top; on the left the weather -- its picture, the temperature outside, today's low and high --, two value rows,
 * two info lines; on the right the clock, the date, the shortcuts in three rows of four; the relays' labels at the
 * bottom (a panel with relays). Each block as the design has it, the blocks spread down a taller screen.
 */
/** Whether any of home's buttons shows (one not set "hidden"): else no room kept for them -- the preview's edit mode
 *  too (the editor offers the hidden ones under it, not in their place). */
private fun anyShown(c: Ctx, relays: List<Boolean>): Boolean {
    val h = obj(c.config, "home")
    // a button without an entry: drawn only on a panel with relays, as a button (Relays)
    val bare = ScreenItems.hasRelays && str(h, "relay_style", "glass") != "label"
    return relays.indices.any { slot(h, "relays", it)?.let { r -> !flag(r, "hidden") } ?: bare }
}

@Composable
fun HomePage(c: Ctx, relays: List<Boolean>, open: (String) -> Unit, relayPressed: (Int, Press) -> Unit) {
    // a screen too low for the design and the buttons under it (the first generation's 16:9, 320 design px high, the
    // design 280 and a button's band up to 108): all of home drawn smaller, as much as leaves them room
    val g = LocalGeo.current
    val style = str(obj(c.config, "home"), "relay_style", "glass")
    // on every page (home.relays_on "all"): the screen draws them, standing while the row moves, at its own scale;
    // home keeps their room
    val sticky = buttonsRoom(c, relays, g)
    // an upright screen (the first generation turned): the ESP32 US design's home, 320 px wide (layout_us.py)
    if (g.upright && str(obj(c.config, "home"), "style") != "clock") {
        val hc = obj(c.config, "home")
        // the relays' room at the bottom, in design px where home draws them itself; on every page ([sticky]) they are
        // drawn at the 450's scale: as many screen px as they take there
        val band = when {
            sticky > 0f -> 0f
            !anyShown(c, relays) || style == "none" -> 28f
            style == "label" -> 48f
            else -> relayBand(hc, g) / g.s
        }
        val ps = minOf(g.w / 320f, (g.h - sticky) / (PORTRAIT_BOTTOM + band))
        CompositionLocalProvider(LocalGeo provides g.part(scale = ps)) { PortraitHome(c, relays, sticky, sticky + band * ps, open, relayPressed) }
        return
    }
    // the large clock's parts end higher (its shortcuts' row at 241): it needs less of the height, its clock as large
    // as the room allows
    val design = if (str(obj(c.config, "home"), "style") == "clock") 248f else 280f
    val fit = when {
        sticky > 0f -> minOf(g.s, (g.h - sticky) / design)
        !anyShown(c, relays) || style == "none" || style == "label" -> g.s
        else -> minOf(g.s, g.h / (design + relayBand(obj(c.config, "home"), g) / g.s))
    }
    if (fit < g.s) {
        CompositionLocalProvider(LocalGeo provides g.part(scale = fit)) { HomeLayout(c, relays, sticky, open, relayPressed) }
    } else HomeLayout(c, relays, sticky, open, relayPressed)
}

@Composable
private fun HomeLayout(c: Ctx, relays: List<Boolean>, sticky: Float, open: (String) -> Unit, relayPressed: (Int, Press) -> Unit) {
    val g = LocalGeo.current
    val h = obj(c.config, "home")
    val t = c.theme
    // x and y as the ESP32's design has them, scaled; the room a taller screen has besides goes in the middle: the
    // status row, the clock, the weather and the values under it stay at the top, the info lines (departures) and
    // the shortcuts go down to the relays at the bottom -- each group as the design draws it
    // the room the relays take at the bottom by how they show (home.relay_style): the ESP32's label and bar keep
    // its design's (the whole 320 px); buttons their height and a margin; none (or no relays): room under the bottom
    // parts too -- what is above ends that much higher, the rest spread between the parts above as before
    val style = str(h, "relay_style", "glass")
    val shownRelays = anyShown(c, relays) && style != "none"
    val extra = when {
        sticky > 0f -> g.h - sticky - g.px(280f)   // drawn by the screen, at its scale
        // no buttons: the parts at the bottom not down at the edge, most of the room between them and
        // the top ones (80 %), the rest under them
        !shownRelays -> (g.h - g.px(280f)) * 0.8f
        style == "label" -> g.h - 320f * g.s
        else -> g.h - relayBand(h, g) - g.px(280f)
    }.coerceAtLeast(0f)
    // a screen wider than the design (the first generation's 16:9): the left column stays left, the right one goes to
    // the right edge, the middle to the middle -- as y() spreads the blocks down a taller one
    val extraX = (g.w - g.px(450f)).coerceAtLeast(0f)
    fun x(v: Float) = g.px(v) + when {
        v < 150f -> 0f
        v <= 300f -> extraX / 2
        else -> extraX
    }
    // anchor: the group's place in the design -- up to 150 px the top (it stays; the values under the weather, from
    // 100, a little apart from it where there is room), below it the bottom (down by all the room there is)
    val valuesDown = minOf(extra, g.px(14f))
    // the weather and the values a little lower too, together (the status row and the clock stay): no buttons by a
    // quarter of the room, up to 10 px; with buttons by a third, up to 16
    val topDown = if (!shownRelays && sticky == 0f) minOf(extra / 4, g.px(10f)) else minOf(extra / 3, g.px(16f))
    // without that room (the first generation across) the weather a little higher instead: the picture's tallest
    // leave its place's top seventh free (WeatherIcon), clear of the status row
    val lift = (g.px(10f) - extra).coerceIn(0f, g.px(10f))
    fun y(anchor: Float, inside: Float = anchor) = inside * g.s + when {
        anchor < 100f -> topDown
        anchor < 150f -> valuesDown + topDown
        else -> extra
    }
    fun yStay(anchor: Float, inside: Float = anchor) = y(anchor, inside) - if (anchor < 150f) topDown else 0f
    if (str(h, "style") == "clock") return Box(Modifier.fillMaxSize()) {
        StatusRow(c, h)
        // upright: the whole (the clock from 32 down to the shortcuts' row, to 241) a little above the middle of the
        // height between the status row and the relays: a third of the room above it, two thirds under it
        if (g.upright) {
            val avail = if (sticky > 0f) g.h - sticky else if (shownRelays && style != "label") g.h - relayBand(h, g) else g.h - g.px(20f)
            val down = (avail - g.px(32f) - g.px(241f - 32f)) / 3
            ClockStyle(c, h, ::x, { _, i -> g.px(i) + down }, open)
        } else ClockStyle(c, h, ::x, ::yStay, open)
        if (relays.isNotEmpty() && sticky == 0f) Relays(c, h, relays, relayPressed)
    }
    Box(Modifier.fillMaxSize()) {
        StatusRow(c, h)
        Weather(c, h, ::x, { an, i -> y(an, i) - lift }, open)
        Clock(c, h, ::x, ::yStay, open)
        ValueRows(c, h, ::x, ::y)
        InfoLines(c, h, ::x, ::y)
        Shortcuts(c, h, ::x, ::y, open)
        if (relays.isNotEmpty() && sticky == 0f) Relays(c, h, relays, relayPressed)
    }
}

/** Where the US design's parts end at the bottom (its second info line), above the relays. */
private const val PORTRAIT_BOTTOM = 432f

/**
 * Home on an upright screen, as the ESP32's US design (layout_us.py, "D" of the mock-ups): the clock and the date on
 * top, centred; the weather block under them, centred; at the bottom, above the relays, the shortcuts in three rows
 * of four on the right, the two value rows beside the lower two on the left, the two info lines under them. The
 * room a taller screen has goes between the weather and the shortcuts (a little above the clock). [room]: the
 * relays' room at the bottom, in screen px.
 */
@Composable
private fun PortraitHome(c: Ctx, relays: List<Boolean>, sticky: Float, room: Float, open: (String) -> Unit, relayPressed: (Int, Press) -> Unit) {
    val g = LocalGeo.current
    val h = obj(c.config, "home")
    // design (320 wide) -> screen, centred across where the screen is wider than the design is scaled
    val left = (g.w - g.px(320f)) / 2
    val extra = (g.h - room - g.px(PORTRAIT_BOTTOM)).coerceAtLeast(0f)
    val topDown = minOf(extra * 0.2f, g.px(16f))
    val bottomDown = extra
    fun xs(v: Float) = left + g.px(v)
    Box(Modifier.fillMaxSize()) {
        StatusRow(c, h)
        // the clock: its digits centred, AM/PM small after them at their top; the date under it, centred
        val mid = xs(160f)
        val ampm = "%p" in c.formats.timeFormat
        val time = Format.time(c.formats.timeFormat.replace("%p", "").trimEnd(), c.now, c.lang)
        TextAt(time, mid, g.px(96f) + topDown, Fonts.TEXT[6], c.theme.text.color(), Align.CENTER)
        if (ampm) TextAt(Format.time("%p", c.now, c.lang), mid + measure(time, Fonts.TEXT[6]) / 2 + g.px(4f), g.px(58f) + topDown,
            Fonts.TEXT[2], c.theme.text.color())
        val date = Format.time(c.formats.dateFormat, c.now, c.lang)
        TextAt(date, mid, g.px(125f) + topDown, fitEm(date, Fonts.TEXT[3], g.px(296f)), c.theme.dim.color(), Align.CENTER, maxWidth = g.px(296f))
        Part("clock", xs(12f), g.px(36f) + topDown, g.px(296f), g.px(95f))
        str(h, "clock_page").takeIf { it.isNotEmpty() }?.let { p -> Hotspot(xs(12f), g.px(36f) + topDown, g.px(296f), g.px(95f)) { open(p) } }
        // the weather block (the landscape's, from 12 there) centred under the date as a whole -- the picture (116
        // px), 6 px, the temperature or today's high and low, the wider: its picture's top at 131
        val tRef = obj(h, "outdoor_temperature")?.takeIf { has(it, "item") }
        fun deg(ref: JsonObject?): String { ref ?: return ""; val (n, u) = c.numberAndUnit(ref); return n + if (u.startsWith("°")) "°" else if (u.isEmpty()) "" else " $u" }
        val tempW = tRef?.let { measure(deg(it), Fonts.TEXT[5]) / g.s + 6f } ?: 0f
        val range = listOf("outdoor_high", "outdoor_low").mapNotNull { obj(h, it)?.takeIf { r -> has(r, "item") } }
        val rangeW = range.sumOf { (24f + measure(deg(it), Fonts.TEXT[2]) / g.s + 4f).toDouble() }.toFloat() + 2f
        val blockW = (if (obj(h, "weather_icon")?.let { has(it, "item") } == true) 124f else 0f) + maxOf(tempW, rangeW)
        val dx = (320f - blockW) / 2 - 12f
        // (then by what it draws: a narrower picture, the block moved by half the difference)
        var fix by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        Weather(c, h, { v -> xs(v + dx) + fix }, { _, i -> g.px(i + 95f) + topDown }, open) { l, r ->
            val off = (g.w - (r - l)) / 2 - l
            if (kotlin.math.abs(off) > 0.5f) fix += off
        }
        // the bottom: the value rows (the landscape's at 174 and 203) at 336 and 365 (the US design's 348 and 377,
        // 12 px up: clear of the info lines), the info lines at 396.5 and 420.5 across the whole width (the right
        // field at its end)
        ValueRows(c, h, { v -> xs(v) }, { _, i -> g.px(i + 162f) + bottomDown })
        InfoLines(c, h, { v -> xs(if (v < 150f) v else v + 52f) }, { _, i -> g.px(i + 156f) + bottomDown })
        // the shortcuts: three rows of four, 43 px apart, right-aligned at 308, numbered as read; the bottom row on the second
        // value row, two pixels above its middle
        val edit = LocalPreviewEdit.current
        for (i in 0 until 12) {
            val cx = xs(308f + 1f - 17.5f - (3 - i % 4) * 43f)
            val cy = g.px(363f - (2 - i / 4) * 47f) + bottomDown
            Part("shortcut:$i", cx - g.px(17.5f), cy - g.px(17.5f), g.px(35f), g.px(35f))
            val sc = slot(h, "shortcuts", i) ?: continue
            if (!c.shown(sc) && !(edit && has(sc, "item") && c.stateOf(sc) == null)) continue
            ShortcutIcon(c, sc, cx, cy)
            val target = shortcutTarget(sc)
            if (target.isNotEmpty()) Hotspot(cx - g.px(21.5f), cy - g.px(23.5f), g.px(43f), g.px(47f)) { open(target) }
        }
        if (relays.isNotEmpty() && sticky == 0f) Relays(c, h, relays, relayPressed)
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
        Part("status:$i", g.px(13f + 29 * i), g.px(5f), g.px(25f), g.px(25f))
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
    val tick = LocalPreviewTick.current
    val frame = when {
        frames.size < 2 -> 0
        tick != null -> tick.value % frames.size   // the preview's animation drawn frame by frame
        else -> frameNow(frames.size, interval)
    }
    if (frames.size >= 2) LocalAnims.current?.let {
        val half = LocalGeo.current.px(em) * 0.6f
        it["icon:${cx.roundToInt()},${cy.roundToInt()}"] = Anim(floatArrayOf(cx - half, cy - half, 2 * half, 2 * half), frames.size, interval)
    }
    IconAt(frames.getOrElse(frame) { "" }, cx, cy, em, (style.color ?: colour).color())
}

@Composable
private fun BoxScope.Weather(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit,
                             extent: ((Float, Float) -> Unit)? = null) {
    val g = LocalGeo.current
    val a = 36f   // the block from the weather picture down to today's low and high
    // the picture and the temperatures placed to each other as the ESP32 places them: the high and low on the line
    // the picture stands on (a moving one: what it draws in all its frames, the rain's drops too)
    val weather = obj(h, "weather_icon")
    val temp = obj(h, "outdoor_temperature")?.takeIf { has(it, "item") }
    val lo = obj(h, "outdoor_low")?.takeIf { has(it, "item") }
    val hi = obj(h, "outdoor_high")?.takeIf { has(it, "item") }
    // the temperatures right beside what the picture draws (narrower than its place, it is centred in it): moved left
    // by what the place has spare on its right, never right; their place in the editor (outdoor) from 6 px beside it,
    // the text 6 px into it as before
    var shift = 0f
    var inkLeft = Float.NaN   // where the picture's ink begins (it is centred in its place)
    if (weather != null && has(weather, "item")) {
        val name = c.design.weatherIcon(str(weather, "codes"), c.stateOf(weather)?.takeIf { !it.undefined }?.state)
        // as the ESP32's: cut to what it draws (moving: in any of its frames, the rain's lowest drop too), filling the
        // 116 px place, standing on its bottom 2 px above the edge
        WeatherIcon(c, name, x(12f), y(a, a), g.px(116f), g.px(116f), g.px(2f), bottom = true)
            ?.let { right -> shift = (right + g.px(6f) - x(136f)).coerceAtMost(0f); inkLeft = x(12f) + (x(12f) + g.px(116f) - right) }
        val page = str(h, "weather_page")
        if (page.isNotEmpty()) Hotspot(x(12f), y(a, a), g.px(116f), g.px(116f)) { open(page) }
    }
    // the picture's place up to the temperatures' (not over them)
    Part("weather", x(12f), y(a, a), minOf(g.px(116f), x(136f) + shift - x(12f)), g.px(116f))
    Part("outdoor", x(136f) + shift, y(a, 70f), g.px(122f), y(a, 160f) - y(a, 70f))
    var blockEnd = if (inkLeft.isNaN()) x(136f) else x(136f) + shift
    // the temperature outside, large beside the picture: "17°" as weather apps write it, another unit small after it
    temp?.let { ref ->
        val (number, unit) = c.numberAndUnit(ref)
        val text = if (unit.startsWith("°")) "$number°" else number
        TextAt(text, x(142f) + shift, y(a, 121f), Fonts.TEXT[5], c.theme.text.color())
        blockEnd = maxOf(blockEnd, x(142f) + shift + measure(text, Fonts.TEXT[5]))
        if (unit.isNotEmpty() && !unit.startsWith("°")) {
            val w = measure(text, Fonts.TEXT[5])
            TextAt(unit, x(142f) + shift + w + g.px(2f), y(a, 121f) - g.px(Fonts.TEXT[5] * Fonts.CAP) + g.px(Fonts.TEXT[2] * Fonts.CAP), Fonts.TEXT[2], c.theme.dim.color())
        }
    }
    // today's high and low under it, the high first as on the weather page (ESP32 0.28.0, forum #182): "↑22° ↓9°",
    // the thin arrows; a low alone in front
    fun deg(ref: JsonObject): String { val (n, u) = c.numberAndUnit(ref); return n + if (u.startsWith("°")) "°" else if (u.isEmpty()) "" else " $u" }
    var at = x(138f) + shift
    val base = y(a, 150f)
    val arrowCy = g.arrowOn(base, Fonts.ICON24)   // its foot on the digits' baseline, as the ESP32's
    for ((ref, arrow) in listOf(hi to "arrow-up-thin", lo to "arrow-down-thin")) {
        ref ?: continue
        IconAt(c.design.glyph(arrow).ifEmpty { c.design.glyph(arrow.removeSuffix("-thin")) }, at + g.px(12f), arrowCy, Fonts.ICON24, c.theme.dim.color())
        at += g.px(24f)
        val text = deg(ref)
        TextAt(text, at, base, Fonts.TEXT[2], c.theme.dim.color())
        at += measure(text, Fonts.TEXT[2]) + g.px(4f)
        blockEnd = maxOf(blockEnd, at - g.px(4f))
    }
    // from here, not from who asks: a picture read later draws this block anew, not the page round it. Not before
    // the picture is there (else the temperature alone is what is told, and centred)
    val pictured = weather != null && has(weather, "item")
    if (extent != null && !(pictured && inkLeft.isNaN())) {
        val from = if (inkLeft.isNaN()) x(136f) + shift else inkLeft
        val to = blockEnd
        androidx.compose.runtime.SideEffect { extent(from, to) }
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
    Part("clock", right - g.px(190f), y(a, a), g.px(192f), y(a, 136f) - y(a, a))
    if (page.isNotEmpty()) Hotspot(right - g.px(165f), y(a, a), g.px(165f), y(a, 134f) - y(a, a)) { open(page) }
}

@Composable
private fun BoxScope.ValueRows(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 100f   // with the weather above them, at the top
    for (i in 0 until 2) {
        Part("value:$i", x(10f), y(a, if (i == 0) 174f else 203f) - g.px(14f), g.px(128f), g.px(28f))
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
        Part("info:$line", x(10f), y(a, if (line == 0) 240.5f else 264.5f) - g.px(12f), x(256f) - x(10f), g.px(24f))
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
            TextMid(rightValue, x(256f), cy, Fonts.TEXT[1], (rightStyle.color ?: c.color(right, "color", c.theme.dim)).color(), Align.END, maxWidth = g.px(74f))
    }
}

@Composable
private fun BoxScope.Shortcuts(c: Ctx, h: JsonObject?, x: (Float) -> Float, y: (Float, Float) -> Float, open: (String) -> Unit) {
    val g = LocalGeo.current
    val a = 160f   // at the bottom
    // as the ESP32's (short1_icon .. short12_icon): three rows of four numbered as read, each shortcut at its own place
    // -- one hidden now leaves its place empty; the last icon's right edge where the clock ends (on a wider screen at
    // its right edge), the bottom row on the second info line, two pixels above its middle: the icons are taller than the text
    val right = x(438f) - g.px(Fonts.ICON32 / 2)
    // the preview's edit mode: one shown or its item without a state yet drawn (to see it); every place told (Part)
    val edit = LocalPreviewEdit.current
    for (i in 0 until 12) {
        val cx = right - (3 - i % 4) * g.px(43f)
        val cy = y(a, 262.5f - 44f * (2 - i / 4))
        // (each 35 px square, as the ESP32's touch areas: apart as the icons are)
        Part("shortcut:$i", cx - g.px(17.5f), cy - g.px(17.5f), g.px(35f), g.px(35f))
        val s = slot(h, "shortcuts", i) ?: continue
        if (!c.shown(s) && !(edit && has(s, "item") && c.stateOf(s) == null)) continue
        ShortcutIcon(c, s, cx, cy)
        val target = shortcutTarget(s)
        if (target.isNotEmpty()) Hotspot(cx - g.px(21.5f), cy - g.px(22f), g.px(43f), g.px(44f)) { open(target) }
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
    // the line under the clock -- the date, the weather icon, the temperature -- centred as one (the ESP32's: the date
    // ending left of the middle, the weather right of it)
    val wRef = obj(h, "weather_icon")?.takeIf { has(it, "item") }
    val tRef = obj(h, "outdoor_temperature")?.takeIf { has(it, "item") }
    val tempText = tRef?.let { ref -> val (n, u) = c.numberAndUnit(ref); if (u.startsWith("°")) "$n°" else if (u.isEmpty()) n else "$n $u" }
    val dateW = minOf(measure(date, Fonts.TEXT[3]), g.w - g.px(200f))
    val tempW = tempText?.let { minOf(measure(it, Fonts.TEXT[3]), g.px(115f)) } ?: 0f
    val iconW = g.px(35f)
    val gap = g.px(16f)
    val lineW = dateW + (if (wRef != null) gap + iconW else 0f) + (if (tempText != null) (if (wRef != null) g.px(4f) else gap) + tempW else 0f)
    val left = mid - lineW / 2
    TextMid(date, left, y(36f, 165f), Fonts.TEXT[3], c.theme.dim.color(), maxWidth = dateW)
    val iconX = left + dateW + gap
    val tempX = if (wRef != null) iconX + iconW + g.px(4f) else left + dateW + gap
    val page = str(h, "clock_page")
    if (page.isNotEmpty()) Hotspot(x(12f), y(36f, 32f), g.w - x(24f), y(36f, 180f) - y(36f, 32f)) { open(page) }
    // the preview's places (as the ESP32 page's for its home_clock): the clock and the date, the weather, the
    // temperature, the shortcuts in their row
    Part("clock", g.px(12f), y(36f, 32f), g.w - g.px(24f), y(36f, 148f) - y(36f, 32f))
    // (where none is set, its place where it would go, to add it)
    Part("weather", if (wRef != null) iconX else left + dateW + gap, y(36f, 147f), iconW, iconW)
    Part("outdoor", if (tempText != null) tempX - g.px(2f) else left + dateW + gap + iconW + g.px(4f), y(36f, 150f),
        maxOf(tempW + g.px(6f), g.px(60f)), g.px(30f))
    wRef?.let { w ->
        val name = c.design.weatherIcon(str(w, "codes"), c.stateOf(w)?.takeIf { !it.undefined }?.state)
        IconAt(c.design.glyph(weatherGlyph(name)), iconX + iconW / 2, y(36f, 164.5f), Fonts.ICON32, c.theme.text.color())
    }
    tempText?.let { TextMid(it, tempX, y(36f, 165f), Fonts.TEXT[3], c.theme.text.color(), maxWidth = tempW) }
    // the shortcuts in one row, as the ESP32's (Engine::draw_home_shortcuts): each at a place of its own, 56 px apart,
    // shortcut 1 the first of 7 -- one not configured (or hidden) leaves its place empty, those after them do not
    // show here; every place told (a + in the edit mode where it is empty)
    val cy = y(160f, 206f + 17.5f)
    val edit = LocalPreviewEdit.current
    val cxOf = { k: Int -> mid + (k - 3) * g.px(56f) }
    for (i in 0 until 7) Part("shortcut:$i", cxOf(i) - g.px(17.5f), cy - g.px(17.5f), g.px(35f), g.px(35f))
    val shown = (0 until 7).mapNotNull { i -> slot(h, "shortcuts", i)?.let { i to it } }
    shown.forEach { (k, s) ->
        // (the edit mode: one whose item has no state yet drawn too, to be seen, as on the normal home)
        if (!c.shown(s) && !(edit && has(s, "item") && c.stateOf(s) == null)) return@forEach
        val cx = cxOf(k)
        ShortcutIcon(c, s, cx, cy)
        val p = shortcutTarget(s)
        if (p.isNotEmpty()) Hotspot(cx - g.px(26f), cy - g.px(24f), g.px(52f), g.px(48f)) { open(p) }
    }
}

/** A shortcut's icon; one that starts an app without an icon of its own: the app's. */
@Composable
private fun BoxScope.ShortcutIcon(c: Ctx, s: JsonObject, cx: Float, cy: Float) {
    if (has(s, "app") && !has(s, "icon")) AppIconAt(str(s, "app"), cx, cy, Fonts.ICON32)
    else Indicator(c, s, cx, cy, Fonts.ICON32, c.color(s, "color", c.theme.text))
}

/** What a shortcut's tap opens: its page, or (the NSPanel Pro's) its app or its relay (APP, RELAY); "" nothing. */
private fun shortcutTarget(s: JsonObject) = when {
    has(s, "open") -> str(s, "open")
    has(s, "app") -> APP + str(s, "app")
    has(s, "relay") -> RELAY + (int(s, "relay") ?: 0)
    else -> ""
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
    val style = str(h, "relay_style", "glass")
    if (style == "none") return
    // both shown (none hidden): the dock's two halves one bar
    val joined = (0 until minOf(2, relays.size)).count { i ->
        slot(h, "relays", i)?.let { !flag(it, "hidden") } ?: (style != "label" && ScreenItems.hasRelays)
    } == 2
    for (i in 0 until minOf(2, relays.size)) {
        // a relay without an entry: shown only as a button (a label and a bar for nothing configured mean nothing);
        // on a panel without relays only what is configured shows, each button on its item only
        val real = ScreenItems.hasRelays
        val r = slot(h, "relays", i) ?: if (style == "label" || !real) continue else JsonObject(emptyMap())
        if (flag(r, "hidden")) continue
        val own = !real || obj(r, "relay") != null || (r["relay"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "false"
        val actual = if (has(r, "item") && own) c.on(r) else relays.getOrElse(i) { false }
        // what a press asked for, at once: until the relay or its item says so, or for EXPECT_MS at most
        val expect = ScreenItems.expected[i]
        LaunchedEffect(expect.value, actual) {
            val e = expect.value ?: return@LaunchedEffect
            if (e != actual) delay(ScreenItems.EXPECT_MS)
            expect.value = null
        }
        val on = LocalPreviewRelays.current?.getOrNull(i) ?: expect.value ?: actual
        // its label: from an item's state where it has one (ESP32 0.28.0 "text"), else its own
        val fixed = str(r, "label").ifEmpty { if (style == "label") "" else "${i + 1}" }
        val textRef = obj(r, "text")
        val label = c.stateOf(textRef)?.takeIf { !it.undefined && it.state.isNotEmpty() }?.let { c.valueOf(textRef) }?.ifEmpty { null } ?: fixed
        // taps counted where a double or triple does something, or is told (events: DOUBLE, TRIPLE)
        val wantsMore = has(r, "double") || has(r, "triple") || has(r, "events")
        if (style == "label") {
            // (an upright screen, its design 320 wide: under the two halves, as the US design's)
            val narrow = g.w / g.s < 400f   // by the scale, not the shape: over the other pages they are at the 450's
            val cx = if (narrow) g.w / 2f + (if (i == 0) -1 else 1) * g.px(80f) else g.px(if (i == 0) 107f else 348f)
            val top = g.h - g.px(37f)
            Part("relay:$i", cx - g.px(70f), top - g.px(14f), g.px(140f), g.px(48f))
            val bar by animateColorAsState((if (on) t.accent else t.tile).color(), tween(250), label = "relay")
            TextMid(label, cx, top + g.px(10f), fitEm(label, Fonts.TEXT[1], g.px(120f)), (if (i == 0) t.text else t.dim).color(), Align.CENTER, maxWidth = g.px(120f))
            Box(Modifier.offset { IntOffset((cx - g.px(60f)).roundToInt(), (top + g.px(24f)).roundToInt()) }.size(g.dp(120f), g.dp(3f)).background(bar))
            Box(Modifier.offset { IntOffset((cx - g.px(70f)).roundToInt(), (top - g.px(14f)).roundToInt()) }.size(g.dp(140f), g.dp(48f))
                .buttonPresses(wantsMore, remember { MutableInteractionSource() }) { pressed(i, it) })
            continue
        }
        val margin = g.px(12f); val gap = g.px(12f)
        val w = (g.w - 2 * margin - gap) / 2
        val lo = low(h)
        val bh = relayButtonHeight(lo, g)
        val x = margin + i * (w + gap)
        val y = g.h - g.px(12f) - bh
        Part("relay:$i", x, y, w, bh)
        // gradient_info's second line: a value from an item of its own (info, the NSPanel Pro's own), after on or off
        val infoRef = obj(r, "info")
        // ("sample": the web interface's picture of the look, PreviewStore, which has no item)
        val info = c.stateOf(infoRef)?.takeIf { !it.undefined }?.let { c.valueOf(infoRef) } ?: str(infoRef, "sample")
        RelayButton(c, style, lo, i == 1, joined, gap, x, y, w, bh, label, c.design.glyph(str(r, "icon", "power")), on, wantsMore, info) { pressed(i, it) }
    }
}

/** A relay button's height, every look alike: high (default) 84 design px (the stacked look's), low 60. */
private fun relayButtonHeight(low: Boolean, g: Geo) = g.px(if (low) 60f else 84f)

/** A label's em where it does not fit its room: smaller by as much as it needs, down to four fifths at most -- only
 *  then cut (TextMid's maxWidth). */
@Composable
internal fun fitEm(text: String, em: Float, room: Float): Float {
    return em * fitted(measure(text, em), room)
}

/** How much smaller a text [w] px wide has to be for [room], four fifths at least. A text's width is told in whole px,
 *  rounded up: a px less than the room's whole ones, so that it is not a px too wide again, and cut. */
internal fun fitted(w: Float, room: Float): Float =
    if (w <= room || w <= 0f) 1f else ((kotlin.math.floor(room) - 1) / w).coerceIn(0.8f, 1f)

/** The gradient cards' second colour: the accent turned on round the colour wheel a little, a little darker. */
private fun gradientEnd(accent: Int): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent or 0xFF000000.toInt(), hsv)
    hsv[0] = (hsv[0] + 35f) % 360f
    hsv[2] *= 0.88f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** Home's buttons on every page (home.relays_on "all"): drawn once by the screen over its pages, at the bottom as on
 *  home, standing while the row moves (buttonsRoom > 0). */
@Composable
internal fun BoxScope.PageButtons(c: Ctx, relays: List<Boolean>, pressed: (Int, Press) -> Unit) =
    Relays(c, obj(c.config, "home"), relays, pressed)

/** The room home's buttons take at the bottom of every other page (home.relays_on "all"), in px: 0 where they are
 *  only on home, or none shows. */
internal fun buttonsRoom(c: Ctx, relays: List<Boolean>, g: Geo): Float {
    val h = obj(c.config, "home")
    if (str(h, "relays_on", "home") != "all" || !anyShown(c, relays)) return 0f
    return when (val style = str(h, "relay_style", "glass")) {
        "none" -> 0f
        "label" -> g.px(52f)   // its label and bar, 37 px up from the bottom and 14 above
        else -> relayBand(h, g)
    }
}

/** What the relay buttons take at the bottom: their height and the margins round them. */
private fun relayBand(h: JsonObject?, g: Geo) = relayButtonHeight(low(h), g) + 2 * g.px(12f)

/** The buttons low (home.relay_height "low", the NSPanel Pro's own): each look in a lower band, the page above it
 *  that much more room; high (default) 84 px for every look. */
private fun low(h: JsonObject?) = str(h, "relay_height", "high") == "low"

/** A relay as a button on home: a pill, a tile (its state under its name) or a row with a switch; lit while on. */
@Composable
private fun BoxScope.RelayButton(c: Ctx, style: String, low: Boolean, right: Boolean, joined: Boolean, gap: Float, x: Float, y: Float, w: Float, h: Float, label: String, glyph: String, on: Boolean,
                                  wantsMore: Boolean, info: String, pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press = remember { MutableInteractionSource() }
    val held by press.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (held) 0.95f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 600f), label = "relay")
    val anim = tween<Color>(220)
    when (style) {
        "framed", "stacked" -> return Key(c, stacked = style == "stacked", low, x, y, w, h, label, glyph, on, wantsMore, press, scale, pressed)
        "gradient", "gradient_info" -> return GradientCard(c, withInfo = style == "gradient_info", low, x, y, w, h, label, glyph, on,
            wantsMore, info, press, scale, pressed)
        "glass", "fill", "outline", "round", "neon", "app_icon", "ring" -> return SoftButton(c, style, low, right, x, y, w, h, label,
            glyph, on, wantsMore, press, scale, pressed)
        "dock" -> return DockHalf(c, low, right, joined, gap, x, y, w, h, label, glyph, on, wantsMore, press, pressed)
    }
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
                // smaller where it does not fit, only then cut (as the ESP32 fits a pill's label)
                val em = fitEm(label, Fonts.TEXT[3], room)
                val lw = measure(label, em).coerceAtMost(room)
                val x0 = (w - (g.px(32f) + lw)) / 2
                IconAt(glyph, x0 + g.px(13f), h / 2, Fonts.ICON32, iconInk)
                TextMid(label, x0 + g.px(32f), h / 2, em, ink, maxWidth = room)
            }
            "tiles" -> {
                // low: the icon smaller, the two lines closer
                val left = g.px(if (low) 54f else 62f)
                IconAt(glyph, g.px(if (low) 28f else 32f), h / 2, if (low) Fonts.ICON32 else Fonts.ICON48, iconInk)
                TextMid(if (on) c.lang.on else c.lang.off, left, h / 2 - g.px(if (low) 10f else 12f), Fonts.TEXT[if (low) 0 else 1],
                    ink.copy(alpha = 0.7f), maxWidth = w - left - g.px(2f))
                val em = Fonts.TEXT[3]
                TextMid(label, left, h / 2 + g.px(if (low) 9f else 11f), fitEm(label, em, w - left - g.px(8f)), ink, maxWidth = w - left - g.px(8f))
            }
            else -> {   // a row: the icon, the name, a switch at its end
                IconAt(glyph, g.px(26f), h / 2, Fonts.ICON32, iconInk)
                val sw = g.px(if (low) 46f else 52f); val sh = g.px(if (low) 26f else 30f)
                val room = w - g.px(50f) - sw - g.px(16f)
                TextMid(label, g.px(50f), h / 2, fitEm(label, Fonts.TEXT[3], room), ink, maxWidth = room)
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

/**
 * A relay as a key (relay_style framed, after the eWeLink app's relay_on / relay_off): a key in a dark frame with
 * small corners, a short bar under the name lit in the accent while on, the frame's lower edge glowing then. stacked: a
 * key, its icon large above the name, the bar across it, ringed in the accent while on.
 */
@Composable
private fun BoxScope.Key(c: Ctx, stacked: Boolean, low: Boolean, x: Float, y: Float, w: Float, h: Float, label: String, glyph: String, on: Boolean,
                            wantsMore: Boolean, press: MutableInteractionSource, scale: Float, pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val accent = t.accent.color()
    val anim = tween<Color>(220)
    // the design's tile colours, as the other buttons and tiles: the key flat as they are, the frame round it the
    // tile darkened, the bar off the switches' track
    val tile = t.tile.color()
    val key = tile.copy(alpha = 0.92f)
    val frame = lerp(tile, Color.Black, if (t.light) 0.12f else 0.4f)
    val lit by animateColorAsState(if (on) accent else t.track.color(), anim, label = "bar")
    val iconInk by animateColorAsState(if (on) t.litIcon(t.accent).color() else t.tileDim.color(), anim, label = "icon")
    val glow by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, tween(220), label = "glow")
    val r = g.dp(5f)
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)) {
        // the glow under it: the accent showing at the frame's lower edge, a faint wider one round it
        if (glow > 0f) {
            Box(Modifier.offset { IntOffset(0, g.px(3f).roundToInt()) }.fillMaxSize().alpha(glow).background(accent, RoundedCornerShape(r)))
            Box(Modifier.offset { IntOffset(-g.px(2f).roundToInt(), g.px(2f).roundToInt()) }.size(g.dpOf(w + g.px(4f)), g.dpOf(h + g.px(4f)))
                .alpha(glow * 0.25f).background(accent, RoundedCornerShape(g.dp(6f))))
        }
        val keyMod = if (stacked) Modifier.fillMaxSize().clip(RoundedCornerShape(g.dp(5f)))
            .background(key)
            .then(if (on) Modifier.border(g.dp(1.5f), accent.copy(alpha = 0.6f), RoundedCornerShape(g.dp(5f))) else Modifier)
        else Modifier.fillMaxSize().background(frame, RoundedCornerShape(r)).padding(g.dp(5f)).clip(RoundedCornerShape(g.dp(2f)))
            .background(key)
        Box(keyMod.buttonPresses(wantsMore, press, pressed)) {
            val kw = if (stacked) w else w - 2 * g.px(5f)
            val kh = if (stacked) h else h - 2 * g.px(5f)
            if (stacked) {
                // low: the icon smaller, closer to the name
                IconAt(glyph, kw / 2, kh / 2 - g.px(if (low) 10f else 12f), if (low) Fonts.ICON24 else Fonts.ICON32, iconInk)
                val em = Fonts.TEXT[2]
                TextMid(label, kw / 2, kh / 2 + g.px(if (low) 11f else 16f), fitEm(label, em, kw - g.px(16f)), t.tileText.color(), Align.CENTER,
                    maxWidth = kw - g.px(16f))
                Box(Modifier.offset { IntOffset(g.px(20f).roundToInt(), (kh - g.px(if (low) 7f else 9f)).roundToInt()) }
                    .size(g.dpOf(kw - g.px(40f)), g.dp(3f)).background(lit, RoundedCornerShape(g.dp(1f))))
            } else {
                val room = kw - g.px(56f)
                val em = fitEm(label, Fonts.TEXT[3], room)
                val lw = measure(label, em).coerceAtMost(room)
                val x0 = (kw - (g.px(30f) + lw)) / 2
                IconAt(glyph, x0 + g.px(11f), kh / 2 - g.px(3f), Fonts.ICON24, iconInk)
                TextMid(label, x0 + g.px(30f), kh / 2 - g.px(3f), em, t.tileText.color(), maxWidth = room)
                Box(Modifier.offset { IntOffset((kw / 2 - g.px(14f)).roundToInt(), (kh - g.px(if (low) 7f else 9f)).roundToInt()) }
                    .size(g.dp(28f), g.dp(4f)).background(lit, RoundedCornerShape(g.dp(1f))))
            }
        }
    }
}

/**
 * A relay as a card (relay_style gradient): filled with a gradient from the accent while on (after the eWeLink app's
 * tc_ic_power_on_bg), its icon large and faint at its right edge, on or off above the name. gradient_info: the icon
 * in a disc at its left, the name, under it on or off and the value of its info item.
 */
@Composable
private fun BoxScope.GradientCard(c: Ctx, withInfo: Boolean, low: Boolean, x: Float, y: Float, w: Float, h: Float, label: String, glyph: String,
                                  on: Boolean, wantsMore: Boolean, info: String, press: MutableInteractionSource, scale: Float,
                                  pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val fill by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, tween(220), label = "fill")
    val shape = RoundedCornerShape(g.dp(14f))
    val state = if (on) c.lang.on else c.lang.off
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale).clip(shape)
        .background(t.tile.color().copy(alpha = 0.92f))
        .buttonPresses(wantsMore, press, pressed)) {
        Box(Modifier.fillMaxSize().alpha(fill).background(Brush.linearGradient(listOf(t.accent.color(), gradientEnd(t.accent)))))
        val ink = lerp(t.tileText.color(), Color.White, fill)
        val dim = lerp(t.dim.color(), Color.White.copy(alpha = 0.88f), fill)
        if (withInfo) {
            val d = g.px(if (low) 34f else 40f)
            Box(Modifier.offset { IntOffset(g.px(12f).roundToInt(), ((h - d) / 2).roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
                .background(lerp(Color(0xFF3A3D40), Color.White.copy(alpha = 0.22f), fill), CircleShape))
            IconAt(glyph, g.px(12f) + d / 2, h / 2, Fonts.ICON24, if (on) Color.White else t.dim.color())
            val left = g.px(12f) + d + g.px(10f)
            TextMid(label, left, h / 2 - g.px(if (low) 8f else 9f), fitEm(label, Fonts.TEXT[2], w - left - g.px(8f)), ink, maxWidth = w - left - g.px(8f))
            TextMid(if (info.isEmpty()) state else "$state · $info", left, h / 2 + g.px(if (low) 11f else 13f), Fonts.TEXT[0], dim,
                maxWidth = w - left - g.px(8f))
        } else {
            IconAt(glyph, w - g.px(26f), h / 2 - g.px(4f), if (low) 64f else 80f, Color.White.copy(alpha = 0.06f + 0.16f * fill))
            TextMid(state, g.px(16f), h / 2 - g.px(if (low) 10f else 12f), Fonts.TEXT[0], dim, maxWidth = w - g.px(60f))
            val em = Fonts.TEXT[3]
            TextMid(label, g.px(16f), h / 2 + g.px(if (low) 9f else 10f), fitEm(label, em, w - g.px(60f)), ink, maxWidth = w - g.px(60f))
        }
    }
}

/** Text on the accent: dark on a light accent (Aurora's, Dunes', Forest's), white on a dark one (Black's, White's). */
internal fun onAccent(accent: Int): Color {
    val c = Color(accent)
    return if (0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue > 0.55f) lerp(c, Color.Black, 0.85f) else Color.White
}

/**
 * The softer looks (the NSPanel Pro's own, after the drafts of December 2026):
 * - glass: a frosted card, faint white (on White faint black) with a fine edge; on: tinted in the accent, its edge the
 *   accent; the icon at its left, on or off above the name.
 * - fill: a tile; on: filled from the accent at its left fading to a tint at its right, the text on the accent.
 * - outline: an edge only; on: filled (white, on White the accent), the icon and the name in the middle.
 * - round: a disc with the icon at the screen's edge, the name and on or off beside it towards the middle; on: the disc
 *   in the accent, glowing.
 * - neon: a dark card with a thin edge; on: the edge in the accent, glowing, the icon in it.
 * - app_icon: a tile, the icon in a rounded square at its left (the accent while on), the name and on or off beside it.
 * - ring: a tile, the icon in a ring at its left, filled in the accent and glowing while on, the name beside it.
 */
@Composable
private fun BoxScope.SoftButton(c: Ctx, style: String, low: Boolean, right: Boolean, x: Float, y: Float, w: Float, h: Float,
                                label: String, glyph: String, on: Boolean, wantsMore: Boolean, press: MutableInteractionSource,
                                scale: Float, pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val accent = t.accent.color()
    val wash = if (t.light) Color.Black else Color.White
    val anim = tween<Color>(220)
    val fill by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, tween(220), label = "fill")
    val state = if (on) c.lang.on else c.lang.off
    val text = t.text.color(); val dim = t.dim.color()
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)) {
        when (style) {
            "glass" -> {
                val shape = RoundedCornerShape(g.dp(18f))
                val bg = lerp(wash.copy(alpha = if (t.light) 0.06f else 0.08f), accent.copy(alpha = 0.22f), fill)
                val edge = lerp(wash.copy(alpha = if (t.light) 0.14f else 0.16f), accent, fill)
                Box(Modifier.fillMaxSize().clip(shape).background(bg).border(g.dp(1f), edge, shape).buttonPresses(wantsMore, press, pressed)) {
                    val icon by animateColorAsState(if (on) accent else dim, anim, label = "icon")
                    IconAt(glyph, g.px(30f), h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, icon)
                    val left = g.px(56f); val room = w - left - g.px(10f)
                    TextMid(state, left, h / 2 - g.px(if (low) 9f else 11f), Fonts.TEXT[0], dim, maxWidth = room)
                    TextMid(label, left, h / 2 + g.px(if (low) 9f else 10f), fitEm(label, Fonts.TEXT[2], room), text, maxWidth = room)
                }
            }
            "fill" -> {
                val shape = RoundedCornerShape(g.dp(16f))
                val ink = lerp(text, onAccent(t.accent), fill)
                Box(Modifier.fillMaxSize().clip(shape).background(t.tile.color().copy(alpha = 0.92f)).buttonPresses(wantsMore, press, pressed)) {
                    Box(Modifier.fillMaxSize().alpha(fill).background(Brush.horizontalGradient(listOf(accent, accent.copy(alpha = 0.22f)))))
                    IconAt(glyph, g.px(30f), h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, lerp(dim, ink, fill))
                    val left = g.px(54f); val room = w - left - g.px(12f)
                    TextMid(label, left, h / 2, fitEm(label, Fonts.TEXT[2], room), ink, maxWidth = room)
                }
            }
            "outline" -> {
                val shape = RoundedCornerShape(g.dp(16f))
                // on: white with the theme's dark ink, on White the accent with white
                val solid = if (t.light) accent else Color.White
                val solidInk = if (t.light) Color.White else t.tileOnText.color()
                val ink = lerp(text, solidInk, fill)
                val icon = lerp(dim, if (t.light) Color.White else accent, fill)
                Box(Modifier.fillMaxSize().clip(shape).background(solid.copy(alpha = fill))
                    .border(g.dp(1.5f), lerp(wash.copy(alpha = 0.3f), solid, fill), shape).buttonPresses(wantsMore, press, pressed)) {
                    val room = w - g.px(64f)
                    val em = fitEm(label, Fonts.TEXT[2], room)
                    val lw = measure(label, em).coerceAtMost(room)
                    val x0 = (w - (g.px(36f) + lw)) / 2
                    IconAt(glyph, x0 + g.px(13f), h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, icon)
                    TextMid(label, x0 + g.px(36f), h / 2, em, ink, maxWidth = room)
                }
            }
            "neon" -> {
                val shape = RoundedCornerShape(g.dp(14f))
                // the glow round it while on: the accent, two faint rings wider
                if (fill > 0f) for ((grow, a) in listOf(g.px(6f) to 0.10f, g.px(3f) to 0.22f))
                    Box(Modifier.offset { IntOffset(-grow.roundToInt(), -grow.roundToInt()) }.size(g.dpOf(w + 2 * grow), g.dpOf(h + 2 * grow))
                        .alpha(fill * a).background(accent, RoundedCornerShape(g.dp(14f) + g.dpOf(grow))))
                val base = if (t.light) Color(0xFFF6F6F6) else Color(0xFF1C1F24)
                Box(Modifier.fillMaxSize().clip(shape).background(base).background(accent.copy(alpha = 0.10f * fill))
                    .border(g.dp(1.5f), lerp(t.pill.color(), accent, fill), shape).buttonPresses(wantsMore, press, pressed)) {
                    val room = w - g.px(64f)
                    val em = fitEm(label, Fonts.TEXT[2], room)
                    val lw = measure(label, em).coerceAtMost(room)
                    val x0 = (w - (g.px(36f) + lw)) / 2
                    IconAt(glyph, x0 + g.px(13f), h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, lerp(dim, accent, fill))
                    TextMid(label, x0 + g.px(36f), h / 2, em, lerp(dim, text, fill), maxWidth = room)
                }
            }
            "app_icon" -> {
                val shape = RoundedCornerShape(g.dp(16f))
                Box(Modifier.fillMaxSize().clip(shape).background(t.tile.color().copy(alpha = 0.92f)).buttonPresses(wantsMore, press, pressed)) {
                    // the icon in a rounded square, filled in the accent while on
                    val q = minOf(h - g.px(16f), g.px(52f))
                    val qx = g.px(10f); val qy = (h - q) / 2
                    Box(Modifier.offset { IntOffset(qx.roundToInt(), qy.roundToInt()) }.size(g.dpOf(q), g.dpOf(q))
                        .background(lerp(t.pill.color(), accent, fill), RoundedCornerShape(g.dpOf(q * 0.3f))))
                    IconAt(glyph, qx + q / 2, h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, lerp(text, onAccent(t.accent), fill))
                    val left = qx + q + g.px(12f); val room = w - left - g.px(8f)
                    TextMid(label, left, h / 2 - g.px(if (low) 7f else 9f), fitEm(label, Fonts.TEXT[2], room), text, maxWidth = room)
                    TextMid(state, left, h / 2 + g.px(if (low) 11f else 13f), Fonts.TEXT[0], dim, maxWidth = room)
                }
            }
            "ring" -> {
                val shape = RoundedCornerShape(g.dp(16f))
                Box(Modifier.fillMaxSize().clip(shape).background(t.tile.color().copy(alpha = 0.92f)).buttonPresses(wantsMore, press, pressed)) {
                    // the icon in a disc: a ring while off, filled in the accent, glowing, while on
                    val d = if (low) g.px(40f) else g.px(48f)
                    val dx = g.px(12f); val dy = (h - d) / 2
                    if (fill > 0f) Box(Modifier.offset { IntOffset((dx - g.px(4f)).roundToInt(), (dy - g.px(4f)).roundToInt()) }
                        .size(g.dpOf(d + g.px(8f)), g.dpOf(d + g.px(8f))).alpha(fill * 0.25f).background(accent, CircleShape))
                    Box(Modifier.offset { IntOffset(dx.roundToInt(), dy.roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
                        .background(accent.copy(alpha = fill), CircleShape)
                        .border(g.dp(2f), t.track.color().copy(alpha = 1f - fill), CircleShape))
                    IconAt(glyph, dx + d / 2, h / 2, Fonts.ICON24, lerp(dim, onAccent(t.accent), fill))
                    val left = dx + d + g.px(12f); val room = w - left - g.px(8f)
                    TextMid(label, left, h / 2, fitEm(label, Fonts.TEXT[2], room), text, maxWidth = room)
                }
            }
            else -> {   // round
                val d = minOf(h - g.px(4f), g.px(64f))
                val dx = if (right) w - d - g.px(2f) else g.px(2f)
                val dy = (h - d) / 2
                if (fill > 0f) for ((grow, a) in listOf(g.px(10f) to 0.12f, g.px(5f) to 0.22f))
                    Box(Modifier.offset { IntOffset((dx - grow).roundToInt(), (dy - grow).roundToInt()) }
                        .size(g.dpOf(d + 2 * grow), g.dpOf(d + 2 * grow)).alpha(fill * a).background(accent, CircleShape))
                Box(Modifier.offset { IntOffset(dx.roundToInt(), dy.roundToInt()) }.size(g.dpOf(d), g.dpOf(d)).clip(CircleShape)
                    .background(lerp(wash.copy(alpha = 0.1f), accent, fill))
                    .border(g.dp(1f), wash.copy(alpha = 0.16f * (1f - fill)), CircleShape))
                IconAt(glyph, dx + d / 2, h / 2, if (low) Fonts.ICON24 else Fonts.ICON32, lerp(text, onAccent(t.accent), fill))
                val room = w - d - g.px(18f)
                val tx = if (right) dx - g.px(12f) else dx + d + g.px(12f)
                val align = if (right) Align.END else Align.START
                TextMid(label, tx, h / 2 - g.px(if (low) 7f else 9f), fitEm(label, Fonts.TEXT[2], room), text, align, maxWidth = room)
                TextMid(state, tx, h / 2 + g.px(if (low) 11f else 13f), Fonts.TEXT[0], dim, align, maxWidth = room)
                Box(Modifier.fillMaxSize().buttonPresses(wantsMore, press, pressed))
            }
        }
    }
}

/**
 * A relay as half a dock (relay_style dock): both buttons one translucent bar, a line between them (joined: both
 * shown; else one alone, round at both ends), each half's mark at its top lit in the accent while on, the icon and the
 * name in the middle.
 */
@Composable
private fun BoxScope.DockHalf(c: Ctx, low: Boolean, right: Boolean, joined: Boolean, gap: Float, x: Float, y: Float, w: Float,
                              h: Float, label: String, glyph: String, on: Boolean, wantsMore: Boolean,
                              press: MutableInteractionSource, pressed: (Press) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val accent = t.accent.color()
    val wash = if (t.light) Color.Black else Color.White
    val fill by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, tween(220), label = "fill")
    // the bar under both: this half reaching to the middle of the gap, round at its outer end only
    val r = g.dp(22f)
    val shape = when {
        !joined -> RoundedCornerShape(r)
        right -> RoundedCornerShape(topEnd = r, bottomEnd = r)
        else -> RoundedCornerShape(topStart = r, bottomStart = r)
    }
    val bx = if (joined && right) x - gap / 2 else x
    val bw = if (joined) w + gap / 2 else w
    val bar = if (t.light) Color.Black.copy(alpha = 0.07f) else Color(0xB812161E)   // on White a faint grey
    Box(Modifier.offset { IntOffset(bx.roundToInt(), y.roundToInt()) }.size(g.dpOf(bw), g.dpOf(h)).clip(shape).background(bar)
        .buttonPresses(wantsMore, press, pressed)) {
        val cx = if (joined && right) gap / 2 else 0f   // this half's button inside the bar
        if (joined && right) Box(Modifier.offset { IntOffset(0, ((h - g.px(36f)) / 2).roundToInt()) }.size(g.dp(1f), g.dp(36f))
            .background(wash.copy(alpha = 0.14f)))
        // the mark at the top: the track's colour, the accent while on
        Box(Modifier.offset { IntOffset((cx + w * 0.3f).roundToInt(), 0) }.size(g.dpOf(w * 0.4f), g.dp(3f))
            .background(lerp(t.track.color(), accent, fill), RoundedCornerShape(bottomStart = g.dp(3f), bottomEnd = g.dp(3f))))
        val room = w - g.px(64f)
        val em = fitEm(label, Fonts.TEXT[2], room)
        val lw = measure(label, em).coerceAtMost(room)
        val x0 = cx + (w - (g.px(36f) + lw)) / 2
        IconAt(glyph, x0 + g.px(13f), h / 2 + g.px(2f), if (low) Fonts.ICON24 else Fonts.ICON32, lerp(t.dim.color(), accent, fill))
        TextMid(label, x0 + g.px(36f), h / 2 + g.px(2f), em, lerp(t.dim.color(), t.text.color(), fill), maxWidth = room)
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

