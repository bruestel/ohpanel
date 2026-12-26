package net.bruestel.ohpanel.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

private const val REFRESH = "refresh"
private const val MAX_FEED_BYTES = 4096
private const val MAX_FEED_ROWS = 40

/**
 * An entity page (Engine::draw_entities, EngineLists.cpp; layout_eu.py ENTITY_*): rows of an icon, a label and a value
 * in one of three styles -- `list` (a thin line between rows), `cards` (two columns, the label small above the value),
 * `rows` (each on a card of its own). The rows its own, an openHAB group's members, or the list an item holds (feed).
 * As many as the screen holds on a sheet, further sheets by swiping (before the next page of the row).
 */
@Composable
fun EntitiesPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit) {
    val g = LocalGeo.current
    val style = str(page, "style", "list")
    val group = str(page, "group")
    val feed = obj(page, "feed")
    val ns = str(page, "metadata")
    LaunchedEffect(str(page, "id")) {
        ScreenItems.askInfo(60)
        if (group.isNotEmpty()) ScreenItems.askGroup(group, ns)
    }
    val feedView = if (feed != null) feedRows(c, page, feed) else null
    titleOf(feedView?.second?.ifEmpty { null } ?: str(page, "title"))
    val rows: List<JsonObject?> = when {
        feedView != null -> feedView.first
        group.isNotEmpty() -> groupRows(c, page, ScreenItems.groups["$group|$ns"])
        else -> (page["rows"] as? JsonArray)?.map { it as? JsonObject }.orEmpty()
    }
    val cards = style == "cards"
    val top = g.px(if (style == "list") 46f else 44f)
    val bottom = g.h - g.px(30f)
    val step0 = g.px(when (style) { "list" -> 35f; "rows" -> 36f; else -> 64f })
    // the cards two across (wide enough for dates and the like; the editor's places the same whatever the values);
    // upright (the first generation turned) one a line, the halves too narrow there
    val cols = if (cards && !g.upright) 2 else 1
    val perColumn = ((bottom - top + (if (cards) g.px(6f) else 0f)) / step0).toInt().coerceAtLeast(1)
    val per = perColumn * cols
    val sheets = ((rows.size + per - 1) / per).coerceAtLeast(1)
    // all on one sheet with height to spare (a few rows, the Gen2's square screen): a list's rows and the cards
    // taller, up to 50 and 84 px, rather than the lower part empty (the rows' cards and a feed as they are)
    // (the editor's edit mode: the place after the last, to add one, on the sheet too)
    val lines = ((rows.size + (if (LocalPreviewEdit.current) 1 else 0) + cols - 1) / cols).coerceAtLeast(1)
    val step = if (sheets > 1 || group.isNotEmpty() || feed != null || style == "rows") step0
        else if (cards) maxOf(step0, minOf((bottom - top + g.px(6f)) / lines, g.px(90f)))
        else maxOf(step0, minOf((bottom - top) / lines, g.px(50f)))
    val first = LocalPreviewSheet.current.coerceIn(0, sheets - 1)
    val pager = rememberPagerState(first) { sheets }
    sheetDots(if (sheets > 1) pager.currentPage to sheets else null)
    TellPager(pager)
    // the preview's places: the rows of the sheet shown and the place after the last (it adds one); fixed rows only
    LocalParts.current?.let { parts ->
        parts["sheets"] = floatArrayOf(sheets.toFloat()); parts["per"] = floatArrayOf(per.toFloat())
        if (group.isEmpty() && feed == null) for (r in 0 until per) {
            val i = first * per + r
            if (i > rows.size) break
            if (cards) {
                val cw = (g.w - g.px(24f) - (cols - 1) * g.px(6f)) / cols
                parts["row:$i"] = floatArrayOf(g.px(12f) + (r % cols) * (cw + g.px(6f)), top + (r / cols) * step, cw, step - g.px(6f))
            } else parts["row:$i"] = floatArrayOf(g.px(12f), top + r * step, g.w - g.px(24f), if (style == "rows") g.px(32f) else step - g.px(1f))
        }
    }
    HorizontalPager(pager, Modifier.fillMaxSize()) { sheet ->
        Box(Modifier.fillMaxSize()) {
            for (r in 0 until per) {
                val row = rows.getOrNull(sheet * per + r) ?: continue
                when (style) {
                    "cards" -> {
                        val cw = (g.w - g.px(24f) - (cols - 1) * g.px(6f)) / cols
                        Card(c, page, row, g.px(12f) + (r % cols) * (cw + g.px(6f)), top + (r / cols) * step, cw, step - g.px(6f))
                    }
                    else -> Row(c, page, row, top + r * step, style == "rows", if (style == "rows") g.px(32f) else step - g.px(1f),
                        line = style == "list" && r + 1 < per && rows.getOrNull(sheet * per + r + 1) != null)
                }
            }
        }
    }
}

/** A row's icon: a rule's, its line badge, or its own -- in its colour, a rule's icon_color first. */
@Composable
private fun BoxScope.RowIcon(c: Ctx, row: JsonObject, s: RuleStyle, cx: Float, cy: Float, em: Float) {
    val colour = s.iconColor ?: c.color(row, "color", c.theme.accent)
    val badge = if (s.icon.isEmpty()) str(row, "badge").filter { it.isLetterOrDigit() }.take(3) else ""
    if (badge.isNotEmpty()) Badge(badge, cx, cy, colour)
    else IconAt(if (s.icon.isNotEmpty()) c.design.glyph(s.icon) else c.glyph(row), cx, cy, em, colour.color())
}

@Composable
private fun BoxScope.Row(c: Ctx, page: JsonObject, row: JsonObject, y: Float, card: Boolean, h: Float, line: Boolean) {
    val g = LocalGeo.current
    val right = g.w - g.px(12f)
    val cy = y + h / 2
    if (card) Box(Modifier.offset { IntOffset(g.px(12f).roundToInt(), y.roundToInt()) }.size(g.dpOf(g.w - g.px(24f)), g.dpOf(h))
        .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(10f))))
    val s = c.styleOf(row, Format.arr(page, "value_style"))
    RowIcon(c, row, s, g.px(30f), cy, if (card) Fonts.ICON24 else Fonts.ICON32)
    val wide = flag(page, "wide") || flag(row, "wide")
    val value = c.valueOf(row, s, page)
    val blinkOff = s.blink > 0 && frameNow(2, s.blink.coerceIn(200, 2000)) == 1
    val valueColour = (s.color ?: c.color(row, "value_color", c.theme.text)).color()
    val valueEnd = right - g.px(if (card) 10f else 0f)
    val x0 = g.px(56f)
    if (wide) {
        if (!blinkOff) TextMid(value, x0, cy, Fonts.TEXT[2], valueColour, maxWidth = valueEnd - x0)
    } else {
        // a value that fits the narrow field leaves the label more room (ENTITY_VALUE_NARROW, ENTITY_VALUE_W)
        val vw = measure(value, Fonts.TEXT[2])
        val narrow = vw <= g.px(92f)
        // (upright, narrower: the label up to the value as wide as it is)
        val labelEnd = if (g.upright) valueEnd - minOf(vw, g.px(168f)) - g.px(12f) else valueEnd - g.px(if (narrow) 92f else 168f) - g.px(8f)
        val label = c.label(row)
        TextMid(label, x0, cy, fitEm(label, Fonts.TEXT[2], labelEnd - x0), c.theme.dim.color(), maxWidth = labelEnd - x0)
        if (!blinkOff) TextMid(value, valueEnd, cy, Fonts.TEXT[2], valueColour, Align.END, maxWidth = g.px(168f))
    }
    if (line) Box(Modifier.offset { IntOffset(x0.roundToInt(), (y + h).roundToInt()) }.size(g.dpOf(right - x0), g.dp(1.5f)).background(Color(0xFF5A5A5A)))
}

@Composable
private fun BoxScope.Card(c: Ctx, page: JsonObject, row: JsonObject, x: Float, y: Float, w: Float, h: Float) {
    val g = LocalGeo.current
    // a taller card (all on one sheet, room to spare): its value a size larger, label and value apart as in 58 px
    val big = h >= g.px(74f)
    val valueEm = if (big) Fonts.TEXT[3] else Fonts.TEXT[2]
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
        .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(12f))))
    val s = c.styleOf(row, Format.arr(page, "value_style"))
    RowIcon(c, row, s, x + g.px(24f), y + h / 2, Fonts.ICON32)
    val wide = flag(page, "wide") || flag(row, "wide")
    val value = c.valueOf(row, s, page)
    val blinkOff = s.blink > 0 && frameNow(2, s.blink.coerceIn(200, 2000)) == 1
    val tx = x + g.px(56f)
    val colour = (s.color ?: c.color(row, "value_color", c.theme.text)).color()
    if (wide) {
        if (!blinkOff) TextMid(value, tx, y + h / 2, Fonts.TEXT[2], colour, maxWidth = x + w - tx - g.px(8f))
    } else {
        val label = c.label(row)
        TextMid(label, tx, y + h / 2 - g.px(if (big) 15f else 14f), fitEm(label, if (big) Fonts.TEXT[1] else Fonts.TEXT[0], x + w - tx - g.px(8f)), c.theme.dim.color(), maxWidth = x + w - tx - g.px(8f))
        if (!blinkOff) TextMid(value, tx, y + h / 2 + g.px(if (big) 13f else 11f), fitEm(value, valueEm, x + w - tx - g.px(8f)), colour, maxWidth = x + w - tx - g.px(8f))
    }
}

/** A line badge ("S12"): a band in the icon's colour, rounded at its ends, its characters cut out of it. */
@Composable
private fun BoxScope.Badge(text: String, cx: Float, cy: Float, colour: Int) {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return
    val m = rememberTextMeasurer(8)
    val layout = m.measure(text.uppercase(), TextStyle(fontSize = g.sp(Fonts.TEXT[1]), fontFamily = design.ubuntu))
    val h = g.px(20f)
    // in a field of its own from the icon's left edge up to the label (as the design of 0.27.0 has it)
    val w = maxOf(layout.size.width + g.px(10f), h * 1.4f).coerceAtMost(g.px(40f))
    val left = maxOf(cx - w / 2, cx - g.px(17f))
    Box(Modifier.offset { IntOffset(left.roundToInt(), (cy - h / 2).roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawBehind {
            drawRoundRect(Color(colour), cornerRadius = CornerRadius(h / 2, h / 2))
            drawText(layout, Color.Black, Offset((w - layout.size.width) / 2, (h - layout.size.height) / 2), blendMode = BlendMode.Clear)
        })
}

/** A group's members as rows (Engine::rows_of): named, sorted, hidden by their metadata; the page's look for each. */
internal fun groupRows(c: Ctx, page: JsonObject, members: List<ScreenItems.Member>?, seenOn: MutableSet<String>? = null): List<JsonObject?> {
    members ?: return emptyList()
    val ns = str(page, "metadata"); val template = str(page, "label")
    val buttons = str(page, "type") == "buttons"
    fun order(m: ScreenItems.Member) = m.meta["order"]?.toDoubleOrNull() ?: Double.MAX_VALUE
    return members.filter { m ->
        (!buttons || m.type.isEmpty() || m.type == "Switch" || m.type == "Dimmer" || m.type == "Color") && m.meta["hidden"] != "true"
    }.sortedBy { order(it) }.map { m ->
        val withMeta = ns.isNotEmpty() && m.metaValue != null
        var text = if (!withMeta) m.label else if (template.isEmpty()) m.metaValue!!.ifEmpty { m.label } else template
        if (withMeta && template.isNotEmpty())
            text = Regex("""\{([^}]*)\}""").replace(text) { r -> val k = r.groupValues[1]; if (k == "value") m.metaValue!! else if (k == "label") m.label else m.meta[k].orEmpty() }
        val row = buildMap<String, JsonElement> {
            put("item", JsonPrimitive(m.name)); put("label", JsonPrimitive(text))
            if (ns.isNotEmpty()) put("meta", JsonObject(m.meta.mapValues { JsonPrimitive(it.value) } + ("value" to JsonPrimitive(m.metaValue.orEmpty()))))
            for (k in listOf("icon", "color", "value_color", "value_style", "format", "factor", "confirm")) page[k]?.let { put(k, it) }
            when {
                m.meta["icon"] != null -> put("icon", JsonPrimitive(m.meta["icon"]))
                m.category.isNotEmpty() && c.design.ohIcon(m.category, null).isNotEmpty() -> put("icon", JsonPrimitive("openhab"))
            }
            if (m.category.isNotEmpty()) put("category", JsonPrimitive(m.category))
            m.meta["badge"]?.takeIf { it.isNotEmpty() }?.let { put("badge", JsonPrimitive(it)) }
        }
        // "only_on": those on as the page opened or since ([seenOn]) stay, grey, so that no tile moves under a finger
        val lit = c.on(JsonObject(row))
        if (lit) seenOn?.add(m.name)
        if (buttons && flag(page, "only_on") && c.stateOf(m.name) != null && !lit && seenOn?.contains(m.name) != true) null else JsonObject(row)
    }.filterNotNull()
}

/** A feed's state machine: asked as the page opens ("Loading..."), again every "refresh", "No answer" after "timeout". */
private class FeedAsk {
    var asked by mutableStateOf(false)
    var waiting by mutableStateOf(false)
    var quiet by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var since by mutableLongStateOf(0L)
    var raw by mutableStateOf<String?>(null)
    /** how many states had come as it was asked: a later one is the answer */
    var before by mutableIntStateOf(0)
}

private val lenient = Json { isLenient = false }

/** The feed's rows and its own title (EngineFeed.cpp). */
@Composable
private fun feedRows(c: Ctx, page: JsonObject, feed: JsonObject): Pair<List<JsonObject?>, String> {
    val item = str(feed, "item")
    val ask = remember(str(page, "id")) { FeedAsk() }
    val asks = (feed["ask"] as? JsonPrimitive)?.content != "false"
    val refresh = (int(feed, "refresh") ?: 0).coerceAtLeast(0)
    val timeout = (int(feed, "timeout") ?: 15).coerceIn(2, 120)
    val st = c.stateOf(item)
    val came = ScreenItems.states.count(item)
    // the state as the list, unless it is the "refresh" a panel asked with (the list drawn stays)
    if (st != null && st.state != REFRESH) {
        val raw = if (st.undefined) "" else st.state
        if (if (ask.waiting) came != ask.before else raw != ask.raw) { ask.raw = raw; ask.waiting = false; ask.quiet = false; ask.failed = false }
    }
    // asked each time the page comes into view, not beside the one shown (the row's neighbours are composed too)
    val view = inView()
    LaunchedEffect(item, view) {
        if (!asks || view == 0) { ask.waiting = false; return@LaunchedEffect }
        ask.before = ScreenItems.states.count(item)
        ScreenItems.command(item, REFRESH)
        ask.waiting = true; ask.quiet = false; ask.failed = false; ask.since = System.currentTimeMillis()
        while (true) {
            delay(1000)
            // no answer in time: said so (the list before it is no longer current); asked again quietly: it stays
            if (ask.waiting && System.currentTimeMillis() - ask.since >= timeout * 1000L) { ask.waiting = false; if (!ask.quiet) ask.failed = true }
            if (!ask.waiting && refresh > 0 && !ScreenItems.dark && System.currentTimeMillis() - ask.since >= refresh * 1000L) {
                ask.before = ScreenItems.states.count(item)
                ScreenItems.command(item, REFRESH)
                ask.waiting = true; ask.quiet = true; ask.since = System.currentTimeMillis()
            }
        }
    }
    val l = c.lang
    fun note(text: String, icon: String, colour: String? = null) = buildJsonObject {
        put("wide", true); put("text", text); put("icon", icon); colour?.let { put("color", it); put("value_color", it) }
    }
    if ((ask.waiting && !ask.quiet) || (ask.raw == null && !ask.failed)) return listOf<JsonObject?>(note(l.t("feed_loading", "Loading..."), "timer-sand")) to ""
    if (ask.failed) return listOf<JsonObject?>(note(l.t("feed_no_answer", "No answer from openHAB"), "alert-circle-outline", "yellow")) to ""
    val raw = ask.raw.orEmpty()
    if (raw.toByteArray().size > MAX_FEED_BYTES) return listOf<JsonObject?>(note(l.t("feed_too_long", "List too long"), "alert-circle-outline", "yellow")) to ""
    val t = raw.trimStart()
    if (!(t.startsWith("[") || t.startsWith("{"))) return (if (raw.isEmpty()) emptyList() else listOf<JsonObject?>(note(raw, "information-outline"))) to ""
    val doc = runCatching { lenient.parseToJsonElement(raw) }.getOrNull()
    val list = doc as? JsonArray ?: (doc as? JsonObject)?.get("rows") as? JsonArray
        ?: return listOf<JsonObject?>(note(l.t("feed_invalid", "Invalid list (JSON)"), "alert-circle-outline", "yellow")) to ""
    val out = mutableListOf<JsonObject?>()
    (doc as? JsonObject)?.let { o -> str(o, "note").takeIf { it.isNotEmpty() }?.let { out += note(it, "information-outline") } }
    for (e in list.take(MAX_FEED_ROWS)) {
        if (e is JsonNull) { out += null; continue }
        val o = e as? JsonObject ?: continue
        out += JsonObject(buildMap {
            put("label", JsonPrimitive(str(o, "label")))
            put("text", JsonPrimitive((o["value"] as? JsonPrimitive)?.content.orEmpty()))
            for (k in listOf("icon", "badge", "color", "value_color", "wide", "scroll")) o[k]?.let { put(k, it) }
            if (!has(o, "icon")) page["icon"]?.let { put("icon", it) }
            if (!has(o, "color")) page["color"]?.let { put("color", it) }
            if (!has(o, "value_color")) page["value_color"]?.let { put("value_color", it) }
        })
    }
    return out to str(doc as? JsonObject, "title")
}

/** Dots for a page's sheets (a page opened over the swipe row): the one shown larger, gliding to the next as the row's
 *  dots do (RowDotsOver). [cy]: their height on the page, at its foot otherwise. */
@Composable
fun BoxScope.SheetDots(at: Int, n: Int, pager: androidx.compose.foundation.pager.PagerState? = null, cy: Float? = null) {
    val g = LocalGeo.current
    val step = g.px(24f)
    val y = cy ?: (g.h - g.px(17f))
    val pos by androidx.compose.animation.core.animateFloatAsState(at.toFloat(), androidx.compose.animation.core.tween(220), label = "sheet")
    val dot = Color(0xFFC8CCC8)
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val x0 = size.width / 2f - step * (n - 1) / 2
        for (k in 0 until n) drawCircle(dot, g.px(3f), androidx.compose.ui.geometry.Offset(x0 + k * step, y))
        // with its pager: as the finger moves it (read as it is drawn), else gliding to the sheet told
        val p = pager?.let { sheetPosition(it).coerceIn(0f, n - 1f) } ?: pos
        drawCircle(dot, g.px(5f), androidx.compose.ui.geometry.Offset(x0 + p * step, y))
    }
}
