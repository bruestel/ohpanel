package net.bruestel.ohpanel.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.spotify.SpotifyAccounts
import net.bruestel.ohpanel.spotify.SpotifyLibrary
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Found
import net.bruestel.ohpanel.spotify.SpotifyLibrary.Kind
import kotlin.math.roundToInt

/** A search as it was left: what is looked for, what was found, whether the keyboard is there. */
internal class SpotifySearch {
    var text by mutableStateOf("")
    var kind by mutableStateOf(Kind.SONGS)
    var typing by mutableStateOf(true)
    /** what [found] is the answer to */
    var asked by mutableStateOf(""); private set
    var failed by mutableStateOf(""); private set
    val found = mutableStateMapOf<Kind, List<Found>>()
    private val next = mutableStateMapOf<Kind, Int>()
    val lists = Kind.entries.associateWith { LazyListState() }

    /** Asks for [text]; false: to be tried again later. */
    suspend fun ask(accounts: SpotifyAccounts, account: String): Boolean {
        val q = text.trim()
        if (q == asked && failed.isEmpty()) return true
        if (q.isEmpty()) { asked = ""; failed = ""; found.clear(); next.clear(); return true }
        val r = SpotifyShelves.search(accounts, account, q, Kind.entries, 0)
        r.onSuccess { all ->
            asked = q; failed = ""; next.clear()
            all.forEach { (k, some) -> found[k] = some.found; some.next?.let { next[k] = it } }
            lists.values.forEach { it.scrollToItem(0) }
        }
        r.onFailure { failed = (it.message ?: "").takeIf { m -> m.startsWith("Spotify") } ?: "Spotify: –" }
        return r.isSuccess
    }

    fun more(kind: Kind) = next[kind] != null

    suspend fun askMore(accounts: SpotifyAccounts, account: String, kind: Kind): Boolean {
        val from = next[kind] ?: return true
        val q = asked
        val some = SpotifyShelves.search(accounts, account, q, listOf(kind), from).getOrNull()?.get(kind) ?: return false
        if (q != asked) return true
        val had = found[kind].orEmpty()
        found[kind] = had + some.found.filter { f -> had.none { it.uri == f.uri } }
        if (some.next == null) next.remove(kind) else next[kind] = some.next
        return true
    }
}

/**
 * The search of all of Spotify, between [top] and [bottom]: what is typed, the answers while it is, and a keyboard of the page's own (Android's
 * covers a small screen whole), which goes as the answers are moved and comes back by a touch on the field. A song plays ([play]), its
 * album after it; a playlist or an album is opened ([open]).
 */
@Composable
internal fun BoxScope.SearchView(c: Ctx, s: SpotifySearch, accounts: SpotifyAccounts, account: String, player: SpotifyPlayer, top: Float, bottom: Float, word: (Int, String) -> String,
                                 back: () -> Unit, open: (SpotifyLibrary.Entry) -> Unit, play: (Found) -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val margin = g.px(12f)
    val d = g.px(38f)
    LaunchedEffect(s.text, account) {
        // (not for each letter)
        if (s.text.isNotBlank()) delay(500)
        while (!s.ask(accounts, account)) delay(10_000)
    }

    Disc(c, margin, top, d, c.design.glyph("chevron-left"), t.text.color(), back)
    val x = margin + d + g.px(12f)
    val w = g.w - margin - x
    Box(Modifier.offset { IntOffset(x.roundToInt(), top.roundToInt()) }.size(g.dpOf(w), g.dpOf(d)).background(t.pill.color(), RoundedCornerShape(50))
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); s.typing = true }) {
        IconAt(c.design.glyph("magnify"), g.px(20f), d / 2, 20f, t.dim.color())
        val tx = g.px(38f); val em = Fonts.TEXT[2]
        val room = w - tx - g.px(44f)
        if (s.text.isEmpty()) TextMid(word(19, "Search"), tx + g.px(4f), d / 2, em, t.dim.color(), maxWidth = room)
        // (longer than the field: its end is what is being typed)
        val cut = fitEnd(s.text, em, room)
        TextMid(cut, tx, d / 2, em, t.text.color())
        if (s.typing) Box(Modifier.offset { IntOffset((tx + g.px(1f)).roundToInt(), (d * 0.24f).roundToInt()) }
            .offset(g.dpOf(if (cut.isEmpty()) 0f else measure(cut, em)))
            .size(g.dpOf(g.px(2f)), g.dpOf(d * 0.52f)).background(t.accent.color()))
        if (s.text.isNotEmpty()) Box(Modifier.offset { IntOffset((w - g.px(44f)).roundToInt(), 0) }.size(g.dpOf(g.px(44f)), g.dpOf(d))
            .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); s.text = ""; s.typing = true }) {
            IconAt(c.design.glyph("close"), g.px(20f), d / 2, 20f, t.dim.color())
        }
    }

    var y = top + d + g.px(8f)
    if (!s.typing) {
        val names = listOf(word(20, "Songs"), word(1, "Albums"), word(0, "Playlists"))   // as Kind
        var tx = margin
        Kind.entries.forEachIndexed { i, k ->
            val tw = measure(names[i], Fonts.TEXT[1]) + 1f + g.px(24f)
            Tab(c, names[i], tx, y, tw, g.px(32f), Fonts.TEXT[1], k == s.kind) { s.kind = k }
            tx += tw + g.px(6f)
        }
        y += g.px(32f + 6f)
    }
    val keysH = if (s.typing) g.px(KEY_H) * 4 + g.px(4f) else 0f
    val end = bottom - keysH
    val found = s.found[s.kind].orEmpty()
    if (found.isEmpty()) {
        val says = when {
            s.failed.isNotEmpty() -> s.failed
            s.text.isBlank() -> ""
            s.asked != s.text.trim() -> c.lang.t("feed_loading", "Loading...")
            else -> word(21, "Nothing found")
        }
        TextMid(says, g.w / 2f, (y + end) / 2, Fonts.TEXT[2], t.dim.color(), Align.CENTER, maxWidth = g.w - 2 * margin)
    } else {
        val state = s.lists.getValue(s.kind)
        val dragged by state.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragged) { if (dragged) { ScreenItems.touched(); s.typing = false } }
        LaunchedEffect(s.kind, s.asked) {
            val kind = s.kind
            while (s.more(kind)) {
                snapshotFlow { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= s.found[kind].orEmpty().size - 4 }.first { it }
                if (!s.askMore(accounts, account, kind)) delay(20_000)
            }
        }
        val rowH = g.px(50f)
        LazyColumn(Modifier.offset { IntOffset(0, y.roundToInt()) }.size(g.dpOf(g.w.toFloat()), g.dpOf(end - y)), state) {
            items(found.size) { i ->
                val one = found[i]
                val song = one.title
                if (song != null) TitleRow(c, song, player.now.isOf(song), margin, rowH) { play(one) }
                else TitleRow(c, SpotifyLibrary.Title(i, one.uri, one.entry.name, one.entry.by, one.entry.cover), false, margin, rowH, true, "chevron-right") { open(one.entry) }
            }
        }
    }
    if (s.typing) Keyboard(c, end + g.px(4f), { if (s.text.length < 100) s.text = (s.text + it).trimStart() }, { s.text = s.text.dropLast(1) }) { s.typing = false }
}

/** The end of [text] that fits into [room]. */
@Composable
private fun fitEnd(text: String, em: Float, room: Float): String {
    var from = 0
    while (from < text.length && measure(text.substring(from), em) > room) from++
    return text.substring(from)
}

private const val KEY_H = 37f

/** The letters of a language's keyboard, three rows; a search needs no accents, the letters of its own a language has are there. */
internal fun keys(lang: String): List<String> = when (lang) {
    "de" -> listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnmß")
    "fr" -> listOf("azertyuiop", "qsdfghjklm", "wxcvbn")
    "es" -> listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")
    "sv", "fi" -> listOf("qwertyuiopå", "asdfghjklöä", "zxcvbnm")
    "da" -> listOf("qwertyuiopå", "asdfghjklæø", "zxcvbnm")
    "nb" -> listOf("qwertyuiopå", "asdfghjkløæ", "zxcvbnm")
    "et" -> listOf("qwertyuiopü", "asdfghjklöä", "zxcvbnmõ")
    "hu" -> listOf("qwertzuiopő", "asdfghjkléá", "yxcvbnmöü")
    "cs", "sk", "hr", "sl" -> listOf("qwertzuiop", "asdfghjkl", "yxcvbnm")
    "el" -> listOf("ςερτυθιοπ", "ασδφγηξκλ", "ζχψωβνμ")
    "bg" -> listOf("явертъуиопч", "асдфгхйклшщ", "зьцжбнмю")
    "uk" -> listOf("йцукенгшщзхї", "фівапролджєґ", "ячсмитьбю")
    else -> LATIN
}
private val LATIN = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
private val SIGNS = listOf("1234567890", "-/:&'().,!", "?+#*%\"")

/** Four rows of keys from [y] down; a language with letters of its own has the Latin ones too. */
@Composable
private fun BoxScope.Keyboard(c: Ctx, y: Float, type: (String) -> Unit, erase: () -> Unit, done: () -> Unit) {
    val g = LocalGeo.current
    val own = remember(c.lang.code) { keys(c.lang.code.lowercase().substringBefore('-').substringBefore('_')) }
    val other = own[0][0] > 'ɏ'
    var set by remember { mutableStateOf(0) }   // 0 the language's, 1 signs, 2 Latin beside another alphabet
    val rows = when (set) { 1 -> SIGNS; 2 -> LATIN; else -> own }
    val h = g.px(KEY_H)
    val left = g.px(6f)
    val whole = g.w - 2 * left
    val w = whole / rows.maxOf { it.length }.coerceAtLeast(10)
    rows.forEachIndexed { r, row ->
        val last = r == 2
        val x = if (last) left else left + (whole - row.length * w) / 2
        // the last row has the key to erase with at its end
        val kw = if (last) minOf(w, (whole - 1.5f * w) / row.length) else w
        val from = if (last) x + ((whole - 1.5f * w) - row.length * kw) / 2 else x
        row.forEachIndexed { i, ch -> Key(c, from + i * kw, y + r * h, kw, h, "$ch") { type("$ch") } }
    }
    Key(c, left + whole - 1.5f * w, y + 2 * h, 1.5f * w, h, "", "backspace-outline", again = true) { erase() }
    val side = whole * 0.16f
    var x = left
    Key(c, x, y + 3 * h, side, h, if (set == 1) "ABC" else "123") { set = if (set == 1) 0 else 1 }
    x += side
    if (other && set != 1) { Key(c, x, y + 3 * h, side, h, if (set == 2) own[1].take(3).uppercase() else "ABC") { set = if (set == 2) 0 else 2 }; x += side }
    Key(c, x, y + 3 * h, left + whole - side - x, h, "", "keyboard-space") { type(" ") }
    Key(c, left + whole - side, y + 3 * h, side, h, "", "magnify", lit = true, onPress = done)
}

/** A key: it counts as it is touched, not as it is let go; [again]: over and over while it is held. */
@Composable
private fun BoxScope.Key(c: Ctx, x: Float, y: Float, w: Float, h: Float, says: String, icon: String = "", lit: Boolean = false, again: Boolean = false, onPress: () -> Unit) {
    val g = LocalGeo.current
    val t = c.theme
    val press by rememberUpdatedState(onPress)
    var down by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(g.dpOf(w), g.dpOf(h)).pointerInput(again) {
        detectTapGestures(onPress = {
            ScreenItems.touched(); down = true; press()
            val more = if (again) scope.launch { delay(450); while (true) { press(); delay(70) } } else null
            try { tryAwaitRelease() } finally { more?.cancel(); down = false }
        })
    }) {
        val gap = g.px(2f)
        Box(Modifier.offset { IntOffset(gap.roundToInt(), gap.roundToInt()) }.size(g.dpOf(w - 2 * gap), g.dpOf(h - 2 * gap))
            .background(if (lit || down) t.accent.color() else t.pill.color(), RoundedCornerShape(g.dp(6f))))
        val ink = if (lit || down) Color(20, 24, 28) else t.text.color()
        if (icon.isEmpty()) TextMid(says, w / 2, h / 2, Fonts.TEXT[2], ink, Align.CENTER) else IconAt(c.design.glyph(icon), w / 2, h / 2, 22f, ink)
    }
}
