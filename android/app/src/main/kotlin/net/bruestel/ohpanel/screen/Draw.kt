package net.bruestel.ohpanel.screen

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.conflate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * The screen's shape, what the pages lay themselves out by -- never the panel's model: [SQUARE] (480 x 480: the Gen2,
 * the first generation's 86 mm one), [WIDE] (the first generation's 120, 1334 x 750) and [UPRIGHT] (that one turned).
 */
enum class Shape {
    SQUARE, WIDE, UPRIGHT;

    companion object {
        /** The only place that decides: more than 1.3 times as wide as high, 1.2 times as high as wide, else square. */
        fun of(w: Int, h: Int) = if (w > h * 1.3f) WIDE else if (h > w * 1.2f) UPRIGHT else SQUARE
    }
}

/**
 * The geometry of the panel's own screen: the ESP32 design's (esp32/boards/nspanel/nextion/layout_eu.py, its 450 x 320 that
 * show) scaled to this screen. [s]: a size (a font, an icon, a block's inside) in design pixels to screen pixels,
 * the screen's width over the design's, or its height over the design's where that is less (a screen wider than
 * the design's, as the first generation's 16:9: the blocks would not fit one above the other); [sy]: where a block
 * sits, down the screen -- a taller screen spreads the blocks apart and keeps each as it is. [shape]: the whole
 * screen's; a part of it ([part]: a page above home's buttons, one off the sides) keeps it, whatever its own sides are.
 */
class Geo(val w: Int, val h: Int, val density: Float, val fontScale: Float, scale: Float? = null, val shape: Shape = Shape.of(w, h)) {
    /** the design's scale: as large as it fits, or as given (home made smaller to leave room for its buttons) */
    val s: Float = scale ?: minOf(w / 450f, h / 320f)
    val sy: Float = h / 320f

    /** design px (a size) -> screen px */
    fun px(v: Float) = v * s
    /** design px -> dp */
    fun dp(v: Float): Dp = (v * s / density).dp
    /** a font's em in design px -> sp */
    fun sp(em: Float): TextUnit = (em * s / density / fontScale).sp
    /** screen px -> dp */
    fun dpOf(px: Float): Dp = (px / density).dp

    val upright get() = shape == Shape.UPRIGHT
    val wide get() = shape == Shape.WIDE

    /** A part of this screen, or all of it at another [scale] (none: as large as the design fits in the part). */
    fun part(w: Int = this.w, h: Int = this.h, scale: Float? = null) = Geo(w, h, density, fontScale, scale, shape)
}

val LocalGeo = staticCompositionLocalOf { Geo(480, 480, 1f, 1f) }

/** On an upright screen the ESP32 US design's scale: 320 px across (layout_us.py); else as it is. */
fun Geo.uprightScale(): Geo = if (upright) part(scale = w / 320f) else this

/**
 * A page's content kept off the sides of a screen much wider than high (the first generation's 16:9): as far in again
 * as the design's own margin (12 px), the background, a page's dimming and the swipe still to the edges. Inside, the
 * screen as narrower ([LocalGeo]); the preview's parts and moving icons placed where they are on the whole screen.
 */
@Composable
fun SideInset(content: @Composable () -> Unit) {
    val g = LocalGeo.current
    if (!g.wide) return content()
    val side = g.px(12f).roundToInt()
    val parts = LocalParts.current?.let { Shifted(it, side.toFloat()) { _, v -> v.size == 4 } }
    // an icon's frames are placed in the box they are drawn in (the weather's Lottie on the screen already)
    val anims = LocalAnims.current?.let { Shifted(it, side.toFloat()) { k, _ -> k.startsWith("icon:") } }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().padding(horizontal = g.dpOf(side.toFloat()))) {
        CompositionLocalProvider(LocalGeo provides g.part(w = g.w - 2 * side),
            LocalParts provides parts, LocalAnims provides anims, content = content)
    }
}

/** A map of places that moves what is put in it [dx] to the right, where [moves] says. */
private class Shifted<V : Any>(val base: MutableMap<String, V>, val dx: Float, val moves: (String, V) -> Boolean) :
    MutableMap<String, V> by base {
    @Suppress("UNCHECKED_CAST")
    override fun put(key: String, value: V): V? = base.put(key, if (!moves(key, value)) value else when (value) {
        is FloatArray -> value.copyOf().also { it[0] += dx } as V
        is Anim -> Anim(value.rect.copyOf().also { it[0] += dx }, value.frames, value.interval, value.lottie, value.speed) as V
        else -> value
    })
}
/**
 * The web interface's preview (Preview.kt): where a page draws its editable parts, by the names the ESP32 page's
 * editor gives them ("weather", "clock", "value:0", "shortcut:3", "relay:1", "tile:2", "row:4", "title" ...), in
 * screen px -- null on the panel's own screen. And which sheet of a page with several to draw.
 */
val LocalParts = staticCompositionLocalOf<MutableMap<String, FloatArray>?> { null }
val LocalPreviewSheet = staticCompositionLocalOf { 0 }
/** The preview in the editor's edit mode: what is hidden now keeps its place (the ESP32 preview's). */
val LocalPreviewEdit = staticCompositionLocalOf { false }
/** The preview's relay buttons on or off as asked (the editor's pictures of the looks: one off, one on), not as they are. */
val LocalPreviewRelays = staticCompositionLocalOf<List<Boolean>?> { null }

/** A part of the page where it is drawn: told to the preview (LocalParts), nothing on the screen. */
@Composable
fun Part(name: String, x: Float, y: Float, w: Float, h: Float) {
    LocalParts.current?.put(name, floatArrayOf(x, y, w, h))
}
/**
 * The preview's animations (Preview.kt, asked for them): where each moves and how, by name -- an icon's frames
 * ("icon:<cx>,<cy>": [frames] of [interval] ms, each drawn by the panel as LocalPreviewTick says) or the weather's
 * Lottie ([lottie] at [speed], played by the browser; the panel leaves its place empty). null on the screen.
 */
class Anim(val rect: FloatArray, val frames: Int = 0, val interval: Int = 0, val lottie: String = "", val speed: Float = 0f)
val LocalAnims = staticCompositionLocalOf<MutableMap<String, Anim>?> { null }
/** The preview drawing its animations frame by frame: which (an animation of n frames its tick modulo n). */
val LocalPreviewTick = staticCompositionLocalOf<androidx.compose.runtime.State<Int>?> { null }
val LocalDesign = staticCompositionLocalOf<Design?> { null }

/** What is behind the pages (Design.behind), as the screen shows it: a page opened over the row has it too. */
val LocalBehind = staticCompositionLocalOf<ImageBitmap?> { null }
/** The swipe row's pages (ids), for the dots under a page in it: a dot for each of their sheets (RowDots). */
val LocalSwipeRow = staticCompositionLocalOf<List<String>> { emptyList() }
/** How many sheets each page had as it was last drawn (one until then): the row's dots count them. */
val SHEETS_OF = androidx.compose.runtime.mutableStateMapOf<String, Int>()
/** The sheet each page shows (0 the first), as it last told: the row's dots light it. */
val SHEET_AT = androidx.compose.runtime.mutableStateMapOf<String, Int>()
/** The row's dots drawn by the screen over its pages (standing while they move), not by each page: the panel's own
 *  screen; the web interface's preview draws one page, its dots with it. */
val LocalRowDotsOver = staticCompositionLocalOf { false }
/** Whether this composition of a row page is the one the row is on: with only a few pages the row (going round) has
 *  a page composed twice, as the neighbour on either side -- only the one shown tells its sheets' place. */
val LocalRowPageCurrent = staticCompositionLocalOf { true }

/** A number that changes each time the page asking comes into view (swiped to, uncovered, the screen on again); 0 while
 *  it is out of view. */
@Composable
internal fun inView(): Int {
    val shown = LocalRowPageCurrent.current && LocalRowCovered.current?.value != true
    return if (shown) ScreenItems.woken.intValue + 1 else 0
}
/** Where a page with sheets tells its sheets' pager (TellPager): the dots under it follow the finger as it swipes. */
val LocalSheetPager = staticCompositionLocalOf<androidx.compose.runtime.MutableState<androidx.compose.foundation.pager.PagerState?>?> { null }
/** The row's pages' sheet pagers as they told them (the panel's own screen): the row's dots follow a page's sheets. */
val SHEET_PAGER_OF = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.runtime.MutableState<androidx.compose.foundation.pager.PagerState?>>()

/** A page's sheets moved by [pager]: told to the dots under it (LocalSheetPager). */
@Composable
fun TellPager(pager: androidx.compose.foundation.pager.PagerState) {
    val holder = LocalSheetPager.current ?: return
    androidx.compose.runtime.SideEffect { if (holder.value !== pager) holder.value = pager }
}

/** Where a sheet pager stands, as a sheet and how far towards the next: 1.4 is 40 % into the second. */
fun sheetPosition(pager: androidx.compose.foundation.pager.PagerState): Float =
    pager.currentPage + pager.currentPageOffsetFraction

/** Whether the swipe row moves (a swipe, its page settling): what moves by itself waits meanwhile. */
val LocalSwiping = staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>> { androidx.compose.runtime.mutableStateOf(false) }

/** The ESP32's text fonts (fonts.py FONTS): font k's em in design px. */
object Fonts {
    val TEXT = floatArrayOf(14.3f, 16.9f, 19.8f, 23.2f, 32.9f, 43.6f, 64.9f)
    /** the icon fonts: 24, 32, 48 px fields, MDI's em in them */
    const val ICON24 = 19f
    const val ICON32 = 27f
    const val ICON48 = 40f
    /** Ubuntu's capitals' height in an em */
    const val CAP = 0.693f
}

enum class Align { START, CENTER, END }

/**
 * A text placed by its baseline: [x] its start, middle or end (by [align]), [baseline] where its letters stand -- in
 * screen px within the parent Box. [maxWidth]: cut with "…" beyond it.
 */
@Composable
fun BoxScope.TextAt(
    text: String, x: Float, baseline: Float, em: Float, color: Color, align: Align = Align.START,
    maxWidth: Float = Float.MAX_VALUE, icon: Boolean = false, modifier: Modifier = Modifier,
) {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return
    val style = TextStyle(
        color = color, fontSize = g.sp(em), fontFamily = if (icon) design.mdi else design.ubuntu,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
    )
    Layout(content = {
        BasicText(text, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }, modifier = modifier) { measurables, _ ->
        val cap = if (maxWidth == Float.MAX_VALUE) Constraints.Infinity else maxWidth.roundToInt().coerceAtLeast(0)
        val p = measurables[0].measure(Constraints(maxWidth = cap))
        val b = p[FirstBaseline].takeIf { it != androidx.compose.ui.layout.AlignmentLine.Unspecified } ?: p.height
        val left = when (align) { Align.START -> x; Align.CENTER -> x - p.width / 2f; Align.END -> x - p.width }
        layout(0, 0) { p.place(left.roundToInt(), (baseline - b).roundToInt()) }
    }
}

/** A text whose capitals are centred on [cy]. */
@Composable
fun BoxScope.TextMid(text: String, x: Float, cy: Float, em: Float, color: Color, align: Align = Align.START, maxWidth: Float = Float.MAX_VALUE) {
    val g = LocalGeo.current
    TextAt(text, x, cy + g.px(em) * Fonts.CAP / 2, em, color, align, maxWidth)
}

/**
 * An MDI icon centred on ([cx], [cy]) at [em] (design px): the font's em square runs from 0.875 em above its baseline
 * to 0.125 below (materialdesignicons-webfont: ascender 448, descender -64 of 512).
 */
@Composable
fun BoxScope.IconAt(glyph: String, cx: Float, cy: Float, em: Float, color: Color) {
    if (glyph.isEmpty()) return
    val g = LocalGeo.current
    // an own icon: its picture, tinted, in the em square an MDI icon fills
    val design = LocalDesign.current
    val at = design?.ownAt(glyph)
    if (at != null) {
        val pic = design.ownPicture ?: return
        val size = g.px(em)
        androidx.compose.foundation.Canvas(Modifier.offset { androidx.compose.ui.unit.IntOffset((cx - size / 2).roundToInt(), (cy - size / 2).roundToInt()) }
            .size(g.dpOf(size), g.dpOf(size))) {
            drawImage(pic, androidx.compose.ui.unit.IntOffset(at.first, at.second), androidx.compose.ui.unit.IntSize(design.ownCell, design.ownCell),
                dstSize = androidx.compose.ui.unit.IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color),
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
        }
        return
    }
    TextAt(glyph, cx, cy + g.px(em) * 0.375f, em, color, Align.CENTER, icon = true)
}

@Composable
fun WithGeo(geo: Geo, design: Design, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGeo provides geo, LocalDesign provides design, content = content)
}

fun Int.color() = Color(this)

/** density of the screen, for a Geo */
@Composable
fun densityNow(): Pair<Float, Float> = LocalDensity.current.let { it.density to it.fontScale }


/** Apps' icons as pictures, by package (one not there is not kept: installed later, its icon then). */
private val APP_ICONS = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.ui.graphics.ImageBitmap>()

/**
 * An app's own icon (its launcher icon, in colour) centred at [cx], [cy], as large as an icon of [em] -- for a tile or a
 * shortcut that starts the app without an icon of its own. Nothing for an app that is not there. [muted] (a tile not
 * on, a shortcut): a third of its colour and at 70 %, so the bright launcher icon does not stand out from the panel's
 * own glyphs; a tile that is on: in its own colours.
 */
@Composable
fun BoxScope.AppIconAt(pkg: String, cx: Float, cy: Float, em: Float, muted: Boolean = true) {
    val g = LocalGeo.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val pic = remember(pkg) {
        APP_ICONS[pkg] ?: runCatching {
            val d = context.packageManager.getApplicationIcon(pkg)
            val px = 144
            val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, px, px)
            d.draw(android.graphics.Canvas(bmp))
            bmp.asImageBitmap()
        }.getOrNull()?.also { APP_ICONS[pkg] = it }
    } ?: return
    // launcher icons leave a margin around their picture: a little larger than the glyph's em
    val size = g.px(em) * 1.15f
    androidx.compose.foundation.Image(pic, null, Modifier.offset {
        androidx.compose.ui.unit.IntOffset((cx - size / 2).roundToInt(), (cy - size / 2).roundToInt())
    }.size(g.dpOf(size), g.dpOf(size)), alpha = if (muted) 0.7f else 1f, colorFilter = if (muted) MUTED else null, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
}

private val MUTED = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
    androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0.35f) })

/**
 * A weather picture as the ESP32's design places it (compose.py fit_icon): cut to what it draws, scaled to fill its
 * place with [margin] px free round it, its proportions kept, centred -- or standing on the place's bottom.
 * [left], [top], [w], [h]: the place, in screen px within the parent Box.
 */
@Composable
fun BoxScope.FittedPicture(pic: androidx.compose.ui.graphics.ImageBitmap, left: Float, top: Float, w: Float, h: Float, margin: Float, bottom: Boolean): Float? {
    val design = LocalDesign.current ?: return null
    val ink = design.inkOf(pic)
    val k = minOf((w - 2 * margin) / ink.width(), (h - 2 * margin) / ink.height())
    val dw = ink.width() * k; val dh = ink.height() * k
    val x = left + (w - dw) / 2
    val y = if (bottom) top + h - margin - dh else top + (h - dh) / 2
    androidx.compose.foundation.Canvas(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.roundToInt(), y.roundToInt()) }
        .size(LocalGeo.current.dpOf(dw), LocalGeo.current.dpOf(dh))) {
        drawImage(pic, androidx.compose.ui.unit.IntOffset(ink.left, ink.top), androidx.compose.ui.unit.IntSize(ink.width(), ink.height()),
            dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
    }
    return x + dw
}


/**
 * The weather icon's frames a second while it moves (at 15 % of Meteocons' pace a move is slow: these do). 10, not 15:
 * hardly to be seen, a third less drawing -- the forecast's seven took two thirds of a core on both panels.
 */
private const val WEATHER_FPS = 10

/**
 * A weather icon (a Meteocons name) in its place as the ESP32 places its picture (FittedPicture): drawn as a vector
 * from Meteocons' Lottie animation (assets design/weather-lottie, @meteocons/lottie), still or -- display.
 * weather_animation, the NSPanel Pro's own -- moving; on the White background, and for an icon without a Lottie,
 * the ESP32's picture. Cut to what it draws as the picture is to its ink: moving, to what it draws in any of its
 * frames (the cloud and the rain's lowest drop both inside the place), still, to its first frame. Its answer: where
 * what it draws ends on the right (screen px), null while nothing is drawn.
 */
@Composable
fun BoxScope.WeatherIcon(c: Ctx, name: String, left: Float, top: Float, w: Float, h: Float, margin: Float, bottom: Boolean,
                         centreStill: Boolean = false): Float? {
    val design = LocalDesign.current ?: return null
    val g = LocalGeo.current
    val lottie = name.isNotEmpty() && c.theme.weather != "line-strong" && design.hasLottie(name)
    if (!lottie) return design.weatherPicture(name, c.theme)?.let { FittedPicture(it, left, top, w, h, margin, bottom) }
    // the preview (Preview.kt) takes one picture a moment after it is asked for: there read at once, not a frame later
    val previewing = LocalParts.current != null
    val context = androidx.compose.ui.platform.LocalContext.current
    val comp = if (previewing) remember(name) {
        com.airbnb.lottie.LottieCompositionFactory.fromAssetSync(context, "design/weather-lottie/$name.json").value
    } else com.airbnb.lottie.compose.rememberLottieComposition(com.airbnb.lottie.compose.LottieCompositionSpec.Asset("design/weather-lottie/$name.json")).value
    // display.weather_animation: how fast, in % of Meteocons' own pace (default 15: calm, for a panel on the wall); 0: still
    val speed = ((Format.int(Format.obj(c.config, "display"), "weather_animation") ?: 15).coerceIn(0, 100)) / 100f
    val moving = speed > 0f
    // its own frames, a few a second (WEATHER_FPS): Lottie's animation drew one at every one of the screen's 60, the
    // home page drawn anew all the time -- a CPU core busy on the Gen2, every swipe slowed on the first generation
    var progress by remember(comp) { androidx.compose.runtime.mutableFloatStateOf(0f) }
    // still while the row moves: each of its frames would draw a page of its own besides (read here, not composed)
    val swiping = LocalSwiping.current
    // and while its page is out of view: a neighbour in the swipe row, or under a page opened over it (each of its
    // frames has the whole screen drawn anew, a video beside it stuttered)
    val current by androidx.compose.runtime.rememberUpdatedState(LocalRowPageCurrent.current)
    val covered = LocalRowCovered.current
    LaunchedEffect(comp, speed) {
        val c = comp ?: return@LaunchedEffect
        if (!moving) return@LaunchedEffect
        val step = 1000L / WEATHER_FPS
        val share = step / (c.duration / speed)       // of the whole animation per frame
        while (true) {
            kotlinx.coroutines.delay(step)
            if (swiping.value || !current || covered?.value == true) continue
            progress = (progress + share) % 1f
        }
    }
    // what it draws, as shares of its box (lottieInk): worked out once per icon, in the background (the preview: at once,
    // as its picture is taken a moment later); nothing drawn until then rather than placed otherwise for a moment
    val key = if (moving) name else "$name/still"
    var ink by remember(key) { androidx.compose.runtime.mutableStateOf(LOTTIE_INK[key]
        ?: if (previewing && comp != null) (lottieInk(comp, moving) ?: USUAL_INK).also { LOTTIE_INK[key] = it } else null) }
    LaunchedEffect(comp, moving) {
        val c = comp ?: return@LaunchedEffect
        if (ink != null) return@LaunchedEffect
        ink = (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { lottieInk(c, moving) } ?: USUAL_INK)
            .also { LOTTIE_INK[key] = it }
    }
    val (l, t, r, b) = ink ?: return null
    // [centreStill] (the weather page upright): across by what its first frame draws -- the cloud in the middle, the
    // rain's drops falling where they fall -- its size still by all its frames
    val still = if (centreStill && moving) remember(name, comp) { comp?.let { LOTTIE_INK["$name/still"] ?: lottieInk(it, false)?.also { i -> LOTTIE_INK["$name/still"] = i } } } else null
    // the vector's box, so its ink fills the place -- but no higher than 6/7 of it: the tall ones (the sun, rain from a
    // cloud) a little smaller, the flat clouds as large as before
    val k = minOf((w - 2 * margin) / (r - l), (h - 2 * margin) * TALLEST / (b - t))
    val x = if (still != null) left + (w - (still.r - still.l) * k) / 2 - still.l * k else left + (w - (r - l) * k) / 2 - l * k
    val y = if (bottom) top + h - margin - b * k else top + (h - (b - t) * k) / 2 - t * k
    // the preview's animations asked for: played by the browser where it would be (Anim), not drawn here
    // (where on the screen, not in the box it is drawn in: the weather page's is offset)
    val told = remember { arrayOfNulls<String>(1) }   // its entry's key: by its place, which may change (home upright)
    LocalAnims.current?.let { anims ->
        if (!moving) return@let
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(k), g.dpOf(k))
            .onGloballyPositioned { at ->
                val p = at.positionInRoot()
                val key = "weather:${p.x.roundToInt()},${p.y.roundToInt()}"
                told[0]?.let { if (it != key) anims.remove(it) }
                told[0] = key
                anims[key] = Anim(floatArrayOf(p.x, p.y, k, k), lottie = name, speed = speed)
            })
        return x + r * k
    }
    // one with masks (sun, cloud and rain together) drawn into a picture of its own, in software: on the GPU each mask is a
    // layer of its own made anew every frame -- twice the render thread's time on the Gen2 (29 ms a frame, not 15)
    val masked = remember(name) { LOTTIE_MASKED.getOrPut(name) {
        runCatching { context.assets.open("design/weather-lottie/$name.json").bufferedReader().use { MASK.containsMatchIn(it.readText()) } }
            .getOrDefault(false)
    } }
    com.airbnb.lottie.compose.LottieAnimation(comp, { if (moving) progress else 0f },
        Modifier.offset { androidx.compose.ui.unit.IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(k), g.dpOf(k)),
        renderMode = if (masked) com.airbnb.lottie.RenderMode.SOFTWARE else com.airbnb.lottie.RenderMode.AUTOMATIC)
    return x + r * k
}

/**
 * Where a thin arrow (MDI arrow-up-thin / arrow-down-thin, before a high and a low) is centred ([IconAt]) so that its
 * ink ends on the digits' [baseline], as the ESP32's (its field bottom-aligned): the ink runs 4.97..18.92 of the
 * glyph's 24, its foot 0.288 em below the em's middle.
 */
fun Geo.arrowOn(baseline: Float, em: Float): Float = baseline - px(em * 0.288f)

/** Whether a weather icon has masks (WeatherIcon: drawn in software), by its name; and how a mask is told in its JSON. */
private val LOTTIE_MASKED = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
private val MASK = Regex("\"masksProperties\"\\s*:\\s*\\[\\s*\\{")

/** How high a weather icon's ink at most, of its place (WeatherIcon). */
private const val TALLEST = 6f / 7f

/** By weather icon (and "<name>/still"): what it draws (lottieInk), once worked out. */
private val LOTTIE_INK = java.util.concurrent.ConcurrentHashMap<String, Ink>()

/** What a weather icon draws, as shares of its box: left, top, right, bottom. */
private data class Ink(val l: Float, val t: Float, val r: Float, val b: Float)
/** Where nothing it draws is found (blank where looked at, or an error): the usual icon's, three quarters of its box. */
private val USUAL_INK = Ink(0.125f, 0.13f, 0.875f, 0.88f)

/**
 * What a Lottie animation draws, as shares of its box: in any of its frames (drawn small at 32 points of it), or
 * [moving] false in its first. null where it draws nothing.
 */
private fun lottieInk(comp: com.airbnb.lottie.LottieComposition, moving: Boolean): Ink? = runCatching {
    val size = 128
    val d = com.airbnb.lottie.LottieDrawable()
    d.composition = comp
    d.setBounds(0, 0, comp.bounds.width(), comp.bounds.height())
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.scale(size / comp.bounds.width().toFloat().coerceAtLeast(1f), size / comp.bounds.height().toFloat().coerceAtLeast(1f))
    val px = IntArray(size * size)
    var l = size; var t = size; var r = -1; var b = -1
    for (i in 0 until if (moving) 32 else 1) {
        bmp.eraseColor(0)
        d.progress = i / 32f
        d.draw(canvas)
        bmp.getPixels(px, 0, size, 0, 0, size, size)
        for (y in 0 until size) for (x in 0 until size) {
            if ((px[y * size + x] ushr 24) <= 24) continue
            if (x < l) l = x
            if (x > r) r = x
            if (y < t) t = y
            if (y > b) b = y
        }
    }
    bmp.recycle()
    if (r < 0) null else Ink(l.toFloat() / size, t.toFloat() / size, (r + 1f) / size, (b + 1f) / size)
}.getOrNull()

/** How long a picture takes to come in over the one before (a cover, the image page's). */
const val PICTURE_FADE_MS = 300

/**
 * [target] coming in softly over what showed before, which stays whole under it until it is covered ([covers]: the new
 * one hides it all) -- in a Crossfade both are half there midway, the background through them: a camera's picture
 * blinked each time it came anew. What is not covered fades out meanwhile. One that comes amid it waits for its end
 * (of several, the last). In the web interface's preview at once.
 */
@Composable
fun <T> FadeOver(target: T, covers: (old: T, new: T) -> Boolean, content: @Composable (T) -> Unit) {
    if (LocalParts.current != null) return content(target)
    var shown by remember { mutableStateOf(target) }
    var before by remember { mutableStateOf<List<T>>(emptyList()) }   // none, or the one before
    val p = remember { androidx.compose.animation.core.Animatable(1f) }
    val latest by androidx.compose.runtime.rememberUpdatedState(target)
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { latest }.conflate().collect { next ->
            if (next == shown) return@collect
            before = listOf(shown)   // the old one under it first: never a frame without either
            p.snapTo(0f)
            shown = next
            p.animateTo(1f, androidx.compose.animation.core.tween(PICTURE_FADE_MS))
            before = emptyList()
        }
    }
    for (old in before) androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (covers(old, shown)) 1f else 1f - p.value }) { content(old) }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { alpha = p.value }) { content(shown) }
}
