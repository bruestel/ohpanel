package net.bruestel.ohpanel.sensor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.math.roundToInt

/**
 * What the panel senses and how its screen is, followed as it changes:
 *
 * - proximity: the sensor in front ("proximity", near or far) -- someone close to the screen; no motion sensor (PIR).
 *   Its driver reports 1 for near and 0 for far, the other way round from Android's rule
 * - light: the light sensor ("lightsensor-level") in lux, about (LightScale: Android tells the chip's bare count)
 * - screen: on or off (Android's interactive state) and its brightness (the backlight, 0..255 as a percentage)
 *
 * Read through Android itself (no root, no eWeLink app): the eWeLink app listens to the proximity sensor too (to wake
 * the screen), the light sensor only with its automatic brightness on -- OHpanel switching it on here changes nothing
 * for it. A small change of the light (under 10 %, or two tenths of a lux) counts as none, so the page is not woken by noise.
 */
class PanelSensors(private val context: Context) : SensorEventListener {
    companion object {
        private const val TAG = "OHpanel.Sensors"
        private const val BACKLIGHT = "/sys/class/backlight/backlight"
    }

    @Serializable
    data class State(
        /** someone close to the screen; null without the sensor */
        val near: Boolean?,
        /** lux, about; null without the sensor or before its first reading */
        val lux: Double?,
        @SerialName("screen_on") val screenOn: Boolean,
        /** the backlight, 0..100 */
        @SerialName("brightness_pct") val brightnessPct: Int?,
        /** Android's automatic brightness */
        @SerialName("auto_brightness") val autoBrightness: Boolean,
        /** after how long without a touch the screen goes off (Android's), seconds */
        @SerialName("off_after_s") val offAfterS: Int?,
        val version: Long,
    )

    private val sm = context.getSystemService(SensorManager::class.java)
    private val pm = context.getSystemService(PowerManager::class.java)
    private val proximity: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val light: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
    /** its own thread: the sensors' events, the broadcasts, the reads -- not the app's main (UI) thread */
    private val main = Handler(android.os.HandlerThread("ohpanel-sensors").apply { start() }.looper)
    private val maxBrightness = runCatching { File("$BACKLIGHT/max_brightness").readText().trim().toInt() }.getOrNull() ?: 255

    private val lightChip = LightScale.chip()
    private val luxPerCount = LightScale.perCount(lightChip)
    private var lightSeen = false

    private val state = MutableStateFlow(read(near = null, lux = null, version = 0))

    fun state(): State = state.value

    /** The states as they change (ScreenKeeper: someone coming close counts as a touch). */
    val flow: kotlinx.coroutines.flow.StateFlow<State> get() = state

    /** Whether the panel has a light sensor. */
    val hasLight: Boolean get() = light != null

    /** Whether the panel has a proximity sensor. */
    val hasProximity: Boolean get() = proximity != null

    suspend fun await(after: Long, timeoutMs: Long): State =
        withTimeoutOrNull(timeoutMs) { state.first { it.version > after } } ?: state.value

    fun start() {
        proximity?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, main) }
        light?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, main) }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = refresh()
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, null, main)
        val observer = object : ContentObserver(main) { override fun onChange(selfChange: Boolean) = refresh() }
        listOf(Settings.System.SCREEN_BRIGHTNESS, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_OFF_TIMEOUT).forEach {
            context.contentResolver.registerContentObserver(Settings.System.getUriFor(it), false, observer)
        }
        // and every few seconds: a change no broadcast tells (the backlight dimmed by another app)
        main.post(object : Runnable { override fun run() { refresh(); main.postDelayed(this, 5000) } })
        Log.i(TAG, "following: proximity ${proximity != null} (range ${proximity?.maximumRange}), light ${light != null} ($lightChip, $luxPerCount lux per count)")
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = state.value
        when (e.sensor.type) {
            // this panel's driver counts the other way round from Android's rule (near below the maximum range):
            // 1 near, 0 far -- as the eWeLink app reads it too (proximity_detect "far" at 0)
            Sensor.TYPE_PROXIMITY -> update(now.lux, e.values[0] > 0f)
            Sensor.TYPE_LIGHT -> {
                val first = !lightSeen
                lightSeen = true
                if (LightScale.isPlaceholder(e.values[0], first)) return
                val lux = LightScale.lux(e.values[0], luxPerCount)
                val before = now.lux
                if (before != null && LightScale.isNoise(before, lux)) return
                update(lux, now.near)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun refresh() = update(state.value.lux, state.value.near)

    @Synchronized
    private fun update(lux: Double?, near: Boolean?) {
        val now = state.value
        val next = read(near, lux, now.version)
        if (next != now) state.value = next.copy(version = now.version + 1)
    }

    private fun read(near: Boolean?, lux: Double?, version: Long): State {
        val cr = context.contentResolver
        // the backlight as it is (it follows the setting, also with the automatic brightness)
        val level = runCatching { File("$BACKLIGHT/brightness").readText().trim().toInt() }.getOrNull()
        val max = maxBrightness
        val pct = (level ?: runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull())
            ?.let { (it * 100.0 / max).roundToInt() }
        return State(
            near = if (proximity == null) null else near,
            lux = if (light == null) null else lux,
            screenOn = pm?.isInteractive ?: true,
            brightnessPct = pct,
            autoBrightness = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1,
            offAfterS = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT) / 1000 }.getOrNull(),
            version = version,
        )
    }
}
