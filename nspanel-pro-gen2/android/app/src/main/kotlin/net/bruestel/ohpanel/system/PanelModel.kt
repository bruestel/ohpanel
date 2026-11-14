package net.bruestel.ohpanel.system

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Which NSPanel Pro this is, told by what it has -- Android names them all alike
 * (PX30_Android11), only the eWeLink app, built per model, knows its UIID:
 *
 *   Gen2 (UIID 278, "NSPanel Pro Relay"): two relays (/sys/class/st_relay), a proximity
 *        sensor, 2 GB RAM, Android 11
 *   NSPanel Pro 120 (Gen1, UIID 228): a 4.7" screen that is not square, no relays, Android 8.1
 *   NSPanel Pro (Gen1, 86 box, UIID 195): square 480x480, no relays, Android 8.1
 */
@Serializable
data class PanelModel(
    val model: String,
    val generation: Int,
    val relays: Int,
    val proximity: Boolean,
    @SerialName("ram_mb") val ramMb: Long,
    val display: String,
) {
    companion object {
        fun detect(context: Context): PanelModel {
            val relays = (1..4).count { File("/sys/class/st_relay/relay$it").exists() }
            val proximity = context.getSystemService(SensorManager::class.java)
                ?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
            val mem = ActivityManager.MemoryInfo().also {
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
            val w = maxOf(dm.widthPixels, dm.heightPixels)
            val h = minOf(dm.widthPixels, dm.heightPixels)
            val (model, gen) = when {
                relays > 0 -> "NSPanel Pro Gen2" to 2
                w != h -> "NSPanel Pro 120" to 1
                Build.VERSION.SDK_INT < 30 -> "NSPanel Pro" to 1
                else -> "NSPanel Pro (unknown)" to 0
            }
            return PanelModel(model, gen, relays, proximity, mem.totalMem / 1048576, "${dm.widthPixels}×${dm.heightPixels}")
        }
    }
}
