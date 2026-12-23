package net.bruestel.ohpanel.sensor

import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The light sensor's counts as lux. Android hands on the chip's bare count as if it were lux, and each generation has
 * another chip (the same light: 1576 on the NSPanel Pro 120, 8301 on the Gen2). Sensortek's own driver has the factor
 * measured per device, as the front's glass counts too: so here, both panels in one place under a lamp, 127 lux by a
 * phone. An approximation, not a light meter.
 */
object LightScale {
    /** Lux per count, by the driver's name: the first generation's; the Gen2's. */
    private val PER_COUNT = mapOf("ls_stk3a5x" to 0.08, "ls_stk3acx" to 0.0153)

    /** A chip not measured: as the first generation's. */
    private const val DEFAULT = 0.08

    /** Where the automatic brightness is at its darkest and at its brightest, in lux (log scale between). */
    private const val DARK = 0.8
    private const val BRIGHT = 160.0

    /**
     * What Android's sensor layer tells first after a start, before the chip has measured: the top of a table of its
     * own, no reading.
     */
    private const val PLACEHOLDER = 10240f

    fun perCount(chip: String?): Double = PER_COUNT[chip] ?: DEFAULT

    fun isPlaceholder(count: Float, first: Boolean): Boolean = first && count == PLACEHOLDER

    /** In lux: a tenth below 10, whole above. */
    fun lux(count: Float, perCount: Double): Double {
        val lux = count * perCount
        return if (lux < 10) (lux * 10).roundToInt() / 10.0 else lux.roundToInt().toDouble()
    }

    /** Whether `lux` is no more than noise beside `before`: under 10 %, or two tenths of a lux. */
    fun isNoise(before: Double, lux: Double): Boolean = abs(lux - before) <= maxOf(0.2001, before / 10)

    /** How far between the darkest and the brightest, 0..1. */
    fun share(lux: Double): Double = ((ln(maxOf(lux, 0.01)) - ln(DARK)) / (ln(BRIGHT) - ln(DARK))).coerceIn(0.0, 1.0)

    /** The driver of the light sensor in use (its I2C device with an input device), null when not found. */
    fun chip(devices: File = File("/sys/bus/i2c/devices")): String? = runCatching {
        devices.listFiles().orEmpty().filter { File(it, "input").exists() }
            .mapNotNull { d -> runCatching { File(d, "name").readText().trim() }.getOrNull() }
            .firstOrNull { it.startsWith("ls_") }
    }.getOrNull()
}
