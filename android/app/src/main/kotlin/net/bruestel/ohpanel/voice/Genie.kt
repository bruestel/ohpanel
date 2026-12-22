package net.bruestel.ohpanel.voice

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The genie (the character "Genie"): a cloud of smoke in the color chosen, its body only to be guessed -- a head,
 * shoulders, a body running out into a tail at the bottom edge --, with a face of light: glowing eyes with a pupil (both
 * always looking the same way), brows and a mouth as glowing strokes. It speaks with its whole face: the mouth opens
 * with each syllable (never round), the brows dance on the stressed ones, the eyes narrow, the head nods and tilts, the
 * smoke swells.
 *
 * Drawn for a 480 x 480 screen (scaled to the one it is on); the smoke as soft puffs of one texture, added up (no edge
 * is ever drawn), the face with gradients and glowing strokes. As the web page's design (genie-konzepte).
 */
internal class Genie(color: Int) {
    enum class Mood { LISTEN, THINK, SPEAK, GLAD, CONFUSED, ERROR, GONE }

    /** One frame: [t] seconds running, [dt] since the last, [level] 0..1 (heard, spoken), [shown] 0..1, [age] in this mood. */
    class Frame(val mood: Mood, val t: Float, val dt: Float, val level: Float, val shown: Float, val age: Float)

    private val rgb = color and 0xFFFFFF
    private val red = 0xE53935

    private class Shades(rgb: Int) {
        val base = rgb
        val light = mix(rgb, 0xFFFFFF, 0.55f)
        val deep = mix(rgb, 0x000000, 0.75f)
        // an eye and a pupil of radius 1 at 0,0 (drawn scaled), made once
        val eye = RadialGradient(0f, 0f, 1f, intArrayOf(argb(0.95f, 0xFFFFFF), argb(0.95f, light), argb(0f, light)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        val pupil = RadialGradient(0f, 0f, 1f, intArrayOf(argb(0.95f, deep), argb(0.7f, deep), argb(0f, deep)),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
    }
    private val chosen = Shades(rgb)
    private val failed = Shades(red)

    // ---- the smoke: one soft round texture, tinted and added up
    private val tex: Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { b ->
        Canvas(b).drawCircle(32f, 32f, 32f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(32f, 32f, 32f, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
    }
    private val added = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val over = Paint(Paint.FILTER_BITMAP_FLAG)
    /** the texture tinted once per color (a color filter on every puff costs) */
    private val tinted = HashMap<Int, Bitmap>()
    private fun tex(color: Int): Bitmap = tinted.getOrPut(color) {
        tex.copy(Bitmap.Config.ARGB_8888, true).also { b ->
            Canvas(b).drawColor(0xFF000000.toInt() or color, PorterDuff.Mode.SRC_IN)
        }
    }
    private val dst = RectF()

    private fun puff(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float, add: Boolean = true) {
        if (alpha <= 0.004f || r <= 0f) return
        val p = if (add) added else over
        p.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        dst.set(x - r, y - r, x + r, y + r)
        c.drawBitmap(tex(color), null, dst, p)
    }


    // ---- the body's points: a head, shoulders, a body running out into a tail (as the design's, the same seed)
    private class Pt(val x: Float, val y: Float, val r: Float, val ph: Float, val sp: Float)
    private val body: List<Pt> = run {
        var s = 7L
        fun r(): Float { s = (s * 16807) % 2147483647; return s / 2147483647f }
        List(SMOKE_PUFFS) {
            val k = r()
            when {
                k < 0.36f -> { val a = r() * 2 * PI.toFloat(); val d = sqrt(r()); Pt(cos(a) * 72 * d, sin(a) * 64 * d, 32f, r() * 6.283f, 0.5f + r()) }
                k < 0.6f -> { val py = 70 + r() * 55; Pt((r() * 2 - 1) * (125 - (py - 70) * 0.55f), py, 30f, r() * 6.283f, 0.5f + r()) }
                else -> { val q = r(); Pt((r() * 2 - 1) * (78 * Math.pow((1 - q).toDouble(), 0.9).toFloat() + 8), 125 + q * 240, 30 - 14 * q, r() * 6.283f, 0.5f + r()) }
            }
        }
    }

    /**
     * The cloud as mist that never holds still (the web page's "Genie als Nebel", A with B's tail): the body is not drawn,
     * it is where mist is now -- puffs well out of it all the time, are carried off by a slow swirling flow (rising,
     * turning, drifting away) and fade within seconds, so its outline is never the same twice; and a thread of smoke
     * rises from the bottom edge, winding, and widens into the body (the genie out of his lamp).
     */
    private class Mist(var x: Float, var y: Float, val r: Float, var life: Float, val max: Float, val seed: Float,
                       val lamp: Boolean = false, val tx: Float = 0f, val ty: Float = 0f)
    private val mist = ArrayList<Mist>(256)
    private var welling = 0f
    private var rising = 0f
    /** where the lamp's thread goes: the shoulders and the body, not the head (the welling mist keeps that) */
    private val lampTo: List<Pt> by lazy { body.filter { it.y in 60f..260f } }

    /** a slow swirling flow: sums of sines, smooth and never repeating quickly */
    private fun flowX(x: Float, y: Float, t: Float) = sin(y * .021f + t * .55f) * .9f + sin((x + y) * .012f - t * .33f) * .6f + sin(x * .035f + t * .9f) * .25f
    private fun flowY(x: Float, y: Float, t: Float) = cos(x * .019f - t * .42f) * .7f + cos((x - y) * .015f + t * .27f) * .4f - 1.1f

    /** New mist ([spawn]: not while he goes), and each puff's life on: welling ones carried by the flow. */
    private fun stepMist(t: Float, dt: Float, level: Float, spawn: Boolean) {
        if (spawn) {
            welling += WELL_RATE * (1 + 0.5f * level) * dt
            while (welling >= 1) {
                welling -= 1
                // a frame's draws held near the old body's (each puff one; the PX30's render thread is the limit)
                if (mist.size >= MAX_MIST) { welling = 0f; break }
                val p = body[Random.nextInt(body.size)]
                // the thin tail welling less: its puffs lie close and would add up to a bright spot
                if (p.y > 140 && Random.nextFloat() < (p.y - 140) / 300) continue
                mist += Mist(p.x + (Random.nextFloat() - .5f) * 20, p.y + (Random.nextFloat() - .5f) * 20, p.r, 0f,
                    1.6f + Random.nextFloat() * 1.4f, Random.nextFloat() * 6.283f)
            }
            rising += LAMP_RATE * (1 + 0.3f * level) * dt
            while (rising >= 1) {
                rising -= 1
                if (mist.size >= MAX_MIST) { rising = 0f; break }
                val p = lampTo[Random.nextInt(lampTo.size)]
                mist += Mist(0f, LAMP_Y, p.r, 0f, 2.4f + Random.nextFloat() * 1.2f, Random.nextFloat() * 6.283f, lamp = true,
                    tx = p.x + (Random.nextFloat() - .5f) * 36, ty = p.y + (Random.nextFloat() - .5f) * 30)
            }
        }
        val it = mist.iterator()
        while (it.hasNext()) {
            val q = it.next()
            q.life += dt
            if (q.life >= q.max) { it.remove(); continue }
            if (q.lamp) continue
            val tail = max(0f, q.y - 100) / 260      // the tail drifts more
            q.x += flowX(q.x * 1.6f + q.seed * 40, q.y * 1.6f, t) * (14 + 22 * tail) * dt
            q.y += flowY(q.x * 1.6f + q.seed * 40, q.y * 1.6f, t) * (10 + 8 * tail) * dt
        }
    }

    private fun drawMist(c: Canvas, cx: Float, cy: Float, sc: Float, t: Float, color: Int, a: Float) {
        for (q in mist) {
            val k = q.life / q.max
            val life = sin(PI.toFloat() * k)
            if (!q.lamp) {
                val fade = if (q.y > 200) max(0f, 1 - (q.y - 200) / 150) else 1f
                puff(c, cx + q.x * sc, cy + q.y * sc, (q.r * 2 + 22 * k) * sc, color, 0.095f * a * fade * life)
                continue
            }
            // rising the first half along a winding thread, then lingering where it arrived, drifting up and away
            val e = 1 - (1 - min(1f, k / .5f)).let { it * it }
            var y = LAMP_Y + (q.ty - LAMP_Y) * e
            var x = sin(y * .028f - t * 1.6f + q.seed * .3f) * 26 * (1 - e) + sin(t * .8f + q.seed) * 6 + q.tx * e
            if (k > .5f) {
                val d = (k - .5f) / .5f
                val fx = flowX(x * 2, y * 2, t); val fy = flowY(x * 2, y * 2, t)
                x += fx * 18 * d; y += fy * 14 * d - 10 * d
            }
            // the thread brighter and thin, the cloud it becomes thinner and wider; low down (where the answer's text
            // is) only a faint thread, as the rest of the mist fades there
            val r = if (k < .5f) 8 + 12 * e else q.r * 1.2f + 40 * (k - .5f)
            val low = if (y > 200) max(0.25f, 1 - (y - 200) / 160) else 1f
            puff(c, cx + x * sc, cy + y * sc, r * sc, color, a * life * low * if (k < .5f) 0.085f else 0.036f)
        }
    }

    // ---- the gaze: both pupils as one -- held a while, a quick glance elsewhere, now and then back at you
    private var gx = 0f; private var gy = 0f; private var gtx = 0f; private var gty = 0.1f; private var gNext = 0f
    private fun gaze(t: Float) {
        if (t > gNext) {
            val atYou = Random.nextFloat() < 0.35f
            gtx = if (atYou) 0f else Random.nextFloat() * 1.8f - 0.9f
            gty = if (atYou) 0.1f else Random.nextFloat() * 1.3f - 0.6f
            gNext = t + 0.9f + Random.nextFloat() * 1.5f
        }
        gx += (gtx - gx) * 0.35f; gy += (gty - gy) * 0.35f
    }

    // ---- syllables: a mouth for each sound -- open, width -- morphing from one to the next
    private val vis = mapOf('a' to floatArrayOf(1f, 1f), 'e' to floatArrayOf(0.5f, 1.2f), 'i' to floatArrayOf(0.3f, 1.25f),
        'o' to floatArrayOf(0.75f, 0.82f), 'u' to floatArrayOf(0.45f, 0.72f), 'm' to floatArrayOf(0f, 0.9f))
    private val sounds = "aeioaueaomeia"
    private var sylAt = 0f; private var sylK = 0; private var want = 'm'
    private val mouth = floatArrayOf(0f, 0.9f)
    private fun syllables(t: Float, level: Float, dt: Float) {
        if (t > sylAt) { sylK++; want = if (level < 0.15f) 'm' else sounds[(sylK * 7) % sounds.length]; sylAt = t + 0.09f + Random.nextFloat() * 0.08f }
        val w = vis.getValue(want)
        val amp = if (want == 'm') 1f else 0.55f + 0.6f * min(1f, level * 1.3f)
        val k = min(1f, dt * 22)
        mouth[0] += (w[0] * amp - mouth[0]) * k
        mouth[1] += (w[1] - mouth[1]) * k
    }

    private fun blink(t: Float): Float { val p = t % 3.7f; return if (p < 0.16f) abs(cos(p / 0.16f * PI.toFloat())) else 1f }

    // ---- a face's expression
    private class Face(var open: Float = 1f, var lookX: Float = 0f, var lookY: Float = 0.15f, var browL: Float = 0.3f,
                       var browR: Float = 0.3f, var browTilt: Float = 0f, var mouth: String = "smile", var smile: Float = 8f,
                       var mouthW: Float = 18f, var mouthX: Float = 0f, var glad: Boolean = false,
                       var visOpen: Float = 0f, var visWidth: Float = 1f)
    private val face = Face()

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()

    private var glowR = 0f
    private fun glowStroke(color: Int, alpha: Float, width: Float, glow: Float) {
        stroke.color = argb(alpha, color); stroke.strokeWidth = width; glowR = glow
    }

    /**
     * A stroke with its glow: two wide faint strokes under it (a shadow layer would blur every stroke anew each frame,
     * on the CPU -- too slow on the PX30).
     */
    private inline fun glow(draw: (Paint) -> Unit) {
        val w = stroke.strokeWidth; val a = stroke.alpha
        stroke.strokeWidth = w + glowR * 1.1f; stroke.alpha = (a * 0.16f).toInt(); draw(stroke)
        stroke.strokeWidth = w + glowR * 0.5f; stroke.alpha = (a * 0.3f).toInt(); draw(stroke)
        stroke.strokeWidth = w; stroke.alpha = a; draw(stroke)
    }

    private fun drawFace(c: Canvas, cx: Float, cy: Float, sc: Float, f: Face, s: Shades, a: Float) {
        for (side in intArrayOf(-1, 1)) {
            val x = cx + side * 30 * sc
            puff(c, x, cy, 30 * sc, s.light, 0.25f * a, add = false)
            if (f.glad) {
                glowStroke(s.light, 0.95f * a, 5 * sc, 12 * sc)
                oval.set(x - 12 * sc, cy - 6 * sc, x + 12 * sc, cy + 18 * sc)
                glow { c.drawArc(oval, 207f, 126f, false, it) }
            } else {
                val open = max(0.08f, f.open)
                c.save(); c.translate(x, cy); c.scale(17 * sc, 17 * sc * open)
                fill.shader = s.eye; fill.alpha = (255 * a).toInt().coerceIn(0, 255)
                c.drawCircle(0f, 0f, 1f, fill)
                c.restore()
                if (f.open > 0.3f) {
                    val px = x + f.lookX * 5 * sc; val py = cy + f.lookY * 4 * sc * open
                    c.save(); c.translate(px, py); c.scale(7 * sc, 7 * sc)
                    fill.shader = s.pupil
                    c.drawCircle(0f, 0f, 1f, fill)
                    c.restore()
                    fill.shader = null; fill.alpha = 255
                    puff(c, px - 2.4f * sc, py - 2.4f * sc, 2.6f * sc, 0xFFFFFF, 0.9f * a, add = false)
                }
            }
            // a brow: a wisp of light
            val lift = if (side < 0) f.browL else f.browR
            val tilt = f.browTilt * side
            val by = cy - (24 + 9 * lift) * sc
            glowStroke(s.light, 0.75f * a, 3.6f * sc, 10 * sc)
            path.reset(); path.moveTo(x - 14 * sc, by + tilt * 5 * sc); path.quadTo(x, by - 4 * sc, x + 14 * sc, by - tilt * 5 * sc)
            glow { c.drawPath(path, it) }
        }
        // the mouth
        val my = cy + 40 * sc; val mw = f.mouthW * sc; val mx = cx + f.mouthX * sc
        glowStroke(s.light, 0.85f * a, 3.8f * sc, 12 * sc)
        path.reset()
        when (f.mouth) {
            "viseme" -> {
                // open, smiling: the upper lip almost straight, the lower one round -- never a ring
                val hw = mw * 1.4f * f.visWidth; val h = f.visOpen * 13 * sc; val up = my - 2 * sc
                if (f.visOpen < 0.06f) {
                    path.moveTo(mx - hw, up); path.quadTo(mx, up + 2 * sc, mx + hw, up); glow { c.drawPath(path, it) }
                } else {
                    path.moveTo(mx - hw, up - 2 * sc)
                    path.cubicTo(mx - hw * 0.45f, up + h * 0.12f, mx + hw * 0.45f, up + h * 0.12f, mx + hw, up - 2 * sc)
                    path.cubicTo(mx + hw * 0.85f, up + h * 1.45f, mx - hw * 0.85f, up + h * 1.45f, mx - hw, up - 2 * sc)
                    path.close()
                    fill.color = argb(0.85f * a, s.deep); c.drawPath(path, fill)
                    c.save(); c.clipPath(path); puff(c, mx, up + h * 0.9f, hw, s.light, (0.25f + 0.35f * f.visOpen) * a, add = false); c.restore()
                    glow { c.drawPath(path, it) }
                }
            }
            "frown" -> { path.moveTo(mx - mw, my + 6 * sc); path.quadTo(mx, my - 8 * sc, mx + mw, my + 6 * sc); glow { c.drawPath(path, it) } }
            "wave" -> { path.moveTo(mx - mw, my); for (i in 1..8) path.lineTo(mx - mw + i * mw / 4, my + (if (i % 2 == 1) -3.5f else 3.5f) * sc); glow { c.drawPath(path, it) } }
            "side" -> { path.moveTo(mx - mw * 0.6f, my); path.quadTo(mx, my + 2 * sc, mx + mw * 0.6f, my - 4 * sc); glow { c.drawPath(path, it) } }
            else -> { path.moveTo(mx - mw, my - 3 * sc); path.quadTo(mx, my + f.smile * sc, mx + mw, my - 3 * sc); glow { c.drawPath(path, it) } }
        }
    }

    /** Thinking: a ring of light over the head, turning; lights run along it, the front half brighter. */
    private fun ring(c: Canvas, x: Float, y: Float, sc: Float, t: Float, s: Shades, a: Float) {
        val rx = 64 * sc; val ry = 15 * sc
        glowStroke(s.light, 0.35f * a, 3 * sc, 14 * sc)
        oval.set(x - rx, y - ry, x + rx, y + ry); glow { c.drawOval(oval, it) }
        for (k in 0 until 3) for (j in 0 until 9) {
            val ang = t * 2.6f + k * 2 * PI.toFloat() / 3 - j * 0.09f
            val front = if (sin(ang) > 0) 1f else 0.45f
            puff(c, x + cos(ang) * rx, y + sin(ang) * ry, (6 - j * 0.5f) * sc, if (j > 0) s.light else 0xFFFFFF, (1 - j / 9f) * 0.9f * front * a)
        }
    }

    private val shade = Paint().apply {
        shader = LinearGradient(0f, 330f, 0f, 470f, intArrayOf(0, argb(0.5f, 0), 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    }

    fun draw(c: Canvas, w: Int, h: Int, f: Frame) {
        val sc = min(w, h) / 480f
        c.save()
        c.translate((w - 480 * sc) / 2, (h - 480 * sc) / 2); c.scale(sc, sc)
        val s = if (f.mood == Mood.ERROR) failed else chosen
        val speaking = f.mood == Mood.SPEAK
        val sink = if (f.mood == Mood.GONE) min(1f, f.age / 1.6f) else 0f
        val cx = 240 + sin(f.t * 0.7f) * 10
        val cy = 150 + sin(f.t * 1.05f) * 7 + sink * 170
        val a = f.shown * (1 - sink * 0.7f)
        // speaking with the whole body: a nod and a tilt with the voice
        val nod = if (speaking) f.level * 7 else 0f
        val tilt = if (speaking) sin(f.t * 1.7f) * 0.06f * (0.3f + f.level) else 0f
        c.save()
        c.translate(0f, nod); c.rotate(Math.toDegrees(tilt.toDouble()).toFloat(), 240f, 170f)
        val swell = when (f.mood) { Mood.LISTEN -> 0.85f + 0.4f * f.level; Mood.SPEAK -> 1f + 0.5f * f.level; else -> 1f }
        val lc = c
        val tt = f.t * if (f.mood == Mood.THINK) 1.6f else 1f
        // shown anew: the mist there at once, as if it had been welling a while
        if (mist.isEmpty() && f.mood != Mood.GONE) repeat(30) { stepMist(tt - (30 - it) * 0.08f, 0.08f, 0f, true) }
        stepMist(tt, f.dt, f.level, f.mood != Mood.GONE)
        drawMist(lc, cx, cy, 1.1f, tt, s.base, a * swell)

        if (f.mood == Mood.THINK) ring(c, cx, cy - 112, 1.1f, f.t, s, a)

        // the expression
        val e = face.apply {
            open = blink(f.t); lookX = 0f; lookY = 0.15f; browL = 0.3f; browR = 0.3f; browTilt = 0f; mouth = "smile"; smile = 8f
            mouthW = 18f; mouthX = 0f; glad = false
        }
        when (f.mood) {
            Mood.LISTEN -> { gaze(f.t); e.lookX = gx; e.lookY = gy; e.browL = 0.3f + f.level * 0.8f; e.browR = e.browL; e.smile = 6 + f.level * 6 }
            Mood.THINK -> { e.lookX = 0.2f; e.lookY = -1f; e.browL = 0.9f; e.browR = 0.4f; e.mouth = "side"; e.mouthX = 8f }
            Mood.SPEAK -> {
                syllables(f.t, f.level, f.dt)
                val stress = max(0f, f.level - 0.45f) * 1.8f
                e.mouth = "viseme"; e.visOpen = mouth[0]; e.visWidth = mouth[1]
                e.open = min(e.open, 1 - 0.3f * stress); e.lookY = 0.05f
                e.browL = 0.3f + stress; e.browR = 0.3f + stress * 0.8f
            }
            Mood.GLAD -> { e.glad = true; e.browL = 0.5f; e.browR = 0.5f; e.smile = 16f; e.mouthW = 22f }
            Mood.CONFUSED -> { e.lookX = -0.4f; e.lookY = 0f; e.browL = 1f; e.browR = 0.1f; e.browTilt = -0.8f; e.mouth = "wave" }
            Mood.ERROR -> { e.open = 0.7f; e.lookY = 0.6f; e.browL = 0.2f; e.browR = 0.2f; e.browTilt = 1f; e.mouth = "frown" }
            Mood.GONE -> e.open = max(0f, 1 - f.age * 1.5f)
        }
        drawFace(c, cx, cy, 1.4f, e, s, a)
        c.restore()

        // under the answer's text: a little darker, so it reads
        if (speaking || f.mood == Mood.LISTEN) {
            shade.alpha = (255 * f.shown).toInt().coerceIn(0, 255)
            c.drawRect(0f, 330f, 480f, 470f, shade)
        }
        c.restore()
    }

    private companion object {
        /** the body's points the mist wells from (each puff a draw command, the PX30's render thread the limit: MAX_MIST) */
        const val SMOKE_PUFFS = 140
        /** new welling puffs a second (more while speaking or heard) */
        const val WELL_RATE = 45f
        /** new puffs a second in the lamp's thread */
        const val LAMP_RATE = 14f
        /** puffs of mist at most: a frame's draws about the old body's (140 puffs and its wisps) */
        const val MAX_MIST = 190
        /** where the thread starts: below the bottom edge, in the body's units */
        const val LAMP_Y = 360f
        fun mix(rgb: Int, to: Int, k: Float): Int {
            fun ch(sh: Int) = (((rgb shr sh) and 255) + (((to shr sh) and 255) - ((rgb shr sh) and 255)) * k).toInt().coerceIn(0, 255)
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        fun argb(a: Float, rgb: Int) = ((a.coerceIn(0f, 1f) * 255).toInt() shl 24) or (rgb and 0xFFFFFF)
    }
}
