package net.bruestel.ohpanel.device.nspanelpro

import net.bruestel.ohpanel.system.Orientation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.R
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The eWeLink app's start screen in OHpanel's look: its background black with OHpanel's logo, so the moment
 * after a start, before eWeLink brings OHpanel up (as its Home App), looks like OHpanel: the logo where
 * OHpanel's own screen has it, so it stays put as OHpanel comes up and only the lines below it appear.
 * Its layout is the empty one (layout12), else eWeLink draws its widgets over it; the image without blur.
 *
 * Set as eWeLink's web interface sets a background: POST /theme/upload_main_bkim on its server (8081, no
 * login), {"data": "{\"data\": <PNG, base64>, \"isBlur\": false, \"fileName\": ...}", sequence, deviceid,
 * selfApikey, iv, encrypt: false}. eWeLink shows it only with its theme "diy" (SCREEN_THEME_KEY; its web
 * interface sets that over its WebSocket, behind its login), so that is set in its settings file -- eWeLink
 * restarted for it (EwelinkConfig). Its file name (MAIN_SCREEN_DIY_BKIMAGE_ORIGINAL_FILE_NAME) and the theme
 * tell whether OHpanel's is in use: switched on, it is set again when it is not (eWeLink reset, or another
 * chosen there) -- the layout (its "theme" key) and the blur too. Switched off, the image goes and the theme
 * and the layout from before come back, eWeLink restarted. Switched with the mode (PanelMode, PanelSetup).
 */
class EwelinkStartScreen(private val context: Context, private val mode: PanelMode) {
    companion object {
        private const val TAG = "OHpanel.StartScreen"
        // a new look gets a new name: one that is not in use is set again (apply)
        private const val FILE_NAME = "ohpanel-start-screen-7.png"   // a new number: the image made anew (the screen's own size)
        private const val KEY_ID = "MAIN_SCREEN_DIY_BKIMAGE_ID"
        private const val KEY_NAME = "MAIN_SCREEN_DIY_BKIMAGE_ORIGINAL_FILE_NAME"
        private const val KEY_THEME = "SCREEN_THEME_KEY"
        private const val DIY = "diy"
        private const val KEY_LAYOUT = "theme"
        private const val EMPTY_LAYOUT = "layout12"
        private const val KEY_BLUR = "DIY_IMAGE_BLUR_LOCAL_STROAGE_KEY"
        private const val UPLOAD = "http://127.0.0.1:8081/theme/upload_main_bkim"
    }

    @Serializable
    data class State(
        /** switched on in OHpanel */
        val enabled: Boolean,
        /** OHpanel's background is the one eWeLink uses */
        val active: Boolean,
    )

    private val prefs = context.getSharedPreferences("ewelink", Context.MODE_PRIVATE)

    /** As PanelMode has it: never while the mode is unset. */
    val enabled: Boolean get() = mode.managed && mode.startScreen

    fun state() = State(enabled, active())

    private fun active(): Boolean {
        val xml = EwelinkConfig.read() ?: return false
        return EwelinkConfig.string(xml, KEY_NAME) == FILE_NAME && theme(xml) == DIY &&
            EwelinkConfig.string(xml, KEY_LAYOUT) == EMPTY_LAYOUT && EwelinkConfig.boolean(xml, KEY_BLUR) != true
    }

    private fun theme(xml: String) = EwelinkConfig.string(xml, KEY_THEME)?.trim('"')

    /**
     * What the eWeLink app's settings need for it as chosen (PanelSetup puts them, one restart with the rest):
     * on, the image uploaded first where it is not in use or blurred, then theme and layout; off, OHpanel's image
     * out and the theme and layout from before back. Nothing while the mode is unset. Throws why not.
     */
    fun changes(): Map<String, Any?> {
        if (!mode.managed) return emptyMap()
        val xml = EwelinkConfig.read() ?: return emptyMap()
        return if (enabled) on(xml) else off(xml)
    }

    private fun on(xml: String): Map<String, Any?> {
        // the image (again) -- also to have it without blur: the upload sets that, eWeLink takes it at once -- and where
        // it was made for the screen turned otherwise (turned in the eWeLink app, or that did not answer then)
        if (EwelinkConfig.string(xml, KEY_NAME) != FILE_NAME || EwelinkConfig.boolean(xml, KEY_BLUR) == true ||
            prefs.getString("image_size", null) != size()) {
            upload()?.let { throw IllegalStateException(it) }
        }
        val change = mutableMapOf<String, Any?>()
        val theme = theme(xml)
        if (theme != DIY) {
            // the theme to come back to when switched off (none: eWeLink's default)
            prefs.edit().putString("theme_before", theme ?: "").commit()
            change[KEY_THEME] = DIY
        }
        val layout = EwelinkConfig.string(xml, KEY_LAYOUT)
        if (layout != EMPTY_LAYOUT) {
            prefs.edit().putString("layout_before", layout ?: "").commit()
            change[KEY_LAYOUT] = EMPTY_LAYOUT
        }
        if (change.isNotEmpty()) Log.i(TAG, "eWeLink: $change (theme was $theme, layout $layout)")
        return change
    }

    private fun off(xml: String): Map<String, Any?> {
        if (EwelinkConfig.string(xml, KEY_NAME) != FILE_NAME) return emptyMap()
        val before = prefs.getString("theme_before", "")!!.ifEmpty { null }
        val layoutBefore = prefs.getString("layout_before", null)
        Log.i(TAG, "removing OHpanel's start screen")
        return buildMap {
            put(KEY_ID, null); put(KEY_NAME, null)
            if (theme(xml) == DIY) put(KEY_THEME, before)
            // the layout from before, if OHpanel set the empty one (left as it is when chosen in eWeLink since)
            if (layoutBefore != null && EwelinkConfig.string(xml, KEY_LAYOUT) == EMPTY_LAYOUT) put(KEY_LAYOUT, layoutBefore.ifEmpty { null })
        }
    }

    /** After the eWeLink app took `change`: removed, what came back is forgotten. */
    fun changed(change: Map<String, Any?>) {
        if (change.containsKey(KEY_NAME) && change[KEY_NAME] == null) prefs.edit().remove("theme_before").remove("layout_before").commit()
    }

    /** The screen turned (Orientation): the image, made at the screen's size, made and set anew where it is in use. */
    fun turned() {
        if (enabled && active()) upload()?.let { Log.w(TAG, "after the screen turned: $it") }
    }

    private fun size() = Orientation.screen(context).let { "${it.widthPixels}x${it.heightPixels}" }

    private fun upload(): String? = runCatching {
        val size = size()
        val png = Base64.encodeToString(render(), Base64.NO_WRAP)
        val inner = buildJsonObject { put("data", png); put("isBlur", false); put("fileName", FILE_NAME) }.toString()
        val body = buildJsonObject {
            put("data", inner)
            put("sequence", System.currentTimeMillis().toString())
            put("deviceid", "ohpanel")
            put("selfApikey", "ohpanel")
            put("iv", "")
            put("encrypt", false)
        }.toString().toByteArray()
        val c = URL(UPLOAD).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 3000
        c.readTimeout = 10000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body) }
        val code = c.responseCode
        val answer = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        Log.i(TAG, "start screen set: HTTP $code $answer")
        if (code == 200) prefs.edit().putString("image_size", size).commit()
        if (code == 200) null else "the eWeLink app answered HTTP $code: ${answer.take(200)}"
    }.getOrElse { "the eWeLink app is not reachable (${it.message})" }

    /**
     * Black, OHpanel's logo where its own screen has it: the screen's size as it is shown (the Gen2's 480×480, the
     * first generation's 1334×750 turned), the logo in its dp across the middle, LOGO_TOP down.
     */
    fun render(): ByteArray {
        val dm = Orientation.screen(context)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        val logo = context.getDrawable(R.drawable.logo)!!
        val w = (net.bruestel.ohpanel.LOGO_W * dm.density).toInt(); val h = (net.bruestel.ohpanel.LOGO_H * dm.density).toInt()
        val left = (dm.widthPixels - w) / 2; val top = (net.bruestel.ohpanel.LOGO_TOP * dm.density).toInt()
        logo.setBounds(left, top, left + w, top + h)
        logo.draw(canvas)
        return ByteArrayOutputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
    }
}
