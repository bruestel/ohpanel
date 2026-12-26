package net.bruestel.ohpanel.system

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** What Android 9 asks otherwise than Android 8.1 (the Pro's first generation) about a package. */
internal object Packages {
    /** The signers' certificates asked for: Android 9's way, or the old one. */
    @Suppress("DEPRECATION")
    val SIGNERS_FLAG =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    /** Whether [new] may go over [there]: signed with the same key, or (Android 9) with one that followed it, as its proof of rotation says. */
    fun updates(new: PackageInfo, there: PackageInfo): Boolean {
        if (signers(new).toSet() == signers(there).toSet()) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val n = new.signingInfo ?: return false
        val old = there.signingInfo?.apkContentsSigners?.singleOrNull() ?: return false
        return !n.hasMultipleSigners() && n.signingCertificateHistory.orEmpty().any { it == old }
    }

    /** Their SHA-256; empty where Android does not tell. */
    @Suppress("DEPRECATION")
    fun signers(p: PackageInfo): List<String> =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.signingInfo?.apkContentsSigners else p.signatures).orEmpty().map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
}

@Suppress("DEPRECATION")
internal val PackageInfo.build: Long
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()
