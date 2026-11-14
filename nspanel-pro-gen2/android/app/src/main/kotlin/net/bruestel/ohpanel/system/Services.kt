package net.bruestel.ohpanel.system

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The services that run on the panel beside OHpanel, for the status page: whether each
 * answers, and where to open it. Told by a connection to its port on the panel itself
 * (127.0.0.1), ADB by Android's properties (AdbControl).
 */
@Serializable
data class Service(
    val id: String,
    val name: String,
    val running: Boolean,
    val port: Int?,
    /** a page to open, as "http://{host}:8080/": the page puts in the host it was opened with */
    val url: String? = null,
    /** how to reach it when it is no page ("ssh -p 8022 {host}") */
    val hint: String? = null,
    /** where it comes from */
    val by: String,
    @SerialName("local_only") val localOnly: Boolean = false,
)

object Services {
    /**
     * The services there are on this panel: one shows once it has been seen running (kept, so one that stops shows
     * "off"), what this panel never had does not -- a Gen1 has an older eWeLink app and Android 8.1, without the Matter
     * bridge or wireless debugging, say. ADB always: OHpanel switches it; wireless debugging only while it runs.
     */
    fun list(context: Context, adb: AdbControl.State): List<Service> {
        val all = all(adb)
        val prefs = context.getSharedPreferences("services", Context.MODE_PRIVATE)
        val before = prefs.getStringSet("seen", emptySet()).orEmpty()
        val seen = before + all.filter { it.running }.map { it.id }
        if (seen != before) prefs.edit().putStringSet("seen", seen).apply()
        return all.filter { s ->
            when (s.id) {
                "adb" -> true
                "adb-wireless" -> s.running
                else -> s.id in seen
            }
        }
    }

    private fun all(adb: AdbControl.State): List<Service> = listOf(
        Service("ewelink-web", "eWeLink web interface", open(8082), 80, url = "http://{host}/", by = "eWeLink app"),
        Service("zigbee2mqtt", "Zigbee2MQTT", open(8080), 8080, url = "http://{host}:8080/", by = "eWeLink app (Zigbee bridge)"),
        Service("ewelink-api", "eWeLink Open API", open(8081), 8081, by = "eWeLink app"),
        Service("matter", "Matter bridge", open(5540), 5540, by = "eWeLink app"),
        Service("mqtt", "MQTT broker", open(1884), 1884, by = "Termux (mosquitto)", localOnly = true),
        Service("ssh", "SSH", open(8022), 8022, by = "Termux (sshd)"),
        Service(
            "adb", "ADB", adb.running && adb.tcpPort != null, adb.tcpPort ?: adb.port,
            hint = adb.tcpPort?.let { "adb connect {host}:$it" }, by = "Android (switched by OHpanel)",
        ),
        Service(
            "adb-wireless", "ADB wireless debugging", adb.running && adb.wireless, adb.wirelessPort,
            hint = adb.wirelessPort?.let { "adb connect {host}:$it" }, by = "Android (Developer options)",
        ),
    )

    /** Whether something answers on `port` on the panel itself: over IPv4, else over IPv6 -- the Matter bridge
     *  listens on IPv6 only. */
    private fun open(port: Int): Boolean = listOf("127.0.0.1", "::1").any { host ->
        runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 300) }; true }.getOrDefault(false)
    }
}
