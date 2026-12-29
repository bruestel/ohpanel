package net.bruestel.ohpanel.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import net.bruestel.ohpanel.voice.wake.Take
import net.bruestel.ohpanel.voice.wake.TrainingTexts
import net.bruestel.ohpanel.voice.wake.WakeTraining
import net.bruestel.ohpanel.voice.wake.WakeTraining.Phase
import kotlin.math.cos
import kotlin.math.sin

private val GOOD = Color(0xFF43A047)
private val AGAIN = Color(0xFFFB8C00)
private val NOW = Color(0xFFE53935)

/**
 * A wake word's training, one person led through it (WakeTraining): where to stand as a picture from above -- the panel
 * on its wall, the person at their distance and side -- and in words large enough for three metres; the colour and
 * the tone say when to speak. A wide screen has the picture beside the words, any other above them.
 */
@Composable
fun TrainingScreen(theme: Theme) {
    val v = WakeTraining.view.collectAsState().value ?: return
    val g = LocalGeo.current.uprightScale()
    androidx.compose.runtime.CompositionLocalProvider(LocalGeo provides g) {
        // all of it in the colour of now: seen from three metres where the words are not
        val plain = if (theme.light) Color(0xFFF4F4F4) else Color(0xFF101214)
        val tint = when (v.phase) { Phase.LISTEN -> NOW; Phase.GOOD -> GOOD; Phase.AGAIN -> AGAIN; else -> plain }
        val back by animateColorAsState(lerp(plain, tint, 0.38f), tween(150), label = "back")
        Column(Modifier.fillMaxSize().background(back).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { }
            .padding(g.dp(12f)), horizontalAlignment = Alignment.CenterHorizontally) {
            Progress(v, theme)
            val picture = v.phase != Phase.DONE
            if (g.wide) Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (picture) Picture(v, theme, Modifier.weight(1f).fillMaxHeight())
                Words(v, theme, Modifier.weight(1.2f))
            } else Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (picture) Picture(v, theme, Modifier.weight(1f).fillMaxWidth())
                Words(v, theme, Modifier.fillMaxWidth())
            }
            Keys(v, theme)
        }
    }
}

@Composable
private fun Words(v: WakeTraining.View, theme: Theme, modifier: Modifier) {
    val g = LocalGeo.current
    val t = remember(v.id) { TrainingTexts.now() }
    val ink = theme.ink()
    val soft = ink.copy(alpha = 0.7f)
    Column(modifier.padding(horizontal = g.dp(8f), vertical = g.dp(6f)), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(g.dp(5f))) {
        val take = v.take
        when {
            v.phase == Phase.START -> {
                Line(t.hello.replace("{p}", v.person), Fonts.TEXT[4], ink)
                // one alone, recorded again: which
                if (v.total == 1 && take != null) { Line(t.where(take), Fonts.TEXT[2], soft); Line(t.what(take), Fonts.TEXT[3], ink, 2) }
                else Line(t.intro.replace("{w}", v.word.replace(' ', '\u00A0')), Fonts.TEXT[2], soft, 4)
            }
            v.phase == Phase.DONE || take == null -> Line(t.done.replace("{p}", v.person), Fonts.TEXT[4], GOOD, 3)
            else -> {
                Line(t.where(take), Fonts.TEXT[3], soft)
                Line(t.what(take), Fonts.TEXT[4], ink, 2)
                when (v.phase) {
                    Phase.MOVE -> Line((if (take.kind == Take.Kind.WORD) t.move + " " else "") + (if (v.seconds > 0) "${v.seconds}" else ""), Fonts.TEXT[3], theme.accent.color())
                    Phase.LISTEN -> Line(t.now, Fonts.TEXT[3], ink)
                    Phase.GOOD -> Line("✓ " + t.good, Fonts.TEXT[3], ink)
                    Phase.AGAIN -> Line((v.why?.let { t.why(it) + ". " } ?: "") + t.again, Fonts.TEXT[3], ink)
                    Phase.PAUSED -> Line(t.paused + (v.why?.let { ": " + t.why(it) } ?: ""), Fonts.TEXT[3], AGAIN)
                    else -> Line(" ", Fonts.TEXT[3], soft)
                }
            }
        }
    }
}

/** From above: the wall with the panel, the person at their spot looking at it (or away), what they say on its way. */
@Composable
private fun Picture(v: WakeTraining.View, theme: Theme, modifier: Modifier) {
    val g = LocalGeo.current
    val take = v.take
    val far by animateFloatAsState(if (take?.place == Take.Place.FAR) 1f else 0.5f, tween(600), label = "far")
    val angle by animateFloatAsState(when (take?.side) { Take.Side.LEFT -> -45f; Take.Side.RIGHT -> 45f; else -> 0f }, tween(600), label = "side")
    val turned by animateFloatAsState(if (take?.side == Take.Side.AWAY) 180f else 0f, tween(600), label = "turned")
    val wave by rememberInfiniteTransition(label = "wave").animateFloat(0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Restart), label = "wave")
    val ink = theme.ink(); val accent = theme.accent.color()
    val body = when (v.phase) { Phase.LISTEN -> NOW; Phase.GOOD -> GOOD; Phase.AGAIN, Phase.PAUSED -> AGAIN; else -> accent }
    Canvas(modifier.padding(g.dp(4f))) {
        val top = Offset(size.width / 2, g.px(10f))
        val head = g.px(15f)
        // as far as there is room, to the sides too
        val room = minOf(size.height - top.y - head * 2.2f, (size.width / 2 - head * 2.5f) / 0.71f)
        val a = Math.toRadians(angle.toDouble())
        fun at(r: Float, w: Double = a) = Offset(top.x + (sin(w) * r).toFloat(), top.y + (cos(w) * r).toFloat())
        // the wall and the panel on it
        drawLine(ink.copy(alpha = 0.35f), Offset(size.width * 0.08f, g.px(4f)), Offset(size.width * 0.92f, g.px(4f)), g.px(3f), StrokeCap.Round)
        drawRoundRect(accent, Offset(top.x - g.px(22f), g.px(4f)), Size(g.px(44f), g.px(8f)), CornerRadius(g.px(3f)))
        // the two distances, the one now stronger
        for (r in listOf(0.5f, 1f)) {
            val on = (r == 1f) == (take?.place == Take.Place.FAR)
            drawArc(ink.copy(alpha = if (on) 0.45f else 0.15f), 35f, 110f, false, Offset(top.x - room * r, top.y - room * r), Size(room * r * 2, room * r * 2),
                style = Stroke(g.px(1.5f), pathEffect = PathEffect.dashPathEffect(floatArrayOf(g.px(5f), g.px(5f)))))
        }
        val p = at(room * far)
        drawLine(body.copy(alpha = 0.5f), at(g.px(8f)), at(room * far - head * 1.6f), g.px(2f), StrokeCap.Round)
        rotate(-angle + turned, p) {
            // said: on its way from the mouth
            if (v.phase == Phase.LISTEN) for (n in 0..2) {
                val k = (wave + n / 3f) % 1f
                val r = head * (1.5f + 1.9f * k)
                drawArc(body.copy(alpha = (1 - k) * (0.4f + 0.6f * v.level)), 235f, 70f, false, Offset(p.x - r, p.y - r), Size(r * 2, r * 2), style = Stroke(g.px(3f), cap = StrokeCap.Round))
            }
            drawOval(body.copy(alpha = 0.55f), Offset(p.x - head * 1.9f, p.y - head * 0.55f), Size(head * 3.8f, head * 1.7f))   // the shoulders
            drawCircle(body, head, p)
            drawCircle(body, head * 0.32f, Offset(p.x, p.y - head * 1.05f))   // the nose: where they look
        }
    }
}

@Composable
private fun Progress(v: WakeTraining.View, theme: Theme) {
    val g = LocalGeo.current
    val part by animateFloatAsState(if (v.total == 0) 0f else (if (v.phase == Phase.DONE) 1f else v.index.toFloat() / v.total), tween(400), label = "progress")
    Row(Modifier.fillMaxWidth().padding(bottom = g.dp(6f)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(g.dp(10f))) {
        Canvas(Modifier.weight(1f).height(g.dp(6f))) {
            drawRoundRect(theme.ink().copy(alpha = 0.15f), cornerRadius = CornerRadius(size.height / 2))
            drawRoundRect(theme.accent.color(), size = Size(size.width * part, size.height), cornerRadius = CornerRadius(size.height / 2))
        }
        Line("${minOf(v.index + 1, v.total)} / ${v.total}", Fonts.TEXT[1], theme.ink().copy(alpha = 0.7f))
    }
}

@Composable
private fun Keys(v: WakeTraining.View, theme: Theme) {
    val g = LocalGeo.current
    val t = remember(v.id) { TrainingTexts.now() }
    @Composable fun Key(label: String, main: Boolean, what: String, modifier: Modifier) {
        Box(modifier.height(g.dp(42f)).background(if (main) theme.accent.color() else theme.ink().copy(alpha = 0.14f), RoundedCornerShape(50))
            .clickable { WakeTraining.command(what, "the screen") }.padding(horizontal = g.dp(6f)), contentAlignment = Alignment.Center) {
            Line(label, Fonts.TEXT[1], if (main) onAccent(theme.accent) else theme.ink())
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = g.dp(6f)), horizontalArrangement = Arrangement.spacedBy(g.dp(10f))) {
        val m = Modifier.weight(1f)
        when (v.phase) {
            Phase.DONE -> { Key(t.back, false, "back", m); Key("OK", true, "go", m) }
            Phase.START -> { Key(t.end, false, "cancel", m); Key(t.go, true, "go", m) }
            else -> {
                Key(t.end, false, "cancel", m)
                if (v.index > 0) Key(t.back, false, "back", m)
                if (v.phase == Phase.PAUSED) Key(t.resume, true, "go", m) else Key(t.pause, false, "pause", m)
            }
        }
    }
}

private fun Theme.ink() = if (light) Color(0xFF202020) else Color.White

@Composable
private fun Line(text: String, em: Float, color: Color, lines: Int = 1) {
    val g = LocalGeo.current
    val design = LocalDesign.current ?: return
    BasicText(text, style = TextStyle(color = color, fontSize = g.sp(em), fontFamily = design.ubuntu, textAlign = TextAlign.Center,
        lineHeight = g.sp(em * 1.22f), platformStyle = PlatformTextStyle(includeFontPadding = false)), maxLines = lines, overflow = TextOverflow.Ellipsis)
}
