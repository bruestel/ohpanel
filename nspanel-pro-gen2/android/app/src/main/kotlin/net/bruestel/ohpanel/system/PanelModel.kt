package net.bruestel.ohpanel.system

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.relay.RelayFiles

/**
 * Which NSPanel Pro this is. Android names them all alike (PX30_Android11, rockchip); only the eWeLink app, built per
 * model, knows: its database has the panel itself in `devices` (type 'device', also without an eWeLink account), with
 * its UIID and product model (Gen2: 278, "SN-RK3326S-NSP86PR-01(278)", named "NSPanel Pro Relay"). The name and the
 * generation come from that UIID alone (PanelNames); what the panel has (relays, proximity sensor, display) is
 * measured besides and decides what OHpanel offers, not its name.
 *
 * The database is read once per start of the app, as root in init's mount namespace (an app's own su sees only its
 * own /data/data), read only. Once read, the UIID is kept: the name stays should the eWeLink app's data go.
 * `devices.name` comes from the eWeLink cloud and can be renamed there: shown besides at most, the product model is
 * what tells.
 */
@Serializable
data class PanelModel(
    val model: String,
    val generation: Int,
    /** the eWeLink app's UIID for the panel, null when not known */
    @SerialName("uiid") val uiid: Int?,
    /** its product model, e.g. "SN-RK3326S-NSP86PR-01(278)" */
    @SerialName("product_model") val productModel: String?,
    /** its name in eWeLink (renamable in its cloud) */
    @SerialName("ewelink_name") val ewelinkName: String?,
    val relays: Int,
    val proximity: Boolean,
    @SerialName("ram_mb") val ramMb: Long,
    val display: String,
) {
    companion object {
        private const val TAG = "OHpanel.Model"

        fun detect(context: Context): PanelModel {
            val known = ewelink(context)
            val (model, gen) = PanelNames.of(known?.uiid, known?.productModel)
            val proximity = context.getSystemService(SensorManager::class.java)
                ?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
            val mem = ActivityManager.MemoryInfo().also {
                context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
            }
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
            return PanelModel(model, gen, known?.uiid, known?.productModel, known?.name, RelayFiles.numbers.size, proximity,
                mem.totalMem / 1048576, "${dm.widthPixels}×${dm.heightPixels}")
        }

        private data class Known(val uiid: Int, val productModel: String?, val name: String?)

        /** The eWeLink app's entry for the panel; the one kept from before when it cannot be read now. */
        private fun ewelink(context: Context): Known? {
            val prefs = context.getSharedPreferences("panel_model", Context.MODE_PRIVATE)
            val read = EwelinkDb.query("select uiId, productModel, name from devices where type = 'device' limit 1")
                ?.firstOrNull()?.let { p ->
                    p.getOrNull(0)?.toIntOrNull()?.let { Known(it, p.getOrNull(1)?.ifEmpty { null }, p.getOrNull(2)?.ifEmpty { null }) }
                }
            if (read != null) {
                prefs.edit().putInt("uiid", read.uiid).putString("product_model", read.productModel).putString("name", read.name).apply()
                Log.i(TAG, "UIID ${read.uiid} (${read.productModel})")
                return read
            }
            if (!prefs.contains("uiid")) {
                Log.i(TAG, "the eWeLink app's database tells no model: unknown")
                return null
            }
            Log.i(TAG, "the eWeLink app's database not readable: the UIID kept from before")
            return Known(prefs.getInt("uiid", 0), prefs.getString("product_model", null), prefs.getString("name", null))
        }
    }
}

/**
 * The model and its generation by the eWeLink app's UIID. Known besides (only by the names of builds, projects and
 * resources in the eWeLink app 4.10.0, no public documentation; not mapped): 203 Coolkit_203 (likely the Chinese
 * version), 219 Coolkit_219 ("eWeLink Smart Panel"), 229 Midea_229 (Midea's panel), 223 CAST (a tablet, no panel).
 */
object PanelNames {
    private val KNOWN = mapOf(
        195 to ("NSPanel Pro" to 1),
        228 to ("NSPanel Pro 120" to 1),
        278 to ("NSPanel Pro Gen2" to 2),
    )

    fun of(uiid: Int?, productModel: String?): Pair<String, Int> = when {
        uiid == null -> "Unknown" to 0
        else -> KNOWN[uiid] ?: ("Unknown (UIID $uiid" + (productModel?.let { ", $it" } ?: "") + ")" to 0)
    }
}
