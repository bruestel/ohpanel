package net.bruestel.ohpanel.system

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * The apps on the panel that can be started (those with a launcher entry), for Settings →
 * Android: listed, and started from the web interface. Started as root (`am start`): an app's
 * service may not bring an activity to the front by itself (Android 10's background rule).
 */
class Apps(private val context: Context) {
    @Serializable
    data class App(
        val `package`: String,
        val label: String,
        /** the activity started, "package/class" */
        val component: String,
        val version: String?,
        val system: Boolean,
        /** a process of it runs */
        val running: Boolean,
        /** it is in front on the screen */
        val foreground: Boolean,
        /** why it cannot be stopped here, null if it can */
        @SerialName("no_stop") val noStop: String? = null,
        /** installed besides, so it can be uninstalled from here ([uninstall]) */
        val removable: Boolean = false,
        /** what stopping it ends, asked before */
        @SerialName("stop_warning") val stopWarning: String? = null,
    )

    companion object {
        const val EWELINK = "com.eWeLinkControlPanel"
        fun isSystem(info: ApplicationInfo?) = (info?.flags ?: 0) and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

        /** An icon as a PNG, 96 px. */
        internal fun png(d: android.graphics.drawable.Drawable): ByteArray {
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 96, 96)
            d.draw(Canvas(bmp))
            return ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
        }

        /**
         * Not stopped from here. A force-stopped app is marked stopped and gets no broadcast until
         * it is started by hand -- not even BOOT_COMPLETED after a restart.
         */
        private val NO_STOP = mapOf(
            "net.bruestel.ohpanel" to "OHpanel cannot stop itself: this page would go with it",
            "com.smatek.test" to "the panel's own tool: it takes the screen-edge gestures, stopped it would miss them",
            "com.termux.boot" to "starts SSH and the MQTT broker at boot: stopped, it would not after the next restart",
        )
        private val STOP_WARNING = mapOf(
            EWELINK to "Stop the eWeLink app? Zigbee, Matter and the relay rules stop with it. It is " +
                "Android's home app, so Android starts it again soon.",
            "com.termux" to "Stop Termux? SSH and the MQTT broker stop with it, until the next restart.",
        )
    }

    private val icons = ConcurrentHashMap<String, ByteArray>()

    private fun launchers() = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
    )

    fun list(): List<App> {
        val pm = context.packageManager
        val processes = Root.run("ps -A -o NAME=").output.lines().map { it.trim().substringBefore(':') }.toSet()
        val front = foreground()
        return launchers().map { r ->
            val a = r.activityInfo
            val info = a.applicationInfo
            App(
                `package` = a.packageName,
                label = r.loadLabel(pm).toString(),
                component = "${a.packageName}/${a.name}",
                version = runCatching { pm.getPackageInfo(a.packageName, 0).versionName }.getOrNull(),
                system = isSystem(info),
                removable = !isSystem(info) && a.packageName != context.packageName,
                running = a.packageName in processes,
                foreground = a.packageName == front,
                noStop = NO_STOP[a.packageName],
                stopWarning = STOP_WARNING[a.packageName],
            )
        }.distinctBy { it.component }.sortedWith(compareBy({ it.system }, { it.label.lowercase() }))
    }

    /** The package of the activity in front ("mResumedActivity: ActivityRecord{… u0 pkg/.Act t16}"). */
    fun foreground(): String? =
        Root.run("dumpsys activity activities | grep -m1 mResumedActivity").output
            .substringAfter(" u0 ", "").substringBefore('/').trim().ifEmpty { null }

    /** Stops `pkg` (force-stop: its processes end, it starts again only when started); null when done. */
    fun stop(pkg: String): String? {
        NO_STOP[pkg]?.let { return it }
        if (!canLaunch(pkg)) return "no such app: $pkg"
        val r = Root.run("am force-stop ${Root.quote(pkg)}")
        return if (r.ok) null else r.output.ifEmpty { "am force-stop: exit ${r.code}" }
    }

    /** Uninstalls `pkg`, its data with it; null when done, else why not. Only an app installed besides. */
    fun uninstall(pkg: String, homeApp: String?): String? {
        val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: return "no such app: $pkg"
        if (pkg == context.packageName) return "OHpanel cannot uninstall itself"
        if (isSystem(info)) return "it came with the panel"
        if (pkg == homeApp) return "it is the panel's Home app: choose another one first"
        val r = Root.run("pm uninstall ${Root.quote(pkg)}")
        changed(pkg)
        return if ("Success" in r.output) null else r.output.trim().ifEmpty { "pm uninstall: exit ${r.code}" }
    }

    /** `pkg` was installed, updated or removed. */
    fun changed(pkg: String) { icons.remove(pkg) }

    fun canLaunch(pkg: String) = launchers().any { it.activityInfo.packageName == pkg }

    /** Starts `pkg` as its launcher entry does; null when done, else why not. */
    fun launch(pkg: String): String? {
        val r = launchers().firstOrNull { it.activityInfo.packageName == pkg } ?: return "no app to start: $pkg"
        val component = "${r.activityInfo.packageName}/${r.activityInfo.name}"
        val result = Root.run("am start -n ${Root.quote(component)} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        return if (result.ok && "Error" !in result.output) null else result.output.ifEmpty { "am start: exit ${result.code}" }
    }

    /** The app's icon as a 96 px PNG, null for an app that cannot be started. */
    fun icon(pkg: String): ByteArray? = icons[pkg] ?: run {
        if (launchers().none { it.activityInfo.packageName == pkg }) return null
        val d = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull() ?: return null
        png(d).also { icons[pkg] = it }
    }
}
