package net.bruestel.ohpanel.screen

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.util.Log
import android.view.ContextThemeWrapper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import net.bruestel.ohpanel.system.Orientation

/**
 * The web interface's preview, drawn by the panel itself: a page of a configuration (the one being edited, not saved
 * yet) drawn by the same code as the screen, at the screen's size, on a display of its own nobody sees (a private
 * virtual display, a Presentation on it) -- what the panel would show, exactly. With it where its editable parts are
 * (LocalParts), by the names the ESP32 page's editor gives them, which it outlines and makes clickable.
 * One at a time; the items' states are the panel's (those it follows).
 */
object Preview {
    private const val TAG = "OHpanel.Preview"
    private val lock = Mutex()

    /** A page drawn: the picture (JPEG), its size, the parts ({name: [x, y, w, h]} in its px), its animations (anims). */
    class Shot(val image: ByteArray, val width: Int, val height: Int, val parts: Map<String, FloatArray>, val anims: JsonObject)

    /** What to draw: a configuration's page, its sheet, in the edit mode or not, its animations or not. */
    private data class Ask(val config: JsonObject, val page: String, val sheet: Int, val edit: Boolean, val anim: Boolean,
                           val relays: List<Boolean>? = null)

    /** An icon's frames at most drawn for the preview (each a drawing more). */
    private const val MAX_FRAMES = 8

    /**
     * The display it draws on, kept between drawings (made anew it cost most of the time), let go a minute after the
     * last: what it shows set for each drawing, nothing between them (no animation runs meanwhile).
     */
    private class Session(app: Context) {
        val w: Int; val h: Int
        val reader: ImageReader
        val display: android.hardware.display.VirtualDisplay
        val owner = Owner()
        val ask = androidx.compose.runtime.mutableStateOf<Ask?>(null)
        val parts = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()
        val anims = java.util.concurrent.ConcurrentHashMap<String, Anim>()
        /** the animations' frame being drawn (LocalPreviewTick) */
        val tick = androidx.compose.runtime.mutableIntStateOf(0)
        val shown: Presentation
        @Volatile var latest: android.media.Image? = null
        /** frames come so far: a drawing takes only one come after it was asked for */
        @Volatile var frames = 0L
        var used = System.currentTimeMillis()

        init {
            // the display as it is now, turned as the panel is
            val dm = Orientation.screen(app)
            w = dm.widthPixels; h = dm.heightPixels
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            // each frame kept as the latest (the one before let go): taken once the page has settled
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                synchronized(this) { latest?.close(); latest = img; frames++ }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            display = app.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay("ohpanel-preview", w, h, dm.densityDpi, reader.surface, 0)
            shown = Presentation(ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen), display.display)
            val view = ComposeView(shown.context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent { ask.value?.let { Drawn(it, parts, if (it.anim) anims else null, tick) } }
            }
            shown.setContentView(view)
            shown.window?.decorView?.setViewTreeLifecycleOwner(owner)
            shown.window?.decorView?.setViewTreeSavedStateRegistryOwner(owner)
            shown.show()
        }

        /** The latest frame as a bitmap of the screen's size; null before the first. Row by row: a row may be padded,
         *  the last one not (the buffer shorter than rowStride x h). */
        fun frame(): Bitmap? = synchronized(this) {
            val image = latest ?: return null
            val plane = image.planes[0]
            val src = plane.buffer
            val row = w * 4
            val out = java.nio.ByteBuffer.allocate(row * h)
            val line = ByteArray(row)
            for (y in 0 until h) {
                src.position(y * plane.rowStride)
                src.get(line, 0, row)
                out.put(line)
            }
            out.rewind()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(out) }
        }

        /** A frame drawn since [before] frames: up to [ms] waited for. */
        suspend fun next(before: Long, ms: Int) {
            for (i in 0 until ms / 20) { if (frames > before && latest != null) return; delay(20) }
        }

        /** Waits until a frame after [before] stood for [quiet] ms, [most] ms at most (something on it moves). */
        suspend fun settle(before: Long, most: Long, quiet: Long) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            var n = before; var at = t0
            while (true) {
                delay(10)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - t0 >= most) return
                if (frames != n) { n = frames; at = now }
                if (n > before && now - at >= quiet) return
            }
        }

        /** What showed before let go: only a frame drawn from now on is taken. */
        fun forget() = synchronized(this) { latest?.close(); latest = null }

        fun close() {
            runCatching { shown.dismiss() }
            owner.destroy()
            display.release()
            synchronized(this) { latest?.close(); latest = null }
            reader.close()
        }
    }

    private var session: Session? = null
    private var closer: kotlinx.coroutines.Job? = null
    private const val KEEP_MS = 60_000L

    /**
     * [anim]: with the page's animations -- an icon's frames each drawn (cut out, WebP data: URLs) with how long it shows,
     * the moving weather icon not drawn but where and how it moves, for the browser to play (anims: {name: {"rect",
     * "frames", "interval"} or {"rect", "lottie", "speed"}}).
     */
    suspend fun render(context: Context, config: JsonObject, page: String, sheet: Int, edit: Boolean = false, anim: Boolean = false,
               relays: List<Boolean>? = null): Shot? =
        lock.withLock {
            // its background made before it is drawn, which happens on the main thread
            withContext(Dispatchers.IO) {
                runCatching { Orientation.screen(context).let { Design.get(context).behind(obj(config, "display"), it.widthPixels, it.heightPixels) } }
            }
            withContext(Dispatchers.Main) {
                runCatching { draw(context.applicationContext, Ask(config, page, sheet, edit, anim, relays)) }
                    .onFailure { Log.w(TAG, "render", it); session?.close(); session = null }.getOrNull()
            }
        }

    private suspend fun draw(app: Context, ask: Ask): Shot? {
        closer?.cancel()
        // the screen turned since: a display of its new size
        session?.let { old -> Orientation.screen(app).let { if (it.widthPixels != old.w || it.heightPixels != old.h) { old.close(); session = null } } }
        val fresh = session == null
        val s = session ?: Session(app).also { session = it }
        s.parts.clear()
        s.anims.clear()
        s.tick.intValue = 0
        s.forget()
        val before = s.frames
        s.ask.value = ask
        // drawn, its pictures loaded, its animations at their start: the first time longer (the display made, the
        // design's pictures and fonts read), longer on the first generation -- or, for a page that loads nothing of
        // its own, as soon as it stands (no frame more for a moment)
        val slow = android.os.Build.VERSION.SDK_INT < 30
        val most = if (fresh) (if (slow) 1400L else 700L) else (if (slow) 600L else 300L)
        if (standsAtOnce(ask)) s.settle(before, most, if (slow) 100L else 60L) else delay(most)
        // a frame drawn since it was asked for (not the empty one before), 2 s more at most
        s.next(before, 2000)
        val bmp = s.frame()
        val parts = HashMap(s.parts)
        val anims = if (ask.anim && bmp != null) animate(s, bmp) else JsonObject(emptyMap())
        s.ask.value = null
        s.used = System.currentTimeMillis()
        closer = kotlinx.coroutines.MainScope().launch {
            delay(KEEP_MS)
            lock.withLock { if (System.currentTimeMillis() - s.used >= KEEP_MS && session === s) { s.close(); session = null } }
        }
        bmp ?: return null
        // JPEG: packed in a tenth of the time WebP takes (the first generation: 65 ms, not 600), twice the size; not on
        // the main thread, which draws the panel's own screen
        val image = withContext(Dispatchers.Default) {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray().also { bmp.recycle() }
        }
        return Shot(image, s.w, s.h, parts, anims)
    }

    /** The pages drawn whole at once, all they show at hand; the others' covers, pictures, lists and numbers come after. */
    private val AT_ONCE = setOf("buttons", "entities", "cover", "light", "thermostat", "keypad", "weather", "qr", "video")
    private fun standsAtOnce(ask: Ask): Boolean {
        if (ask.page == "home") return true
        val page = (ask.config["pages"] as? JsonArray)?.firstOrNull { str(it as? JsonObject, "id") == ask.page } as? JsonObject ?: return false
        return str(page, "type") in AT_ONCE && str(page, "group").isEmpty() && obj(page, "feed") == null
    }

    /** The animations of what [s] shows ([first]: its first frame): each icon's frames drawn in turn and cut out. */
    private suspend fun animate(s: Session, first: Bitmap): JsonObject {
        val all = HashMap(s.anims)
        val cuts = HashMap<String, MutableList<String>>()
        fun cut(bmp: Bitmap, k: Int) {
            for ((name, a) in all) {
                if (a.frames == 0 || k >= minOf(a.frames, MAX_FRAMES)) continue
                val x = a.rect[0].toInt().coerceIn(0, s.w - 1); val y = a.rect[1].toInt().coerceIn(0, s.h - 1)
                val w = a.rect[2].toInt().coerceIn(1, s.w - x); val h = a.rect[3].toInt().coerceIn(1, s.h - y)
                val part = Bitmap.createBitmap(bmp, x, y, w, h)
                val out = ByteArrayOutputStream()
                @Suppress("DEPRECATION") part.compress(Bitmap.CompressFormat.WEBP, 90, out)
                part.recycle()
                cuts.getOrPut(name) { mutableListOf() }.add("data:image/webp;base64," +
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
            }
        }
        cut(first, 0)
        val most = all.values.maxOfOrNull { minOf(it.frames, MAX_FRAMES) } ?: 0
        for (k in 1 until most) {
            val before = s.frames
            s.tick.intValue = k
            s.next(before, 1000)
            val bmp = s.frame() ?: break
            cut(bmp, k)
            bmp.recycle()
        }
        return kotlinx.serialization.json.buildJsonObject {
            for ((name, a) in all) put(name, kotlinx.serialization.json.buildJsonObject {
                put("rect", kotlinx.serialization.json.buildJsonArray { a.rect.forEach { add(JsonPrimitive(it)) } })
                if (a.lottie.isNotEmpty()) { put("lottie", JsonPrimitive(a.lottie)); put("speed", JsonPrimitive(a.speed)) }
                else {
                    val frames = cuts[name] ?: return@buildJsonObject
                    put("interval", JsonPrimitive(a.interval))
                    put("frames", JsonArray(frames.map { JsonPrimitive(it) }))
                }
            })
        }
    }

    /** What the screen draws (PanelScreen), for one page of [config]: its background, the page, its dots and cross. */
    @androidx.compose.runtime.Composable
    private fun Drawn(ask: Ask, parts: MutableMap<String, FloatArray>, anims: MutableMap<String, Anim>?,
                      tick: androidx.compose.runtime.State<Int>) {
        val config = ask.config; val id = ask.page; val sheet = ask.sheet; val edit = ask.edit
        val context = androidx.compose.ui.platform.LocalContext.current
        val d = remember { Design.get(context) }
        val display = obj(config, "display")
        val background = str(display, "background", d.defaultBackground).let { if (it in d.themes) it else d.defaultBackground }
        val theme = remember(background, display) { d.theme(background).with(display) }
        val lang = d.lang(str(display, "language", "en"))
        val formats = remember(lang, display) {
            Formats(lang, str(display, "date_format", lang.date), str(display, "time_format", "%H:%M"))
        }
        val now = remember { mutableStateOf(ZonedDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES)) }
        val (density, fontScale) = densityNow()
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = constraints.maxWidth; val h = constraints.maxHeight
            val geo = remember(w, h) { Geo(w, h, density, fontScale) }
            val bg = remember(background, str(display, "background_picture", ""), display?.get("background_dim"), w, h) { d.behind(display, w, h) }
            WithGeo(geo, d) {
                if (bg != null) Image(bg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Box(Modifier.fillMaxSize().background(Color.Black))
                val c = remember(config, theme, formats) { Ctx(config, d, theme, formats, now, ScreenItems.states, ScreenItems.info) }
                // its place in the swipe row: the dots, and the start page without a cross
                val row = ((config["swipe"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                    ?.filter { it == "home" || c.page(it) != null }.orEmpty()).ifEmpty { listOf("home") }
                val at = row.indexOf(id)
                CompositionLocalProvider(LocalParts provides parts, LocalPreviewSheet provides sheet, LocalPreviewEdit provides edit,
                                         LocalAnims provides anims, LocalPreviewTick provides anims?.let { tick },
                                         LocalPreviewRelays provides ask.relays, LocalSwipeRow provides row) {
                    Page(c, id, start = at == 0, dots = if (row.size > 1 && at >= 0) at to row.size else null,
                        open = {}, act = { _, _ -> }, relayPressed = { _, _ -> }, close = {}, openMade = {})
                    StickyButtons(c) { _, _ -> }
                }
            }
        }
    }

    /** A lifecycle for the view nobody sees: resumed while it is drawn, destroyed after. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        init {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED }
    }
}
