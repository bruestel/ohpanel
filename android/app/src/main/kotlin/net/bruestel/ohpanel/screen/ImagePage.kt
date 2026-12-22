package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.openhab.OpenhabConfig
import net.bruestel.ohpanel.openhab.Transports
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.str
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "OHpanel.Image"
private const val URL_REFRESH_S = 10            // a fixed address (a camera's snapshot): fetched again this often by default
private const val MAX_IMAGE_BYTES = 24 * 1024 * 1024
private const val TIMEOUT_MS = 20_000L

/**
 * The image page (Engine::draw_image, EngineImage.cpp): one picture under the title, as large as the page has room
 * for, its shape kept, its corners rounded -- an Image item's (its picture in the state, or fetched from openHAB's REST
 * API when the stream sent only that it changed), an address a String item holds, or a fixed "url" (http(s), a path on
 * openHAB with the token, "data:image/..."). "refresh": fetched again that long after the last one (default 10 s with
 * "url", only on a change with "item"). A new picture fades in over the last; one that cannot be fetched leaves the
 * last as it is (the log says why). Drawn sharp at the screen's own pixels (the ESP32's "pixel" is not needed).
 */
@Composable
fun ImagePage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val context = LocalContext.current.applicationContext
    titleOf(str(page, "title"))
    sheetDots(null)
    val item = str(page, "item")
    val source = if (item.isNotEmpty()) itemSource(item, c.stateOf(item)) else str(page, "url").takeIf { isSource(it) }?.let { ImageSource(it) }
    val refresh = (int(page, "refresh") ?: if (item.isNotEmpty()) 0 else URL_REFRESH_S).coerceIn(0, 86400)
    // the area: under the title (where the QR page's code begins) to above the page dots, 10 px in from the sides
    val left = g.px(10f); val top = g.px(40f)
    val aw = g.w - 2 * left; val ah = g.h - top - g.px(32f)
    var picture by remember(str(page, "id")) { mutableStateOf<ImageBitmap?>(null) }
    // again as it comes into view; out of view (beside the page shown) once, not over and over
    val view = inView()
    LaunchedEffect(source, refresh, view) {
        if (source == null) { picture = null; return@LaunchedEffect }
        while (true) {
            while (ScreenItems.dark) delay(1000)
            withContext(Dispatchers.IO) { runCatching { fetch(context, source, aw.roundToInt(), ah.roundToInt()) } }
                .onSuccess { picture = it }
                .onFailure { Log.w(TAG, "${source.shown()}: ${it.message ?: it.javaClass.simpleName}") }
            if (refresh <= 0 || view == 0) break
            delay(refresh * 1000L)
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (source == null) {
            TextMid(c.lang.undefined, g.w / 2f, top + ah / 2, Fonts.TEXT[2], c.theme.dim.color(), Align.CENTER)
            return@Box
        }
        // the same shape (a camera's next snapshot): over the last, which stays until it is covered
        Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(g.dpOf(aw), g.dpOf(ah))) { FadeOver(picture,
            covers = { old, new -> old != null && new != null && !new.hasAlpha && old.width * new.height == new.width * old.height }) { pic ->
            if (pic == null) return@FadeOver
            val k = min(aw / pic.width, ah / pic.height)
            val w = pic.width * k; val h = pic.height * k
            Box(Modifier.fillMaxSize()) {
                Image(pic, null,
                    Modifier.offset { IntOffset(((aw - w) / 2).roundToInt(), ((ah - h) / 2).roundToInt()) }
                        .size(g.dpOf(w), g.dpOf(h)).clip(RoundedCornerShape(g.dp(8f))),
                    contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High)
            }
        } }
    }
}

/**
 * Where a picture comes from: [text] an address (http(s), a path on openHAB, "data:image/..."), or the base64 of an
 * Image item's state; [item]: fetched as that item's state from openHAB's REST API; [version] tells a new one of the
 * same address apart.
 */
private data class ImageSource(val text: String, val item: String = "", val version: Int = 0) {
    fun shown() = if (item.isNotEmpty()) "the picture of $item" else text.take(80)
}

/** cover_source: an address the panel can fetch a picture from. */
private fun isSource(t: String) = t.startsWith("http://") || t.startsWith("https://") ||
    (t.length > 1 && t[0] == '/' && t[1] != '/') || t.startsWith("data:image/")

/**
 * An item's picture: its state where that is an address or the picture itself; an Image item's too large for the
 * stream (it sent only its size): from openHAB's REST API. None while the item has no state.
 */
private fun itemSource(item: String, s: ItemState?): ImageSource? {
    if (s == null || s.undefined) return null
    if (s.large != null) return if (OpenhabClient.validName(item)) ImageSource("", item, ScreenItems.states.count(item)) else null
    if (isSource(s.state)) return ImageSource(s.state)
    if (s.type == "Raw" && s.state.isNotEmpty()) return ImageSource(s.state)   // base64 without "data:"
    return null
}

private val web: OkHttpClient by lazy {
    OkHttpClient.Builder().connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .followRedirects(true).build()
}

/** The picture of a source, decoded no larger than it is shown (off the main thread). */
private fun fetch(context: Context, src: ImageSource, maxW: Int, maxH: Int): ImageBitmap {
    val bytes: ByteArray = when {
        src.item.isNotEmpty() -> openhab(context, "/rest/items/${src.item}/state")
        src.text.startsWith("http://") || src.text.startsWith("https://") -> get(web, Request.Builder().url(src.text).build())
        src.text.startsWith("/") -> openhab(context, src.text)
        else -> src.text.toByteArray()
    }
    return decode(picture(bytes), maxW, maxH)
}

/** A path on openHAB, with its token, through the panel's connection to it. */
private fun openhab(context: Context, path: String): ByteArray {
    val cfg = OpenhabConfig(context).cfg()
    if (!cfg.configured) error("openHAB is not set up")
    val req = Request.Builder().url(cfg.url.trimEnd('/') + path).header("Accept", "*/*").header("X-OpenHAB-Source", net.bruestel.ohpanel.openhab.OpenhabHttp.source)
        .apply { if (cfg.token.isNotEmpty()) header("Authorization", "Bearer ${cfg.token}") }.build()
    val client = Transports.of(cfg).client.newBuilder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    return get(client, req)
}

private fun get(client: OkHttpClient, req: Request): ByteArray = client.newCall(req).execute().use { r ->
    if (!r.isSuccessful) error("HTTP ${r.code}")
    val body = r.body ?: error("no answer")
    val n = body.contentLength()
    if (n > MAX_IMAGE_BYTES) error("too large ($n bytes)")
    body.byteStream().use { input ->
        val out = java.io.ByteArrayOutputStream(if (n > 0) n.toInt() else 64 * 1024)
        val buf = ByteArray(16 * 1024)
        while (true) {
            val k = input.read(buf)
            if (k < 0) break
            out.write(buf, 0, k)
            if (out.size() > MAX_IMAGE_BYTES) error("too large")
        }
        out.toByteArray()
    }
}

/** The picture's own bytes: a "data:...;base64," text's, or base64 alone (an Image item's state), or as they came. */
private fun picture(bytes: ByteArray): ByteArray {
    val head = String(bytes, 0, min(bytes.size, 64), Charsets.ISO_8859_1).trimStart()
    if (head.startsWith("data:")) {
        val text = String(bytes, Charsets.ISO_8859_1)
        val comma = text.indexOf(',')
        if (comma < 0) error("a data address without its data")
        val meta = text.substring(0, comma)
        val data = text.substring(comma + 1).trim()
        return if (meta.endsWith(";base64")) Base64.decode(data, Base64.DEFAULT) else java.net.URLDecoder.decode(data, "UTF-8").toByteArray(Charsets.ISO_8859_1)
    }
    val jpeg = bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
    val png = bytes.size > 4 && bytes[0] == 0x89.toByte() && head.startsWith("\u0089PNG")
    if (!jpeg && !png && head.isNotEmpty() && head.all { it.isLetterOrDigit() || it in "+/=\r\n" })
        return runCatching { Base64.decode(bytes, Base64.DEFAULT) }.getOrDefault(bytes)
    return bytes
}

/** Decoded, halved while it is still twice the size it is shown at (a camera's large snapshot). */
private fun decode(bytes: ByteArray, maxW: Int, maxH: Int): ImageBitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("not a picture Android can read")
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("not a picture Android can read")
    return bmp.asImageBitmap()
}
