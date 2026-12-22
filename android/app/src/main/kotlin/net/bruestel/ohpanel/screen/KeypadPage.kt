package net.bruestel.ohpanel.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

private const val LONGEST = 8              // the code's places at most (ohpanel_hmi.py KEYPAD_LONGEST)
private val REFUSED = Color(0xFFF87171)    // not accepted
private const val SENT_MS = 2000L          // "sent" shows this long
private const val MESSAGE_MS = 3000L       // any other message
private const val WAIT_MS = 6000L          // the state has this long to become a button's "when"
private const val RESULT_MS = 10000L       // ... the result item to change
private const val FORGET_MS = 20000L       // a code typed goes after this long without a key
/** the keys, left to right, top to bottom; null: backspace (or "*" with "phone") */
private val LABELS = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", null, "0", "C")

/** A button of the page as it shows in the state now (Engine::keypad_buttons). */
private data class PadButton(val label: String, val icon: String, val item: String, val command: String,
                             val whenState: String, val code: Boolean, val toggle: JsonObject?)

/** The buttons that show in the state [now] ("show_when"), 4 at most. */
private fun buttonsOf(page: JsonObject, now: String): List<PadButton> {
    val out = ArrayList<PadButton>()
    for (e in (page["buttons"] as? JsonArray).orEmpty()) {
        if (out.size >= 4) break
        val b = e as? JsonObject ?: continue
        when (val show = b["show_when"]) {
            null -> {}
            is JsonPrimitive -> if (!show.isString || show.content != now) continue
            is JsonArray -> if (show.none { (it as? JsonPrimitive)?.let { s -> s.isString && s.content == now } == true }) continue
            else -> continue
        }
        val toggle = str(b, "action") == "toggle"
        out += PadButton(str(b, "label"), str(b, "icon"), str(b, "item", str(page, "item")), str(b, "command", "{code}"),
            str(b, "when"), !toggle && (Format.bool(b, "code") ?: true), if (toggle) b else null)
    }
    return out
}

/** A key: its digit (or icon), a disc in the accent behind it while pressed (and a moment after a quick tap). */
@Composable
private fun BoxScope.PadKey(c: Ctx, cx: Float, cy: Float, w: Float, h: Float, discR: Float, label: String, glyph: String,
                            em: Float, iconEm: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    var flash by remember { mutableLongStateOf(0L) }
    LaunchedEffect(flash) { if (flash != 0L) { delay(140); flash = 0L } }
    val on = pressed || flash != 0L
    val disc by animateFloatAsState(if (on) 1f else 0f, if (on) tween(70) else tween(260), label = "key")
    val grow by animateFloatAsState(if (on) 1f else 0.7f, spring(dampingRatio = 0.6f, stiffness = 800f), label = "key")
    val ink by animateColorAsState(if (on) Color.White else c.theme.text.color(), tween(120), label = "key")
    val accent = c.theme.accent.color()
    Box(Modifier.offset { IntOffset((cx - w / 2).roundToInt(), (cy - h / 2).roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
        .clickable(press, null) { flash = System.currentTimeMillis(); onClick() }) {
        Canvas(Modifier.fillMaxSize()) { if (disc > 0.01f) drawCircle(accent.copy(alpha = disc), discR * grow, center) }
        if (glyph.isNotEmpty()) IconAt(glyph, w / 2, h / 2, iconEm, ink) else TextMid(label, w / 2, h / 2, em, ink, Align.CENTER)
    }
}

/**
 * The keypad page (Engine::draw_keypad, EngineKeypad.cpp, and the display's own part of it, ohpanel_hmi.py
 * keypad_page): the keys on the right, 3 x 4; on the left, on the keys' rows, the state (its rules' words, icon and
 * colour), the code's places -- a message there for a while --, the buttons as pills on the last two rows. The code
 * is never shown, only its places filling; a button sends it (in its command) and empties it.
 */
@Composable
fun KeypadPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val id = str(page, "id")
    titleOf(str(page, "title"))
    sheetDots(null)
    val places = int(page, "length")?.coerceIn(1, LONGEST) ?: 0
    val longest = if (places > 0) places else LONGEST
    val phone = str(page, "keys") == "phone"
    val state = obj(page, "state")
    val stated = str(state, "item").isNotEmpty()
    val stateNow = if (stated) c.stateOf(state)?.state.orEmpty() else ""
    val result = obj(page, "result")
    val resultNow = c.stateOf(result)?.state.orEmpty()
    val buttons = buttonsOf(page, stateNow)

    var code by remember(id) { mutableStateOf("") }
    var keyAt by remember(id) { mutableLongStateOf(0L) }
    var message by remember(id) { mutableStateOf<Pair<String, Color>?>(null) }
    var messageAt by remember(id) { mutableLongStateOf(0L) }
    var messageMs by remember(id) { mutableLongStateOf(MESSAGE_MS) }
    var tapped by remember(id) { mutableIntStateOf(-1) }
    var tappedAt by remember(id) { mutableLongStateOf(0L) }
    var waiting by remember(id) { mutableStateOf<String?>(null) }
    var waitingAt by remember(id) { mutableLongStateOf(0L) }
    var resultWas by remember(id) { mutableStateOf<String?>(null) }
    var resultAt by remember(id) { mutableLongStateOf(0L) }
    var shownNow by remember(id) { mutableStateOf(true) }

    fun say(text: String, colour: Color, ms: Long) { message = text to colour; messageMs = ms; messageAt = System.currentTimeMillis() }
    fun forgetAll() { code = ""; keyAt = 0; message = null; tapped = -1; waiting = null; resultWas = null }

    // the message's end; the code forgotten after a while without a key
    LaunchedEffect(messageAt) { if (message != null) { delay(messageMs); message = null } }
    LaunchedEffect(keyAt) { if (keyAt != 0L) { delay(FORGET_MS); code = ""; keyAt = 0 } }
    // a button pressed: lit until the state is its "when" (or 6 s); not there in time: "not accepted"
    LaunchedEffect(tappedAt) { if (tapped >= 0) { delay(WAIT_MS); tapped = -1 } }
    LaunchedEffect(stateNow, tapped) { if (tapped >= 0 && stateNow.isNotEmpty() && stateNow == buttons.getOrNull(tapped)?.whenState) tapped = -1 }
    LaunchedEffect(waitingAt) {
        if (waiting == null) return@LaunchedEffect
        delay(WAIT_MS)
        if (waiting != null) { waiting = null; say(c.lang.t("keypad_refused", "Not accepted"), REFUSED, MESSAGE_MS) }
    }
    LaunchedEffect(stateNow, waiting) { if (waiting != null && stateNow.isNotEmpty() && stateNow == waiting) waiting = null }
    // the result item changed within 10 s of sending: what it says, instead of waiting for the state
    LaunchedEffect(resultAt) { if (resultWas != null) { delay(RESULT_MS); resultWas = null } }
    LaunchedEffect(resultNow, resultWas) {
        val was = resultWas ?: return@LaunchedEffect
        if (resultNow == was) return@LaunchedEffect
        resultWas = null; waiting = null; tapped = -1
        val style = c.styleOf(result)
        say(c.valueOf(result, style), style.color?.color() ?: t.text.color(), MESSAGE_MS)
    }
    // another set of buttons shows: the one lit is another's place now
    val set = buttons.joinToString("\n") { it.label + "|" + it.command }
    LaunchedEffect(set) { tapped = -1 }

    fun key(i: Int) {
        ScreenItems.touched()
        keyAt = System.currentTimeMillis()
        message = null
        fun add(ch: String) { if (code.length < longest) code += ch }
        when (i) {
            9 -> if (phone) add("*") else code = code.dropLast(1)
            11 -> if (phone) add("#") else code = ""
            else -> add(LABELS[i]!!)
        }
    }
    fun press(k: Int, b: PadButton) {   // (its tone: the pill's)
        val typed = code
        code = ""; keyAt = 0; message = null
        if (b.toggle != null) {   // its own item switched, no code: lit by its state
            if (b.item.isNotEmpty()) ScreenItems.command(b.item, c.toggleCommand(b.toggle))
            return
        }
        if (b.code && typed.isEmpty()) { say(c.lang.t("keypad_enter", "Enter the code"), t.text.color(), MESSAGE_MS); return }
        val command = b.command.replace("{code}", typed)
        if (b.item.isEmpty() || command.isEmpty()) return
        // the code kept out of the log (as the ESP32's secret_command)
        if (typed.isNotEmpty() && "{code}" in b.command) ScreenItems.secretCommand(b.item, command) else ScreenItems.command(b.item, command)
        val now = System.currentTimeMillis()
        tapped = k; tappedAt = now
        if (b.whenState.isNotEmpty() && stated) { waiting = b.whenState; waitingAt = now }
        if (str(result, "item").isNotEmpty()) { resultWas = resultNow; resultAt = now }
        say(c.lang.t("keypad_sent", "Sent"), t.dim.color(), SENT_MS)
    }

    // the geometry: the keys' columns as the EU design's, its rows spread over the height (EU: as the ESP32's); the
    // keys' digits, discs and the left side's pills a little larger where the rows are further apart
    // the keys as far apart across as down (as the rows allow, the left side's room keeps the columns from 284 on),
    // their last column at the right edge (the first generation's 16:9: the keys to the right, the rest left), the
    // rows in the middle of the height where they are closer than it would allow
    // 24 px in from either edge (more where the screen is wider than the block needs), the left side 192 px wide and
    // up to 260 where there is room (the first generation's 16:9: no wide gap between it and the keys), 24 between
    // upright (the ESP32's US design): under one another, across the middle -- the state, the code's places, the
    // keys (up to 96 px apart), the buttons (one to three side by side, four two pairs); the whole in the middle of
    // the height
    val top0 = g.px(44f); val bottom = g.h - g.px(20f)
    val edge0 = g.px(24f); val mid = g.px(24f)
    val up = g.upright
    val btnRows = if (buttons.isEmpty()) 0 else if (buttons.size >= 4) 2 else 1
    val upPill = g.px(48f)
    val upHead = g.px(38f + 40f)
    val upTail = if (btnRows == 0) 0f else g.px(12f) + btnRows * upPill + (btnRows - 1) * g.px(8f)
    val step = if (up) minOf((g.w - 2 * edge0) / 3, g.px(96f), (bottom - top0 - upHead - upTail) / 4)
        else minOf((bottom - top0) / 4, (g.w - 2 * edge0 - g.px(192f) - mid) / 3)
    val lw = if (up) g.w - 2 * edge0 else minOf(g.px(260f), g.w - 2 * edge0 - mid - 3 * step)
    val edge = if (up) edge0 else edge0 + (g.w - 2 * edge0 - mid - 3 * step - lw) / 3
    val upTop = top0 + ((bottom - top0) - (upHead + 4 * step + upTail)) / 2
    val top = if (up) upTop + upHead else top0 + ((bottom - top0) - 4 * step) / 2
    fun colX(k: Int) = if (up) g.w / 2 + (k - 1) * step else g.w - edge - (2.5f - k) * step
    fun rowY(k: Int) = top + step * (k + 0.5f)
    val stateY = if (up) upTop + g.px(19f) else rowY(0)
    val codeRowY = if (up) upTop + g.px(38f + 20f) else rowY(1)
    val btnTop = top + 4 * step + g.px(12f)
    val kk = minOf(1.3f, step / (64f * g.s))
    val bk = minOf(kk, 1.2f)
    val left = edge
    val lcx = left + lw / 2

    Box(Modifier.fillMaxSize().onGloballyPositioned { co ->
        // swiped away (the pager keeps its neighbours): the code and what was pending forgotten, as the page closing
        val visible = co.boundsInWindow().width > co.size.width / 2f
        if (visible != shownNow) { shownNow = visible; if (!visible) forgetAll() }
    }) {
        // the keys
        val kw = step
        val discR = minOf(27f * g.s * kk, kw / 2, step / 2 - g.px(2f))
        for (i in 0 until 12) {
            val glyph = if (i == 9 && !phone) c.design.glyph("backspace-outline") else ""
            val label = when (i) { 9 -> "*"; 11 -> if (phone) "#" else "C"; else -> LABELS[i]!! }
            PadKey(c, colX(i % 3), rowY(i / 3), kw, step, discR, label, glyph, Fonts.TEXT[4] * kk, Fonts.ICON32 * kk) { key(i) }
        }

        // the state: its rules' words, icon and colour (else the page's "text" and "icon"), centred, blinking by its rule
        val style = if (stated) c.styleOf(state) else RuleStyle.NONE
        val word = if (stated) c.valueOf(state, style) else str(page, "text")
        val icon = style.icon.ifEmpty { str(if (stated) state else page, "icon", str(page, "icon")) }
        val colour = style.color ?: c.color(if (stated) state else page, "color", t.text)
        // a clock only while it blinks: else a recomposition each second for nothing
        val frame = if (style.blink > 0) frameNow(2, style.blink.coerceIn(200, 2000)) else 0
        val blinkAlpha by animateFloatAsState(if (style.blink <= 0 || frame == 0) 1f else 0f, tween(120), label = "blink")
        val ink by animateColorAsState(colour.color(), tween(250), label = "state")
        AnimatedContent(word to icon, Modifier.fillMaxSize(), transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "state") { (w, ic) ->
            Box(Modifier.fillMaxSize().alpha(blinkAlpha)) {
                val glyph = c.design.glyph(ic)
                val iconW = if (glyph.isEmpty()) 0f else g.px(24f) * bk
                val gap = if (glyph.isEmpty() || w.isEmpty()) 0f else g.px(6f) * bk
                val em = Fonts.TEXT[2] * bk
                val tw = minOf(measure(w, em), lw - iconW - gap)
                val x0 = lcx - (iconW + gap + tw) / 2
                val y = stateY
                if (glyph.isNotEmpty()) IconAt(glyph, x0 + iconW / 2, y, Fonts.ICON24 * bk, ink)
                if (w.isNotEmpty()) TextMid(w, x0 + iconW + gap, y, em, ink, maxWidth = tw + 1)
            }
        }

        // the code's places (filling as keys are pressed), or a message there
        val codeY = codeRowY
        AnimatedContent(message, Modifier.fillMaxSize(), transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            label = "code") { m ->
            Box(Modifier.fillMaxSize()) {
                if (m != null) TextMid(m.first, lcx, codeY, Fonts.TEXT[2] * bk, m.second, Align.CENTER, maxWidth = lw)
                else {
                    val n = if (places > 0) places else code.length
                    val room = lw - (if (phone) g.px(44f) else 0f)
                    val pitch = minOf(g.px(24f) * bk, room / maxOf(1, n))
                    val dot = minOf(g.px(6.5f) * bk, pitch * 0.36f)
                    val x0 = left + room / 2 - pitch * (n - 1) / 2
                    val ring = t.text.color()
                    for (k in 0 until n) {
                        val filled by animateFloatAsState(if (k < code.length) 1f else 0f,
                            spring(dampingRatio = 0.5f, stiffness = 700f), label = "place")
                        val d = 2 * dot + g.px(4f)
                        val px = x0 + k * pitch
                        Canvas(Modifier.offset { IntOffset((px - d / 2).roundToInt(), (codeY - d / 2).roundToInt()) }.size(g.dpOf(d), g.dpOf(d))) {
                            val ctr = Offset(size.width / 2, size.height / 2)
                            drawCircle(ring, dot - g.px(1f), ctr, style = Stroke(width = g.px(2f)))
                            if (filled > 0.01f) drawCircle(ring, dot * filled.coerceAtMost(1.15f), ctr)
                        }
                    }
                }
            }
        }
        // "phone": backspace at the end of the code's places
        if (phone) {
            val bw = g.px(40f)
            val bxx = left + lw - g.px(18f)
            IconAt(c.design.glyph("backspace-outline"), bxx, codeY, Fonts.ICON24 * bk, t.dim.color())
            // (upright the keys begin right under the code's row: down to them, not into the 3)
            val reach = if (up) g.px(20f) else step / 2
            Hotspot(left + lw - bw, codeY - reach, bw, 2 * reach) {
                ScreenItems.touched(); keyAt = System.currentTimeMillis(); message = null; code = code.dropLast(1)
            }
        }

        // the buttons on the last two rows: one on the last, two one each, three a pair then one, four two pairs
        val bh = if (up) upPill else minOf(46f * g.s * bk, step - g.px(6f))
        val gap = g.px(8f)
        val half = (lw - gap) / 2
        val boxes: List<Pair<Float, Pair<Float, Float>>> = if (up) {
            // upright: one row of one to three, four two pairs
            val n = if (buttons.size >= 4) 2 else buttons.size
            val bw = (lw - (n - 1) * gap) / maxOf(1, n)
            buttons.indices.map { k -> (left + (k % n) * (bw + gap)) to (btnTop + (k / n) * (bh + gap) to bw) }
        } else run {   // x, (y, w)
            fun full(row: Int) = listOf(left to (rowY(row) - bh / 2 to lw))
            fun pair(row: Int) = (0 until 2).map { k -> (left + k * (half + gap)) to (rowY(row) - bh / 2 to half) }
            when (buttons.size) { 0 -> emptyList(); 1 -> full(3); 2 -> full(2) + full(3); 3 -> pair(2) + full(3); else -> pair(2) + pair(3) }
        }
        buttons.forEachIndexed { k, b ->
            val (x, yw) = boxes[k]
            val (y, w) = yw
            val lit = if (b.toggle != null) c.on(b.toggle) else if (tapped >= 0) tapped == k else b.whenState.isNotEmpty() && stateNow == b.whenState
            // the label in font 2, else smaller; the icon left out where it would not fit
            val room = w - g.px(16f)
            var glyph = c.design.glyph(b.icon)
            val iconRoom = g.px(30f) * bk
            var em = Fonts.TEXT[2] * bk
            if (measure(b.label, em) + (if (glyph.isEmpty()) 0f else iconRoom) > room) em = Fonts.TEXT[1] * bk
            if (glyph.isNotEmpty() && measure(b.label, em) + iconRoom > room) glyph = ""
            PillWithIcon(c, x, y, w, bh, glyph, b.label, lit, em, Fonts.ICON24 * bk) { press(k, b) }
        }
    }
}
