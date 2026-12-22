package net.bruestel.ohpanel.sensor

import android.content.Context
import android.provider.Settings
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.bruestel.ohpanel.device.nspanelpro.EwelinkBus
import net.bruestel.ohpanel.device.nspanelpro.EwelinkConfig
import net.bruestel.ohpanel.system.Root

/**
 * The screen's settings, where they live: the eWeLink app keeps and applies them (LOCAL_SETTING_DISPLAY_INFO in its
 * settings file; it changes them from its own menu too), Android the time until the screen goes off. So they are read
 * from there each time and set there -- not kept by OHpanel (the Panel page's display.screen, as the ESP32's):
 *
 * - brightness (1..100) and the automatic brightness: on the eWeLink app's broker (EwelinkBus: screen_brightness,
 *   auto_brightness_state); it sets Android's brightness and keeps its own. Android 11 keeps the brightness twice
 *   (screen_brightness, 0..255, and screen_brightness_float); once a change left the float behind (the screen stayed
 *   brighter): after a change they are compared and the float set to the integer's, as Android maps it
 * - wake on approach (the proximity sensor): the eWeLink app's (proximity_wake)
 * - off after: Android's screen_off_timeout; the eWeLink app follows it (its autoLockTime, tried)
 */
class ScreenSettings(private val context: Context, private val bus: EwelinkBus) {
    companion object {
        private const val TAG = "OHpanel.Screen"
        private const val KEY = "LOCAL_SETTING_DISPLAY_INFO"
        /** the eWeLink app's choices, seconds; NEVER: Android's "never" */
        const val NEVER = 2147483
        val OFF_AFTER = listOf(15, 30, 60, 120, 300, 600, 1800, NEVER)
        private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

        /** 1..100 to Android's 0..255, as the eWeLink app maps it (seen: 45 -> 120, 46 -> 123, 55 -> 145, 60 -> 157) */
        fun toAndroid(pct: Int): Int = if (pct <= 0) 0 else Math.round(10 + pct * 2.45f).coerceIn(1, 255)
    }

    @Serializable
    data class Screen(
        /** 1..100 */
        val brightness: Int,
        @SerialName("auto_brightness") val autoBrightness: Boolean,
        @SerialName("wake_on_approach") val wakeOnApproach: Boolean,
        /** seconds; NEVER for never */
        @SerialName("off_after") val offAfter: Int,
    )

    fun read(): Screen {
        val info = EwelinkConfig.read()?.let { EwelinkConfig.string(it, KEY) }
            ?.let { runCatching { lenient.parseToJsonElement(it).jsonObject }.getOrNull() }
        val cr = context.contentResolver
        val androidPct = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255 }.getOrDefault(50)
        return Screen(
            brightness = info?.get("brightness")?.jsonPrimitive?.intOrNull ?: androidPct,
            autoBrightness = info?.get("useAutomatic")?.jsonPrimitive?.booleanOrNull
                ?: (Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1),
            wakeOnApproach = info?.get("useProximityWake")?.jsonPrimitive?.booleanOrNull ?: true,
            offAfter = (Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 300_000) / 1000).let { if (it >= NEVER) NEVER else it },
        )
    }

    /** What differs from now is set; null when done, else why not. */
    fun set(want: Screen): String? {
        if (want.brightness !in 1..100) return "brightness: 1 to 100"
        if (want.offAfter !in OFF_AFTER) return "off_after: one of ${OFF_AFTER.joinToString(", ")}"
        val now = read()
        val update = buildList {
            if (want.brightness != now.brightness) add("\"screen_brightness\":${want.brightness}")
            if (want.autoBrightness != now.autoBrightness) add("\"auto_brightness_state\":\"${if (want.autoBrightness) "on" else "off"}\"")
            if (want.wakeOnApproach != now.wakeOnApproach) add("\"proximity_wake\":\"${if (want.wakeOnApproach) "on" else "off"}\"")
        }
        if (update.isNotEmpty()) {
            Log.i(TAG, "eWeLink: $update")
            bus.update("{${update.joinToString(",")}}")?.let { return it }
            if (want.brightness != now.brightness) syncBrightness()
        }
        if (want.offAfter != now.offAfter) {
            val ms = if (want.offAfter == NEVER) Int.MAX_VALUE else want.offAfter * 1000
            val r = Root.run("settings put system screen_off_timeout $ms")
            if (!r.ok) return "setting the screen's time failed: ${r.output.take(200)}"
        }
        return null
    }

    /**
     * Android's brightness set directly (ScreenKeeper's levels, often): 1..100 as the eWeLink app maps it. Through
     * Android's API (WRITE_SETTINGS, given at the start: at once, no `settings` program started); its float form
     * follows by itself, should it not: set as root a moment later.
     */
    fun setAndroidBrightness(pct: Int) {
        val n = toAndroid(pct)
        val direct = runCatching { Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, n) }.isSuccess
        if (!direct) Root.run("settings put system screen_brightness $n")
        Thread { syncBrightness() }.start()
    }

    /** Android's brightness 0..255 as it is now. */
    fun androidBrightness(): Int = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)

    /** One step of a fade: Android's brightness (0..255) through its API only, nothing checked after. */
    fun stepAndroidBrightness(n: Int) {
        runCatching { Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, n) }
    }

    /** OHpanel may write Android's settings itself (WRITE_SETTINGS, an app op the user grants; here as root). */
    fun allowWriting() {
        if (Settings.System.canWrite(context)) return
        Root.run("appops set ${context.packageName} WRITE_SETTINGS allow")
        Log.i(TAG, "WRITE_SETTINGS: ${Settings.System.canWrite(context)}")
    }

    /** The float brightness to the integer's, should a change have left it behind. */
    private fun syncBrightness() {
        Thread.sleep(800)
        val cr = context.contentResolver
        val int = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull() ?: return
        val float = runCatching { Settings.System.getFloat(cr, "screen_brightness_float") }.getOrNull() ?: return
        val want = (int - 1).coerceAtLeast(0) / 254f      // as Android 11 maps 1..255 to 0..1
        if (kotlin.math.abs(float - want) > 0.01f) {
            Log.w(TAG, "brightness $int, its float $float left behind: set to $want")
            Root.run("settings put system screen_brightness_float $want")
        }
    }
}
