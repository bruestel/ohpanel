package net.bruestel.ohpanel.screen

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.screen.Format.arr
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.roundToInt

/** A station of a catalogue (Engine::Station): its stream, its key, the names on its tile and its player, icon, logo. */
private data class Station(val uri: String, val key: String, val short: String, val name: String, val icon: String, val logo: String)

private fun stationsOf(options: List<ScreenItems.Option>?): List<Station> = options.orEmpty().map { o ->
    val name = o.name.ifEmpty { o.label }
    Station(o.value, o.label, o.short.ifEmpty { name }, name, o.icon, o.logo)
}

/** The player a favourites page plays on (Engine::player_of): the one it was opened from, else its "player", else
 *  the one media page linking it. */
private fun playerOf(c: Ctx, favorites: JsonObject, opener: String?): JsonObject? {
    val id = str(favorites, "id")
    fun links(p: JsonObject?) = p != null && str(p, "type") == "media" && str(p, "favorites") == id
    opener?.let { c.page(it) }?.takeIf { links(it) }?.let { return it }
    c.page(str(favorites, "player"))?.takeIf { str(it, "type") == "media" }?.let { return it }
    val linking = arr(c.config, "pages")?.mapNotNull { (it as? JsonObject)?.takeIf { p -> links(p) } }.orEmpty()
    return linking.singleOrNull()
}

/**
 * A favourites page (Engine::draw_favorites, EngineMedia.cpp): a station catalogue as tiles on the button pages' design,
 * eight to a sheet, more by swiping -- each its icon (or the station's logo) above its short name. The catalogue is
 * its "stations" item's options, with the names, icons and logos of its "ohpanel" metadata, asked anew each time the
 * page opens (what is known shows at once). A tap sends the station's stream to the player's play item and shows the
 * player, which names the station until the speaker tells a title worth showing.
 */
@Composable
fun FavoritesPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit, open: (String) -> Unit) {
    val g = LocalGeo.current
    val id = str(page, "id")
    val item = str(obj(page, "stations"), "item")
    LaunchedEffect(id, item) { if (item.isNotEmpty()) ScreenItems.askOptions(item) }
    val opener = remember(id) { MediaHints.takeOpener(id) }
    titleOf(str(page, "title"))
    val list = stationsOf(ScreenItems.options[item])
    // the button page's grid (ButtonsPage)
    val grid = tileGrid(g, list.size)
    val (margin, gap, tw, th, rowGap, top) = grid
    val per = grid.per   // stations to a sheet
    val sheets = ((list.size + per - 1) / per).coerceAtLeast(1)
    val pager = rememberPagerState(LocalPreviewSheet.current.coerceIn(0, (sheets - 1).coerceAtLeast(0))) { sheets }
    LocalParts.current?.put("sheets", floatArrayOf(sheets.coerceAtLeast(1).toFloat()))
    sheetDots(if (sheets > 1) pager.currentPage to sheets else null)
    TellPager(pager)
    fun play(s: Station) {
        val player = playerOf(c, page, opener) ?: return
        val playItem = str(obj(player, "play"), "item")
        if (playItem.isEmpty()) return
        ScreenItems.command(playItem, s.uri)
        val control = str(obj(player, "control"), "item")
        if (control.isNotEmpty()) c.stateOf(control)?.state?.takeIf { it != "PLAY" }?.let {
            MediaHints.expected[control] = it to System.currentTimeMillis() + 8000
        }
        if (MediaHints.logos.size >= 32) MediaHints.logos.clear()
        if (s.logo.isEmpty()) MediaHints.logos.remove(s.name) else MediaHints.logos[s.name] = s.logo
        val trackRef = obj(player, "track")
        val track = c.stateOf(trackRef)?.takeIf { !it.undefined }?.let { c.valueOf(trackRef) }.orEmpty()
        val uri = if (has(player, "uri")) c.stateOf(obj(player, "uri"))?.state.orEmpty() else if (cryptic(track)) track else ""
        MediaHints.hint = MediaHints.Hint(str(player, "id"), s.name, if (cryptic(track)) "" else track, uri)
        open(str(player, "id"))
    }
    HorizontalPager(pager, Modifier.fillMaxSize()) { sheet ->
        Box(Modifier.fillMaxSize()) {
            for (i in 0 until per) {
                val s = list.getOrNull(sheet * per + i) ?: continue
                CompositionLocalProvider(LocalGeo provides g.inTile(tw, th)) {
                    StationTile(c, s, margin + (i % grid.cols) * (tw + gap), top + (i / grid.cols) * (th + rowGap), tw, th) { play(s) }
                }
            }
        }
    }
}

/** A station's tile: a button page's tile in the middle layout, the station's logo in place of its icon. */
@Composable
private fun BoxScope.StationTile(c: Ctx, s: Station, x: Float, y: Float, w: Float, h: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.55f, stiffness = 600f), label = "station")
    val radius = g.dp(20f * 96f / 100f)
    val logo = remember(s.logo) { StationLogos.of(s.logo) }
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).scale(scale)
        .clip(RoundedCornerShape(radius)).background(t.tile.color())
        .clickable(press, indication = null) { ScreenItems.touched(); onClick() }) {
        // the icon's field (layout FAV_ICON): the tile's upper part, above the name
        val cy = h * 0.40f
        if (logo != null) {
            val fieldW = w - g.px(12f); val fieldH = h - g.px(44f)
            val k = minOf(1.25f, fieldW / g.px(logo.width.toFloat()), fieldH / g.px(logo.height.toFloat()))
            val lw = g.px(logo.width * k); val lh = g.px(logo.height * k)
            Image(logo, null, Modifier.offset { IntOffset((w / 2 - lw / 2).roundToInt(), (cy - lh / 2).roundToInt()) }.size(g.dpOf(lw), g.dpOf(lh)),
                contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
        } else {
            IconAt(c.design.glyph(s.icon).ifEmpty { c.design.glyph("radio") }, w / 2, cy, Fonts.ICON48, t.accent.color())
        }
        TextMid(s.short, w / 2, h - g.px(19f), fitEm(s.short, Fonts.TEXT[1], w - g.px(12f)), t.tileDim.color(), Align.CENTER, maxWidth = w - g.px(12f))
    }
}
