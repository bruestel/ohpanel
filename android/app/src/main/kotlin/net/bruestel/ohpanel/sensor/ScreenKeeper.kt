package net.bruestel.ohpanel.sensor

import kotlinx.coroutines.flow.drop
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
import net.bruestel.ohpanel.system.Root
import java.io.File
import java.time.LocalTime

/**
 * The screen driven by OHpanel, as the ESP32 firmware drives its own: bright while in use, dimmed (or off) after a
 * while without a touch, off at night; a touch -- or someone coming close, when chosen and the panel has the sensor --
 * counts as use and brings it to its bright level, also out of the dark. The night's end counts as use too: bright in
 * the morning, dimmed after a while.
 *
 * Driven by OHpanel when `control` is "ohpanel", and without a choice when OHpanel is the panel's interface
 * (PanelMode). Then the eWeLink app's own screen control is held still -- off never, no wake on approach, no automatic
 * brightness. Letting go (`control` "ewelink", or OHpanel beside it) changes nothing there: the eWeLink app's settings
 * are then set as wanted on the page (they are read from it, not kept here).
 *
 * - a touch: the touch controller's input device (chsc_cap_touch), read raw as root: every app, also with the screen
 *   dark
 * - brightness: Android's setting (both of its forms, ScreenSettings), not the eWeLink app's broker -- dimming often
 *   would have it write its settings file each time
 * - off and on: Android's SLEEP and WAKEUP keys
 * - fading: dimming and a change by the light go in steps over half a second; a touch or someone coming close
 *   brightens at once
 * - by the ambient light (auto_brightness): the light sensor's level, once it has held for a few seconds (a hand in
 *   front, someone passing: no flicker), on a log scale from about 10 (dark) to 2000 (daylight; this sensor reads
 *   about 2300 by a window by day) between brightness_dark and brightness_bright; dimmed never above it
 */
class ScreenKeeper(
    private val context: Context,
    private val scope: CoroutineScope,
    val settings: ScreenSettings,
    private val sensors: PanelSensors,
    private val mode: PanelMode,
) {
    companion object {
        private const val TAG = "OHpanel.ScreenKeeper"
        const val OHPANEL = "ohpanel"
        const val EWELINK = "ewelink"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        /** dimming and a change by the light fade over this */
        private const val FADE_MS = 500
    }

    /** off between these times (local) -- or, with `item`, while that Switch item is ON */
    @Serializable
    data class Night(val from: String = "23:00", val to: String = "06:00", val item: String? = null)

    /** the screen on as if touched all the while this item is ON (a Contact: OPEN), at night too: a motion sensor */
    @Serializable
    data class Wake(val item: String = "")

    /** As the ESP32's display.screen, its defaults. */
    @Serializable
    data class Driven(
        /** 1..100, while in use (fixed) */
        val brightness: Int = 85,
        /** while in use by the ambient light instead: from brightness_dark (dark) to brightness_bright (daylight) */
        @SerialName("auto_brightness") val autoBrightness: Boolean = false,
        @SerialName("brightness_dark") val brightnessDark: Int = 20,
        @SerialName("brightness_bright") val brightnessBright: Int = 100,
        /** 0..100 dimmed, 0: off */
        @SerialName("idle_brightness") val idleBrightness: Int = 60,
        /** seconds without a touch until dimmed; 0: never */
        @SerialName("idle_after") val idleAfter: Int = 60,
        /** off between these times (local), null: not off at night */
        val night: Night? = null,
        /** what holds the screen on, null: nothing */
        val wake: Wake? = null,
        /** someone coming close counts as a touch (with a proximity sensor) */
        @SerialName("wake_on_approach") val wakeOnApproach: Boolean = true,
        /**
         * The items kept in step with brightness, idle_brightness and idle_after (a Dimmer or Number; "" none): in
         * the panel's config each such number is {"value", "item"} as the ESP32's (PanelConfig folds them so).
         */
        @SerialName("brightness_item") val brightnessItem: String = "",
        @SerialName("idle_brightness_item") val idleBrightnessItem: String = "",
        @SerialName("idle_after_item") val idleAfterItem: String = "",
    ) {
        /** the items it follows */
        fun items(): List<String> = listOfNotNull(brightnessItem, idleBrightnessItem, idleAfterItem, night?.item, wake?.item).filter { it.isNotEmpty() }
    }

    private val pm = context.getSystemService(PowerManager::class.java)

    @Volatile private var config = Driven()
    @Volatile private var chosen: String? = null
    @Volatile private var lastUse = System.currentTimeMillis()
    @Volatile private var active = false
    /** the night as the last turn saw it: its end counts as use (bright in the morning, dimmed after a while) */
    private var wasNight = false
    /** `wake`'s item as the last turn saw it: idle_after counts from when it goes off */
    private var wasHeld = false
    /** the light level that has held a few seconds; null before the first */
    @Volatile private var settledLux: Int? = null
    private var settleJob: kotlinx.coroutines.Job? = null
    private var fadeJob: kotlinx.coroutines.Job? = null
    private var shownLevel = -1

    /** Who drives the screen: as chosen, else OHpanel when it is the panel's interface. */
    fun control(): String = chosen ?: defaultControl()

    /** Without a choice: OHpanel when it is the panel's interface, else the eWeLink app. */
    fun defaultControl(): String = if (mode.mode == PanelMode.INTERFACE) OHPANEL else EWELINK

    /** Whether the panel has a light sensor (else the brightness by the light is no choice). */
    val hasLight: Boolean get() = sensors.hasLight

    /** Whether the panel has a proximity sensor (else coming close is no choice). */
    val hasProximity: Boolean get() = sensors.hasProximity

    /** OHpanel drives it now. */
    val driving: Boolean get() = active

    /**
     * The page's choice and settings (PanelConfig): seen at once, bright. A number an item changed (`asUse` false)
     * is only taken: the screen as it is with it, no touch counted.
     */
    fun configure(control: String?, driven: Driven, asUse: Boolean = true) {
        chosen = control
        config = driven
        if (asUse) use() else kick.trySend(Unit)
    }

    /** An item's state as openHAB last told it (the night's Switch, what wakes it); set by PanelConfig. */
    @Volatile var stateOf: (String) -> String? = { null }

    /** The night's item or the one that wakes it changed: looked at now. */
    fun switchChanged() { kick.trySend(Unit) }

    /** Wakes the loop: something changed (a touch, the settings). */
    private val kick = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun use() { lastUse = System.currentTimeMillis(); kick.trySend(Unit) }

    /**
     * The voice assistant started (the wake word, the web page): as a touch where OHpanel drives the screen; else
     * the screen at least on, the eWeLink app dimming it as it does.
     */
    fun voiceStarted() {
        if (active) use()
        else if (!pm.isInteractive) Root.run("input keyevent KEYCODE_WAKEUP")
    }

    fun start() {
        scope.launch(Dispatchers.IO) { runCatching { settings.allowWriting() } }
        scope.launch(Dispatchers.IO) { while (true) { runCatching { followTouch() }.onFailure { Log.w(TAG, "touch", it) }; delay(5000) } }
        scope.launch {
            var near = false
            var lux: Int? = null
            sensors.flow.collect { st ->
                val now = st.near == true
                if (now && !near && config.wakeOnApproach && sensors.hasProximity) use()
                near = now
                // the light, once it has held 3 s
                if (st.lux != null && st.lux != lux) {
                    lux = st.lux
                    val l = st.lux
                    settleJob?.cancel()
                    settleJob = scope.launch {
                        delay(if (settledLux == null) 0 else 3000)
                        settledLux = l
                        if (config.autoBrightness) kick.trySend(Unit)
                    }
                }
            }
        }
        // a video that is watched: bright until it ends, then as after a touch
        scope.launch { net.bruestel.ohpanel.screen.VideoPlayback.watched.drop(1).collect { use() } }
        // no polling: each turn sets the screen and sleeps until its next change is due (dimmed, night begins or
        // ends) or something wakes it (a touch, the settings); a minute at most, to check who drives
        scope.launch(Dispatchers.IO) {
            while (true) {
                val wait = runCatching { tick() }.getOrElse { Log.w(TAG, "tick", it); 5000L }
                kotlinx.coroutines.withTimeoutOrNull(wait.coerceIn(50L, 60_000L)) { kick.receive() }
            }
        }
    }

    /**
     * The touch controller's events: any is a touch. Read raw (`cat` of its device, input_event structs as they come):
     * `getevent` buffers its text into the pipe, the touch seen late.
     */
    private fun followTouch() {
        val dev = touchDevice() ?: run { Log.w(TAG, "no touch screen found"); return }
        val p = Root.start("exec cat $dev", errors = false)
        try {
            val buf = ByteArray(4096)
            var last = 0L
            val input = p.inputStream
            while (true) {
                if (input.read(buf) < 0) break
                val now = System.currentTimeMillis()
                if (now - last > 150) {   // a touch is many events
                    last = now
                    use()
                    net.bruestel.ohpanel.voice.VoiceAssistant.touched()
                }
            }
        } finally { p.destroy() }
    }

    private fun touchDevice(): String? = File("/sys/class/input").listFiles()?.sortedBy { it.name }?.firstNotNullOfOrNull { d ->
        val name = runCatching { File(d, "name").readText().trim() }.getOrNull() ?: return@firstNotNullOfOrNull null
        if (!name.contains("touch", ignoreCase = true)) return@firstNotNullOfOrNull null
        d.listFiles()?.firstOrNull { it.name.startsWith("event") }?.let { "/dev/input/${it.name}" }
    }

    /** Sets the screen as it is to be now; the ms until that changes by itself. */
    private fun tick(): Long {
        val drive = control() == OHPANEL
        if (drive != active) { if (drive) takeOver() else letGo() }
        if (!active) return 60_000
        val c = config
        val night = atNight(c.night)
        if (wasNight && !night) { Log.i(TAG, "the night is over"); lastUse = System.currentTimeMillis() }
        wasNight = night
        // as the ESP32's Engine::screen_tick: its change either way counts as a touch, while on it is never idle
        val held = heldOn(c.wake)
        if (held != wasHeld) {
            Log.i(TAG, "${c.wake?.item ?: "no item"} ${if (held) "holds the screen on" else "lets the screen go"}")
            lastUse = System.currentTimeMillis()
        }
        wasHeld = held
        val now = System.currentTimeMillis()
        // at night it goes off after a while also when it is never dimmed by day (a minute then)
        val after = if (c.idleAfter > 0) c.idleAfter else if (night) 60 else 0
        val dimAt = if (after > 0) lastUse + after * 1000L else Long.MAX_VALUE
        val watched = held || net.bruestel.ohpanel.screen.VideoPlayback.watched.value
        val idle = now >= dimAt && !watched
        val inUse = inUseLevel(c)
        val level = when {
            !idle -> inUse
            night -> 0
            c.idleBrightness == 0 -> 0
            else -> minOf(c.idleBrightness, inUse)
        }
        if (level == 0) {
            if (pm.isInteractive) { Log.i(TAG, "off"); Root.run("input keyevent KEYCODE_SLEEP") }
            shownLevel = 0
        } else {
            if (!pm.isInteractive) { Log.i(TAG, "on"); Root.run("input keyevent KEYCODE_WAKEUP") }
            // by the light: a change of a few points is left (no creeping)
            val small = c.autoBrightness && shownLevel > 0 && kotlin.math.abs(level - shownLevel) < 4
            val want = if (small) shownLevel else level
            val android = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            if (want != shownLevel || (fadeJob?.isActive != true && android != ScreenSettings.toAndroid(want))) {
                // brighter because of a touch or someone coming close: at once; else (dimming, the light) faded
                val touched = want > shownLevel && System.currentTimeMillis() - lastUse < 2000
                Log.i(TAG, "brightness $want %" + (if (c.autoBrightness) " (light ${settledLux})" else "") + if (touched) " at once" else "")
                fadeTo(want, if (touched || shownLevel <= 0) 0 else FADE_MS)
                shownLevel = want
            }
        }
        // next: dimmed, or the night beginning or ending
        val untilDim = if (idle || watched) Long.MAX_VALUE else dimAt - now
        return minOf(untilDim, msToNightChange(c.night))
    }

    /** To `level` (1..100) over `ms`, in steps of about 40 ms; a fade running is replaced. */
    private fun fadeTo(level: Int, ms: Int) {
        fadeJob?.cancel()
        val to = ScreenSettings.toAndroid(level)
        val from = settings.androidBrightness().takeIf { it > 0 } ?: to
        if (ms <= 0 || from == to) { settings.setAndroidBrightness(level); return }
        fadeJob = scope.launch(Dispatchers.IO) {
            val steps = (ms / 40).coerceAtLeast(1)
            for (i in 1 until steps) {
                settings.stepAndroidBrightness(from + (to - from) * i / steps)
                delay(ms.toLong() / steps)
            }
            settings.setAndroidBrightness(level)
        }
    }

    /** The brightness while in use: fixed, or by the light (log scale, 10 to 2000). */
    private fun inUseLevel(c: Driven): Int {
        if (!c.autoBrightness || !sensors.hasLight) return c.brightness
        val lux = settledLux ?: return c.brightnessBright
        val lo = kotlin.math.ln(10.0)
        val hi = kotlin.math.ln(2000.0)
        val t = ((kotlin.math.ln(maxOf(lux, 1).toDouble()) - lo) / (hi - lo)).coerceIn(0.0, 1.0)
        return (c.brightnessDark + t * (c.brightnessBright - c.brightnessDark)).roundToIntSafe().coerceIn(1, 100)
    }

    private fun Double.roundToIntSafe(): Int = Math.round(this).toInt()

    private fun msToNightChange(n: Night?): Long {
        if (n == null || n.item != null) return Long.MAX_VALUE   // an item's: told as it changes
        val from = runCatching { LocalTime.parse(n.from) }.getOrNull() ?: return Long.MAX_VALUE
        val to = runCatching { LocalTime.parse(n.to) }.getOrNull() ?: return Long.MAX_VALUE
        val now = LocalTime.now()
        fun until(t: LocalTime): Long {
            val d = java.time.Duration.between(now, t).toMillis()
            return if (d <= 0) d + 86_400_000 else d
        }
        return minOf(until(from), until(to)) + 500
    }

    private fun heldOn(w: Wake?): Boolean = !w?.item.isNullOrEmpty() && stateOf(w!!.item).let { it == "ON" || it == "OPEN" }

    private fun atNight(n: Night?): Boolean {
        if (n == null) return false
        if (n.item != null) return n.item.isNotEmpty() && stateOf(n.item) == "ON"
        val from = runCatching { LocalTime.parse(n.from) }.getOrNull() ?: return false
        val to = runCatching { LocalTime.parse(n.to) }.getOrNull() ?: return false
        val now = LocalTime.now()
        return if (from <= to) now >= from && now < to else now >= from || now < to
    }

    /** The eWeLink app's control held still: off never, no wake on approach, no automatic brightness. */
    private fun takeOver() {
        val now = settings.read()
        val held = ScreenSettings.Screen(now.brightness, autoBrightness = false, wakeOnApproach = false, offAfter = ScreenSettings.NEVER)
        if (now != held) settings.set(held)?.let { Log.w(TAG, "holding the eWeLink app's screen control: $it"); return }
        Log.i(TAG, "OHpanel drives the screen")
        active = true
        shownLevel = -1
        use()
    }

    /** OHpanel lets go: the eWeLink app's settings stay as they are (set on the page as wanted). */
    private fun letGo() {
        active = false
        Log.i(TAG, "the eWeLink app drives the screen again")
        if (!pm.isInteractive) Root.run("input keyevent KEYCODE_WAKEUP")
    }
}
