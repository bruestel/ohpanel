package net.bruestel.ohpanel.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.voice.VoiceAssistant
import net.bruestel.ohpanel.voice.VoiceTimers
import kotlin.math.roundToInt

/**
 * The voice server's timers on the screen, in OHpanel's look (its theme, its font, its icons) -- drawn by OHpanel itself
 * while it is in front ([TimerLayer], over its pages), else over the app in front (TimerOverlay, the same parts):
 * - while timers run, a pill at the top middle, the next one's label, a ring of its time left and the time; a touch
 *   opens them all, each with +1 min and its cancel;
 * - while one rings, the whole screen darkened as behind the genie: a ring beating round the alarm, its label, its
 *   announcement, how long it has rung, Stop and +5 min.
 * While the voice assistant is busy the pill steps back (the genie in front).
 */
object TimerTexts {
    private val STOP = mapOf("de" to "Stopp", "fr" to "Arrêter", "es" to "Parar", "it" to "Ferma", "nl" to "Stop",
        "pt" to "Parar", "da" to "Stop", "sv" to "Stoppa", "nb" to "Stopp", "fi" to "Pysäytä", "bg" to "Спри",
        "cs" to "Zastavit", "el" to "Διακοπή", "et" to "Peata", "ga" to "Stop", "hr" to "Zaustavi", "hu" to "Leállítás",
        "lt" to "Sustabdyti", "lv" to "Apturēt", "mt" to "Waqqaf", "pl" to "Zatrzymaj", "ro" to "Oprește",
        "sk" to "Zastaviť", "sl" to "Ustavi", "uk" to "Зупинити")
    private val TIMER = mapOf("de" to "Timer", "fr" to "Minuteur", "es" to "Temporizador", "it" to "Timer",
        "nl" to "Timer", "pt" to "Temporizador", "pl" to "Minutnik", "cs" to "Časovač", "sk" to "Časovač",
        "fi" to "Ajastin", "hu" to "Időzítő", "bg" to "Таймер", "et" to "Taimer", "lt" to "Laikmatis", "lv" to "Taimeris", "ro" to "Temporizator",
        "uk" to "Таймер")

    private fun lang() = PanelConfig.language.value.substringBefore('-').substringBefore('_')
    fun stop() = STOP[lang()] ?: "Stop"
    fun timer() = TIMER[lang()] ?: "Timer"
    fun label(t: VoiceTimers.Timer) = t.label.ifEmpty { timer() }

    /** 4:05, 1:02:03 */
    fun left(ms: Long): String {
        val s = ((ms + 999) / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

private const val RED = 0xFFE53935.toInt()
/** the list opened from the pill closes by itself after this long untouched */
private const val OPEN_MS = 10_000L

/** Both, over OHpanel's pages (in front of all of it). */
@Composable
fun TimerLayer(theme: Theme) {
    val open = remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        TimerPill(theme, open, scrim = true, modifier = Modifier.align(Alignment.TopCenter))
        TimerRing(theme)
    }
}

/** The server's clock, a new value each second. */
@Composable
private fun serverNow(): Long = produceState(VoiceTimers.serverNow()) {
    while (true) { value = VoiceTimers.serverNow(); delay(1000 - System.currentTimeMillis() % 1000) }
}.value

@Composable
private fun assistantBusy(): Boolean {
    val s by VoiceAssistant.state.collectAsState()
    return s !is VoiceAssistant.State.Idle && s !is VoiceAssistant.State.Told
}

/**
 * The running timers: a pill (the next one) that opens into all of them. [scrim]: a touch anywhere else closes them
 * (over OHpanel's pages; the overlay's window hears a touch outside itself instead).
 */
@Composable
fun TimerPill(theme: Theme, open: MutableState<Boolean>, scrim: Boolean, modifier: Modifier = Modifier) {
    val g = LocalGeo.current
    val list by VoiceTimers.timers.collectAsState()
    val running = list.filter { !it.ringing }
    if (running.isEmpty() || list.any { it.ringing }) {
        if (open.value) androidx.compose.runtime.SideEffect { open.value = false }
        return
    }
    val now = serverNow()
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(open.value, touched) { if (open.value) { delay(OPEN_MS); open.value = false } }
    val fade by animateFloatAsState(if (assistantBusy()) 0.3f else 1f, tween(250), label = "pill")
    val first = running.first()
    if (scrim && open.value)
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { open.value = false } })
    Column(modifier.padding(top = g.dp(4f)).alpha(fade), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.height(g.dp(30f)).background(theme.tile.color().copy(alpha = 0.94f), RoundedCornerShape(50))
            .clickable(remember { MutableInteractionSource() }, null) { open.value = !open.value; touched++ }
            .padding(start = g.dp(8f), end = g.dp(14f)), verticalAlignment = Alignment.CenterVertically) {
            TimeRing(first, now, 20f, theme)
            Spacer(Modifier.width(g.dp(8f)))
            Txt(TimerTexts.label(first), Fonts.TEXT[1], theme.tileText.color(), Modifier.widthIn(max = g.dp(160f)))
            Spacer(Modifier.width(g.dp(10f)))
            Txt(TimerTexts.left(first.due - now), Fonts.TEXT[1], theme.tileText.color())
            if (running.size > 1) {
                Spacer(Modifier.width(g.dp(8f)))
                Txt("+${running.size - 1}", Fonts.TEXT[0], theme.tileDim.color())
            }
        }
        AnimatedVisibility(open.value, enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(160))) {
            Column(Modifier.padding(top = g.dp(6f)).width(g.dpOf(minOf(g.w - g.px(24f), g.px(380f))))
                .background(theme.tile.color().copy(alpha = 0.97f), RoundedCornerShape(g.dp(18f)))
                .pointerInput(Unit) { detectTapGestures { touched++ } }
                .padding(vertical = g.dp(6f))) {
                val canExtend by VoiceTimers.canExtend.collectAsState()
                running.take(6).forEach { t ->
                    Row(Modifier.height(g.dp(48f)).padding(horizontal = g.dp(12f)), verticalAlignment = Alignment.CenterVertically) {
                        TimeRing(t, now, 28f, theme)
                        Spacer(Modifier.width(g.dp(10f)))
                        Txt(TimerTexts.label(t), Fonts.TEXT[1], theme.tileText.color(), Modifier.weight(1f))
                        Spacer(Modifier.width(g.dp(8f)))
                        Txt(TimerTexts.left(t.due - now), Fonts.TEXT[1], theme.tileText.color())
                        if (canExtend) {
                            Spacer(Modifier.width(g.dp(10f)))
                            Chip("+1 min", theme.pill, theme.tileText) { touched++; VoiceTimers.extend(t.id, 60) }
                        }
                        Spacer(Modifier.width(g.dp(8f)))
                        RoundKey(LocalDesign.current?.glyph("close").orEmpty(), theme.pill, theme.tileText) {
                            touched++; VoiceTimers.stop(t.id)
                        }
                    }
                }
            }
        }
    }
}

/** A ringing timer: the whole screen -- one column in its middle: the ring, its label, its announcement (a few lines),
 *  how long it has rung, the keys. */
@Composable
fun TimerRing(theme: Theme) {
    val g = LocalGeo.current
    val list by VoiceTimers.timers.collectAsState()
    val ringing = list.filter { it.ringing }
    val t = ringing.firstOrNull() ?: return
    // the time it has rung, counted here
    val rang = produceState(VoiceTimers.ringingFor(t.id), t.id) {
        while (true) { value = VoiceTimers.ringingFor(t.id); delay(1000 - System.currentTimeMillis() % 1000) }
    }.value
    val canExtend by VoiceTimers.canExtend.collectAsState()
    val beat = rememberInfiniteTransition(label = "ring")
    val pulse by beat.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "pulse")
    val accent = theme.accent.color()
    val design = LocalDesign.current ?: return
    // a low screen (the first generation lying): the announcement in two lines, else three
    val lines = if (g.h / g.s < 400f) 2 else 3
    val wide = g.w - g.px(32f)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f))
        // what is behind it is not touched while it rings
        .pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val r = g.px(46f)
            Box(Modifier.size(g.dpOf(2 * r), g.dpOf(2 * r))) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = Offset(r, r)
                    // a wave going out, the ring standing
                    drawCircle(accent.copy(alpha = 0.45f * (1 - pulse)), r * (1f + 0.6f * pulse), c, style = Stroke(g.px(3f)))
                    drawCircle(accent.copy(alpha = 0.22f), r, c)
                    drawCircle(accent, r - g.px(1.5f), c, style = Stroke(g.px(3f)))
                }
                IconAt(design.glyph("alarm"), r, r, Fonts.ICON48, Color.White)
            }
            Spacer(Modifier.height(g.dp(22f)))
            Lines(TimerTexts.label(t) + if (ringing.size > 1) "  +${ringing.size - 1}" else "", Fonts.TEXT[4], Color.White, 1, wide)
            if (t.announce.isNotBlank()) {
                Spacer(Modifier.height(g.dp(8f)))
                Lines(t.announce, Fonts.TEXT[2], Color.White.copy(alpha = 0.85f), lines, wide)
            }
            Spacer(Modifier.height(g.dp(8f)))
            Lines("+" + TimerTexts.left(rang), Fonts.TEXT[1], Color.White.copy(alpha = 0.6f), 1, wide)
            Spacer(Modifier.height(g.dp(18f)))
            // the keys: +5 min beside Stop (every one ringing, as "noch 5 Minuten")
            val kh = g.px(46f)
            val kw = minOf(g.px(160f), (g.w - g.px(16f * 3)) / 2)
            Row(horizontalArrangement = Arrangement.spacedBy(g.dp(16f))) {
                if (canExtend) Key(kw, kh, theme.pill, 0xFFFFFFFF.toInt(), "+5 min") { ringing.forEach { VoiceTimers.extend(it.id, 300) } }
                Key(kw, kh, RED, 0xFFFFFFFF.toInt(), TimerTexts.stop()) { VoiceTimers.stopRinging() }
            }
        }
    }
}

/** A text centred in [width], in up to [lines] lines, cut with "…" beyond them. */
@Composable
private fun Lines(text: String, em: Float, color: Color, lines: Int, width: Float) {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return
    BasicText(text, Modifier.widthIn(max = g.dpOf(width)), style = TextStyle(color = color, fontSize = g.sp(em),
        fontFamily = design.ubuntu, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        lineHeight = g.sp(em * 1.25f), platformStyle = PlatformTextStyle(includeFontPadding = false)),
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

/** A timer's time left as a ring: full when it was set, empty when it is due. */
@Composable
private fun TimeRing(t: VoiceTimers.Timer, now: Long, size: Float, theme: Theme) {
    val g = LocalGeo.current
    val whole = (t.due - t.created).coerceAtLeast(1)
    val part = if (t.created <= 0) 1f else ((t.due - now).toFloat() / whole).coerceIn(0f, 1f)
    val track = theme.track.color(); val accent = theme.accent.color()
    Canvas(Modifier.size(g.dp(size))) {
        val w = g.px(3f)
        val inset = w / 2
        val box = Size(this.size.width - w, this.size.height - w)
        drawArc(track, 0f, 360f, false, Offset(inset, inset), box, style = Stroke(w))
        drawArc(accent, -90f, 360f * part, false, Offset(inset, inset), box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

@Composable
private fun Txt(text: String, em: Float, color: Color, modifier: Modifier = Modifier) {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = g.sp(em), fontFamily = design.ubuntu,
        platformStyle = PlatformTextStyle(includeFontPadding = false)), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Chip(label: String, fill: Int, ink: Int, onClick: () -> Unit) {
    val g = LocalGeo.current
    Box(Modifier.height(g.dp(32f)).background(fill.color(), RoundedCornerShape(50))
        .clickable(remember { MutableInteractionSource() }, null, onClick = onClick).padding(horizontal = g.dp(12f)),
        contentAlignment = Alignment.Center) { Txt(label, Fonts.TEXT[0], ink.color()) }
}

@Composable
private fun RoundKey(glyph: String, fill: Int, ink: Int, onClick: () -> Unit) {
    val g = LocalGeo.current
    Box(Modifier.size(g.dp(32f)).background(fill.color(), CircleShape)
        .clickable(remember { MutableInteractionSource() }, null, onClick = onClick)) {
        IconAt(glyph, g.px(16f), g.px(16f), Fonts.ICON24, ink.color())
    }
}

@Composable
private fun Key(w: Float, h: Float, fill: Int, ink: Int, label: String, onClick: () -> Unit) {
    val g = LocalGeo.current
    // the one of now (what it does changes as timers ring and stop), not the first composition's
    val click by androidx.compose.runtime.rememberUpdatedState(onClick)
    var down by remember { mutableStateOf(false) }
    val k by animateFloatAsState(if (down) 0.95f else 1f, tween(90), label = "key")
    Box(Modifier.size(g.dpOf(w), g.dpOf(h)).scale(k)
        .background(fill.color(), RoundedCornerShape(50))
        .pointerInput(Unit) { detectTapGestures(onPress = { down = true; tryAwaitRelease(); down = false }, onTap = { click() }) }) {
        TextMid(label, w / 2, h / 2, Fonts.TEXT[2], ink.color(), Align.CENTER, maxWidth = w - h / 2)
    }
}
