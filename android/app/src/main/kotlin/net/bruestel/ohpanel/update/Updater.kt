package net.bruestel.ohpanel.update

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.system.Root
import net.bruestel.ohpanel.system.Installer
import java.io.File
import java.security.MessageDigest

/**
 * Updates OHpanel from an APK sent to the web interface (POST /api/v1/ota, as the ESP32's firmware update):
 * checked first -- this app's package, signed with the same key (one signed with another would not install over
 * this one anyway: Android wants it uninstalled, its data with it), not older unless asked -- then installed as root.
 * Android stops this app for that; it is woken again by MY_PACKAGE_REPLACED (UpdateReceiver), which starts the
 * service and the screen again and notes the outcome.
 */
class Updater(private val context: Context) {
    companion object {
        private const val TAG = "OHpanel.Update"
        const val MAX_BYTES = 100L * 1024 * 1024
        /** where Android's package manager may read it (this app's own files it may not) */
        private const val STAGED = "/data/local/tmp/ohpanel-update.apk"
    }

    @Serializable
    data class Status(
        val version: String,
        @SerialName("version_code") val versionCode: Long,
        /** when this version was installed */
        val installed: Long,
        /** SHA-256 of the signing certificate: an update must have the same */
        val signer: String,
        val debuggable: Boolean,
        /** the last update: "installing", "done", "failed: …", null if none */
        val last: String?,
        @SerialName("last_at") val lastAt: Long?,
    )

    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    val incoming: File get() = File(context.cacheDir, "update.apk")

    fun status(): Status {
        val me = info(context.packageName)!!
        return Status(
            me.versionName ?: "?", me.build, me.lastUpdateTime, signers(me).firstOrNull() ?: "?",
            ((me.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            prefs.getString("last", null), prefs.getLong("last_at", 0).takeIf { it > 0 },
        )
    }

    /** The APK received: whether it may be installed. Null when it may, else why not. */
    fun check(apk: File, downgrade: Boolean): String? {
        val pm = context.packageManager
        val new = pm.getPackageArchiveInfo(apk.path, SIGNERS_FLAG)
            ?: return "not an APK Android can read"
        if (new.packageName != context.packageName) return "an APK of ${new.packageName}, not of OHpanel"
        val me = info(context.packageName)!!
        if (signers(new).toSet() != signers(me).toSet()) {
            return "signed with another key (${signers(new).firstOrNull()?.take(11) ?: "?"}…, this one: " +
                "${signers(me).firstOrNull()?.take(11)}…): it would not install over this app"
        }
        if (new.build < me.build && !downgrade) {
            return "older than this one (${new.versionName} build ${new.build}, this one: ${me.versionName} build ${me.build}); to install it all the same, allow an older version (?downgrade=1)"
        }
        return null
    }

    fun describe(apk: File): String? =
        context.packageManager.getPackageArchiveInfo(apk.path, 0)?.let { "${it.versionName} (build ${it.build})" }

    /** Installs the checked APK; this app is stopped by it -- when the call returns at all, it failed. */
    fun install(apk: File, downgrade: Boolean): String? {
        note("installing")
        val cp = Root.run("cp ${Root.quote(apk.path)} $STAGED && chmod 644 $STAGED && (chcon u:object_r:apk_data_file:s0 $STAGED 2>/dev/null || true)")
        if (!cp.ok) return fail("could not stage it: ${cp.output.take(200)}")
        Log.w(TAG, "installing ${describe(apk)}")
        // not incrementally: an APK pm reads from a file is installed whole (the incremental kind broke this panel)
        // with the installer recorded so far (none: the package installer): the eWeLink app's menu "Apps" lists it (Installer)
        val installer = Installer.current(context) ?: Installer.PACKAGE_INSTALLER
        val r = Root.run("pm install -r -i ${Root.quote(installer)} ${if (downgrade) "-d " else ""}$STAGED; rm -f $STAGED")
        apk.delete()
        // still here: Android did not take it
        return fail(r.output.trim().ifEmpty { "pm install: exit ${r.code}" })
    }

    /** UpdateReceiver, after Android installed this app anew. */
    fun installed() {
        if (prefs.getString("last", null) == "installing") note("done")
        Root.run("rm -f $STAGED ${Installer.STAGED}")   // root's directory: this app may not delete there
    }

    private fun fail(why: String): String {
        note("failed: $why")
        Log.e(TAG, why)
        return why
    }

    private fun note(what: String) = prefs.edit().putString("last", what).putLong("last_at", System.currentTimeMillis()).commit()

    private fun info(pkg: String): PackageInfo? =
        runCatching { context.packageManager.getPackageInfo(pkg, SIGNERS_FLAG) }.getOrNull()

    /** The signers' certificates asked for: Android 9's way, or the old one on Android 8.1 (the Pro's first generation). */
    @Suppress("DEPRECATION")
    private val SIGNERS_FLAG =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private val PackageInfo.build: Long
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): List<String> =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.signingInfo?.apkContentsSigners else p.signatures).orEmpty().map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
}
