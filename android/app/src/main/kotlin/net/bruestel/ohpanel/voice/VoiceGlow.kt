package net.bruestel.ohpanel.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bruestel.ohpanel.sound.Player
import net.bruestel.ohpanel.system.Root
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The voice assistant seen on the screen: drawn over whatever app is in front (the eWeLink app's too: a window of its
 * own above all, not touchable -- the app below works as before), while the assistant is busy -- listening (moving
 * with the level heard), thinking, speaking (moving with the answer's speech); red a moment when something failed.
 *
 * Its effect as set under Settings → Voice (prefs "voice"), each in the color chosen (glow_color; the rainbow its own):
 * - edges: a glow from the four edges, the corners filled; thinking, a light running round
 * - rainbow: the same in all colors, turning
 * - bottom: light rising from the bottom edge; thinking, a light going to and fro along it
 * - dots: four dots at the bottom -- hopping while listening, circling while thinking, bars while speaking
 * - bars: an equalizer along the bottom; thinking, a wave running through it
 * - ripples: rings spreading from the middle
 * - orb: a soft ball of light in the middle, breathing
 * - aurora: a flowing band of light at the top
 * And: glow_state_colors -- thinking blue, speaking green (listening in the color chosen); glow_darken -- the screen
 * darkened behind it, so the effect stands out: auto (strongly behind the genie, lightly behind the others), light,
 * strong, off.
 *
 * When the assistant starts, the screen comes on ([onStart]). Android lets an app draw over the others with
 * SYSTEM_ALERT_WINDOW, granted here as root (appops). Drawn only while it shows: nothing runs while the assistant is idle.
 */
class VoiceGlow(private val context: Context, private val scope: CoroutineScope, private val onStart: () -> Unit) {
    companion object {
        private const val TAG = "OHpanel.Glow"
        private const val PREFS = "voice"
        const val EDGES = "edges"
        const val GENIE = "genie"
        val EFFECTS = listOf(EDGES, "rainbow", "bottom", "dots", "bars", "ripples", "orb", "aurora", GENIE)
        /** how dark the screen behind it goes (glow_darken) */
        val DARKEN = listOf("auto", "light", "strong", "off")
        const val DEFAULT_COLOR = "#E64A19"
        private val COLOR = Regex("^#[0-9A-Fa-f]{6}$")
        private const val RED = 0xE53935
        /** the effect while none was chosen */
        const val DEFAULT_EFFECT = "bottom"
        /** the states' own colors (glow_state_colors) while none were chosen */
        const val THINKING_COLOR = "#2979FF"
        const val SPEAKING_COLOR = "#00BFA5"
        private val RAINBOW = intArrayOf(0xFF7C4DFF.toInt(), 0xFF2979FF.toInt(), 0xFF00BFA5.toInt(), 0xFFFFC400.toInt(),
            0xFFFF5722.toInt(), 0xFFFF4081.toInt(), 0xFF7C4DFF.toInt())
        private const val RINGS = 48
        private const val FADE_IN_MS = 250f
        private const val FADE_OUT_MS = 600f
        private const val ERROR_MS = 1500L
        /** the genie glad after a command, and his going (eyes closing, sinking) */
        private const val GLAD_MS = 1300L
        private const val GENIE_OUT_MS = 1600f

        /** The one running (the web page's preview). */
        @Volatile var instance: VoiceGlow? = null; private set

        /** [genie]: the effect "genie" -- the genie himself (Genie), whichever character answers */
        data class Look(val effect: String, val color: String, val stateColors: Boolean = false, val darken: String = "auto",
                        val genie: Boolean = false, val thinkingColor: String = THINKING_COLOR,
                        val speakingColor: String = SPEAKING_COLOR) {
            /** the black laid over the screen behind it, 0..1 */
            val darkness: Float get() = when (darken) {
                "off" -> 0f
                "light" -> 0.35f
                "strong" -> 0.6f
                else -> if (genie) 0.6f else 0.35f
            }
        }

        /** The genie on the screen now: the home screen's text goes below him. */
        val genieShown = MutableStateFlow(false)

        fun look(context: Context): Look = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let {
            Look(it.getString("glow_effect", DEFAULT_EFFECT).orEmpty().takeIf { e -> e in EFFECTS } ?: DEFAULT_EFFECT,
                it.getString("glow_color", DEFAULT_COLOR).orEmpty(),
                it.getBoolean("glow_state_colors", false),
                // (before: glow_dim, on or off; on was darker than light)
                it.getString("glow_darken", null)?.takeIf { d -> d in DARKEN } ?: if (it.getBoolean("glow_dim", false)) "strong" else "auto",
                thinkingColor = it.getString("glow_thinking_color", THINKING_COLOR).orEmpty(),
                speakingColor = it.getString("glow_speaking_color", SPEAKING_COLOR).orEmpty()).let { l -> l.copy(genie = l.effect == GENIE) }
        }

        /** Why these would not do, or null. */
        fun problem(effect: String?, color: String?, thinking: String? = null, speaking: String? = null, darken: String? = null): String? {
            if (darken != null && darken !in DARKEN) return "glow_darken: ${DARKEN.joinToString()}"
            if (effect != null && effect !in EFFECTS) return "glow_effect: ${EFFECTS.joinToString()}"
            if (color != null && !COLOR.matches(color)) return "glow_color: #rrggbb"
            if (thinking != null && !COLOR.matches(thinking)) return "glow_thinking_color: #rrggbb"
            if (speaking != null && !COLOR.matches(speaking)) return "glow_speaking_color: #rrggbb"
            return null
        }
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: GlowView? = null
    /** the web page's preview: shown as the assistant's state would be, while it is idle */
    private val preview = MutableStateFlow<VoiceAssistant.State?>(null)
    @Volatile private var previewLook: Look? = null

    fun start() {
        instance = this
        scope.launch(Dispatchers.IO) {
            if (!Settings.canDrawOverlays(context)) Root.run("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
            withContext(Dispatchers.Main) {
                var before: VoiceAssistant.State = VoiceAssistant.State.Idle
                VoiceAssistant.state.combine(preview) { real, p -> real to p }.collect { (real, p) ->
                    val wasIdle = before is VoiceAssistant.State.Idle || before is VoiceAssistant.State.Told
                    if (real is VoiceAssistant.State.Listening && wasIdle) runCatching(onStart).onFailure { Log.w(TAG, "screen", it) }
                    before = real
                    // a ringing timer's announcement: heard only, over its own screen
                    val s = if (real is VoiceAssistant.State.Idle && p != null) p
                        else if (real is VoiceAssistant.State.Speaking && real.quiet) VoiceAssistant.State.Idle else real
                    if (s !is VoiceAssistant.State.Idle) show()
                    view?.state = s
                }
            }
        }
    }

    /** Shown on the panel as given, for the web page: listening (a voice made up), thinking, speaking, then gone. */
    fun preview(look: Look) {
        scope.launch(Dispatchers.Main) {
            // one showing another look goes first
            view?.let { if (it.look != look) hide(it) }
            previewLook = look
            val t0 = SystemClock.uptimeMillis()
            fun voice() = ((SystemClock.uptimeMillis() - t0) / 1000f).let { t ->
                (0.2f + 0.2f * sin(t * 7f) * sin(t * 2.3f) + 0.1f * sin(t * 13f)).coerceAtLeast(0f)
            }
            while (SystemClock.uptimeMillis() - t0 < 3000) { preview.value = VoiceAssistant.State.Listening(voice()); delay(50) }
            preview.value = VoiceAssistant.State.Thinking()
            delay(2500)
            fakeSpeech = true
            preview.value = VoiceAssistant.State.Speaking("", "")
            val t1 = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - t1 < 3000) { fakeLevel = voice(); delay(50) }
            preview.value = null
            delay(FADE_OUT_MS.toLong() + 200)
            fakeSpeech = false
            previewLook = null
        }
    }
    @Volatile private var fakeSpeech = false
    @Volatile private var fakeLevel = 0f

    private fun show() {
        view?.let { it.wanted = true; it.postInvalidateOnAnimation(); return }
        val look = previewLook ?: look(context)
        if (!Settings.canDrawOverlays(context)) { Log.w(TAG, "may not draw over other apps"); return }
        val v = GlowView(context, look)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "OHpanel voice" }
        runCatching { wm.addView(v, lp); view = v; genieShown.value = look.genie }.onFailure { Log.w(TAG, "overlay", it) }
    }

    private fun hide(v: GlowView) {
        if (view === v) { view = null; genieShown.value = false }
        runCatching { wm.removeView(v) }
    }

    @SuppressLint("ViewConstructor")
    private inner class GlowView(context: Context, val look: Look) : View(context) {
        var state: VoiceAssistant.State = VoiceAssistant.State.Idle
            set(s) {
                if (s is VoiceAssistant.State.Told && field !is VoiceAssistant.State.Told) toldAt = SystemClock.uptimeMillis()
                // the genie, a command done: glad a moment
                val was = field
                if (genie != null && was is VoiceAssistant.State.Speaking && was.done && s is VoiceAssistant.State.Idle)
                    gladUntil = SystemClock.uptimeMillis() + GLAD_MS
                field = s
                wanted = s !is VoiceAssistant.State.Idle
                postInvalidateOnAnimation()
            }
        var wanted = true
        private val chosen = runCatching { Color.parseColor(look.color) and 0xFFFFFF }.getOrDefault(0xE64A19)
        private val thinkingRgb = runCatching { Color.parseColor(look.thinkingColor) and 0xFFFFFF }.getOrDefault(0x2979FF)
        private val speakingRgb = runCatching { Color.parseColor(look.speakingColor) and 0xFFFFFF }.getOrDefault(0x00BFA5)
        private val genie = if (look.genie) Genie(chosen) else null
        private var gladUntil = 0L
        private var mood: Genie.Mood? = null
        private var moodSince = 0L
        private var toldAt = 0L
        /** 0..1: how far it is shown (in, out) */
        private var shown = 0f
        /** the level drawn, smoothed */
        private var level = 0f
        private var lastFrame = 0L
        private val born = SystemClock.uptimeMillis()
        private var gone = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val path = Path()
        private val matrix = Matrix()
        private val dp = resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            if (gone) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(1, 100).toFloat()
            lastFrame = now
            val s = state
            val failed = s is VoiceAssistant.State.Told && s.notice != VoiceAssistant.Notice.NOTHING_HEARD &&
                now - toldAt < ERROR_MS
            // a notice: the red a moment for a failure, else out at once (the genie: puzzled a moment too; glad after a command)
            val held = genie != null && (s is VoiceAssistant.State.Told && now - toldAt < ERROR_MS || now < gladUntil)
            val on = wanted && (s !is VoiceAssistant.State.Told || failed) || held
            shown = if (on) min(1f, shown + dt / FADE_IN_MS) else max(0f, shown - dt / (if (genie != null) GENIE_OUT_MS else FADE_OUT_MS))
            if (shown <= 0f && !on) {
                // not from within drawing: the window goes after this frame
                gone = true
                post { hide(this) }
                return
            }
            val target = when (s) {
                is VoiceAssistant.State.Listening -> 0.35f + 0.65f * min(1f, s.level * 2.5f)
                is VoiceAssistant.State.Thinking -> 0.3f
                // the genie's mouth only with sound really playing (streamed, the reply comes before its first sound)
                is VoiceAssistant.State.Speaking -> min(1f, (if (fakeSpeech) fakeLevel else Player.speechLevel()) * 3f)
                    .let { if (genie != null) it else 0.35f + 0.65f * it }
                else -> 0.8f
            }
            // up quickly, down slowly: it breathes, it does not flicker
            level += (target - level) * if (target > level) min(1f, dt / 60f) else min(1f, dt / 220f)
            val color = when {
                failed -> RED
                look.stateColors && s is VoiceAssistant.State.Thinking -> thinkingRgb
                look.stateColors && s is VoiceAssistant.State.Speaking -> speakingRgb
                else -> chosen
            }
            val f = Frame(s, color, (now - born) / 1000f, s is VoiceAssistant.State.Thinking,
                s is VoiceAssistant.State.Speaking, failed)
            if (look.darkness > 0f) canvas.drawColor(argb((look.darkness * shown * 255).toInt(), 0))
            if (genie != null) {
                val m = when {
                    s is VoiceAssistant.State.Told && now - toldAt < ERROR_MS -> if (failed) Genie.Mood.ERROR else Genie.Mood.CONFUSED
                    now < gladUntil -> Genie.Mood.GLAD
                    s is VoiceAssistant.State.Listening -> Genie.Mood.LISTEN
                    s is VoiceAssistant.State.Thinking -> Genie.Mood.THINK
                    s is VoiceAssistant.State.Speaking -> Genie.Mood.SPEAK
                    else -> Genie.Mood.GONE
                }
                if (m != mood) { mood = m; moodSince = now }
                genie.draw(canvas, width, height, Genie.Frame(m, (now - born) / 1000f, dt / 1000f, level, shown, (now - moodSince) / 1000f))
                postInvalidateOnAnimation()
                return
            }
            when (look.effect) {
                "rainbow" -> rainbow(canvas, f)
                "bottom" -> bottom(canvas, f)
                "dots" -> dots(canvas, f)
                "bars" -> bars(canvas, f)
                "ripples" -> ripples(canvas, f)
                "orb" -> orb(canvas, f)
                "aurora" -> aurora(canvas, f)
                else -> edges(canvas, f)
            }
            postInvalidateOnAnimation()
        }

        private inner class Frame(val s: VoiceAssistant.State, val color: Int, val t: Float, val thinking: Boolean,
                                  val speaking: Boolean, val failed: Boolean)

        // ---- the effects

        /** Square rings from the edges inward, each fainter than the one outside it (the corners filled). */
        private fun rings(canvas: Canvas, depthDp: Float, color: Int, shader: Shader?) {
            val depth = depthDp * dp * (0.55f + 0.45f * level)
            val step = depth / RINGS
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = step * 1.6f
            paint.shader = shader
            for (i in 0 until RINGS) {
                val inset = step * (i + 0.5f)
                val a = 0.7f * shown * level * (1f - i / RINGS.toFloat()).pow(2.2f)
                if (shader == null) paint.color = argb((a * 255).toInt(), color) else paint.alpha = (a * 255).toInt().coerceIn(0, 255)
                rect.set(inset, inset, width - inset, height - inset)
                canvas.drawRect(rect, paint)
            }
            paint.shader = null
        }

        /** A light running round the edge (thinking). */
        private fun runningLight(canvas: Canvas, f: Frame, color: Int) {
            val g = SweepGradient(width / 2f, height / 2f,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, argb(0xFF, color), Color.WHITE, Color.TRANSPARENT),
                floatArrayOf(0f, 0.72f, 0.9f, 0.93f, 1f))
            matrix.setRotate((f.t % 1.6f) / 1.6f * 360f, width / 2f, height / 2f)
            g.setLocalMatrix(matrix)
            paint.style = Paint.Style.STROKE
            paint.shader = g
            paint.alpha = (255 * shown).toInt()
            paint.strokeWidth = 6f * dp
            val inset = 3f * dp
            rect.set(inset, inset, width - inset, height - inset)
            canvas.drawRect(rect, paint)
            paint.shader = null
        }

        private fun edges(canvas: Canvas, f: Frame) {
            rings(canvas, 34f, f.color, null)
            if (f.thinking) runningLight(canvas, f, f.color)
        }

        private fun rainbow(canvas: Canvas, f: Frame) {
            if (f.failed) return edges(canvas, f)
            val g = SweepGradient(width / 2f, height / 2f, RAINBOW, null)
            // turning: slowly, faster while thinking
            matrix.setRotate((f.t * if (f.thinking) 180f else 40f) % 360f, width / 2f, height / 2f)
            g.setLocalMatrix(matrix)
            rings(canvas, 38f, 0, g)
        }

        private fun bottom(canvas: Canvas, f: Frame) {
            val depth = 90f * dp * (0.55f + 0.45f * level)
            val a = 0.8f * shown * level
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(0f, height.toFloat(), 0f, height - depth,
                intArrayOf(argb((a * 255).toInt(), f.color), argb((a * 0.35f * 255).toInt(), f.color), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, height - depth, width.toFloat(), height.toFloat(), paint)
            if (f.thinking) {
                val phase = (f.t % 1.6f) / 1.6f
                val x = width * (1f - abs(1f - 2f * phase))
                val r = width * 0.18f
                paint.style = Paint.Style.STROKE
                paint.shader = LinearGradient(x - r, 0f, x + r, 0f,
                    intArrayOf(Color.TRANSPARENT, argb((255 * shown).toInt(), 0xFFFFFF), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                paint.strokeWidth = 5f * dp
                val y = height - 2.5f * dp
                canvas.drawLine(0f, y, width.toFloat(), y, paint)
            }
            paint.shader = null
        }

        /** Four dots at the bottom, each a shade of the color: hopping, circling, bars. */
        private fun dots(canvas: Canvas, f: Frame) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            val cx = width / 2f
            val cy = height - 56f * dp
            val r = 7f * dp
            val gap = 24f * dp
            for (i in 0 until 4) {
                paint.color = argb((255 * shown).toInt(), hueShift(f.color, (i - 1.5f) * 22f))
                val x0 = cx + (i - 1.5f) * gap
                when {
                    f.thinking -> {
                        val a = f.t * 4f + i * (PI.toFloat() / 2)
                        canvas.drawCircle(cx + cos(a) * 16f * dp, cy + sin(a) * 16f * dp, r, paint)
                    }
                    f.speaking -> {
                        val h = r + level * 26f * dp * (0.45f + 0.55f * abs(sin(f.t * 9f + i * 1.7f)))
                        rect.set(x0 - r, cy - h, x0 + r, cy + h)
                        canvas.drawRoundRect(rect, r, r, paint)
                    }
                    else -> {
                        val hop = level * 18f * dp * abs(sin(f.t * 7f + i * 0.9f))
                        canvas.drawCircle(x0, cy - hop, r * (0.85f + 0.3f * level), paint)
                    }
                }
            }
        }

        /** An equalizer along the bottom: bars by the level; thinking, a wave running through them. */
        private fun bars(canvas: Canvas, f: Frame) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            val n = 24
            val margin = 24f * dp
            val w = (width - 2 * margin) / n
            val bw = w * 0.55f
            val base = height - 18f * dp
            val maxH = 80f * dp
            for (i in 0 until n) {
                val v = if (f.thinking) 0.15f + 0.25f * (0.5f + 0.5f * sin(i * 0.55f - f.t * 6f))
                else 0.08f + level * (0.5f + 0.5f * sin(f.t * 9f + i * 0.7f) * sin(f.t * 5.3f + i * 1.9f))
                val h = max(bw, v * maxH)
                val x = margin + i * w + (w - bw) / 2
                paint.color = argb((255 * shown * (0.55f + 0.45f * v)).toInt(), f.color)
                rect.set(x, base - h, x + bw, base)
                canvas.drawRoundRect(rect, bw / 2, bw / 2, paint)
            }
        }

        /** Rings spreading from the middle, faster and brighter with the level. */
        private fun ripples(canvas: Canvas, f: Frame) {
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * dp
            val maxR = max(width, height) * 0.62f
            val k = 4
            val speed = if (f.thinking) 0.25f else 0.35f + 0.5f * level
            for (i in 0 until k) {
                val p = ((f.t * speed + i / k.toFloat()) % 1f)
                val a = shown * (1f - p).pow(1.5f) * (if (f.thinking) 0.5f else 0.4f + 0.6f * level)
                paint.color = argb((a * 255).toInt(), f.color)
                canvas.drawCircle(width / 2f, height / 2f, 30f * dp + p * maxR, paint)
            }
        }

        /** A soft ball of light in the middle: three lights of the color's shades, moving round one another. */
        private fun orb(canvas: Canvas, f: Frame) {
            paint.style = Paint.Style.FILL
            val cx = width / 2f
            val cy = height / 2f
            val r = 70f * dp * (0.75f + 0.45f * level)
            val spin = if (f.thinking) 2.4f else 0.8f
            for (i in 0 until 3) {
                val a = f.t * spin + i * (2 * PI.toFloat() / 3)
                val off = r * (if (f.thinking) 0.35f else 0.18f + 0.15f * level)
                val x = cx + cos(a) * off
                val y = cy + sin(a) * off
                val c = hueShift(f.color, (i - 1) * 35f)
                paint.shader = RadialGradient(x, y, r,
                    intArrayOf(argb((0.75f * shown * 255).toInt(), c), argb((0.25f * shown * 255).toInt(), c), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, r, paint)
            }
            paint.shader = null
        }

        /** A flowing band at the top: two waves of the color's shades, the level their height. */
        private fun aurora(canvas: Canvas, f: Frame) {
            paint.style = Paint.Style.FILL
            val speed = if (f.thinking) 2.5f else 1.2f
            for (layer in 0 until 2) {
                val depth = (if (layer == 0) 110f else 80f) * dp * (0.5f + 0.5f * level)
                path.reset()
                path.moveTo(0f, 0f)
                val steps = 24
                for (j in 0..steps) {
                    val x = width * j / steps.toFloat()
                    val y = depth * (0.6f + 0.25f * sin(x / width * 2 * PI.toFloat() * 1.3f + f.t * speed + layer * 2f) +
                        0.15f * sin(x / width * 2 * PI.toFloat() * 3.1f - f.t * speed * 1.7f))
                    path.lineTo(x, y)
                }
                path.lineTo(width.toFloat(), 0f)
                path.close()
                val c = hueShift(f.color, if (layer == 0) -25f else 30f)
                val a = shown * (if (layer == 0) 0.7f else 0.5f)
                paint.shader = LinearGradient(0f, 0f, 0f, depth,
                    intArrayOf(argb((a * 255).toInt(), c), argb((a * 0.4f * 255).toInt(), c), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                canvas.drawPath(path, paint)
            }
            paint.shader = null
        }

        private fun hueShift(rgb: Int, degrees: Float): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(rgb or 0xFF000000.toInt(), hsv)
            hsv[0] = (hsv[0] + degrees + 360f) % 360f
            return Color.HSVToColor(hsv) and 0xFFFFFF
        }

        private fun argb(a: Int, rgb: Int) = (a.coerceIn(0, 255) shl 24) or (rgb and 0xFFFFFF)
    }
}
