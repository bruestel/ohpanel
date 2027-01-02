package net.bruestel.ohpanel.screen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.google.zxing.qrcode.encoder.QRCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MAX_VERSION = 10   // as the ESP32's (57 modules)

/**
 * The QR page (Engine::draw_qr, draw_code; layout_eu.py QR_*): the code on a white card just around it, drawn by the
 * panel itself -- the modules in the page's colour (the theme's accent by default), "dots": apart, the three finder
 * squares whole --, a light colour darkened so that a phone reads it, its caption under it in up to two lines, {ssid} and {password} in it from a Wi-Fi login. The
 * code grows from its middle outwards as the ESP32's is drawn, here as one quick animation.
 */
@Composable
fun QrPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    titleOf(str(page, "title"))
    sheetDots(null)
    val text = str(page, "text")
    val ecc = str(page, "ecc", "medium")
    val dots = str(page, "style") == "dots"
    val colour = c.color(page, "color", c.theme.accent).color().readable()
    val code = remember(text, ecc) { qrCode(text, ecc) }

    // the caption's lines: under the code, then the page dots (QR_CAPTION: 24 px each)
    val (ssid, password) = wifiLogin(text)
    val caption = page["caption"]
    val lines = (0 until 2).map { k ->
        val line = if (caption is JsonArray) caption.getOrNull(k) else if (k == 0) caption else null
        val s = (line as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        s.replace("{ssid}", ssid).replace("{password}", password)
    }
    val line = g.px(24f)
    // the code's area: from under the title (QR_AREA's top) down to the caption, as wide as the page leaves
    val top = g.px(40f)
    val side = min(g.h - g.px(32f) - 2 * line - g.px(2f) - top, g.w - 2 * g.px(12f))
    Box(Modifier.fillMaxSize()) {
        var captionTop = top + side + g.px(2f)
        if (code != null) {
            val n = code.size
            val least = g.px(6f).roundToInt()
            val m = max(1, ((side - 2 * least) / n).toInt())   // whole px a module: sharp edges, no seams between them
            val pad = ((side - n * m) / 2).toInt().coerceIn(least, max(least, 2 * m))   // two modules of white where there is room
            val card = n * m + 2 * pad
            val left = ((g.w - card) / 2f).roundToInt()
            // (upright: the code and its caption together in the middle of the height under the title)
            val cardTop = (if (g.upright) top + (g.h - g.px(32f) - top - (card + g.px(2f) + 2 * line)) / 2f
                else top + (side - card) / 2f).roundToInt()
            captionTop = cardTop + card + g.px(2f)
            val apart = dots && m >= g.px(5f)
            val gap = if (apart) max(1, g.px(1f).roundToInt()) else 0
            val radius = g.px(6f)
            // (the web interface's preview: whole at once, its picture is taken before it has grown)
            val previewing = LocalParts.current != null
            val grow = remember(text, ecc, dots, colour) { Animatable(if (previewing) 1f else 0f) }
            LaunchedEffect(grow) { grow.animateTo(1f, tween(650, easing = FastOutSlowInEasing)) }
            val far = sqrt(2f) * n / 2f
            Canvas(Modifier.offset { IntOffset(left, cardTop) }.size(g.dpOf(card.toFloat()), g.dpOf(card.toFloat()))
                .graphicsLayer {
                    val k = 0.94f + 0.06f * min(1f, grow.value * 2f)
                    scaleX = k; scaleY = k; alpha = min(1f, grow.value * 3f)
                }) {
                drawRoundRect(Color.White, cornerRadius = CornerRadius(radius, radius))
                val p = grow.value
                for (y in 0 until n) for (x in 0 until n) {
                    if (!code.dark(x, y)) continue
                    // from the middle outwards: a module shows as the wave passes its distance from the centre
                    val dx = x + 0.5f - n / 2f; val dy = y + 0.5f - n / 2f
                    val a = ((p * 1.25f - sqrt(dx * dx + dy * dy) / far) / 0.25f).coerceIn(0f, 1f)
                    if (a <= 0f) continue
                    val single = apart && !code.finder(x, y)
                    val px = (pad + x * m).toFloat(); val py = (pad + y * m).toFloat()
                    val s = (m - if (single) gap else 0).toFloat()
                    if (single) drawRoundRect(colour.copy(alpha = a), Offset(px, py), Size(s, s), CornerRadius(s * 0.22f, s * 0.22f))
                    else drawRect(colour.copy(alpha = a), Offset(px, py), Size(s, s))
                }
            }
        }
        // the caption under the code (QR_CAPTION: 24 px a line); nothing or too long a text: the area stays empty
        lines.forEachIndexed { k, l ->
            TextMid(l, g.w / 2f, captionTop + k * line + line / 2, Fonts.TEXT[2], c.theme.text.color(), Align.CENTER,
                maxWidth = g.w - 2 * g.px(12f))
        }
    }
}

/** The code's colour, darkened until a camera tells it from the white (Engine::draw_code). */
private fun Color.readable(): Color {
    var c = this
    while (c.red * 0.3f + c.green * 0.6f + c.blue * 0.1f > 0.35f) c = Color(c.red / 2, c.green / 2, c.blue / 2, c.alpha)
    return c
}

/** A QR code's modules. */
class QrModules(val size: Int, private val bits: BooleanArray) {
    fun dark(x: Int, y: Int) = bits[y * size + x]
    /** one of the three finder squares (they stay whole as dots: scanners look for them) */
    fun finder(x: Int, y: Int) = ((x < 7 || x >= size - 7) && y < 7) || (x < 7 && y >= size - 7)
}

/**
 * The code of a text as the ESP32 makes it (qrcodegen_encodeText): the level asked for, raised where that costs no
 * larger version (boostEcl); when the text does not fit up to version 10, low without raising; null for none.
 */
fun qrCode(text: String, ecc: String): QrModules? {
    if (text.isEmpty()) return null
    val levels = listOf(ErrorCorrectionLevel.L, ErrorCorrectionLevel.M, ErrorCorrectionLevel.Q, ErrorCorrectionLevel.H)
    val asked = when (ecc) { "low" -> ErrorCorrectionLevel.L; "quartile" -> ErrorCorrectionLevel.Q; "high" -> ErrorCorrectionLevel.H; else -> ErrorCorrectionLevel.M }
    // the text's bytes in UTF-8, as qrcodegen writes them; zxing marks a non-ASCII one so (ECI), Latin-1 otherwise
    val hints = HashMap<EncodeHintType, Any>()
    if (text.any { it.code > 0x7F }) hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
    fun encode(level: ErrorCorrectionLevel, version: Int? = null): QRCode? = runCatching {
        val h = HashMap(hints)
        if (version != null) h[EncodeHintType.QR_VERSION] = version
        Encoder.encode(text, level, h)
    }.getOrNull()?.takeIf { it.version.versionNumber <= MAX_VERSION }
    var qr = encode(asked)
    if (qr != null) {
        val v = qr.version.versionNumber
        for (higher in levels.drop(levels.indexOf(asked) + 1)) encode(higher, v)?.let { qr = it }
    } else qr = encode(ErrorCorrectionLevel.L)
    val matrix = qr?.matrix ?: return null
    val n = matrix.width
    return QrModules(n, BooleanArray(n * n) { matrix.get(it % n, it / n).toInt() == 1 })
}

/** A Wi-Fi login's network and password (WIFI:T:WPA;S:name;P:secret;;, "\" escaping); empty for other texts. */
fun wifiLogin(text: String): Pair<String, String> {
    if (!text.startsWith("WIFI:")) return "" to ""
    val key = StringBuilder(); val value = StringBuilder()
    var ssid = ""; var password = ""
    var inKey = true
    var i = 5
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == '\\' && i + 1 < text.length -> { (if (inKey) key else value).append(text[++i]) }
            inKey && ch == ':' -> inKey = false
            ch == ';' -> {
                if (key.toString() == "S") ssid = value.toString() else if (key.toString() == "P") password = value.toString()
                key.setLength(0); value.setLength(0); inKey = true
            }
            else -> (if (inKey) key else value).append(ch)
        }
        i++
    }
    return ssid to password
}

/** A Wi-Fi login's text for a QR code (Format.cpp wifi_qr_text): an open network without a type. */
fun wifiQrText(ssid: String, password: String): String {
    fun esc(v: String) = buildString { for (ch in v) { if (ch in "\\;,:\"") append('\\'); append(ch) } }
    return if (password.isEmpty()) "WIFI:S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(password)};;"
}
