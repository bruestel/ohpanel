package net.bruestel.ohpanel.screen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

private const val LIVE_MS = 300L          // a slider moving sends this often at most (EngineMedia.cpp kLiveMs)
private const val HELD_MS = 1500L         // the finger's volume shown this long after: its own echo would pull it back
private const val EXPECT_MS = 8000L       // a favourite's player shown as playing this long before openHAB says so
private val SYMBOL = Color(20, 24, 28)    // the play/pause symbol on its disc (Engine.h kSymbol)

/**
 * What the media pages share (the ESP32 Engine's hint_, stations_heard_, station_logos_): the station a favourite's
 * tap started, until its player tells a title worth showing; the streams learnt as stations; the stations' logos; the
 * player whose star opened a favourites page; a player expected to play (appoh::expect) after a favourite's tap.
 */
internal object MediaHints {
    class Hint(val page: String, val name: String, val track: String, var uri: String)
    var hint by mutableStateOf<Hint?>(null)
    /** a stream's key -> the station's name ("" for one heard for two stations) */
    val heard = HashMap<String, String>()
    /** a station's name -> its logo's code */
    val logos = HashMap<String, String>()
    private var opener: Triple<String, String, Long>? = null
    /** control item -> (its state at the tap, until when): shown as playing meanwhile */
    val expected = mutableStateMapOf<String, Pair<String, Long>>()

    fun openedFrom(favorites: String, media: String) { opener = Triple(favorites, media, System.currentTimeMillis()) }

    /** The media page whose star opened [favorites] just now; taken once. */
    fun takeOpener(favorites: String): String? {
        val o = opener ?: return null
        opener = null
        return if (o.first == favorites && System.currentTimeMillis() - o.third < 5000) o.second else null
    }
}

/** A title that is a stream's address or file name ("stream.mp3?cid=..."): one long word, or one with "?", "/", "=". */
internal fun cryptic(t: String): Boolean = ' ' !in t && (t.length >= 24 || t.any { it == '?' || it == '/' || it == '=' })

/** What a stream is known by (Engine::stream_key): its address without the server and the parameters. */
internal fun streamKey(uri: String): String {
    var key = uri.substringBefore('?')
    while (true) { val at = key.indexOf("://"); if (at < 0) break; key = key.substring(at + 3) }
    val slash = key.indexOf('/')
    if (slash >= 0 && "://" in uri) key = key.substring(slash)
    return key
}

/** A cover's address as the ESP32 takes one (Cover.cpp cover_source). */
internal fun coverSource(t: String): Boolean = t.startsWith("http://") || t.startsWith("https://") ||
    (t.length > 1 && t[0] == '/' && t[1] != '/') || t.startsWith("data:image/")

/** Covers loaded, the last few by their address. */
internal object Covers {
    private val cache = object : LinkedHashMap<String, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 6
    }

    fun cached(source: String): ImageBitmap? = synchronized(cache) { cache[source] }

    /** The picture at [source], decoded no larger than needed for [side] px (blocks). */
    fun load(source: String, side: Int): ImageBitmap? {
        cached(source)?.let { return it }
        val bytes = ScreenItems.pictureBytes(source) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val pic = bmp.asImageBitmap()
        synchronized(cache) { cache[source] = pic }
        return pic
    }
}

/**
 * A station's logo from its code (Logo.cpp decode_logo, made by tools/station_logo.py): base64url of 1, w, h, the
 * number of colours, the colours (RGB565 little-endian, alpha), then rectangles (x, y, w, h, colour) -- drawn into a
 * picture of w x h, its translucent colours left translucent (laid on what is under it as it is drawn). Null for a
 * code that is none.
 */
internal object StationLogos {
    private val cache = HashMap<String, ImageBitmap?>()

    fun of(code: String): ImageBitmap? {
        if (code.length < 8) return null
        synchronized(cache) {
            if (cache.containsKey(code)) return cache[code]
            if (cache.size >= 48) cache.clear()
            return decode(code).also { cache[code] = it }
        }
    }

    private fun decode(code: String): ImageBitmap? = runCatching {
        val b = android.util.Base64.decode(code.substringBefore('='),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        fun u(i: Int) = b[i].toInt() and 0xFF
        if (b.size < 4 || u(0) != 1) return null
        val w = u(1); val h = u(2); val colours = u(3)
        val rectsAt = 4 + 3 * colours
        if (w == 0 || h == 0 || w > 64 || h > 64 || b.size < rectsAt || (b.size - rectsAt) % 5 != 0) return null
        val palette = IntArray(colours) { i ->
            val v = u(4 + 3 * i) or (u(5 + 3 * i) shl 8)
            val r = (v shr 11 and 31) * 255 / 31; val g = (v shr 5 and 63) * 255 / 63; val bl = (v and 31) * 255 / 31
            (u(6 + 3 * i) shl 24) or (r shl 16) or (g shl 8) or bl
        }
        // the large rectangles first, as the ESP32 draws them
        val rects = (rectsAt until b.size step 5).map { at -> IntArray(5) { u(at + it) } }
            .sortedByDescending { it[2] * it[3] }
        val px = IntArray(w * h)
        for (r in rects) {
            if (r[4] >= colours || r[2] == 0 || r[3] == 0 || r[0] + r[2] > w || r[1] + r[3] > h) return null
            for (y in r[1] until r[1] + r[3]) for (x in r[0] until r[0] + r[2]) px[y * w + x] = palette[r[4]]
        }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()
}

/** What plays, as the page shows it (Engine::media_refresh): the station's name in place of a stream's nothing. */
private data class NowPlaying(val track: String, val artist: String, val album: String, val station: String)

private fun nowPlaying(c: Ctx, page: JsonObject): NowPlaying {
    fun text(k: String): String {
        val ref = obj(page, k) ?: return ""
        val s = c.stateOf(ref)
        if (!has(ref, "text") && (s == null || s.undefined || s.state == "NULL")) return ""   // nothing, not "-"
        return c.valueOf(ref)
    }
    var track = text("track"); var artist = text("artist"); var album = text("album")
    val rawTitle = if (cryptic(track)) track else ""
    if (cryptic(track)) track = ""
    if (cryptic(artist)) artist = ""
    if (cryptic(album)) album = ""
    val id = str(page, "id")
    val raw = if (has(page, "uri")) text("uri") else rawTitle
    val uri = streamKey(raw)
    val h = MediaHints.hint?.takeIf { it.page == id }
    if (h != null && uri.isNotEmpty() && raw != h.uri) {
        if (MediaHints.heard.size >= 32) MediaHints.heard.clear()
        val known = MediaHints.heard[uri]
        MediaHints.heard[uri] = if (known != null && known != h.name) "" else h.name
        h.uri = raw
    }
    var hint = h
    if (h != null && track.isNotEmpty() && track != h.track) { MediaHints.hint = null; hint = null }
    val station = hint?.name ?: if (track.isEmpty() && uri.isNotEmpty()) MediaHints.heard[uri].orEmpty() else ""
    if (station.isNotEmpty()) return NowPlaying(station, "", "", station)
    return NowPlaying(track, artist, album, "")
}

/** A text cut with "…" to [maxW] screen px at font [em] (the title beside the clock). */
@Composable
private fun fitted(text: String, em: Float, maxW: Float): String {
    val g = LocalGeo.current
    val d = LocalDesign.current ?: return text
    val m = rememberTextMeasurer(8)
    val style = TextStyle(fontSize = g.sp(em), fontFamily = d.ubuntu)
    fun w(s: String) = m.measure(s, style, softWrap = false, maxLines = 1).size.width
    if (w(text) <= maxW) return text
    var lo = 0; var hi = text.length
    while (lo < hi) { val mid = (lo + hi + 1) / 2; if (w(text.take(mid).trimEnd() + "…") <= maxW) lo = mid else hi = mid - 1 }
    return text.take(lo).trimEnd() + "…"
}

/**
 * The media page (Engine::draw_media, EngineMedia.cpp; layout MEDIA_*): the art on the left -- the cover, a favourite's
 * logo while it plays, else a large icon on its box --, beside it the title, artist and album; previous, play/pause
 * (a disc in the accent) and next at the bottom between the favourites' star (left) and the volume (right). The
 * volume opens as a card over the page ("volpage" on the ESP32): minus, the volume, plus, a slider and the mute.
 * A taller screen than the design's gives the art more room.
 */
@Composable
fun MediaPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val id = str(page, "id")
    sheetDots(null)
    val favorites = str(page, "favorites").takeIf { str(c.page(it), "type") == "media_favorites" }
    val volumeRef = obj(page, "volume")
    var volumeOpen by remember(id) { mutableStateOf(false) }
    // the clock in the title's row, the title cut before it
    val clock = flag(page, "clock")
    val time = if (clock) Format.time(c.formats.timeFormat, c.now, c.lang) else ""
    val clockRight = g.w - g.px(12f + 30f + 10f)
    val clockW = if (clock) maxOf(measure(time, Fonts.TEXT[3]), minOf(g.w / 3f, g.px(60f))) else 0f
    titleOf(if (clock) fitted(str(page, "title"), Fonts.TEXT[3], clockRight - clockW - g.px(10f) - g.px(12f)) else str(page, "title"))
    // the catalogue's logos known before a favourite is chosen (EngineMedia's stations fetched once openHAB is there)
    val stationsItem = str(obj(favorites?.let { c.page(it) }, "stations"), "item")
    LaunchedEffect(stationsItem) { if (stationsItem.isNotEmpty() && ScreenItems.options[stationsItem] == null) ScreenItems.askOptions(stationsItem) }

    val control = str(obj(page, "control"), "item")
    val state = c.stateOf(control)?.state
    val expect = MediaHints.expected[control]
    val now = System.currentTimeMillis()
    val playing = state == "PLAY" || (expect != null && now < expect.second && state == expect.first)
    LaunchedEffect(expect) {
        if (expect != null) { delay((expect.second - System.currentTimeMillis()).coerceAtLeast(0)); MediaHints.expected.remove(control) }
    }
    val hasStop = str(obj(page, "stop"), "item").isNotEmpty()
    val np = nowPlaying(c, page)

    // geometry: the controls as far from the bottom as in the design, the art and the texts centred above them
    val ctrlCy = g.h - g.px(68f)
    val disc = g.px(84f)
    val top = g.px(48f)
    val blockBottom = ctrlCy - disc / 2 - g.px(16f)
    // upright (the ESP32's US design): the art large at the top in the middle, what plays centred under it
    val up = g.upright
    val upText = g.px(16f + 106f)
    val artSide = if (up) minOf(g.w - g.px(48f), blockBottom - top - upText - g.px(36f)).coerceAtLeast(g.px(80f))
        else minOf(g.px(180f), blockBottom - top, g.w * 0.45f).coerceAtLeast(g.px(80f))
    val artX = if (up) (g.w - artSide) / 2 else g.px(24f)
    val artY = if (up) top + (blockBottom - top - artSide - upText - g.px(36f)) / 2 else top + (blockBottom - top - artSide) / 2
    val k = artSide / g.px(140f)

    Box(Modifier.fillMaxSize()) {
        if (clock) TextAt(time, clockRight, g.px(24f), Fonts.TEXT[3], t.text.color(), Align.END, maxWidth = clockW)
        // the art
        val artRef = obj(page, "art")
        val art = c.stateOf(artRef); val artItem = str(artRef, "item")
        val artState = art?.state.orEmpty()
        val source = when {
            // the picture itself, too large for the event stream: fetched as the item's state
            art?.large != null -> "${ScreenItems.ITEM}$artItem#${ScreenItems.states.count(artItem)}"
            coverSource(artState) -> artState
            else -> ""
        }
        val logoCode = if (np.station.isNotEmpty()) MediaHints.logos[np.station].orEmpty() else ""
        val logo = if (source.isEmpty()) StationLogos.of(logoCode) else null
        val icon = c.design.glyph(if (playing || np.track.isNotEmpty()) "music" else str(page, "icon", "speaker"))
        Art(c, artX, artY, artSide, source, logo, icon, playing, k)

        // the texts beside it, their block centred on the art
        val tx = if (up) g.w / 2f else artX + artSide + g.px(20f)
        val tw = if (up) g.w - g.px(24f) else g.w - g.px(12f) - tx
        val al = if (up) Align.CENTER else Align.START
        // a title too wide: a little smaller first (to four fifths), then on two lines, the block that much taller
        val titleEm = fitEm(np.track, Fonts.TEXT[4], tw)
        val (line1, line2) = twoLines(np.track, titleEm, tw)
        val more = if (line2.isEmpty()) 0f else g.px(36f)
        val blockH = g.px(106f) + more
        val by = if (up) artY + artSide + g.px(16f) else artY + (artSide - blockH) / 2
        Line(line1, tx, by + g.px(22f), titleEm, t.text, tw, al)
        if (line2.isNotEmpty()) Line(line2, tx, by + g.px(22f) + more, titleEm, t.text, tw, al)
        Line(np.artist, tx, by + g.px(60f) + more, Fonts.TEXT[3], t.text, tw, al)
        Line(np.album, tx, by + g.px(93f) + more, Fonts.TEXT[2], t.text, tw, al)

        // previous, play/pause, next
        val cx = g.w / 2f
        // (upright: closer, clear of the star and the volume on the margins)
        val step = g.px(if (up) 70f else 95f)
        IconKey(c.design.glyph("skip-previous"), cx - step, ctrlCy, g.px(72f), 54f, t.dim.color()) { if (control.isNotEmpty()) ScreenItems.command(control, "PREVIOUS") }
        IconKey(c.design.glyph("skip-next"), cx + step, ctrlCy, g.px(72f), 54f, t.dim.color()) { if (control.isNotEmpty()) ScreenItems.command(control, "NEXT") }
        PlayDisc(c, cx, ctrlCy, disc, if (!playing) "play" else if (hasStop) "stop" else "pause") {
            val stop = str(obj(page, "stop"), "item")
            if (stop.isNotEmpty() && playing) ScreenItems.command(stop, "ON")
            else if (control.isNotEmpty()) { MediaHints.expected.remove(control); ScreenItems.command(control, if (playing) "PAUSE" else "PLAY") }
        }
        // the favourites' star on the left, the volume on the right: discs level with the controls
        val d = g.px(48f)
        if (favorites != null) Disc(c, g.px(12f), ctrlCy - d / 2, d, c.design.glyph("star"), t.accent.color()) {
            MediaHints.openedFrom(favorites, id); open(favorites)
        }
        if (volumeRef != null) {
            val muted = c.on(obj(page, "mute"))
            Disc(c, g.w - g.px(12f) - d, ctrlCy - d / 2, d, c.design.glyph(if (muted) "volume-off" else "volume-high"), t.text.color()) { volumeOpen = true }
        }
        VolumeCard(c, page, volumeOpen) { volumeOpen = false }
    }
}

/** A text on one line where it fits [maxW] at [em], else broken at the last space that lets the first line fit (the
 *  second cut with "…" where it is still too wide); one word too long: one line, cut. */
@Composable
internal fun twoLines(text: String, em: Float, maxW: Float): Pair<String, String> {
    val g = LocalGeo.current
    val d = LocalDesign.current ?: return text to ""
    val m = rememberTextMeasurer(8)
    val style = TextStyle(fontSize = g.sp(em), fontFamily = d.ubuntu)
    fun w(s: String) = m.measure(s, style, softWrap = false, maxLines = 1).size.width
    if (w(text) <= maxW) return text to ""
    var cut = text.lastIndexOf(' ')
    while (cut > 0 && w(text.substring(0, cut).trimEnd()) > maxW) cut = text.lastIndexOf(' ', cut - 1)
    if (cut <= 0) return text to ""
    return text.substring(0, cut).trimEnd() to text.substring(cut + 1).trim()
}

/** A line of what plays, a new text faded in over the old. */
@Composable
internal fun BoxScope.Line(text: String, x: Float, cy: Float, em: Float, color: Int, maxW: Float, align: Align = Align.START) {
    Crossfade(text, Modifier.fillMaxSize(), animationSpec = tween(350), label = "media-line") { s ->
        Box(Modifier.fillMaxSize()) { if (s.isNotEmpty()) TextMid(s, x, cy, em, color.color(), align, maxWidth = maxW) }
    }
}

/**
 * The art's box (layout MEDIA_ART, ART_RADIUS): the cover over it once loaded -- the one before stays while the next
 * comes --, else a favourite's logo twice its tiles' size, else the large icon in the accent; each coming in softly over
 * the one before. Paused, it sits a little smaller.
 */
@Composable
private fun BoxScope.Art(c: Ctx, x: Float, y: Float, side: Float, source: String, logo: ImageBitmap?, icon: String, playing: Boolean, k: Float) {
    val g = LocalGeo.current
    val t = c.theme
    val px = side.roundToInt()
    val cover by produceState(Covers.cached(source), source) {
        if (source.isEmpty()) { value = null; return@produceState }
        Covers.cached(source)?.let { value = it; return@produceState }
        value = withContext(Dispatchers.IO) { Covers.load(source, px) }
    }
    val shown = cover?.let { Shown(it, true, "") } ?: logo?.let { Shown(it, false, "") } ?: Shown(null, false, icon)
    val scale by animateFloatAsState(if (playing) 1f else 0.94f, spring(dampingRatio = 0.7f, stiffness = 200f), label = "art")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(side), g.dpOf(side)).scale(scale)
        .clip(RoundedCornerShape(g.dp(18f * k))).background(t.tile.color())) {
        FadeOver(shown, covers = { _, new -> new.cover && new.pic?.hasAlpha == false }) { s ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val pic = s.pic
                when {
                    // cut to a square in the middle; softly over what was there, the picture being there whole (the
                    // ESP32's cover_reveal makes something of the seconds its display takes to draw one)
                    pic != null && s.cover -> Image(pic, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
                    pic != null -> {
                        val lw = minOf(g.px(pic.width * 2f) * k, side * 0.9f)
                        val lh = lw * pic.height / pic.width
                        Image(pic, null, Modifier.size(g.dpOf(lw), g.dpOf(lh)), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
                    }
                    // placed from the top left (IconAt), not by the box's centring
                    else -> Box(Modifier.fillMaxSize()) { IconAt(s.glyph, side / 2, side / 2, 54f * k, t.accent.color()) }
                }
            }
        }
    }
}

/** What the art's box shows: a cover, a logo, or an icon's glyph. */
private data class Shown(val pic: ImageBitmap?, val cover: Boolean, val glyph: String)

/** A glyph to press (previous, next): centred on ([cx], [cy]), [size] its touch area; it gives a little as pressed. */
@Composable
internal fun BoxScope.IconKey(glyph: String, cx: Float, cy: Float, size: Float, em: Float, ink: Color, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.85f else 1f, spring(dampingRatio = 0.5f, stiffness = 700f), label = "key")
    Box(Modifier.offset { IntOffset((cx - size / 2).roundToInt(), (cy - size / 2).roundToInt()) }.size(g.dpOf(size), g.dpOf(size))
        .scale(scale).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        IconAt(glyph, size / 2, size / 2, em, ink)
    }
}

/** Play/pause (Engine::draw_play): a disc in the accent, two bars while playing (a square with a stop item), else a
 *  triangle nudged right to look centred; the symbol turns into the next one. */
@Composable
internal fun BoxScope.PlayDisc(c: Ctx, cx: Float, cy: Float, d: Float, symbol: String, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "play")
    val fill by animateColorAsState(c.theme.accent.color(), tween(220), label = "play")
    Box(Modifier.offset { IntOffset((cx - d / 2).roundToInt(), (cy - d / 2).roundToInt()) }.size(g.dpOf(d), g.dpOf(d))
        .scale(scale).background(fill, CircleShape).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        AnimatedContent(symbol, Modifier.fillMaxSize(), label = "play", transitionSpec = {
            (fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.6f)) togetherWith (fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.6f))
        }) { s ->
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension / 2
                val mx = size.width / 2; val my = size.height / 2
                when (s) {
                    "stop" -> { val side = r * 28 / 42; drawRect(SYMBOL, Offset(mx - side / 2, my - side / 2), Size(side, side)) }
                    "pause" -> {
                        val bw = r * 9 / 42; val bh = r * 32 / 42; val gap = r * 8 / 42
                        val x0 = mx - (2 * bw + gap) / 2; val y0 = my - bh / 2
                        drawRect(SYMBOL, Offset(x0, y0), Size(bw, bh))
                        drawRect(SYMBOL, Offset(x0 + bw + gap, y0), Size(bw, bh))
                    }
                    else -> {
                        val h = r * 36 / 42; val w = r * 31 / 42; val x0 = mx - w / 2 + w / 10; val y0 = my - h / 2
                        drawPath(Path().apply { moveTo(x0, y0); lineTo(x0 + w, my); lineTo(x0, y0 + h); close() }, SYMBOL)
                    }
                }
            }
        }
    }
}

/** A disc with a glyph on it (the favourites' star, the volume): layout MEDIA_FAV / MEDIA_VOLUME, PILL_COLOUR. */
@Composable
internal fun BoxScope.Disc(c: Ctx, x: Float, y: Float, d: Float, glyph: String, ink: Color, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "disc")
    // the touch a little larger than the disc (the ESP32's hotspot: 4 px each side, 6 above and below)
    Box(Modifier.offset { IntOffset((x - g.px(4f)).roundToInt(), (y - g.px(6f)).roundToInt()) }
        .size(g.dpOf(d + g.px(8f)), g.dpOf(d + g.px(12f))).clickable(press, null) { ScreenItems.touched(); onClick() })
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(d), g.dpOf(d)).scale(scale)
        .background(c.theme.pill.color(), CircleShape)) {
        IconAt(glyph, d / 2, d / 2, 22f, ink)
    }
}

/**
 * The volume (Engine::draw_volume_page, layout VOLUME_*), as a card coming up over the media page: its title, minus /
 * the volume large / plus (5 points a touch), a slider across -- sending while it moves, every 300 ms at most, unless
 * the page says "live": false --, the mute button (lit while muted). A tap beside it or a swipe down closes it.
 */
@Composable
private fun BoxScope.VolumeCard(c: Ctx, page: JsonObject, shown: Boolean, close: () -> Unit) {
    BottomCard(c, LocalGeo.current.px(262f), shown, close) { cw ->
        val volRef = obj(page, "volume"); val muteRef = obj(page, "mute")
        val volItem = str(volRef, "item")
        val vs = c.stateOf(volRef)
        VolumeContent(c, cw, if (vs?.numeric != null && !vs.undefined) (vs.numeric!! + 0.5).toInt().coerceIn(0, 100) else null,
            if (muteRef != null) c.on(muteRef) else null, (page["live"] as? JsonPrimitive)?.content != "false",
            { if (volItem.isNotEmpty()) ScreenItems.command(volItem, it.toString()) },
            { on -> str(muteRef, "item").takeIf { it.isNotEmpty() }?.let { ScreenItems.command(it, if (on) "ON" else "OFF") } }, close)
    }
}

/** A card coming up over a page, [ch] high, the page dimmed behind it; a tap beside it closes it. [content]: its width. */
@Composable
internal fun BoxScope.BottomCard(c: Ctx, ch: Float, shown: Boolean, close: () -> Unit, content: @Composable BoxScope.(Float) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    AnimatedVisibility(shown, enter = fadeIn(tween(220)), exit = fadeOut(tween(200))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) { detectTapGestures { close() } }
            .pointerInput(Unit) { detectDragGestures { ch, _ -> ch.consume() } })
    }
    val cw = g.w - 2 * g.px(8f)
    AnimatedVisibility(shown, Modifier.offset { IntOffset(g.px(8f).roundToInt(), (g.h - ch - g.px(8f)).roundToInt()) },
        enter = slideInVertically(spring(dampingRatio = 0.85f, stiffness = 400f)) { it } + fadeIn(tween(150)),
        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(220))) {
        Box(Modifier.size(g.dpOf(cw), g.dpOf(ch)).background(t.tile.color(), RoundedCornerShape(g.dp(22f)))
            .pointerInput(Unit) { detectTapGestures { } }) {
            content(cw)
        }
    }
}

/** The volume card's content: [level] 0 to 100 (null: not known), [muted] (null: no mute button); [live]: sent while the
 *  slider moves. */
@Composable
internal fun BoxScope.VolumeContent(c: Ctx, cw: Float, level: Int?, muted: Boolean?, live: Boolean, set: (Int) -> Unit,
                                    mute: (Boolean) -> Unit, close: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val known = level != null
    val volume = level ?: 0
    var held by remember { mutableIntStateOf(-1) }
    var heldUntil by remember { mutableLongStateOf(0L) }
    var sentAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(heldUntil) {
        if (heldUntil in 1 until Long.MAX_VALUE) { delay((heldUntil - System.currentTimeMillis()).coerceAtLeast(0)); held = -1 }
    }
    val holding = held >= 0 && (heldUntil == Long.MAX_VALUE || System.currentTimeMillis() < heldUntil)
    val shownValue = if (holding) held else volume
    fun send(v: Int, done: Boolean) {
        val now = System.currentTimeMillis()
        if (!done && (!live || now - sentAt < LIVE_MS)) return
        sentAt = now
        set(v)
    }
    fun step(by: Int) {
        val v = (shownValue + by).coerceIn(0, 100)
        held = v; heldUntil = System.currentTimeMillis() + HELD_MS
        send(v, true)
    }
    val pad = g.px(16f)
    // the grip and the title; a swipe down on them closes the card
    Box(Modifier.size(g.dpOf(cw), g.dp(52f)).pointerInput(Unit) {
        var moved = 0f
        detectVerticalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (moved > g.px(30f)) close() }) { ch, dy -> moved += dy; ch.consume() }
    }) {
        Box(Modifier.offset { IntOffset((cw / 2 - g.px(20f)).roundToInt(), g.px(8f).roundToInt()) }.size(g.dp(40f), g.dp(4f))
            .background(t.tileDim.color().copy(alpha = 0.45f), RoundedCornerShape(50)))
        TextMid(c.lang.t("volume_title", "Volume"), pad, g.px(32f), Fonts.TEXT[3], t.tileText.color(), maxWidth = cw - 2 * pad - g.px(40f))
    }
    // the close cross at the right of the title, as the pages' own (the tap beside the card and the swipe down stay):
    // on the first generation lying the card leaves only a narrow strip above it to tap
    val xd = g.px(30f)
    val xx = cw - g.px(12f) - xd
    Box(Modifier.offset { IntOffset(xx.roundToInt(), (g.px(32f) - xd / 2).roundToInt()) }.size(g.dpOf(xd), g.dpOf(xd))
        .background(Color(0x99303030), CircleShape)) {
        IconAt(c.design.glyph("close"), xd / 2, xd / 2, Fonts.ICON24, Color(0xFFE0E0E0))
    }
    Box(Modifier.offset { IntOffset((xx - g.px(9f)).roundToInt(), (g.px(32f) - xd / 2 - g.px(9f)).roundToInt()) }
        .size(g.dpOf(xd + g.px(18f)), g.dpOf(xd + g.px(18f)))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); close() })
    // minus, the volume, plus
    val rowCy = g.px(92f)
    val key = g.px(60f)
    RoundKey(c, pad, rowCy - key / 2, key, c.design.glyph("minus")) { step(-5) }
    RoundKey(c, cw - pad - key, rowCy - key / 2, key, c.design.glyph("plus")) { step(5) }
    TextMid(if (holding || known) "$shownValue %" else c.lang.undefined, cw / 2, rowCy, Fonts.TEXT[5], t.tileText.color(), Align.CENTER,
        maxWidth = cw - 2 * pad - 2 * key)
    // the slider
    val sx = pad; val sw = cw - 2 * pad; val sh = g.px(30f); val sy = g.px(146f)
    val p by animateFloatAsState(shownValue / 100f, tween(if (holding) 0 else 250), label = "volume")
    fun at(x: Float) = ((x / sw) * 100).roundToInt().coerceIn(0, 100)
    Box(Modifier.offset { IntOffset(sx.roundToInt(), (sy - g.px(8f)).roundToInt()) }.size(g.dpOf(sw), g.dpOf(sh + g.px(16f)))
        .pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { o -> held = at(o.x); heldUntil = Long.MAX_VALUE },
                onDragEnd = { send(held, true); heldUntil = System.currentTimeMillis() + HELD_MS },
                onDragCancel = { heldUntil = System.currentTimeMillis() + HELD_MS },
            ) { ch, _ -> ch.consume(); held = at(ch.position.x); send(held, false) }
        }
        .pointerInput(Unit) { detectTapGestures { o -> held = at(o.x); heldUntil = System.currentTimeMillis() + HELD_MS; send(held, true) } }) {
        Canvas(Modifier.fillMaxSize()) {
            val y0 = g.px(8f); val r = sh / 2
            drawRoundRect(t.track.color(), Offset(0f, y0), Size(size.width, sh), androidx.compose.ui.geometry.CornerRadius(r))
            val fw = r * 2 + (size.width - r * 2) * p
            drawRoundRect(t.accent.color(), Offset(0f, y0), Size(fw, sh), androidx.compose.ui.geometry.CornerRadius(r))
            drawCircle(Color.White, r + g.px(3f), Offset(fw - r, y0 + r))
        }
    }
    // the mute button, lit while muted
    if (muted != null) {
        val by = g.px(196f); val bh = g.px(48f)
        val press = remember { MutableInteractionSource() }
        val pressed by press.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.55f), label = "mute")
        val bg by animateColorAsState((if (muted) t.tileOn else t.pill).color(), tween(220), label = "mute")
        val ink by animateColorAsState((if (muted) t.tileOnText else t.tileText).color(), tween(220), label = "mute")
        Box(Modifier.offset { IntOffset(pad.roundToInt(), by.roundToInt()) }.size(g.dpOf(cw - 2 * pad), g.dpOf(bh)).scale(scale)
            .background(bg, RoundedCornerShape(g.dp(14f))).clickable(press, null) {
                ScreenItems.touched()
                mute(!muted)
            }) {
            val label = c.lang.t("mute", "Mute")
            val iconW = g.px(24f); val gap = g.px(10f)
            val total = iconW + gap + measure(label, Fonts.TEXT[2])
            val x0 = (cw - 2 * pad - total) / 2
            IconAt(c.design.glyph(if (muted) "volume-off" else "volume-high"), x0 + iconW / 2, bh / 2, Fonts.ICON24, ink)
            TextMid(label, x0 + iconW + gap, bh / 2, Fonts.TEXT[2], ink)
        }
    }
}

/** minus / plus: a round key in the pill's colour. */
@Composable
private fun BoxScope.RoundKey(c: Ctx, x: Float, y: Float, d: Float, glyph: String, onClick: () -> Unit) {
    val g = LocalGeo.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "round")
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(d), g.dpOf(d)).scale(scale)
        .background(c.theme.pill.color(), CircleShape).clickable(press, null) { ScreenItems.touched(); onClick() }) {
        IconAt(glyph, d / 2, d / 2, Fonts.ICON32, c.theme.tileText.color())
    }
}
