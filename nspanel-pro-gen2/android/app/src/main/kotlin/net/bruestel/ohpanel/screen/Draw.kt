package net.bruestel.ohpanel.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
 * The geometry of the panel's own screen: the ESP32 design's (boards/nspanel/nextion/layout_eu.py, its 450 x 320 that
 * show) scaled to this screen. [s]: a size (a font, an icon, a block's inside) in design pixels to screen pixels,
 * the screen's width over the design's; [sy]: where a block sits, down the screen -- a taller screen spreads the
 * blocks apart and keeps each as it is.
 */
class Geo(val w: Int, val h: Int, val density: Float, val fontScale: Float) {
    val s: Float = w / 450f
    val sy: Float = h / 320f

    /** design px (a size) -> screen px */
    fun px(v: Float) = v * s
    /** design px -> dp */
    fun dp(v: Float): Dp = (v * s / density).dp
    /** a font's em in design px -> sp */
    fun sp(em: Float): TextUnit = (em * s / density / fontScale).sp
    /** screen px -> dp */
    fun dpOf(px: Float): Dp = (px / density).dp
}

val LocalGeo = staticCompositionLocalOf { Geo(480, 480, 1f, 1f) }
val LocalDesign = staticCompositionLocalOf<Design?> { null }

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
