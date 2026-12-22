package net.bruestel.ohpanel.screen

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.slot
import net.bruestel.ohpanel.screen.Format.str
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val MAX_WEATHER_BYTES = 6144   // the feed item's text: more is refused ("List too long")
private const val MAX_WEATHER_DAYS = 7
private const val MAX_WEATHER_EXTRAS = 6

/**
 * The weather page (Engine::draw_weather, EngineInfo.cpp; layout_eu.py WEATHER_*): the days of the forecast, a sheet
 * each, swiped -- the day and its date as the title; the condition's picture on the left, the high large beside it
 * and the low under it -- or, with the condition in words, the high smaller with the low after it and the condition
 * large under them --; below, up to six cards of an extra (an icon, the value, a small label). The days its own
 * ("days", or the old form: one day on the page itself), or those a rule writes to one item ("feed", EngineFeed.cpp).
 */
@Composable
fun WeatherPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val days = daysOf(c, page)
    // the preview's sheet (a day), and how many it has (Preview)
    val pager = rememberPagerState(LocalPreviewSheet.current.coerceIn(0, (days.size - 1).coerceAtLeast(0))) { days.size }
    LocalParts.current?.put("sheets", floatArrayOf(days.size.coerceAtLeast(1).toFloat()))
    val at = pager.currentPage.coerceIn(0, days.size - 1)
    titleOf(dayTitle(c, days[at]))
    sheetDots(if (days.size > 1) at to days.size else null)
    TellPager(pager)
    // a block's place, as on home: x scaled, y where the block begins on this screen plus inside it scaled
    fun y(anchor: Float, inside: Float) = anchor * g.sy + (inside - anchor) * g.s
    // (a day beside the one shown, composed ahead: its moving icon still, as a page beside the one shown is)
    val pageShown = LocalRowPageCurrent.current
    HorizontalPager(pager, Modifier.fillMaxSize()) { k ->
        val d = days.getOrNull(k) ?: return@HorizontalPager
        androidx.compose.runtime.CompositionLocalProvider(LocalRowPageCurrent provides (pageShown && k == pager.currentPage)) {
        Box(Modifier.fillMaxSize()) {
            if (g.upright) UprightDay(c, d)
            else {
                Day(c, d, ::y)
                Extras(c, d, ::y)
            }
        }
        }
    }
}

/** The days: the feed's, else "days", else the page itself (the old form of one day). */
@Composable
private fun daysOf(c: Ctx, page: JsonObject): List<JsonObject> {
    val feed = obj(page, "feed")
    if (feed != null) return feedDays(c, feed)
    val list = (page["days"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    return list.ifEmpty { listOf(page) }
}

/** Its title, else Today / Tomorrow / its weekday -- and its date after " · ". */
private fun dayTitle(c: Ctx, d: JsonObject): String {
    val ahead = int(d, "day") ?: 0
    val l = c.lang
    val day = c.now.plusDays(ahead.toLong())
    var title = str(d, "title")
    if (title.isEmpty()) title = when (ahead) {
        0 -> l.t("today", "Today")
        1 -> l.t("tomorrow", "Tomorrow")
        else -> l.weekdays.getOrElse(day.dayOfWeek.value % 7) { "" }
    }
    val date = Format.time(c.formats.dateFormat, day, l)
    return if (title.isEmpty()) date else "$title · $date"
}

/** "13,4°": the number and the scale left out (as on home), another unit after a space. */
private fun degrees(c: Ctx, ref: JsonObject?): String {
    ref ?: return ""
    val (number, unit) = c.numberAndUnit(ref)
    if (number.isEmpty()) return ""
    return number + when { unit.startsWith("°") -> "°"; unit.isEmpty() -> ""; else -> " $unit" }
}

/** The picture, the high, the low and the condition: the block under the title (anchored at the picture's top). */
@Composable
private fun BoxScope.Day(c: Ctx, d: JsonObject, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 46f
    val t = c.theme
    obj(d, "icon")?.let { icon ->
        val code = if (has(icon, "code")) str(icon, "code") else c.stateOf(icon)?.state
        val name = c.design.weatherIcon(str(icon, "codes"), code)
        // (drawn on the whole page, not in a box of its place: a Lottie's box is larger than what it draws, and a
        // box as small as the place would cut it to its size -- smaller and off to the left)
        val top = y(a, a)
        Crossfade(name, Modifier.fillMaxSize(), animationSpec = tween(400), label = "weather") { n ->
            // as the ESP32's: filling its 100 px place, centred
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { WeatherIcon(c, n, g.px(16f), top, g.px(100f), g.px(100f), g.px(2f), bottom = false) }
        }
    }
    val mx = obj(d, "max"); val mn = obj(d, "min"); val cond = obj(d, "condition")
    val high = degrees(c, mx); val low = degrees(c, mn)
    val words = if (cond != null) c.valueOf(cond) else ""
    /* The high and the low on one line, the same size (font 4), each after its arrow ("↑ 16°  ↓ 11°"), as the ESP32
       0.27.5 (forum #173: a high alone, large, read as the temperature now): with the condition in words the line at
       the top and the words under it, without them in the middle beside the icon. The low at the first of its places
       (6 px apart from x 200) past the high's width, as the ESP32's (layout WEATHER_LINE_*). */
    val up = c.design.glyph("arrow-up-thin").ifEmpty { c.design.glyph("arrow-up") }
    val down = c.design.glyph("arrow-down-thin").ifEmpty { c.design.glyph("arrow-down") }
    val top = words.isNotEmpty()
    val lineY = if (top) 50f else 73f
    val base = y(a, lineY + 46f) - g.px(Fonts.TEXT[4] * 0.21f)     // the field's text on its bottom
    val arrowCy = g.arrowOn(base, Fonts.ICON32)   // its foot on the digits' baseline, as the ESP32's (bottom-aligned)
    if (mx != null) {
        IconAt(up, g.px(128f + 16f), arrowCy, Fonts.ICON32, t.text.color())
        TextAt(high, g.px(160f), base, Fonts.TEXT[4], t.text.color(), maxWidth = g.px(120f))
    }
    if (mn != null) {
        val highEnd = if (mx != null) 160f + measure(high, Fonts.TEXT[4]) / g.s + 8f else 128f
        val k = ceil((highEnd - 200f) / 6f).toInt().coerceIn(0, 9)
        val ax = if (mx != null) 200f + k * 6f else 128f
        IconAt(down, g.px(ax + 16f), arrowCy, Fonts.ICON32, t.dim.color())
        TextAt(low, g.px(ax + 32f), base, Fonts.TEXT[4], t.dim.color(), maxWidth = minOf(g.px(120f), g.w - g.px(12f) - g.px(ax + 32f)))
    }
    if (top) TextMid(words, g.px(128f), y(a, 120f), Fonts.TEXT[3], t.text.color(), maxWidth = g.w - g.px(12f) - g.px(128f))
}

/**
 * A day on an upright screen (the ESP32's US design, taller): the picture large in the middle at the top, the high
 * and the low centred under it, the condition under them; the extras' cards two across, a little apart from them.
 */
@Composable
private fun BoxScope.UprightDay(c: Ctx, d: JsonObject) {
    val g = LocalGeo.current
    val t = c.theme
    val mid = g.w / 2f
    // the picture's place up to 200 px square (a moving one fills it with all its frames draw, the rain's drops too:
    // the cloud itself smaller), as large as leaves the rest room above the dots
    val rows = ((0 until MAX_WEATHER_EXTRAS).count { slot(d, "extras", it) != null } + 1) / 2
    val rest = g.px(8f + 44f + 34f + 28f) + rows * g.px(65f)
    val pic = (g.h - g.px(36f) - g.px(44f) - rest).coerceIn(g.px(120f), g.px(200f))
    var y = g.px(44f)
    obj(d, "icon")?.let { icon ->
        val code = if (has(icon, "code")) str(icon, "code") else c.stateOf(icon)?.state
        val name = c.design.weatherIcon(str(icon, "codes"), code)
        val picY = y   // (read when laid out: y goes on below)
        // (on the whole page, as Day's)
        Crossfade(name, Modifier.fillMaxSize(), animationSpec = tween(400), label = "weather") { n ->
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { WeatherIcon(c, n, mid - pic / 2, picY, pic, pic, g.px(2f), bottom = false, centreStill = true) }
        }
        y += pic + g.px(8f)
    }
    val mx = obj(d, "max"); val mn = obj(d, "min"); val cond = obj(d, "condition")
    val high = degrees(c, mx); val low = degrees(c, mn)
    val up = c.design.glyph("arrow-up-thin").ifEmpty { c.design.glyph("arrow-up") }
    val down = c.design.glyph("arrow-down-thin").ifEmpty { c.design.glyph("arrow-down") }
    // the high and the low on one line, centred: "↑ 16°   ↓ 11°"
    if (mx != null || mn != null) {
        val arrow = g.px(30f); val gap = g.px(18f)
        val hw = if (mx != null) arrow + measure(high, Fonts.TEXT[4]) else 0f
        val lw = if (mn != null) arrow + measure(low, Fonts.TEXT[4]) else 0f
        var x = mid - (hw + lw + (if (mx != null && mn != null) gap else 0f)) / 2
        val cy = y + g.px(20f)
        // the arrows' foot on the digits' baseline (TextMid: their capitals centred on cy), as the ESP32's
        val arrowCy = g.arrowOn(cy + g.px(Fonts.TEXT[4] * Fonts.CAP / 2), Fonts.ICON32)
        if (mx != null) {
            IconAt(up, x + g.px(14f), arrowCy, Fonts.ICON32, t.text.color())
            TextMid(high, x + arrow, cy, Fonts.TEXT[4], t.text.color())
            x += hw + gap
        }
        if (mn != null) {
            IconAt(down, x + g.px(14f), arrowCy, Fonts.ICON32, t.dim.color())
            TextMid(low, x + arrow, cy, Fonts.TEXT[4], t.dim.color())
        }
        y += g.px(44f)
    }
    val words = if (cond != null) c.valueOf(cond) else ""
    if (words.isNotEmpty()) {
        TextMid(words, mid, y + g.px(12f), Fonts.TEXT[3], t.text.color(), Align.CENTER, maxWidth = g.w - g.px(24f))
        y += g.px(34f)
    }
    // the extras: two across, 9 px apart
    y += g.px(28f)
    val gap = g.px(9f)
    val w = (g.w - 2 * g.px(12f) - gap) / 2; val h = g.px(56f)
    val extras = (0 until MAX_WEATHER_EXTRAS).mapNotNull { slot(d, "extras", it) }
    extras.forEachIndexed { k, e ->
        val x = g.px(12f) + (k % 2) * (w + gap)
        val top = y + (k / 2) * (h + gap)
        Box(Modifier.offset { IntOffset(x.roundToInt(), top.roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
            .background(t.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(10f))))
        IconAt(c.glyph(e), x + g.px(20f), top + h / 2, Fonts.ICON24, c.color(e, "color", t.accent).color())
        val tx = x + g.px(38f); val tw = w - g.px(44f)
        TextMid(c.valueOf(e), tx, top + g.px(19f), Fonts.TEXT[2], t.tileText.color(), maxWidth = tw)
        TextMid(str(e, "label"), tx, top + g.px(41f), Fonts.TEXT[0], t.tileDim.color(), maxWidth = tw)
    }
}

/**
 * The cards of the extras: three in a row, two rows (WEATHER_CHIPS); across the width, 9 px apart (on the design's
 * width as the ESP32's, wider on the first generation's 16:9).
 */
@Composable
private fun BoxScope.Extras(c: Ctx, d: JsonObject, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 166f
    val gap = g.px(9f)
    val w = maxOf(g.px(136f), (g.w - 2 * g.px(12f) - 2 * gap) / 3); val h = g.px(56f)
    for (k in 0 until MAX_WEATHER_EXTRAS) {
        val e = slot(d, "extras", k) ?: continue
        val x = g.px(12f) + (k % 3) * (w + gap)
        val top = y(a, 166f + (k / 3) * 64f)
        Box(Modifier.offset { IntOffset(x.roundToInt(), top.roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
            .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(10f))))
        IconAt(c.glyph(e), x + g.px(20f), top + h / 2, Fonts.ICON24, c.color(e, "color", c.theme.accent).color())
        val tx = x + g.px(38f); val tw = w - g.px(44f)
        TextMid(c.valueOf(e), tx, top + g.px(19f), Fonts.TEXT[2], c.theme.tileText.color(), maxWidth = tw)
        TextMid(str(e, "label"), tx, top + g.px(41f), Fonts.TEXT[0], c.theme.tileDim.color(), maxWidth = tw)
    }
}

// ------------------------------------------------------------ the feed (EngineFeed.cpp weather_feed_build)

private val feedJson = Json { isLenient = false }

/** A number as the ESP32 writes a feed's (number_text): whole without decimals, else as it is; the language's decimal. */
private fun numberText(v: Double, decimal: Char, decimals: Int = -1): String {
    var x = v
    if (decimals >= 0 && Math.abs(x) < 1e15) x = Math.round(x * Math.pow(10.0, decimals.toDouble())) / Math.pow(10.0, decimals.toDouble())
    val s = when {
        Math.abs(x) < 1e15 && x == Math.floor(x) -> (if (x == 0.0) 0L else x.toLong()).toString()
        decimals >= 0 -> "%.${decimals}f".format(java.util.Locale.ROOT, x)
        else -> "%.10g".format(java.util.Locale.ROOT, x).let { t ->
            if ('e' in t || 'E' in t || '.' !in t) t else t.trimEnd('0').trimEnd('.')
        }
    }
    return s.replace('.', decimal)
}

/** A value of the JSON as text: a text as it is, a number written out. */
private fun valueText(v: kotlinx.serialization.json.JsonElement?, decimal: Char): String {
    val p = v as? JsonPrimitive ?: return ""
    if (p.isString) return p.content
    return p.doubleOrNull?.let { numberText(it, decimal) } ?: ""
}

/** A temperature as a fixed value: a number in whole degrees with "°", a text as it is. */
private fun temperature(v: kotlinx.serialization.json.JsonElement?, decimal: Char): JsonObject? {
    val p = v as? JsonPrimitive ?: return null
    if (p.isString) return buildJsonObject { put("text", p.content) }
    val n = p.doubleOrNull ?: return null
    return buildJsonObject { put("text", numberText(n, decimal, 0)); put("unit", "°") }
}

/**
 * The days of a weather feed ({"item", "codes"}), each as a day of "days" has it, with fixed values: {"day": days
 * ahead, "title", "icon": {"code", "codes"}, "max", "min", "condition": {"text"}, "extras": [...]}. None (no state yet,
 * too long, no such JSON, no day from today on): one day that says so.
 */
@Composable
private fun feedDays(c: Ctx, feed: JsonObject): List<JsonObject> {
    val st = c.stateOf(str(feed, "item"))
    val raw = if (st == null || st.undefined) "" else st.state
    val today = c.now.toLocalDate()
    val l = c.lang
    return remember(raw, today, str(feed, "codes"), l) { buildFeedDays(raw, str(feed, "codes"), today, l) }
}

internal fun buildFeedDays(raw: String, codes: String, today: LocalDate, l: Lang): List<JsonObject> {
    fun note(text: String) = listOf(buildJsonObject {
        put("day", 0); put("note", true); put("condition", buildJsonObject { put("text", text) })
    })
    if (raw.isEmpty()) return note(l.undefined)
    if (raw.toByteArray().size > MAX_WEATHER_BYTES) return note(l.t("feed_too_long", "List too long"))
    val doc = runCatching { feedJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    val list = doc?.get("days") as? JsonArray ?: return note(raw)
    val set = str(doc, "codes", codes)
    val out = mutableListOf<JsonObject>()
    var i = -1
    for (e in list) {
        if (out.size >= MAX_WEATHER_DAYS) break
        val o = e as? JsonObject ?: continue
        i++
        val date = runCatching { LocalDate.parse(str(o, "date").take(10)) }.getOrNull()
        val ahead = date?.let { Format.days(today, it) } ?: i.toLong()   // without a date: the first is today
        if (ahead < 0 || ahead > 15) continue   // gone (a list from yesterday), or beyond a forecast's reach
        out += buildJsonObject {
            put("day", ahead)
            (o["title"] as? JsonPrimitive)?.takeIf { it.isString }?.let { put("title", it.content) }
            val code = valueText(o["icon"], '.')
            if (code.isNotEmpty()) put("icon", buildJsonObject {
                put("code", code)
                str(o, "codes", set).takeIf { it.isNotEmpty() }?.let { put("codes", it) }
            })
            temperature(o["max"], l.decimal)?.let { put("max", it) }
            temperature(o["min"], l.decimal)?.let { put("min", it) }
            str(o, "condition").takeIf { it.isNotEmpty() }?.let { t -> put("condition", buildJsonObject { put("text", t) }) }
            val extras = (o["extras"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.take(MAX_WEATHER_EXTRAS).orEmpty()
            if (extras.isNotEmpty()) put("extras", JsonArray(extras.map { x ->
                buildJsonObject {
                    for (k in listOf("icon", "label", "color"))
                        (x[k] as? JsonPrimitive)?.takeIf { it.isString }?.let { put(k, it.content) }
                    put("text", valueText(x["value"], l.decimal))
                }
            }))
        }
    }
    return out.ifEmpty { note(l.undefined) }
}
