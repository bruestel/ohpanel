package net.bruestel.ohpanel.screen

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import net.bruestel.ohpanel.screen.Format.flag
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.str
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Whether a page of the swipe row lies under one opened over it: its video waits. */
val LocalRowCovered = staticCompositionLocalOf<State<Boolean>?> { null }

/** The video shown over the whole screen ([FullVideo]), by its page. */
private val full = mutableStateOf<Pair<VideoPlayback, JsonObject>?>(null)

private const val CONTROLS_MS = 4000L

/**
 * The video page, the NSPanel Pro's own: a clip or a camera's stream (VideoPlayback) under the title -- an address the
 * page has ("url") or a String item holds ("item"), with a login ("user", "password"). It plays while the page is in view and the screen on, and starts by
 * itself; a touch shows its controls: pause (a stream's let go of, on again live), a clip's place, the sound (off unless "sound"), the whole screen.
 * "fit" "fill": the room filled, the picture's edges cut; "repeat": a clip over and over; "keep_on": the screen
 * stays bright and the page open while it plays, as they do for a clip that ends; "tls_verify" false: a camera's
 * certificate (https, rtsps) not checked.
 */
@Composable
fun VideoPage(c: Ctx, page: JsonObject, titleOf: (String) -> Unit, sheetDots: (Pair<Int, Int>?) -> Unit) {
    val g = LocalGeo.current
    titleOf(str(page, "title"))
    sheetDots(null)
    val item = str(page, "item")
    val address = (if (item.isNotEmpty()) c.stateOf(item)?.takeIf { !it.undefined }?.state.orEmpty() else str(page, "url")).trim()
        .takeIf { VideoSource.playable(it) }?.let { VideoSource.withLogin(it, str(page, "user"), str(page, "password")) }.orEmpty()
    val left = g.px(10f); val top = g.px(40f)
    val aw = g.w - 2 * left; val ah = g.h - top - g.px(32f)
    Part("video", left, top, aw, ah)
    Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.size(g.dpOf(aw), g.dpOf(ah))) {
        // nothing to play yet, and the web interface's preview, which plays nothing: what will be there
        if (address.isEmpty() || LocalParts.current != null) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(g.dp(8f))).background(Color.Black.copy(alpha = 0.45f)))
            IconAt(c.design.glyph(if (address.isEmpty()) "video-off" else "video"), aw / 2, ah / 2 - g.px(14f), Fonts.ICON48, c.theme.dim.color())
            TextMid(if (address.isEmpty()) c.lang.undefined else VideoSource.shown(address), aw / 2, ah / 2 + g.px(24f), Fonts.TEXT[1],
                c.theme.dim.color(), Align.CENTER, maxWidth = aw - g.px(24f))
            return@Box
        }
        val verify = (page["tls_verify"] as? JsonPrimitive)?.booleanOrNull != false
        val volume = (int(page, "volume") ?: 40).coerceIn(1, 100)
        key(address, flag(page, "repeat"), flag(page, "keep_on"), flag(page, "sound"), volume, verify) {
            val context = LocalContext.current.applicationContext
            val v = remember { VideoPlayback(context, address, flag(page, "repeat"), flag(page, "keep_on"), flag(page, "sound"), volume, verify) }
            val inView = LocalRowPageCurrent.current && LocalRowCovered.current?.value != true
            val on = started()
            LaunchedEffect(v, inView && on) { if (inView && on) v.run() }
            if (!inView && full.value?.first === v) full.value = null
            DisposableEffect(v) { onDispose { if (full.value?.first === v) full.value = null } }
            if (full.value?.first !== v)
                Video(c, v, page, aw, ah, corner = 8f, fullIcon = "fullscreen") { full.value = v to page }
        }
    }
}

/** The video over the whole screen, over the row, its dots and the buttons that show on every page. */
@Composable
fun FullVideo(c: Ctx) {
    val g = LocalGeo.current
    val (v, page) = full.value ?: return
    BackHandler { full.value = null }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Video(c, v, page, g.w.toFloat(), g.h.toFloat(), corner = 0f, fullIcon = "fullscreen-exit") { full.value = null }
    }
}

/** Whether the panel's screen is on and OHpanel the app in front. */
@Composable
private fun started(): Boolean {
    val life = LocalLifecycleOwner.current.lifecycle
    var on by remember(life) { mutableStateOf(life.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(life) {
        val o = LifecycleEventObserver { _, _ -> on = life.currentState.isAtLeast(Lifecycle.State.STARTED) }
        life.addObserver(o)
        onDispose { life.removeObserver(o) }
    }
    return on
}

@Composable
private fun Video(c: Ctx, v: VideoPlayback, page: JsonObject, w: Float, h: Float, corner: Float, fullIcon: String, toggleFull: () -> Unit) {
    val g = LocalGeo.current
    val phase = v.phase
    var controls by remember(v) { mutableStateOf(v.phase == VideoPlayback.Phase.PAUSED) }   // full screen and back: a paused one keeps them
    var touches by remember(v) { mutableIntStateOf(0) }
    LaunchedEffect(controls, touches, phase) {
        if (controls && phase != VideoPlayback.Phase.PAUSED) { delay(CONTROLS_MS); controls = false }
    }
    // the picture's place: whole in the room, or filling it
    val known = v.width > 0 && v.height > 0
    val k = if (!known) 1f else if (str(page, "fit") == "fill") max(w / v.width, h / v.height) else min(w / v.width, h / v.height)
    val pw = if (known) v.width * k else w; val ph = if (known) v.height * k else h
    val bw = min(pw, w); val bh = min(ph, h)      // what shows of it: the controls lie in there
    Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); controls = !controls }) {
        Box(Modifier.offset { IntOffset(((w - bw) / 2).roundToInt(), ((h - bh) / 2).roundToInt()) }.size(g.dpOf(bw), g.dpOf(bh))
            .clip(RoundedCornerShape(g.dp(corner))).background(Color.Black)) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                val at = Modifier.align(Alignment.Center)
                val p = v.player
                // a camera's pictures, or a paused stream's last one (under the player until its first picture is there)
                v.frame?.let { if (p == null || !v.showing) Image(it, null, at.requiredSizeOf(g, pw, ph), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium) }
                if (p != null) AndroidView(factory = { TextureView(it).apply { isOpaque = false } }, at.requiredSizeOf(g, pw, ph),
                    onRelease = { t -> v.player?.clearVideoTextureView(t); if (v.view === t) v.view = null },
                    update = { t -> p.setVideoTextureView(t); v.view = t })
            }
            // (a page beside the one shown, composed ahead: no circle turning unseen, the screen drawn anew for it)
            val waiting = v.running && (phase == VideoPlayback.Phase.LOADING || (phase == VideoPlayback.Phase.PLAYING && !v.showing))
            if (phase == VideoPlayback.Phase.FAILED) IconAt(c.design.glyph("video-off"), bw / 2, bh / 2, Fonts.ICON48, Color.White.copy(alpha = 0.6f))
            else if (waiting) CircularProgressIndicator(Modifier.align(Alignment.Center).size(g.dp(36f)), color = c.theme.accent.color(), strokeWidth = g.dp(3f))
            val clip = v.duration > 0
            if (phase == VideoPlayback.Phase.ENDED && !controls) Round(c, "replay", bw / 2, bh / 2, 64f) { v.toggle() }
            AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize()) {
                    val used = { touches++; Unit }
                    if (!waiting && phase != VideoPlayback.Phase.FAILED) Round(c, when (phase) { VideoPlayback.Phase.ENDED -> "replay"; VideoPlayback.Phase.PAUSED -> "play"; else -> "pause" },
                        bw / 2, bh / 2, 64f) { used(); v.toggle() }
                    val y = bh - g.px(36f)
                    Round(c, fullIcon, bw - g.px(36f), y, 56f) { used(); toggleFull() }
                    if (v.hasSound) {
                        // a narrow (upright) picture: under the button in its middle, not over it
                        val under = bw - g.px(100f + 24f) < bw / 2 + g.px(40f)
                        if (v.sound) Volume(c, v, bw - g.px(100f), if (under) bh / 2 + g.px(40f) else g.px(8f), y - g.px(36f), used)
                        Round(c, if (v.sound && v.volume > 0) "volume-high" else "volume-off", bw - g.px(100f), y, 56f) { used(); v.toggleSound() }
                    }
                    if (clip) Seek(c, v, g.px(12f), y, bw - g.px(if (v.hasSound) 138f else 74f), used)
                }
            }
        }
    }
}

private fun Modifier.requiredSizeOf(g: Geo, w: Float, h: Float) = requiredSize(g.dpOf(w), g.dpOf(h))

/** A round key over the video, dark behind it: readable on any picture. */
@Composable
private fun Round(c: Ctx, icon: String, cx: Float, cy: Float, d: Float, onClick: () -> Unit) {
    val g = LocalGeo.current
    val px = g.px(d)
    Box(Modifier.offset { IntOffset((cx - px / 2).roundToInt(), (cy - px / 2).roundToInt()) }.size(g.dpOf(px), g.dpOf(px))
        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
        .clickable(remember { MutableInteractionSource() }, null) { ScreenItems.touched(); onClick() }) {
        IconAt(c.design.glyph(icon), px / 2, px / 2, if (d > 50f) Fonts.ICON32 else Fonts.ICON24, Color.White)
    }
}

/** The video's own volume, upright over the loudspeaker from [bottom] up, no higher than [top]: a finger on it sets it. */
@Composable
private fun Volume(c: Ctx, v: VideoPlayback, cx: Float, top: Float, bottom: Float, used: () -> Unit) {
    val g = LocalGeo.current
    val h = min(g.px(130f), bottom - top)
    if (h < g.px(60f)) return   // a flat picture: the loudspeaker alone
    val w = g.px(48f); val pad = g.px(16f)
    Box(Modifier.offset { IntOffset((cx - w / 2).roundToInt(), (bottom - h).roundToInt()) }.size(g.dpOf(w), g.dpOf(h))
        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
        .pointerInput(v, h) {
            fun to(y: Float) = v.turnTo(((1f - (y - pad) / (h - 2 * pad)) * 100).roundToInt())
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume(); to(down.position.y); used()
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    e.consume()
                    if (!e.pressed) break
                    to(e.position.y); used()
                }
                used()
            }
        }) {
        val part = v.volume / 100f; val bar = h - 2 * pad; val th = g.px(6f); val dot = g.px(18f)
        Box(Modifier.offset { IntOffset(((w - th) / 2).roundToInt(), pad.roundToInt()) }.size(g.dpOf(th), g.dpOf(bar)).background(Color.White.copy(alpha = 0.3f), CircleShape))
        Box(Modifier.offset { IntOffset(((w - th) / 2).roundToInt(), (pad + bar * (1 - part)).roundToInt()) }.size(g.dpOf(th), g.dpOf(bar * part)).background(c.theme.accent.color(), CircleShape))
        Box(Modifier.offset { IntOffset(((w - dot) / 2).roundToInt(), (pad + bar * (1 - part) - dot / 2).roundToInt()) }.size(g.dpOf(dot), g.dpOf(dot)).background(Color.White, CircleShape))
    }
}

/** A clip's place: how far it is, a finger on it sets it; the time past and in all above it. */
@Composable
private fun Seek(c: Ctx, v: VideoPlayback, x: Float, cy: Float, right: Float, used: () -> Unit) {
    val g = LocalGeo.current
    val w = right - x
    if (w < g.px(60f)) return
    var held by remember { mutableStateOf<Float?>(null) }
    val part = held ?: (v.position.toFloat() / v.duration.coerceAtLeast(1)).coerceIn(0f, 1f)
    val hh = g.px(48f)
    val now = ((held?.let { (it * v.duration).toLong() } ?: v.position) / 1000)
    Box(Modifier.offset { IntOffset(x.roundToInt(), (cy - hh / 2).roundToInt()) }.size(g.dpOf(w), g.dpOf(hh))
        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(50))
        .pointerInput(v, w) {
            val pad = g.px(14f)
            fun at(px: Float) = ((px - pad) / (w - 2 * pad)).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume(); held = at(down.position.x); used()
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    e.consume()
                    if (!e.pressed) { v.seek(((held ?: 0f) * v.duration).toLong()); break }
                    held = at(e.position.x); used()   // the controls stay as long as it is held
                }
                held = null; used()
            }
        }) {
        val pad = g.px(14f); val bar = w - 2 * pad; val y = g.px(33f)
        TextMid(time(now), pad, g.px(15f), Fonts.TEXT[0], Color.White)
        TextMid(time(v.duration / 1000), w - pad, g.px(15f), Fonts.TEXT[0], Color.White.copy(alpha = 0.75f), Align.END)
        val th = g.px(4f); val dot = g.px(12f)
        Box(Modifier.offset { IntOffset(pad.roundToInt(), (y - th / 2).roundToInt()) }.size(g.dpOf(bar), g.dpOf(th)).background(Color.White.copy(alpha = 0.3f), CircleShape))
        Box(Modifier.offset { IntOffset(pad.roundToInt(), (y - th / 2).roundToInt()) }.size(g.dpOf(bar * part), g.dpOf(th)).background(c.theme.accent.color(), CircleShape))
        Box(Modifier.offset { IntOffset((pad + bar * part - dot / 2).roundToInt(), (y - dot / 2).roundToInt()) }.size(g.dpOf(dot), g.dpOf(dot)).background(Color.White, CircleShape))
    }
}

/** 75 s: "1:15"; an hour and more: "1:02:05". */
internal fun time(s: Long): String =
    if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
