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
    val pager = rememberPagerState { days.size }
    val at = pager.currentPage.coerceIn(0, days.size - 1)
    titleOf(dayTitle(c, days[at]))
    sheetDots(if (days.size > 1) at to days.size else null)
    // a block's place, as on home: x scaled, y where the block begins on this screen plus inside it scaled
    fun y(anchor: Float, inside: Float) = anchor * g.sy + (inside - anchor) * g.s
    HorizontalPager(pager, Modifier.fillMaxSize()) { k ->
        val d = days.getOrNull(k) ?: return@HorizontalPager
        Box(Modifier.fillMaxSize()) {
            Day(c, d, ::y)
            Extras(c, d, ::y)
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
        val pic = c.design.weatherPicture(c.design.weatherIcon(str(icon, "codes"), code), t)
        Crossfade(pic, Modifier.offset { IntOffset(g.px(16f).roundToInt(), y(a, a).roundToInt()) }.size(g.dp(100f), g.dp(100f)),
            animationSpec = tween(400), label = "weather") { p ->
            if (p != null) Image(p, null, Modifier.fillMaxSize())
        }
    }
    val mx = obj(d, "max"); val mn = obj(d, "min"); val cond = obj(d, "condition")
    val high = degrees(c, mx); val low = degrees(c, mn)
    val words = if (cond != null) c.valueOf(cond) else ""
    val arrow = c.design.glyph("arrow-down-thin").ifEmpty { c.design.glyph("arrow-down") }
    val x0 = g.px(128f)
    if (words.isNotEmpty()) {
        // the high a size smaller, the low right after it (at the next of its places the high's width leaves), the
        // condition large under them
        val bottom = y(a, 96f)
        if (mx != null) TextAt(high, x0, bottom - g.px(Fonts.TEXT[4] * 0.21f), Fonts.TEXT[4], t.text.color(), maxWidth = g.px(150f))
        if (mn != null) {
            val need = 128f + (if (high.isEmpty()) 0f else measure(high, Fonts.TEXT[4]) / g.s + 10f)
            val k = ceil((need - 172f) / 10f).toInt().coerceIn(0, 9)
            val ax = 172f + k * 10f
            IconAt(arrow, g.px(ax + 13f), y(a, 87f), Fonts.ICON24, t.dim.color())
            TextAt(low, g.px(ax + 26f), bottom - g.px(Fonts.TEXT[3] * 0.25f), Fonts.TEXT[3], t.dim.color(), maxWidth = g.px(110f))
        }
        TextMid(words, x0, y(a, 120f), Fonts.TEXT[3], t.text.color(), maxWidth = g.w - g.px(12f) - x0)
    } else {
        if (mx != null) TextMid(high, x0, y(a, 77f), Fonts.TEXT[5], t.text.color(), maxWidth = g.px(300f))
        if (mn != null) {
            IconAt(arrow, g.px(141f), y(a, 121f), Fonts.ICON24, t.dim.color())
            TextMid(low, g.px(156f), y(a, 121f), Fonts.TEXT[3], t.dim.color(), maxWidth = g.px(270f))
        }
    }
}

/** The cards of the extras: three in a row, two rows (WEATHER_CHIPS). */
@Composable
private fun BoxScope.Extras(c: Ctx, d: JsonObject, y: (Float, Float) -> Float) {
    val g = LocalGeo.current
    val a = 166f
    val w = g.px(136f); val h = g.px(56f)
    for (k in 0 until MAX_WEATHER_EXTRAS) {
        val e = slot(d, "extras", k) ?: continue
        val x = g.px(12f + (k % 3) * 145f)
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
