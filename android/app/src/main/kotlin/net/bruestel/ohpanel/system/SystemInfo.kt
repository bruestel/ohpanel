package net.bruestel.ohpanel.system

import net.bruestel.ohpanel.device.nspanelpro.PanelModel
import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.BuildConfig
import net.bruestel.ohpanel.device.Device
import net.bruestel.ohpanel.settings.DeviceSettings
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.TimeZone

/* GET /api/v1/info. The names follow the ESP32 firmware's where both have the
   same thing (device, version, uptime_s, relays, net.*, time.*, https.*). */

@Serializable
data class Info(
    val device: String,
    val version: String,
    /** the build number (versionCode: the commit count) */
    @kotlinx.serialization.SerialName("version_code") val versionCode: Long,
    /** the network hostname, the firmware's ("smart"): what the router shows */
    val hostname: String?,
    /** changes with every install: an open page reloads to get the new web interface */
    val build: Long,
    val panel: PanelModel,
    @SerialName("uptime_s") val uptimeS: Long,
    @SerialName("app_uptime_s") val appUptimeS: Long,
    val system: SystemPart,
    val cpu: Cpu,
    val memory: Memory,
    @SerialName("temperature_c") val temperatureC: Double?,
    val relays: List<Boolean>?,
    val net: Net,
    val time: Time,
    val https: Https,
    /** the password protection (WebAuth) */
    val auth: net.bruestel.ohpanel.auth.WebAuth.State,
    /** an update running or just ended (update/Transfer): the page then follows /api/v1/transfer */
    val transfer: net.bruestel.ohpanel.update.Transfer.State?,
    /** how OHpanel runs (PanelMode): "unset" until chosen, the page then asks */
    val setup: String,
    /** the web interface's Voice assistant page in its menu: only where the panel has the marker (VOICE_MENU) */
    @SerialName("voice_menu") val voiceMenu: Boolean,
    /** openHAB as set, its state stream and items (the status page) */
    val openhab: net.bruestel.ohpanel.openhab.OpenhabClient.Status,
)

@Serializable
data class SystemPart(
    val model: String,
    val manufacturer: String,
    val android: String,
    val sdk: Int,
    /** the panel's firmware as Sonoff numbers it (ro.build.display.id), e.g. 4.10.0 */
    val firmware: String,
    val kernel: String?,
    /** the eWeLink app's version, which runs beside this one */
    val ewelink: String?,
)

@Serializable
data class Cpu(
    val cores: Int,
    val mhz: Int?,
    @SerialName("load_pct") val loadPct: Double?,
    /** per core over the last 2 s, as the ESP32 page shows its two */
    @SerialName("cores_pct") val coresPct: List<Double>,
)

@Serializable
data class Memory(
    val total: Long,
    val available: Long,
    @SerialName("app_heap_used") val appHeapUsed: Long,
    @SerialName("app_heap_max") val appHeapMax: Long,
)

@Serializable
data class Net(
    val state: String,
    val ssid: String?,
    val rssi: Int?,
    val channel: Int?,
    @SerialName("frequency_mhz") val frequencyMhz: Int?,
    @SerialName("link_mbps") val linkMbps: Int?,
    val ip: String?,
    val prefix: Int?,
    val ipv6: List<String>,
    val gateway: String?,
    /** the IPv6 router (the ESP32's gateway6) */
    val gateway6: String?,
    val dns: List<String>,
    @SerialName("time_servers") val timeServers: List<TimeServer>,
    @SerialName("interface") val iface: String?,
)

/** as the ESP32's: source "configured" (set under Device) or "default" (pool.ntp.org, as the ESP32's fallback) */
@Serializable
data class TimeServer(val server: String, val source: String)

@Serializable
data class Time(
    @SerialName("epoch_ms") val epochMs: Long,
    @SerialName("tz_name") val tzName: String,
    /** the one set (Device page), empty for Android's built-in one */
    @SerialName("ntp_server") val ntpServer: String,
    /** whether Android sets the clock from the network */
    val auto: Boolean,
)

@Serializable
data class Https(
    val running: Boolean,
    val port: Int,
    @SerialName("http_port") val httpPort: Int,
    /** "Always use https": the page asked for over http is sent to https */
    val force: Boolean,
)

class SystemInfo(private val context: Context, private val device: DeviceSettings) {
    /** When this APK was installed: new with every install, also of the same version. */
    private val build: Long by lazy {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
    }
    private val cpuSampler = CpuSampler()
    private val panel: PanelModel by lazy { PanelModel.detect(context) }

    fun startSampling(scope: kotlinx.coroutines.CoroutineScope) = cpuSampler.start(scope)

    /* The Voice assistant page in the web interface's menu, as the compiling's marker (SelfCompile): only where
       the panel has /data/local/tmp/ohpanel-voice-menu (adb shell touch it; adb can write there, root reads it) --
       still in the making, hidden by default. Looked at once a minute (the info is asked every few seconds). */
    private var voiceMenuAt = 0L
    private var voiceMenuSeen = false
    private fun voiceMenu(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (voiceMenuAt == 0L || now - voiceMenuAt > 60_000) {
            voiceMenuSeen = runCatching { Root.run("[ -e $VOICE_MENU ]").code == 0 }.getOrDefault(false)
            voiceMenuAt = now
        }
        return voiceMenuSeen
    }

    fun collect(https: Https, auth: net.bruestel.ohpanel.auth.WebAuth.State, transfer: net.bruestel.ohpanel.update.Transfer.State?, setup: String,
                openhab: net.bruestel.ohpanel.openhab.OpenhabClient.Status): Info {
        val am = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        return Info(
            device = device.name,
            version = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            hostname = device.hostname(),
            build = build,
            panel = panel.copy(display = PanelModel.display(context)),   // it may be turned since (Orientation)
            uptimeS = SystemClock.elapsedRealtime() / 1000,
            appUptimeS = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000,
            system = SystemPart(
                model = Build.MODEL,
                manufacturer = Build.MANUFACTURER,
                android = Build.VERSION.RELEASE,
                sdk = Build.VERSION.SDK_INT,
                firmware = Build.DISPLAY,
                kernel = System.getProperty("os.version"),
                ewelink = runCatching {
                    context.packageManager.getPackageInfo("com.eWeLinkControlPanel", 0).versionName
                }.getOrNull(),
            ),
            cpu = Cpu(
                cores = Runtime.getRuntime().availableProcessors(),
                mhz = readText("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")?.toIntOrNull()?.div(1000),
                loadPct = cpuSampler.loadPct,
                coresPct = cpuSampler.coresPct,
            ),
            memory = Memory(
                total = mem.totalMem,
                available = mem.availMem,
                appHeapUsed = rt.totalMemory() - rt.freeMemory(),
                appHeapMax = rt.maxMemory(),
            ),
            temperatureC = readText("/sys/class/thermal/thermal_zone0/temp")?.toDoubleOrNull()?.div(1000),
            relays = Device.relayStates()
                .takeIf { r -> r.isNotEmpty() && r.all { it != null } }?.map { it == true },
            net = net(),
            time = Time(
                epochMs = System.currentTimeMillis(),
                tzName = TimeZone.getDefault().id,
                ntpServer = device.ntpServer,
                auto = Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 0) == 1,
            ),
            https = https,
            auth = auth,
            transfer = transfer,
            setup = setup,
            voiceMenu = voiceMenu(),
            openhab = openhab,
        )
    }

    @Suppress("DEPRECATION")   // connectionInfo: the way to the RSSI and SSID on Android 11
    private fun net(): Net {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork
        val link = network?.let { cm.getLinkProperties(it) }
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val info = if (wifi) context.getSystemService(WifiManager::class.java).connectionInfo else null
        val v4 = link?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        val freq = info?.frequency?.takeIf { it > 0 }
        return Net(
            state = when {
                network == null -> "disconnected"
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true -> "connected"
                else -> "connected (no internet)"
            },
            // "<unknown ssid>" without the location permission
            ssid = info?.ssid?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" && it.isNotEmpty() },
            rssi = info?.rssi,
            channel = freq?.let { channelOf(it) },
            frequencyMhz = freq,
            linkMbps = info?.linkSpeed?.takeIf { it > 0 },
            ip = v4?.address?.hostAddress,
            prefix = v4?.prefixLength,
            ipv6 = link?.linkAddresses.orEmpty().filter { it.address is Inet6Address }
                .map { "${it.address.hostAddress?.substringBefore('%')}/${it.prefixLength}" },
            gateway = link?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress,
            gateway6 = link?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet6Address }
                ?.gateway?.hostAddress?.substringBefore('%'),
            dns = link?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') },
            timeServers = listOf(TimeServer(device.effectiveNtpServer, if (device.ntpServer.isEmpty()) "default" else "configured")),
            iface = link?.interfaceName,
        )
    }

    private fun channelOf(mhz: Int): Int? = when (mhz) {
        2484 -> 14
        in 2412..2472 -> (mhz - 2407) / 5
        in 5000..5900 -> (mhz - 5000) / 5
        in 5925..7125 -> (mhz - 5950) / 5
        else -> null
    }

    private fun readText(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()
}

/** Its presence shows the Voice assistant page in the web interface's menu (SystemInfo.voiceMenu). */
const val VOICE_MENU = "/data/local/tmp/ohpanel-voice-menu"
