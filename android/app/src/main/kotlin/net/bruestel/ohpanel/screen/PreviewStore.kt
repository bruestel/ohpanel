package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.BuildConfig
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import net.bruestel.ohpanel.system.Orientation
import net.bruestel.ohpanel.system.SelfCompile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The web interface's pictures the panel keeps (in its cache folder), so they are there at once:
 *
 * - the home buttons' looks ([style], home.relay_style), drawn with example buttons (a light off, a radio on, in the
 *   panel's language) -- they depend on the background, the buttons' height and the screen alone, not on what is
 *   configured, and are drawn once, ahead of being asked for ([warm]);
 * - every page as last drawn with the saved configuration ([last]): shown until the panel has drawn it anew.
 */
class PreviewStore(private val context: Context) {
    companion object {
        private const val TAG = "OHpanel.PreviewStore"
        /** home.relay_style's, as the web interface offers them ("none": no picture) */
        val STYLES = listOf("glass", "stacked", "framed", "pills", "tiles", "switches", "gradient", "gradient_info", "fill",
            "outline", "round", "neon", "app_icon", "dock", "ring", "label")
        private const val STYLES_KEPT = 128      // eight backgrounds, heights or ways to turn the screen
        private const val PAGES_KEPT = 60
        private const val PAGE_WRITE_MS = 600_000L   // the open editor asks every few seconds: written no more often
        private const val IDLE_MS = 30_000L

        /** The example buttons' names by display.language. */
        internal val NAMES = mapOf(
            "en" to ("Light" to "Radio"), "de" to ("Licht" to "Radio"), "fr" to ("Lumière" to "Radio"),
            "es" to ("Luz" to "Radio"), "it" to ("Luce" to "Radio"), "nl" to ("Licht" to "Radio"),
            "pt" to ("Luz" to "Rádio"), "da" to ("Lys" to "Radio"), "sv" to ("Ljus" to "Radio"),
            "nb" to ("Lys" to "Radio"), "fi" to ("Valo" to "Radio"), "bg" to ("Светлина" to "Радио"),
            "cs" to ("Světlo" to "Rádio"), "el" to ("Φως" to "Ράδιο"), "et" to ("Valgus" to "Raadio"),
            "ga" to ("Solas" to "Raidió"), "hr" to ("Svjetlo" to "Radio"), "hu" to ("Lámpa" to "Rádió"),
            "lt" to ("Šviesa" to "Radijas"), "lv" to ("Gaisma" to "Radio"), "mt" to ("Dawl" to "Radju"),
            "pl" to ("Światło" to "Radio"), "ro" to ("Lumină" to "Radio"), "sk" to ("Svetlo" to "Rádio"),
            "sl" to ("Luč" to "Radio"), "uk" to ("Світло" to "Радіо"),
        )

        /** What a look's picture is drawn with: the example buttons, and of [config] only what changes how they look. */
        internal fun sample(config: JsonObject, style: String): JsonObject {
            val display = obj(config, "display"); val home = obj(config, "home")
            val (light, radio) = NAMES[str(display, "language", "en")] ?: NAMES.getValue("en")
            return buildJsonObject {
                put("version", 1)
                put("display", buildJsonObject { for (k in listOf("background", "background_picture", "background_dim", "theme", "language")) display?.get(k)?.let { put(k, it) } })
                put("home", buildJsonObject {
                    for (k in listOf("relay_height", "relays_on")) home?.get(k)?.let { put(k, it) }
                    put("relay_style", style)
                    put("relays", buildJsonArray {
                        for ((name, icon) in listOf(light to "lightbulb", radio to "radio")) add(buildJsonObject {
                            put("label", name); put("icon", icon)
                            put("info", buildJsonObject { put("sample", "42 W") })   // gradient_info's value, without an item
                        })
                    })
                })
            }
        }

        /** All kept gone (the factory reset): what they show is one's own, a background picture too. */
        fun clear(context: Context): Boolean =
            listOf("preview-styles", "preview-pages").map { File(context.cacheDir, it).deleteRecursively() }.all { it }

        /** Whether two configurations draw alike: but for the screen's own numbers, which change by themselves. */
        internal fun drawsAlike(a: JsonObject, b: JsonObject): Boolean {
            fun plain(c: JsonObject) = JsonObject(c + ("display" to JsonObject(obj(c, "display").orEmpty() - "screen")))
            return plain(a) == plain(b)
        }

        /** A drawing as the API answers it. */
        fun answer(shot: Preview.Shot): JsonObject = buildJsonObject {
            put("width", shot.width); put("height", shot.height)
            put("image", url(shot.image, "jpeg"))
            put("parts", buildJsonObject {
                shot.parts.forEach { (k, v) -> put(k, JsonArray(v.map { JsonPrimitive(Math.round(it * 10) / 10.0) })) }
            })
            put("anims", shot.anims)
        }

        private fun url(image: ByteArray, type: String = "webp") = "data:image/$type;base64," + Base64.encodeToString(image, Base64.NO_WRAP)
    }

    private val styles = File(context.cacheDir, "preview-styles")
    private val pages = File(context.cacheDir, "preview-pages")
    private val written = ConcurrentHashMap<String, Long>()
    private val turned = MutableStateFlow(0)

    private fun screen() = Orientation.screen(context).let { "${it.widthPixels}x${it.heightPixels}" }

    private fun file(dir: File, key: String, type: String) = File(dir,
        MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + type)

    /** Whole or not at all, the oldest beyond [keep] deleted. */
    private fun write(f: File, bytes: ByteArray, keep: Int) = runCatching {
        f.parentFile!!.mkdirs()
        val part = File(f.path + ".part")
        part.writeBytes(bytes)
        check(part.renameTo(f)) { "not renamed" }
        f.parentFile!!.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }.drop(keep).forEach { it.delete() }
    }.onFailure { Log.w(TAG, "${f.name}: ${it.message}") }

    // ------------------------------------------------------------ the buttons' looks

    /** The build in the key: its look may be drawn otherwise by another. */
    private fun styleFile(sample: JsonObject) = file(styles, "${BuildConfig.VERSION_CODE}|${build}|${screen()}|$sample", ".webp")
    private val build by lazy { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }

    private fun kept(config: JsonObject, style: String): ByteArray? = styleFile(sample(config, style)).takeIf { it.isFile }
        ?.let { f -> runCatching { f.readBytes().also { f.setLastModified(System.currentTimeMillis()) } }.getOrNull() }

    /** The looks there are pictures of already, for [config]: {style: data: URL}. */
    fun stylesKept(config: JsonObject): JsonObject = buildJsonObject {
        for (s in STYLES) kept(config, s)?.let { put(s, url(it)) }
    }

    /** A look's picture as a data: URL, drawn where it is not kept; null: could not be drawn. */
    suspend fun style(config: JsonObject, style: String): String? = (kept(config, style) ?: drawStyle(config, style))?.let { url(it) }

    /** Home's bottom, from a little above its buttons down. */
    private suspend fun drawStyle(config: JsonObject, style: String): ByteArray? {
        val sample = sample(config, style)
        val f = styleFile(sample)
        val shot = Preview.render(context, sample, "home", 0, relays = listOf(false, true)) ?: return null
        val tops = shot.parts.filterKeys { it.startsWith("relay:") }.values.map { it[1] }
        if (tops.isEmpty()) return null
        val whole = BitmapFactory.decodeByteArray(shot.image, 0, shot.image.size) ?: return null
        val top = (tops.min() - shot.height * 0.03f).toInt().coerceIn(0, whole.height - 1)
        val cut = Bitmap.createBitmap(whole, 0, top, whole.width, whole.height - top)
        val out = ByteArrayOutputStream()
        @Suppress("DEPRECATION") cut.compress(Bitmap.CompressFormat.WEBP, 85, out)
        if (cut !== whole) cut.recycle()
        whole.recycle()
        return out.toByteArray().also { write(f, it, STYLES_KEPT) }
    }

    /**
     * Draws the looks ahead: once the panel has settled after its start (the eWeLink app, openHAB and the page itself
     * start then), and after a change of what they depend on; one at a time, only while nobody touches the panel.
     */
    fun warm(scope: CoroutineScope, config: kotlinx.coroutines.flow.StateFlow<JsonObject>) {
        val started = System.currentTimeMillis()
        val settle = if (android.os.Build.VERSION.SDK_INT < 30) 120_000L else 60_000L
        scope.launch {
            config.combine(turned) { c, _ -> c }.collectLatest { c ->
                if (c.isEmpty()) return@collectLatest
                SelfCompile.awaitClear()   // after an update: first that, it starts the app anew
                delay(maxOf(10_000L, started + settle - System.currentTimeMillis()))
                var drawn = 0
                for (s in STYLES) {
                    if (kept(c, s) != null) continue
                    while (System.currentTimeMillis() - ScreenItems.touchedAt < IDLE_MS) delay(5_000)
                    if (runCatching { drawStyle(c, s) }.getOrNull() != null) drawn++
                    delay(1_500)
                }
                if (drawn > 0) Log.i(TAG, "$drawn of the buttons' looks drawn ahead")
            }
        }
    }

    /** The screen turned: the looks at its new size. */
    fun turned() { turned.value++ }

    // ------------------------------------------------------------ the pages as last drawn

    private fun pageFile(page: String, sheet: Int, anim: Boolean) = file(pages, "${screen()}|$page|$sheet|$anim", ".json")

    /** Kept where it was drawn with the configuration saved ([saved]), not with one being edited. */
    fun keep(config: JsonObject, saved: JsonObject, page: String, sheet: Int, anim: Boolean, answer: JsonObject) {
        if (!drawsAlike(config, saved)) return
        val f = pageFile(page, sheet, anim)
        val now = System.currentTimeMillis()
        if (f.isFile && now - (written[f.name] ?: 0) < PAGE_WRITE_MS) return
        written[f.name] = now
        write(f, answer.toString().toByteArray(), PAGES_KEPT)
    }

    /** A page as last drawn, null if never at this size. */
    fun last(page: String, sheet: Int, anim: Boolean): JsonElement? = pageFile(page, sheet, anim).takeIf { it.isFile }
        ?.let { f -> runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull() }
}
