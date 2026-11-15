package net.bruestel.ohpanel.system

import android.content.Context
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
 * run with the package installer's uid.
 */
object Installer {
    private const val TAG = "OHpanel.Installer"
    const val PACKAGE_INSTALLER = "com.android.packageinstaller"

    /** The installer recorded for OHpanel, null when none. */
    fun current(context: Context): String? =
        runCatching { context.packageManager.getInstallerPackageName(context.packageName) }.getOrNull()

    fun ensure(context: Context) {
        if (current(context) != null) return
        val uid = runCatching { context.packageManager.getPackageUid(PACKAGE_INSTALLER, 0) }.getOrNull() ?: return
        val r = Root.run("su $uid sh -c ${Root.quote("pm set-installer ${context.packageName} $PACKAGE_INSTALLER")}")
        Log.i(TAG, "no installer recorded, now $PACKAGE_INSTALLER: ${r.output.trim().lines().firstOrNull()}")
    }
}
