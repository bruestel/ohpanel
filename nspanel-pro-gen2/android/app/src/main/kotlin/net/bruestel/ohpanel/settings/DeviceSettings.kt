package net.bruestel.ohpanel.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import net.bruestel.ohpanel.system.Root
import java.io.File
import java.util.TimeZone

/**
 * The panel's name and clock, as the ESP32 firmware's Device page sets them.
 *
 * The name is the mDNS name (<name>.local, net/MdnsAnnouncer), and the https certificate's.
 * The network hostname -- what the router shows, net.hostname, which the DHCP client sends --
 * is the firmware's ("smart", from its /vendor/build.prop) and stays so: OHpanel no longer sets
 * it (that took the WiFi joining anew at every start, to tell the router).
 * The timezone and the time server are Android's own settings, kept by Android -- and by OHpanel too, set
 * again at every start: a reset of the panel (or its firmware) puts back Asia/Shanghai and a server in China.
 */
class DeviceSettings(private val context: Context) {
    companion object {
        private const val TAG = "OHpanel.Device"
        private val NAME = Regex("^[a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?$")
        private val HOST = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$")
        fun validName(n: String) = n.isEmpty() || NAME.matches(n)
        fun validHost(h: String) = h.isEmpty() || HOST.matches(h)
        const val NAME_RULE = "1-32 characters, a-z 0-9 and dashes, not starting or ending with a dash"

        /** The ESP32 firmware's fallback, in place of Android's built-in ntp1.aliyun.com. */
        const val DEFAULT_NTP = "pool.ntp.org"
    }

    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)

    /** "ohpanel-a1b2c3" from the WiFi MAC, as the ESP32 firmware names itself. Android
     *  hides the MAC from apps (02:00:00:00:00:00); the kernel's file still has it. */
    val defaultName: String by lazy {
        val mac = runCatching { File("/sys/class/net/wlan0/address").readText().trim() }.getOrNull()
            ?.replace(":", "")?.takeIf { it.length == 12 && it != "000000000000" }
        val id = mac ?: Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        "ohpanel-" + id.takeLast(6).lowercase()
    }

    val name: String get() = prefs.getString("name", null)?.takeIf { it.isNotEmpty() } ?: defaultName

    /** Empty: back to the default. Lowercased, as the ESP32 does. Null when it is no valid name. */
    fun setName(value: String): String? {
        val n = value.trim().lowercase()
        if (n.isNotEmpty() && !NAME.matches(n)) return null
        prefs.edit().putString("name", n).apply()
        return name
    }

    /** The timezone chosen on the Device page (null: none chosen, Android's). */
    val chosenTimeZone: String? get() = prefs.getString("tz", null)

    /** The factory reset: the default name and time server, the timezone as Android has it. */
    fun reset(): Boolean = prefs.edit().clear().commit()

    /** The network hostname as the firmware set it ("smart"): what the router shows. */
    fun hostname(): String? = Root.run("getprop net.hostname").output.trim().ifEmpty { null }

    val timeZone: String get() = TimeZone.getDefault().id

    /** An Olson id Android knows; through the AlarmManager, which tells every app. Kept for applyTimeZone. */
    fun setTimeZone(id: String): Boolean {
        if (id !in TimeZone.getAvailableIDs()) return false
        prefs.edit().putString("tz", id).apply()
        // no telephony or location to detect it from: a zone set by hand stays
        Root.run("settings put global auto_time_zone 0")
        return Root.run(setTimeZoneCommand(id)).ok && Root.run("getprop persist.sys.timezone").output.trim() == id
    }

    /**
     * The AlarmManager's setTimeZone from the shell: `cmd alarm set-timezone` from Android 11; Android 8.1 (the first
     * generation) has no shell command for it ("No shell command implementation", exit 0) -- there the binder call
     * itself, IAlarmManager's third (set, setTime, setTimeZone).
     */
    private fun setTimeZoneCommand(id: String) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "cmd alarm set-timezone ${Root.quote(id)}"
        else "service call alarm 3 s16 ${Root.quote(id)}"

    /** At the start: the timezone chosen on the Device page, should Android have another (after a reset). */
    fun applyTimeZone() {
        val want = prefs.getString("tz", null) ?: return
        if (want == Root.run("getprop persist.sys.timezone").output.trim()) return
        Log.i(TAG, "timezone -> $want")
        Root.run("settings put global auto_time_zone 0; ${setTimeZoneCommand(want)}")
    }

    /** The time server entered on the Device page, empty for the default (pool.ntp.org). */
    val ntpServer: String get() = prefs.getString("ntp", null).orEmpty()

    /** The one Android is to ask: the one entered, else pool.ntp.org. */
    val effectiveNtpServer: String get() = ntpServer.ifEmpty { DEFAULT_NTP }

    /**
     * Empty: the default. Android takes one server only (no list with a fallback behind it,
     * no server from DHCP), and asks it at its next sync: once a day (network_time_update_service,
     * PollingInterval 1 d) and after a restart -- switching the automatic time off and on
     * does not make it ask sooner, it takes its cached time.
     */
    fun setNtpServer(host: String): Boolean {
        val h = host.trim()
        if (h.isNotEmpty() && !HOST.matches(h)) return false
        prefs.edit().putString("ntp", h).apply()
        return applyNtpServer()
    }

    /** Android's ntp_server as it should be; at every start, so the built-in Chinese one goes. */
    fun applyNtpServer(): Boolean {
        val want = effectiveNtpServer
        if (Settings.Global.getString(context.contentResolver, "ntp_server") == want) return true
        Log.i(TAG, "time server -> $want")
        return Root.run("settings put global ntp_server ${Root.quote(want)}").ok
    }
}
