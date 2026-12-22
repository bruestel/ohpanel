package net.bruestel.ohpanel.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

/**
 * The panel info (page type "system", built in as "info"; Engine::draw_system): eight cards of an icon, a small label
 * and the value, refreshed every second. As the ESP32's, but what the NSPanel Pro has: its model where the ESP32 has
 * its display design, the processor where it has its PSRAM.
 */
@Composable
fun SystemPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    titleOf(str(page, "title").ifEmpty { c.lang.t("system_title", "Panel info") })
    val info by produceState<net.bruestel.ohpanel.system.Info?>(null) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { ScreenItems.panel?.info() }.getOrNull() }
            delay(1000)
        }
    }
    val labels = c.lang.list("system").ifEmpty { listOf("Firmware", "Display", "Uptime", "Memory", "PSRAM", "WiFi", "IP address", "openHAB") }
    val i = info
    fun uptime(s: Long): String {
        val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
        return (if (d > 0) "$d d " else "") + "%02d:%02d".format(h, m)
    }
    fun mb(b: Long) = if (b >= 1L shl 30) Format.number(b / 1073741824.0, 1, false, c.lang.decimal) + " GB" else "${b shr 20} MB"
    val oh = i?.openhab?.url.orEmpty()
    val ohUri = runCatching { java.net.URI(oh) }.getOrNull()
    val cards = listOf(
        Triple("information-outline", labels.getOrElse(0) { "" }, i?.version.orEmpty()),
        Triple("tablet", "Panel", i?.panel?.model.orEmpty()),
        Triple("timer-outline", labels.getOrElse(2) { "" }, i?.let { uptime(it.uptimeS) }.orEmpty()),
        Triple("memory", labels.getOrElse(3) { "" }, i?.let { "${mb(it.memory.available)} ${c.lang.t("free", "free")}" }.orEmpty()),
        Triple("chip", "CPU", i?.let { (it.cpu.loadPct?.let { l -> "${l.roundToInt()} %" } ?: "") + (it.temperatureC?.let { t -> "  ${t.roundToInt()} °C" } ?: "") }.orEmpty()),
        Triple("wifi", labels.getOrElse(5) { "" }, i?.net?.ssid ?: i?.net?.state.orEmpty()),
        Triple("ip-network", labels.getOrElse(6) { "" }, listOfNotNull(i?.net?.ip, i?.net?.ipv6?.firstOrNull { !it.lowercase().startsWith("fe80") }).joinToString("\n")),
        Triple("ohpanel-openhab", labels.getOrElse(7) { "openHAB" } + (ohUri?.let { u -> " · ${u.scheme} ${if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80}" } ?: ""), ohUri?.host ?: oh),
    )
    val top = g.px(44f); val bottom = g.h - g.px(14f)
    val gap = g.px(6f)
    // upright: the eight in one column (as the ESP32's US design), each up to 64 px apart, from the top
    val cols = if (g.upright) 1 else 2
    val cw = (g.w - g.px(24f) - (cols - 1) * gap) / cols
    val step = if (g.upright) minOf((bottom - top + gap) / 8, g.px(64f)) else (bottom - top + gap) / 4
    // the cards as tall as the rows allow, up to 88 px (the Gen2's square screen: taller cards, not wider gaps)
    val ch = minOf(step - gap, g.px(88f))
    Box(Modifier.fillMaxSize()) {
        cards.forEachIndexed { k, (icon, label, value) ->
            val x = g.px(12f) + (k % cols) * (cw + gap)
            val y = top + (k / cols) * step + (step - gap - ch) / 2
            Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(cw), g.dpOf(ch))
                .background(c.theme.tile.color().copy(alpha = 0.92f), RoundedCornerShape(g.dp(12f)))
                // the IP card opens the network page over it
                .then(if (k == 6) Modifier.clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); open("network") } else Modifier)) {
                IconAt(c.design.glyph(icon), g.px(24f), ch / 2, Fonts.ICON32, c.theme.accent.color())
                val tx = g.px(48f); val maxW = cw - tx - g.px(8f)
                val lines = value.split('\n')
                if (lines.size > 1 || measure(value, Fonts.TEXT[2]) > maxW) {
                    // a value too long for its line: the label smaller, the value in two smaller lines
                    TextMid(label, tx, ch / 2 - g.px(18f), Fonts.TEXT[0], c.theme.dim.color(), maxWidth = maxW)
                    val two = if (lines.size > 1) lines else listOf(value.take(value.length / 2), value.drop(value.length / 2))
                    TextMid(two[0], tx, ch / 2, Fonts.TEXT[1], c.theme.text.color(), maxWidth = maxW)
                    TextMid(two.getOrElse(1) { "" }, tx, ch / 2 + g.px(18f), Fonts.TEXT[1], c.theme.text.color(), maxWidth = maxW)
                } else {
                    TextMid(label, tx, ch / 2 - g.px(12f), Fonts.TEXT[0], c.theme.dim.color(), maxWidth = maxW)
                    TextMid(value, tx, ch / 2 + g.px(12f), Fonts.TEXT[2], c.theme.text.color(), maxWidth = maxW)
                }
                // the WiFi signal small at the top right
                if (k == 5) i?.net?.rssi?.let { r ->
                    val bars = when { r >= -55 -> 4; r >= -65 -> 3; r >= -75 -> 2; else -> 1 }
                    IconAt(c.design.glyph(listOf("wifi-strength-1", "wifi-strength-2", "wifi-strength-3", "wifi-strength-4")[bars - 1]),
                        cw - g.px(16f), g.px(16f), Fonts.ICON24, c.theme.dim.color())
                }
            }
        }
    }
}

/**
 * The network page (the info page's IP card tapped; Engine's network page): a label and a value a row -- the IPv4
 * address with its prefix, the gateway, the IPv6 addresses (global, unique local, link-local), the IPv6 router on a
 * network without IPv4, the DNS servers, the time server, the panel's .local name. The close cross goes back.
 */
@Composable
fun NetworkPage(c: Ctx, titleOf: (String) -> Unit) {
    val g = LocalGeo.current
    titleOf(c.lang.t("network_title", "Network"))
    val info by produceState<net.bruestel.ohpanel.system.Info?>(null) {
        while (true) { value = withContext(Dispatchers.IO) { runCatching { ScreenItems.panel?.info() }.getOrNull() }; delay(2000) }
    }
    val n = info?.net
    val labels = c.lang.list("network").ifEmpty { listOf("IPv4", "Gateway", "IPv6", "Local (ULA)", "Link-local", "IPv6 router", "DNS", "Time server", "Name") }
    val v6 = n?.ipv6.orEmpty().map { it.substringBefore('/') }
    fun kind(a: String) = a.lowercase().let { if (it.startsWith("fe80")) 2 else if (it.startsWith("fc") || it.startsWith("fd")) 1 else 0 }
    val rows = listOfNotNull(
        n?.ip?.let { labels[0] to (it + (n.prefix?.let { p -> "/$p" } ?: "")) },
        n?.gateway?.let { labels[1] to it },
        v6.firstOrNull { kind(it) == 0 }?.let { labels[2] to it },
        v6.firstOrNull { kind(it) == 1 }?.let { labels[3] to it },
        v6.firstOrNull { kind(it) == 2 }?.let { labels[4] to it },
        n?.gateway6?.takeIf { n.ip == null }?.let { labels[5] to it },
        n?.dns?.takeIf { it.isNotEmpty() }?.let { labels[6] to it.joinToString(", ") },
        n?.timeServers?.firstOrNull()?.let { labels[7] to it.server },
        info?.let { labels[8] to "${it.device}.local" },
    )
    val top = g.px(38f)
    // upright (the ESP32's US design): the value under its label, across the whole width -- an IPv6 address is long
    val up = g.upright
    val step = minOf(if (up) g.px(52f) else g.px(30f) * 1.4f, (g.h - top - g.px(14f)) / maxOf(rows.size, 1))
    val labelW = g.px(104f) * 1.3f
    val valueW = if (up) g.w - g.px(24f) else g.w - g.px(24f) - labelW - g.px(8f)
    Box(Modifier.fillMaxSize()) {
        rows.forEachIndexed { k, (label, value) ->
            val cy = top + step * k + step / 2
            // a value too long for its line a size smaller first
            val size = if (measure(value, Fonts.TEXT[2]) <= valueW) Fonts.TEXT[2] else fitEm(value, Fonts.TEXT[1], valueW)
            if (up) {
                TextMid(label, g.px(12f), cy - step * 0.22f, Fonts.TEXT[0], c.theme.dim.color(), maxWidth = valueW)
                TextMid(value, g.px(12f), cy + step * 0.16f, size, c.theme.text.color(), maxWidth = valueW)
            } else {
                TextMid(label, g.px(12f), cy, Fonts.TEXT[2], c.theme.dim.color(), maxWidth = labelW)
                TextMid(value, g.w - g.px(12f), cy, size, c.theme.text.color(), Align.END, maxWidth = valueW)
            }
            if (k + 1 < rows.size) Box(Modifier.offset { IntOffset(g.px(12f).roundToInt(), (cy + step / 2).roundToInt()) }
                .size(g.dpOf(g.w - g.px(24f)), g.dp(1f)).background(Color(0xFF3A3A3A)))
        }
    }
}

private val IDLE_STEPS = listOf(0, 15, 30, 60, 120, 300, 600)

/**
 * The settings page (built in as "settings"; Engine::draw_settings): the brightness in use and when idle, the time
 * until idle (in steps), each a label, its value and a slider; the restart button, which asks for a second tap.
 * What is set here is kept as a change in the web interface is, and sent to a linked item.
 */
@Composable
fun SettingsPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    titleOf(str(page, "title").ifEmpty { c.lang.t("settings_title", "Settings") })
    val labels = c.lang.list("settings").ifEmpty { listOf("Brightness in use", "Brightness dimmed", "Dim after inactivity") }
    val keys = listOf("brightness", "idle_brightness", "idle_after")
    val values = remember { mutableStateOf(listOf(85, 60, 60)) }
    LaunchedEffect(Unit) {
        values.value = withContext(Dispatchers.IO) { keys.map { ScreenItems.panel?.screenNumber(it) ?: 0 } }
    }
    fun text(k: Int, v: Int) = when {
        k == 2 -> if (v <= 0) c.lang.t("never", "never") else if (v % 60 == 0) "${v / 60} min" else "$v s"
        k == 1 && v == 0 -> c.lang.off
        else -> "$v %"
    }
    val x = g.px(12f); val w = g.w - g.px(24f)
    val buttonH = g.px(48f)
    val rowsTop = g.px(44f); val rowsBottom = g.h - g.px(12f) - buttonH - g.px(16f)
    // the sliders no further apart than 72 px (the ESP32's 67; the Gen2's square screen: not over its whole height),
    // the restart button at the foot
    val step = minOf((rowsBottom - rowsTop) / 3, g.px(72f))
    // the names beside the widest value each can have (no smaller and larger as a slider moves), smaller where one
    // does not fit (upright), the three alike
    val rooms = (0 until 3).map { k -> w - g.px(12f) - (if (k == 2) IDLE_STEPS else listOf(0, 100)).maxOf { measure(text(k, it), Fonts.TEXT[3]) } }
    val nameEm = (0 until 3).minOf { k -> fitEm(labels.getOrElse(k) { "" }, Fonts.TEXT[3], rooms[k]) }
    Box(Modifier.fillMaxSize()) {
        for (k in 0 until 3) {
            val y = rowsTop + k * step
            val v = values.value[k]
            TextMid(labels.getOrElse(k) { "" }, x, y + g.px(14f), nameEm, t.dim.color(), maxWidth = rooms[k])
            TextMid(text(k, v), x + w, y + g.px(14f), Fonts.TEXT[3], t.dim.color(), Align.END)
            // the slider: its share in the accent, the handle white
            val min = if (k == 0) 1 else 0
            val share = if (k == 2) IDLE_STEPS.indexOf(IDLE_STEPS.minBy { kotlin.math.abs(it - v) }) / (IDLE_STEPS.size - 1f) else (v - min) / (100f - min)
            val shown by animateFloatAsState(share, tween(150), label = "set")
            val sh = g.px(30f)
            fun at(px: Float): Int {
                val s = (px / w).coerceIn(0f, 1f)
                return if (k == 2) IDLE_STEPS[(s * (IDLE_STEPS.size - 1)).roundToInt()] else (min + s * (100 - min)).roundToInt()
            }
            fun set(nv: Int, done: Boolean) {
                values.value = values.value.toMutableList().also { it[k] = nv }
                if (done) Thread { ScreenItems.panel?.setScreenNumber(keys[k], nv) }.start()
            }
            Box(Modifier.offset { IntOffset(x.roundToInt(), (y + g.px(30f)).roundToInt()) }.size(g.dpOf(w), g.dpOf(sh))
                .background(t.track.color(), RoundedCornerShape(50))
                .pointerInput(k) {
                    detectDragGestures(onDragEnd = { set(values.value[k], true) }) { ch, _ -> set(at(ch.position.x), false) }
                }
                .pointerInput(k) { detectTapGestures { o -> set(at(o.x), true) } }) {
                Box(Modifier.size(g.dpOf(sh + (w - sh) * shown), g.dpOf(sh)).background(t.accent.color(), RoundedCornerShape(50)))
                Box(Modifier.offset { IntOffset(((w - sh) * shown).roundToInt(), 0) }.size(g.dpOf(sh), g.dpOf(sh)).background(t.text.color(), CircleShape))
            }
        }
        // the restart button: a second tap within 5 s restarts the panel
        var armed by remember { mutableLongStateOf(0L) }
        val now = System.currentTimeMillis()
        val isArmed = armed > 0 && now - armed < 5000
        LaunchedEffect(armed) { if (armed > 0) { delay(5000); armed = 0 } }
        val press = remember { MutableInteractionSource() }
        val pressed by press.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.6f), label = "restart")
        val bg by animateColorAsState(if (isArmed) Color(0xFFD32F2F) else t.tile.color(), tween(200), label = "restart")
        val by = g.h - g.px(12f) - buttonH   // at the foot, the sliders above it from the top
        Box(Modifier.offset { IntOffset(x.roundToInt(), by.roundToInt()) }.size(g.dpOf(w), g.dpOf(buttonH)).scale(scale)
            .background(bg, RoundedCornerShape(g.dp(14f))).clickable(press, null) {
                ScreenItems.touched()
                if (isArmed) ScreenItems.panel?.restart() else armed = System.currentTimeMillis()
            }) {
            TextMid(if (isArmed) c.lang.t("restart_confirm", "Tap again to reboot") else c.lang.t("restart", "Reboot"), w / 2, buttonH / 2,
                Fonts.TEXT[2], (if (isArmed) Color.White else t.tileText.color()), Align.CENTER, maxWidth = w - g.px(20f))
        }
    }
}

