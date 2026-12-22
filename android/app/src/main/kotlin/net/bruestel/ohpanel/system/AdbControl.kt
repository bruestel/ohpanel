package net.bruestel.ohpanel.system

import android.content.Context
import android.provider.Settings
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * ADB over the network on a TCP port (5555 unless set otherwise), switched from the web
 * interface (Settings → Android), as the eWeLink app's RootManager does it when "rooted". Off
 * unless switched on there: at every start it is set as chosen, off also ending Android's
 * wireless debugging. Switched on, it is there after a restart too --
 * with OHpanel as the panel's "Home App" the eWeLink settings, where wireless debugging is
 * switched on, are out of reach.
 *
 * This firmware's adbd asks for no authorization (ro.adb.secure unset, userdebug): on, it is
 * a root shell for anyone in the network.
 */
class AdbControl(private val context: Context) {
    companion object {
        private const val TAG = "OHpanel.Adb"
        const val DEFAULT_PORT = 5555

        /** taken on the panel: OHpanel's own, the eWeLink app's, Termux's (Services.kt) */
        val TAKEN = mapOf(
            8443 to "OHpanel (https)", 8888 to "OHpanel (http)", 8080 to "Zigbee2MQTT",
            8081 to "eWeLink Open API", 8082 to "eWeLink web interface", 5540 to "Matter",
            8022 to "SSH", 1884 to "MQTT",
        )
    }

    @Serializable
    data class State(
        /** adbd runs */
        val running: Boolean,
        /** reachable over the network: on a TCP port or by wireless debugging */
        val network: Boolean,
        /** the port adbd listens on now */
        @SerialName("tcp_port") val tcpPort: Int?,
        /** Android's wireless debugging (Developer options) */
        val wireless: Boolean,
        /** its port, a random one */
        @SerialName("wireless_port") val wirelessPort: Int?,
        /** as switched in the web interface; off until switched on there */
        val wanted: Boolean,
        /** the port set in the web interface (or 5555), used when switched on */
        val port: Int,
    )

    private val prefs = context.getSharedPreferences("services", Context.MODE_PRIVATE)

    val wanted: Boolean get() = prefs.getBoolean("adb", false)
    val port: Int get() = prefs.getInt("adb_port", DEFAULT_PORT)

    fun state(): State {
        val running = Root.run("getprop init.svc.adbd").output == "running"
        val tcp = Root.run("getprop service.adb.tcp.port").output.toIntOrNull()?.takeIf { it > 0 }
        val wireless = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        val tls = Root.run("getprop service.adb.tls.port").output.toIntOrNull()?.takeIf { it > 0 && wireless }
        return State(running, running && (tcp != null || wireless), tcp, wireless, tls, wanted, port)
    }

    /** Why `p` cannot be ADB's port, or null if it can. */
    fun portProblem(p: Int): String? = when {
        p !in 1024..65535 -> "port 1024 to 65535"
        p in TAKEN -> "port $p is taken by ${TAKEN[p]}"
        else -> null
    }

    /** Switches it (`on` null: as it is) and sets the port (null: as it is); kept for the next start. */
    fun set(on: Boolean?, newPort: Int?) {
        val edit = prefs.edit()
        if (on != null) edit.putBoolean("adb", on)
        if (newPort != null) edit.putInt("adb_port", newPort)
        edit.commit()
        val s = state()
        val want = on ?: (s.running && s.tcpPort != null)
        if (want) { if (s.tcpPort != port || !s.running) apply(true) }
        else if (on == false && s.network) apply(false)
    }

    /** At the start: as switched in the web interface, off if never. */
    fun applyWanted() {
        val want = wanted
        val s = state()
        if (want && !(s.running && s.tcpPort == port)) apply(true)
        if (!want && s.network) apply(false)
    }

    /** Switched on here but off now (the eWeLink app switched it off): on again. */
    fun keepOn() {
        if (!wanted) return
        val s = state()
        if (!(s.running && s.tcpPort == port)) {
            Log.i(TAG, "network ADB was switched off (by the eWeLink app?): on again")
            apply(true)
        }
    }

    private fun apply(on: Boolean) {
        Log.i(TAG, "network ADB ${if (on) "on (:$port)" else "off"}")
        // USB stays as it is (adb_enabled); only the network is switched
        if (on) Root.run("setprop service.adb.tcp.port $port; settings put global adb_enabled 1; stop adbd; start adbd")
        else Root.run("settings put global adb_wifi_enabled 0; setprop service.adb.tcp.port -1; stop adbd; start adbd")
    }
}
