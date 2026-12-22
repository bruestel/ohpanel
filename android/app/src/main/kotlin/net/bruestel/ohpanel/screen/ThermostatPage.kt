package net.bruestel.ohpanel.screen

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.arr
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.num
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The ring: from the lower left, clockwise, three quarters round, open below (EngineThermostat.cpp kRingFrom). */
private const val RING_FROM = 135f
private const val RING_SWEEP = 270f
/** in design px of the ring (layout_eu.py THERMO_*): the beads' circle, a bead's, the knob's radius, the touch margin */
private const val RING_R = 112f
private const val RING_BEAD = 7f
private const val RING_KNOB = 11f
private const val RING_MARGIN = 18f
/** from the ring's middle: its top's outer edge above, the power pill's bottom below */
private const val RING_ABOVE = RING_R + RING_BEAD
private const val RING_BELOW = 108f
/** how far past the ring's ends a touch still takes hold of it, in degrees: its knob there and half a finger */
private const val RING_PAST = 12f

/**
 * Whether a touch [x], [y] ring px from the ring's middle takes hold of it: not inside it, not beyond its margin, not
 * in its opening -- the nearer end there would be the lowest or the highest temperature sent, for a finger that
 * missed minus or plus (under the ring on an upright screen).
 */
internal fun onRing(x: Float, y: Float): Boolean {
    val r = kotlin.math.hypot(x, y)
    if (r < RING_R - 2.5f * RING_BEAD || r > RING_R + RING_MARGIN) return false
    val past = ((Math.toDegrees(atan2(y, x).toDouble()) - RING_FROM) % 360 + 360) % 360   // from its start, clockwise
    return past <= RING_SWEEP + RING_PAST || past >= 360 - RING_PAST
}
private const val SENT_MS = 6000L
private const val MODE_MS = 3000L
private val HEATING = Color(0xFFFF8A3D)
private val COOLING = Color(0xFF4FC3F7)
/** a mode pill's width by how many there are (THERMO_MODE_W) */
private val MODE_W = mapOf(1 to 120f, 2 to 110f, 3 to 96f, 4 to 90f)

/** The target's ends and step (Engine::thermo_range). */
private data class ThermoRange(val min: Double, val max: Double, val step: Double) {
    fun snap(v: Double) = (min + Math.round((v - min) / step) * step).coerceIn(min, max)
    /** as many decimals as the step has */
    val decimals: Int get() = if (abs(step - Math.round(step)) < 1e-6) 0 else if (abs(step * 10 - Math.round(step * 10)) < 1e-6) 1 else 2
}

/** The page's, else the item's in openHAB (its state description), else 5 .. 30 by 0.5. */
private fun rangeOf(page: JsonObject, limits: ScreenItems.Member?): ThermoRange {
    var step = num(page, "step") ?: limits?.step ?: 0.5
    if (step <= 0) step = 0.5
    val min = num(page, "min") ?: limits?.min ?: 5.0
    var max = num(page, "max") ?: limits?.max ?: 30.0
    if (max <= min) max = min + step
    return ThermoRange(min, max, step)
}

/** The modes to choose from: the page's "modes" (label, value), else the mode item's options in openHAB; 4 at most;
 *  none without a mode item. */
private fun modesOf(page: JsonObject): List<Pair<String, String>> {
    val item = str(obj(page, "mode"), "item")
    if (item.isEmpty()) return emptyList()
    val own = (page["modes"] as? JsonArray)?.mapNotNull { e ->
        (e as? JsonObject)?.let { str(it, "label", str(it, "value")) to str(it, "value") }
    }
    return (own ?: ScreenItems.options[item]?.map { it.label.ifEmpty { it.value } to it.value }).orEmpty().take(4)
}

/** x (0..1) to the power `curve` (0.25, 0.5, 0.75, 1, 1.5, 2), as EngineThermostat.cpp curved(). */
private fun curved(x: Double, curve: Double): Double {
    val r = sqrt(x); val rr = sqrt(r)
    return when ((curve * 4).roundToInt()) { 1 -> rr; 2 -> r; 3 -> r * rr; 6 -> x * r; 8 -> x * x; else -> x }
}

/** "style": "gradient": #00a0ff to #ff2828 along the ring, by its curve. */
private fun gradientAt(p: Double, curve: Double): Color {
    val f = curved(p.coerceIn(0.0, 1.0), curve)
    return Color((255 * f).roundToInt(), (160 - 120 * f).roundToInt(), (255 - 215 * f).roundToInt())
}

/** The gradient as a sweep round the ring's middle: a sweep starts at 3 o'clock, the ring at 135 deg and goes past 360. */
private fun ringBrush(center: Offset, curve: Double): Brush {
    val stops = ArrayList<Pair<Float, Color>>()
    val n = 90
    for (i in 0..n) {
        val p = i.toDouble() / n
        stops += ((RING_FROM + RING_SWEEP * p) % 360f / 360f).toFloat() to gradientAt(p, curve)
    }
    val wrap = gradientAt((360.0 - RING_FROM) / RING_SWEEP, curve)
    stops += 0f to wrap; stops += 1f to wrap
    // the opening: the end's colour, then the start's (the round caps reach into it)
    stops += 0.2f to gradientAt(1.0, curve); stops += 0.3f to gradientAt(0.0, curve)
    stops.sortBy { it.first }
    return Brush.sweepGradient(*stops.toTypedArray(), center = center)
}

/** A pill with an icon before its label, both centred: lit in the accent, its ink white -- else the tile's. */
@Composable
internal fun BoxScope.PillWithIcon(
    c: Ctx, x: Float, y: Float, w: Float, h: Float, glyph: String, label: String, lit: Boolean,
    em: Float, iconEm: Float, onClick: () -> Unit,
) {
    val g = LocalGeo.current
    val t = c.theme
    val bg by animateColorAsState((if (lit) t.accent else t.tile).color(), tween(220), label = "pill")
    val ink by animateColorAsState((if (lit) Color.White else t.tileDim.color()), tween(220), label = "pill")
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "pill")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .background(bg, RoundedCornerShape(50)).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        val iconW = if (glyph.isEmpty()) 0f else g.px(24f) * iconEm / Fonts.ICON24
        val gap = if (glyph.isEmpty() || label.isEmpty()) 0f else g.px(6f) * iconEm / Fonts.ICON24
        val room = w - g.px(16f) - iconW - gap
        val tw = minOf(measure(label, em), room)
        val x0 = (w - (iconW + gap + tw)) / 2
        if (glyph.isNotEmpty()) IconAt(glyph, x0 + iconW / 2, h / 2, iconEm, ink)
        if (label.isNotEmpty()) TextMid(label, x0 + iconW + gap, h / 2, em, ink, maxWidth = room + 1)
    }
}

/** Minus or plus: its icon on a disc, in the accent while pressed; gone (faded) while the mode locks the target. */
@Composable
private fun BoxScope.RoundKey(c: Ctx, cx: Float, cy: Float, r: Float, glyph: String, shown: Boolean, onClick: () -> Unit) {
    val g = LocalGeo.current
    val fade by animateFloatAsState(if (shown) 1f else 0f, tween(250), label = "round")
    if (fade <= 0.01f) return
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = 0.5f, stiffness = 700f), label = "round")
    val ink by animateColorAsState((if (pressed) c.theme.accent else c.theme.tileText).color(), tween(120), label = "round")
    Box(Modifier.offset { IntOffset((cx - r).roundToInt(), (cy - r).roundToInt()) }.size(g.dpOf(2 * r), g.dpOf(2 * r))
        .alpha(fade).scale(scale * (0.85f + 0.15f * fade))
        .background(c.theme.pill.color(), CircleShape)
        .clickable(press, null, enabled = shown) { ScreenItems.touched(); onClick() }) {
        IconAt(glyph, r, r, Fonts.ICON32 * r / g.px(24f), ink)
    }
}

/**
 * The thermostat page (Engine::draw_thermostat, EngineThermostat.cpp): a ring of three quarters of a circle in the
 * middle, open below, filled as far as the target with a knob where it ends -- dragging on it sets the target, sent
 * when let go --; inside it the temperature now large, the target under it, whether it heats or cools; minus and
 * plus beside it; on / off ("switch") in the ring's opening; the modes as pills under it.
 */
@Composable
fun ThermostatPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val id = str(page, "id")
    val item = str(page, "item")
    LaunchedEffect(item) {
        if (item.isNotEmpty()) ScreenItems.askMeta(item, "")
        // the modes from openHAB where the page names none
        str(obj(page, "mode"), "item").takeIf { it.isNotEmpty() && page["modes"] == null }?.let { ScreenItems.askOptions(it) }
    }
    titleOf(str(page, "title"))
    sheetDots(null)
    val r = rangeOf(page, ScreenItems.metas["$item|"])
    val modes = modesOf(page)
    val mode = obj(page, "mode")
    val sw = obj(page, "switch")
    val own = c.stateOf(page)

    // the finger's target on the ring, one sent (until the item says so, 6 s at most), a mode tapped (3 s)
    var drag by remember(id) { mutableStateOf<Double?>(null) }
    var sent by remember(id) { mutableStateOf<Double?>(null) }
    var sentAt by remember(id) { mutableLongStateOf(0L) }
    var tapped by remember(id) { mutableIntStateOf(-1) }
    var tappedAt by remember(id) { mutableLongStateOf(0L) }
    LaunchedEffect(sentAt) { if (sent != null) { delay(SENT_MS); sent = null } }
    LaunchedEffect(tappedAt) { if (tapped >= 0) { delay(MODE_MS); tapped = -1 } }
    LaunchedEffect(own?.numeric, sent) { val v = sent; val n = own?.numeric; if (v != null && n != null && abs(n - v) < 1e-3) sent = null }
    val modeNow = c.stateOf(mode)?.state.orEmpty()
    LaunchedEffect(modeNow, tapped) { if (tapped >= 0 && modes.getOrNull(tapped)?.second == modeNow) tapped = -1 }

    // off ("switch" with "locked" and its item off): "off" for the target, the ring grey, no minus / plus, no mode lit
    val swState = c.stateOf(sw)
    val off = flag(sw, "locked") && str(sw, "item").isNotEmpty() && swState != null && !swState.undefined && !c.on(sw)
    // the mode's rules: the first that holds with "locked": the target not to be set now
    val modeState = c.stateOf(mode)
    val locked = off || (modeState != null && (arr(mode, "value_style")?.firstOrNull { e ->
        (e as? JsonObject)?.let { Format.ruleMatchesAt(it, modeState, { c.now }, obj(mode, "meta"), c.lookup) } == true
    } as? JsonObject)?.let { flag(it, "locked") } == true)
    val target: Double? = drag ?: sent ?: own?.takeIf { !it.undefined }?.numeric
    val share = if (off || target == null) -1f else ((target - r.min) / (r.max - r.min)).coerceIn(0.0, 1.0).toFloat()

    fun text(v: Double): String {
        val unit = str(page, "unit").ifEmpty { own?.let { Format.unitOf(it) }.orEmpty() }
        return Format.number(r.snap(v), r.decimals, false, c.lang.decimal) + if (unit.isEmpty() || unit == "°") "°" else " $unit"
    }
    fun send(v0: Double) {
        val v = r.snap(v0)
        sent = v; sentAt = System.currentTimeMillis()
        if (item.isEmpty()) return
        val number = "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')
        val unit = own?.unit.orEmpty()
        ScreenItems.command(item, if (unit.isEmpty()) number else "$number $unit")
    }

    // the geometry: minus / plus at the sides, the modes at the bottom, the ring as large as the rest takes (EU: as
    // the ESP32's), its parts scaled with it (kr: screen px per design px of the ring)
    val n = modes.size
    val ms = if (n == 0) g.s else minOf(g.s * 1.15f, (g.w - g.px(24f)) / (n * MODE_W.getValue(n) + (n - 1) * 10f))
    val modesH = 32f * ms
    val modesY = g.h - g.px(12f) - modesH
    val top = g.px(36f)
    val bottom = if (n == 0) g.h - g.px(12f) else modesY - g.px(10f)
    val br = g.px(26f)
    val bx = g.px(18f) + br
    // upright (the ESP32's US design): minus and plus under the ring, the ring as wide as the screen allows
    val up = g.upright
    val keysRow = if (up) 2 * br + g.px(16f) else 0f
    val kr = if (up) minOf(g.s * 1.6f, (g.w / 2f - g.px(12f)) / (RING_R + RING_MARGIN), (bottom - top - keysRow) / (RING_ABOVE + RING_BELOW))
        else minOf(g.s * 1.3f, (g.w / 2f - (bx + br + g.px(10f))) / RING_ABOVE, (bottom - top) / (RING_ABOVE + RING_BELOW))
    val emK = kr / g.s
    val cx = g.w / 2f
    val cy = top + ((bottom - top - keysRow) - (RING_ABOVE + RING_BELOW) * kr) * 0.45f + RING_ABOVE * kr
    val keysY = if (up) cy + RING_BELOW * kr + g.px(8f) + br else cy
    val radius = RING_R * kr
    val side = 2 * (RING_R + RING_MARGIN) * kr

    val dragging = drag != null
    val shownShare by animateFloatAsState(if (share < 0) 0f else share,
        if (dragging) snap() else tween(450, easing = FastOutSlowInEasing), label = "ring")
    val fillFade by animateFloatAsState(if (share < 0) 0f else 1f, tween(250), label = "fill")
    // the knob is what a finger takes hold of: gone with minus and plus while the target is locked, the ring then only
    // shows it
    val knobFade by animateFloatAsState(if (share < 0 || locked) 0f else 1f, tween(250), label = "knob")
    val knobGrow by animateFloatAsState(if (dragging) 1.25f else 1f, spring(dampingRatio = 0.5f, stiffness = 500f), label = "knob")
    val fillColour by animateColorAsState(t.accent.color(), tween(250), label = "ring")
    val gradient = str(page, "style") == "gradient"
    val curve = num(page, "curve") ?: 0.5

    val doSend = rememberUpdatedState(::send)
    val isLocked = rememberUpdatedState(locked)
    val range = rememberUpdatedState(r)

    Box(Modifier.fillMaxSize()) {
        // the ring: its touch area a square round it; a touch has to begin on the ring (onRing)
        Canvas(Modifier.offset { IntOffset((cx - side / 2).roundToInt(), (cy - side / 2).roundToInt()) }.size(g.dpOf(side), g.dpOf(side))
            .pointerInput(id, radius, kr) {
                fun valueAt(p: Offset): Double {
                    val rr = range.value
                    var a = atan2(p.y - size.height / 2f, p.x - size.width / 2f).toDouble()
                    val from = Math.toRadians(RING_FROM.toDouble()); val sweep = Math.toRadians(RING_SWEEP.toDouble())
                    while (a < from) a += 2 * Math.PI
                    var s = (a - from) / sweep
                    if (s > 1) s = if (s < 1 + (2 * Math.PI - sweep) / sweep / 2) 1.0 else 0.0   // in the opening: the nearer end
                    return rr.snap(rr.min + s * (rr.max - rr.min))
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (isLocked.value) return@awaitEachGesture
                    val d0 = down.position - Offset(size.width / 2f, size.height / 2f)
                    if (!onRing(d0.x / kr, d0.y / kr)) return@awaitEachGesture
                    drag = valueAt(down.position)   // shown at once
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            val v = drag
                            drag = null
                            if (v != null) { ScreenItems.touched(); doSend.value(v) }
                            return@awaitEachGesture
                        }
                        val d = ch.position - down.position
                        if (!moved) {
                            if (d.getDistance() < viewConfiguration.touchSlop) continue
                            // sideways where the ring runs up and down: a swipe (the next page), not the ring's
                            if (abs(d.x) > 2 * abs(d.y) && abs(cos(atan2(d0.y, d0.x))) > 0.7f) { drag = null; return@awaitEachGesture }
                            moved = true
                        }
                        ch.consume()
                        drag = valueAt(ch.position)
                    }
                    drag = null
                }
            }) {
            val ctr = Offset(size.width / 2, size.height / 2)
            val arcTopLeft = Offset(ctr.x - radius, ctr.y - radius)
            val arcSize = Size(2 * radius, 2 * radius)
            val stroke = Stroke(width = 2 * RING_BEAD * kr, cap = StrokeCap.Round)
            drawArc(t.track.color(), RING_FROM, RING_SWEEP, false, arcTopLeft, arcSize, style = stroke)
            if (fillFade > 0.01f) {
                val sweep = RING_SWEEP * shownShare
                if (gradient) drawArc(ringBrush(ctr, curve), RING_FROM, sweep, false, arcTopLeft, arcSize, alpha = fillFade, style = stroke)
                else drawArc(fillColour, RING_FROM, sweep, false, arcTopLeft, arcSize, alpha = fillFade, style = stroke)
                if (knobFade > 0.01f) {
                    val a = Math.toRadians((RING_FROM + sweep).toDouble())
                    val k = Offset(ctr.x + radius * cos(a).toFloat(), ctr.y + radius * sin(a).toFloat())
                    val kR = RING_KNOB * kr * knobGrow
                    drawCircle(Color.Black.copy(alpha = 0.28f * knobFade), kR + 1.5f * kr, k + Offset(0f, 1.5f * kr))
                    drawCircle(t.tileText.color().copy(alpha = knobFade), kR, k)
                }
            }
        }

        // the temperature now: its number large, the degree sign after it (the number centred without it)
        val current = obj(page, "current")
        if (str(current, "item").isNotEmpty()) {
            val s = c.stateOf(current)
            val known = s?.numeric != null && !s.undefined
            val nowAnim by animateFloatAsState((s?.numeric ?: 0.0).toFloat(), tween(600, easing = FastOutSlowInEasing), label = "now")
            val y = cy - 19f * kr
            if (!known) TextMid(c.lang.undefined, cx, y, Fonts.TEXT[6] * emK, t.text.color(), Align.CENTER)
            else {
                val number = Format.number(nowAnim.toDouble(), 1, false, c.lang.decimal)
                val unit = str(page, "unit")
                val degree = unit.isEmpty() || unit == "°"
                val whole = if (degree) "$number°" else number + unit
                // a unit wider than the field: a size smaller
                val em = if (measure(whole, Fonts.TEXT[6] * emK) > 170f * kr) Fonts.TEXT[5] * emK else Fonts.TEXT[6] * emK
                if (degree) {
                    val w = measure(number, em)
                    TextMid(number, cx, y, em, t.text.color(), Align.CENTER)
                    TextMid("°", cx + w / 2, y, em, t.text.color())
                } else TextMid(whole, cx, y, em, t.text.color(), Align.CENTER, maxWidth = 176f * kr)
            }
        }
        // the target under it
        TextMid(if (off) c.lang.off else c.lang.t("thermostat_target", "Target") + " " + (target?.let { text(it) } ?: c.lang.undefined),
            cx, cy + 35f * kr, Fonts.TEXT[2] * emK, t.dim.color(), Align.CENTER, maxWidth = 176f * kr)
        // heating or cooling: its icon and word in its colour, centred together
        val heating = !off && str(obj(page, "heating"), "item").isNotEmpty() && c.on(obj(page, "heating"))
        val cooling = !off && !heating && str(obj(page, "cooling"), "item").isNotEmpty() && c.on(obj(page, "cooling"))
        Crossfade(if (heating) 1 else if (cooling) 2 else 0, Modifier.fillMaxSize(), tween(300), label = "heat") { which ->
            Box(Modifier.fillMaxSize()) {
                if (which != 0) {
                    val colour = if (which == 1) HEATING else COOLING
                    val word = if (which == 1) c.lang.t("heating", "heating") else c.lang.t("cooling", "cooling")
                    val iconW = 24f * kr; val gap = 4f * kr
                    val em = Fonts.TEXT[1] * emK
                    val tw = minOf(measure(word, em), 150f * kr - iconW - gap)
                    val x0 = cx - (iconW + gap + tw) / 2
                    val y = cy + 58f * kr
                    IconAt(c.design.glyph(if (which == 1) "fire" else "snowflake"), x0 + iconW / 2, y, Fonts.ICON24 * emK, colour)
                    TextMid(word, x0 + iconW + gap, y + 2f * kr, em, colour, maxWidth = tw + 1)
                }
            }
        }
        // on / off: a pill in the ring's opening, in the accent while on (not known yet: as on)
        if (str(sw, "item").isNotEmpty()) {
            val lit = swState == null || swState.undefined || c.on(sw)
            PillWithIcon(c, cx - 48f * kr, cy + 78f * kr, 96f * kr, 30f * kr, c.design.glyph(str(sw, "icon", "power")),
                str(sw, "label", if (lit) c.lang.on else c.lang.off), lit, Fonts.TEXT[1] * emK, Fonts.ICON24 * emK) {
                str(sw, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, c.toggleCommand(sw!!)) }
            }
        }
        // minus and plus beside the ring: a step from the target shown
        for ((k, name) in listOf("minus", "plus").withIndex()) {
            RoundKey(c, if (k == 0) bx else g.w - bx, keysY, br, c.design.glyph(name), !locked) {
                if (!locked) target?.let { send(it + if (k == 1) r.step else -r.step) }
            }
        }
        // the modes: a pill each, centred under the ring; the one it is in (or just tapped) in the accent
        if (n > 0) {
            val w = MODE_W.getValue(n) * ms; val gap = 10f * ms
            val left = cx - (n * w + (n - 1) * gap) / 2
            modes.forEachIndexed { k, (label, value) ->
                val at = (!off && modeNow == value && tapped < 0) || tapped == k
                LabelPill(c, left + k * (w + gap), modesY, w, modesH, label, at, Fonts.TEXT[2] * ms / g.s) {
                    str(mode, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, value) }
                    tapped = k; tappedAt = System.currentTimeMillis()
                }
            }
        }
    }
}
