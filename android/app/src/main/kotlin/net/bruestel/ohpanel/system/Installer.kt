package net.bruestel.ohpanel.system

import android.content.Context
import android.os.Build
import android.util.Log

/**
 * The app that installed OHpanel, as Android records it. The eWeLink app's own menu "Apps" lists only apps
 * installed from F-Droid or by Android's package installer (its FDroidUtils.isInstalledFromFDroid: the installer
 * org.fdroid.fdroid or com.android.packageinstaller); one installed by adb or pm has none and is left out there
 * (its Home App choice lists every app). So OHpanel has the package installer recorded: an APK file installed --
 * true enough. Only where none is recorded: an installer recorded (F-Droid, ...) is left as it is -- the update
 * installs with the one recorded (Updater), every start sets it where there is none (after adb).
 *
 * Android lets only the new installer itself record it (as root: "Unknown calling UID: 0"): `pm set-installer` is
 * run with the package installer's uid. Android 8.1 (the first generation) has no `pm set-installer`: there OHpanel
 * installs itself anew once, its own APK with `pm install -i` (as an update does, UpdateReceiver starting it again).
 */
object Installer {
    private const val TAG = "OHpanel.Installer"
    const val PACKAGE_INSTALLER = "com.android.packageinstaller"

    /** its own APK for [reinstall]; one left behind (the panel without power meanwhile) goes with the next update */
    const val STAGED = "/data/local/tmp/ohpanel-self.apk"

    /** The installer recorded for OHpanel, null when none. */
    fun current(context: Context): String? =
        runCatching { context.packageManager.getInstallerPackageName(context.packageName) }.getOrNull()

    /**
     * Whether this start installs OHpanel anew (Android 8.1, no installer recorded): Android compiles it anew after
     * that, so it is not compiled before (SelfCompile) -- the install waited for that (4.5 min) and undid it.
     */
    fun reinstalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R && current(context) == null

    private val issued = java.util.concurrent.atomic.AtomicBoolean(false)

    fun ensure(context: Context) {
        if (current(context) != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return reinstall(context)
        val uid = runCatching { context.packageManager.getPackageUid(PACKAGE_INSTALLER, 0) }.getOrNull() ?: return
        val r = Root.run("su $uid sh -c ${Root.quote("pm set-installer ${context.packageName} $PACKAGE_INSTALLER")}")
        Log.i(TAG, "no installer recorded, now $PACKAGE_INSTALLER: ${r.output.trim().lines().firstOrNull()}")
    }

    /** Its own APK installed over it with the package installer named; detached: Android stops this app for it. */
    private fun reinstall(context: Context) {
        val apk = context.applicationInfo.sourceDir
        val staged = STAGED
        // once: asked again by this start, or by the next while the install still runs (its APK staged till its end; an older one was left behind),
        // it would install once more
        if (!issued.compareAndSet(false, true)) return
        InstallLock.await(InstallLock.RESTART)   // an app being installed: not broken off
        // still here some minutes later: it failed, others may go on
        Thread {
            for (i in 1..36) { Thread.sleep(5_000); if (Root.run("[ -e $staged ]").code != 0) break }
            InstallLock.release()
        }.apply { name = "reinstall"; isDaemon = true }.start()
        if (Root.run("[ -n \"\$(find $staged -mmin -15 2>/dev/null)\" ]").code == 0) { Log.i(TAG, "no installer recorded: installing anew already"); return }
        Log.i(TAG, "no installer recorded: installing anew with $PACKAGE_INSTALLER")
        Root.run("cp ${Root.quote(apk)} $staged && chmod 644 $staged && " +
            "(nohup sh -c 'pm install -r -i $PACKAGE_INSTALLER $staged; rm -f $staged' >/dev/null 2>&1 &)")
    }
}
