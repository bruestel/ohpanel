package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The display design the panel's own screen draws with: the ESP32's, from the APK's assets under design/ (the build's
 * copyDesign takes them from where the ESP32's live; the backgrounds at the panel's size come from
 * android/tools/backgrounds.py). Loaded once, off the main thread, before the screen draws.
 */
class Design private constructor(private val context: Context) {
    companion object {
        /** what an own icon's glyph begins with (no font has it: drawn from the own icons' picture) */
        const val OWN = "\u0001"
        private const val TAG = "OHpanel.Design"
        private val json = Json { ignoreUnknownKeys = true }
        @Volatile private var loaded: Design? = null

        /** The design, loaded the first time (call it off the main thread). */
        fun get(context: Context): Design = loaded ?: synchronized(this) {
            loaded ?: run {
                val t0 = android.os.SystemClock.elapsedRealtime()
                Design(context.applicationContext).also { loaded = it; Log.i(TAG, "loaded in ${android.os.SystemClock.elapsedRealtime() - t0} ms") }
            }
        }

        /** Loaded already: the screen can be drawn at once. */
        val ready: Boolean get() = loaded != null

        /**
         * Loaded ahead, while the start screen shows (at the app's start): the design, and the background the
         * configuration has, in the screen's size -- home then comes at once instead of black for a few seconds
         * (the first generation took that long).
         */
        fun preload(context: Context, display: JsonObject?, w: Int, h: Int) {
            Thread {
                runCatching {
                    val d = get(context)
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    d.behind(display, w, h)
                    Log.i(TAG, "background in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                }.onFailure { Log.w(TAG, "preload", it) }
            }.apply { name = "design-preload" }.start()
        }
    }

    private fun read(path: String): JsonObject =
        json.parseToJsonElement(context.assets.open("design/$path").bufferedReader().use { it.readText() }) as JsonObject

    val ubuntu = FontFamily(Font("design/fonts/Ubuntu-R.ttf", context.assets))
    val mdi = FontFamily(Font("design/fonts/mdi.ttf", context.assets))

    /** MDI name -> its glyph in the MDI font (icons.json: the display's code point U+E000+n is MDI's U+F0001+n; from
     *  U+FF00 the ESP32's own icons, which MDI's font has not) */
    private val icons: Map<String, String> = runCatching {
        read("icons.json").mapNotNull { (name, v) ->
            val hex = (v as? JsonPrimitive)?.content ?: return@mapNotNull null
            val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val cp = String(bytes, Charsets.UTF_8).codePointAt(0)
            if (cp !in 0xE000 until 0xFF00) null else name to String(Character.toChars(cp - 0xE000 + 0xF0001))
        }.toMap()
    }.onFailure { Log.e(TAG, "icons.json", it) }.getOrDefault(emptyMap())

    /** An icon's glyph by its MDI name ("mdi:" or not), or an own one's mark (OWN + its name); "" for none. */
    fun glyph(name: String?): String {
        val n = name?.removePrefix("mdi:") ?: return ""
        if (n.startsWith("ohpanel-")) return if (n in ownIndex) OWN + n else ""
        return icons[n] ?: ""
    }

    /** OHpanel's own icons (android/tools/own_icons.py: the ESP32 design's own drawn large, side by side). */
    private val ownSheet: JsonObject? = runCatching { read("own-icons.json") }.getOrNull()
    private val ownIndex: Map<String, Int> = Format.obj(ownSheet, "icons")?.mapValues { (_, v) -> (v as JsonPrimitive).content.toInt() }.orEmpty()
    val ownCell: Int = Format.int(ownSheet, "cell") ?: 96
    private val ownColumns: Int = Format.int(ownSheet, "columns") ?: 16
    val ownPicture: ImageBitmap? by lazy { picture("design/own-icons.png") }

    /** An own icon's place in [ownPicture]: x, y of its cell; null for none. */
    fun ownAt(glyph: String): Pair<Int, Int>? {
        if (!glyph.startsWith(OWN)) return null
        val i = ownIndex[glyph.removePrefix(OWN)] ?: return null
        return (i % ownColumns) * ownCell to (i / ownColumns) * ownCell
    }

    /** The languages (texts.json), by code. */
    private val langs: Map<String, Lang> = runCatching {
        (read("texts.json")["languages"] as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun list(k: String) = (o[k] as? JsonArray)?.map { (it as JsonPrimitive).content }
            val d = Lang("en")
            val code = Format.str(o, "code")
            code to Lang(
                code,
                decimal = Format.str(o, "decimal", ".").firstOrNull() ?: '.',
                group = Format.str(o, "group").firstOrNull(),
                date = Format.str(o, "date", d.date),
                on = Format.str(o, "on", d.on), off = Format.str(o, "off", d.off),
                undefined = Format.str(o, "undefined", d.undefined),
                weekdays = list("weekdays") ?: d.weekdays, weekdaysShort = list("weekdays_short") ?: d.weekdaysShort,
                months = list("months") ?: d.months, monthsShort = list("months_short") ?: d.monthsShort,
                confirmOn = Format.str(o, "confirm_on", d.confirmOn), confirmOff = Format.str(o, "confirm_off", d.confirmOff),
                confirmDo = Format.str(o, "confirm_do", d.confirmDo), confirmYes = Format.str(o, "confirm_yes", d.confirmYes),
                confirmNo = Format.str(o, "confirm_no", d.confirmNo),
                texts = o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap(),
                raw = o,
            )
        }.toMap()
    }.onFailure { Log.e(TAG, "texts.json", it) }.getOrDefault(emptyMap())

    fun lang(code: String): Lang = langs[code] ?: langs["en"] ?: Lang("en")

    /** The backgrounds' themes, by id, and the default one (the manifest). */
    private val manifest = runCatching { read("manifest.json") }.onFailure { Log.e(TAG, "manifest.json", it) }.getOrNull()
    val themes: Map<String, Theme> = (manifest?.get("backgrounds") as? JsonArray)?.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val id = Format.str(o, "id")
        id to Theme.of(id, Format.obj(o, "theme") ?: JsonObject(emptyMap()))
    }?.toMap().orEmpty()
    val defaultBackground: String = Format.str(manifest, "default_background", "aurora")

    fun theme(background: String): Theme = themes[background] ?: themes[defaultBackground] ?: Theme.AURORA

    /** The weather code sets (weather-icons.json). */
    private val weather = runCatching { read("weather-icons.json") }.getOrNull()

    /** A weather condition code of a set as a Meteocons name (Engine::weather_icon); "" without the set. */
    fun weatherIcon(codes: String, code: String?): String {
        val set = Format.obj(weather, codes.ifEmpty { "openweathermap" }) ?: return ""
        val name = Format.str(set, "default")
        if (code == null) return name
        val table = Format.obj(set, "codes")
        return Format.str(table, code).ifEmpty { Format.wholeNumber(code)?.let { Format.str(table, it) } ?: "" }.ifEmpty { name }
    }

    /** openHAB's icons (openhab-icons.json): category -> an MDI name, or state -> MDI name; "=other" another's */
    private val ohIcons: JsonObject = runCatching { Format.obj(read("openhab-icons.json"), "icons") }.getOrNull() ?: JsonObject(emptyMap())

    /**
     * An item's icon in openHAB (its category; its state as openHAB's dynamic icons) as an MDI name, as the ESP32's
     * oh_icon (OhIcons.cpp); "" for one the table has not.
     */
    fun ohIcon(category: String, state: net.bruestel.ohpanel.openhab.ItemState?): String {
        var name = category.lowercase()
        for (mdi in listOf("iconify:mdi:", "if:mdi:", "mdi:")) if (name.startsWith(mdi)) {
            name = name.removePrefix(mdi); return if (glyph(name).isEmpty()) "" else name
        }
        for (p in listOf("oh:classic:", "oh:", "classic:")) if (name.startsWith(p)) name = name.removePrefix(p)
        var entry = ohIcons[name]
        if (entry == null) {
            val family = name.substringBefore('_')
            if (family in listOf("baby", "boy", "girl", "man", "woman", "parents") && family.length < name.length) entry = ohIcons[family]
        }
        (entry as? JsonPrimitive)?.content?.let { if (it.startsWith("=")) entry = ohIcons[it.drop(1)] else return it }
        val table = entry as? JsonObject ?: return (entry as? JsonPrimitive)?.content.orEmpty()
        var key = ""; var value = 0.0; var isNumber = false
        if (state != null && !state.undefined) {
            if (state.numeric != null && state.state != "ON" && state.state != "OFF") { isNumber = true; value = state.numeric }
            else key = state.state.lowercase()
        }
        var plain: String? = null; var below: String? = null; var lowest: String? = null; var highest: String? = null
        var belowAt = Double.NEGATIVE_INFINITY; var lowestAt = Double.POSITIVE_INFINITY; var highestAt = Double.NEGATIVE_INFINITY
        for ((k, v) in table) {
            val icon = (v as? JsonPrimitive)?.content ?: continue
            val at = k.toDoubleOrNull()
            when {
                k.isEmpty() -> plain = icon
                at != null -> {
                    if (isNumber && at <= value && at > belowAt) { below = icon; belowAt = at }
                    if (at < lowestAt) { lowest = icon; lowestAt = at }
                    if (at > highestAt) { highest = icon; highestAt = at }
                }
                !isNumber && key == k -> return icon
            }
        }
        if (!isNumber && lowest != null) {
            if (key == "on" || key == "closed") return highest ?: lowest
            if (key == "off" || key == "open") return lowest
        }
        return below ?: (if (isNumber) lowest else null) ?: plain ?: ""
    }

    private val pictures = HashMap<String, ImageBitmap?>()

    private fun picture(path: String): ImageBitmap? = synchronized(pictures) {
        pictures.getOrPut(path) {
            runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it).asImageBitmap() } }
                .onFailure { Log.w(TAG, "$path: ${it.message}") }.getOrNull()
        }
    }

    /** The weather picture of a Meteocons name, in the background's style (fill, or line-strong on White). */
    fun weatherPicture(name: String, theme: Theme): ImageBitmap? =
        if (name.isEmpty()) null
        else picture("design/${if (theme.weather == "line-strong") "weather-line-strong" else "weather"}/$name.png")
            ?: picture("design/weather/$name.png")

    /** The Meteocons Lottie animations there are (assets design/weather-lottie). */
    private val lotties: Set<String> = runCatching { context.assets.list("design/weather-lottie")?.map { it.removeSuffix(".json") }?.toSet() }.getOrNull().orEmpty()
    fun hasLottie(name: String) = name in lotties

    private val inks = HashMap<ImageBitmap, android.graphics.Rect>()

    /** What a picture draws: the box round its pixels that are not (nearly) transparent (compose.py fit_icon). */
    fun inkOf(pic: ImageBitmap): android.graphics.Rect = synchronized(inks) {
        inks.getOrPut(pic) {
            val w = pic.width; val h = pic.height
            val px = IntArray(w * h).also { pic.asAndroidBitmap().getPixels(it, 0, w, 0, 0, w, h) }
            var l = w; var t = h; var r = -1; var b = -1
            for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > 8) {
                if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            }
            if (r < 0) android.graphics.Rect(0, 0, w, h) else android.graphics.Rect(l, t, r + 1, b + 1)
        }
    }

    /** What is behind the pages: a picture of one's own (display.background_picture, _dim), else the theme's. */
    fun behind(display: JsonObject?, w: Int, h: Int): ImageBitmap? = behind(display, w, h, made = false)

    /** As [behind], but only one of one's own already made: null where it has to be loaded first (off the main thread). */
    fun behindReady(display: JsonObject?, w: Int, h: Int): ImageBitmap? = behind(display, w, h, made = true)

    private fun behind(display: JsonObject?, w: Int, h: Int, made: Boolean): ImageBitmap? {
        val id = Format.str(display, "background", defaultBackground).let { if (it in themes) it else defaultBackground }
        val own = Format.str(display, "background_picture", "")
        val dim = Format.int(display, "background_dim") ?: 0
        if (made && own.isNotEmpty()) return OwnBackground.ready(own, w, h, dim, theme(id).light)
        return OwnBackground.picture(context, own, w, h, dim, theme(id).light) ?: background(id, w, h)
    }

    /** A background at the screen's size: the one made for it, else the nearest made (scaled by the caller). */
    fun background(id: String, w: Int, h: Int): ImageBitmap? {
        val made = runCatching { context.assets.list("design/backgrounds")?.toList() }.getOrNull().orEmpty()
        val mine = made.filter { it.startsWith("$id-") }.ifEmpty { made.filter { it.startsWith("$defaultBackground-") } }
        val exact = mine.firstOrNull { it == "${id}-${w}x${h}.png" }
        val pick = exact ?: mine.minByOrNull { f ->
            val (fw, fh) = f.substringAfterLast('-').removeSuffix(".png").split('x').map { it.toIntOrNull() ?: 1 }
            Math.abs(fw.toDouble() / fh - w.toDouble() / h)
        } ?: return null
        return picture("design/backgrounds/$pick")
    }
}
