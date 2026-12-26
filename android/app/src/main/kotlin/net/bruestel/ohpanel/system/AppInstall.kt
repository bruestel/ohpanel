package net.bruestel.ohpanel.system

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.res.AssetManager
import android.os.Build
import android.os.StatFs
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.util.zip.ZipFile

/**
 * Other apps put on the panel from the web interface (Settings → Android → Apps): an APK received ([incoming]), looked
 * at ([offer]: what it is, whether it can be installed here), and installed as root once that was agreed to ([install]),
 * on request compiled ahead of time after it. OHpanel itself is updated on the Firmware page (update/Updater), the
 * eWeLink app by the panel's own update. One at a time.
 */
class AppInstall(private val context: Context, private val apps: Apps) {
    companion object {
        private const val TAG = "OHpanel.AppInstall"
        const val MAX_BYTES = 1024L * 1024 * 1024
        /** where Android's package manager may read it (this app's own files it may not) */
        private const val STAGED = "/data/local/tmp/ohpanel-app.apk"
        /** kept free beside the app: Android stops installing, and more, on a full panel */
        const val ROOM = 200L * 1024 * 1024
        private const val ANDROID = "http://schemas.android.com/apk/res/android"
        /** an offer nobody answered is let go */
        const val OFFER_MS = 30 * 60_000L
    }

    /** An APK received. [problem]: why it cannot be installed here, null when it can. */
    @Serializable
    data class Offer(
        val id: String,
        val `package`: String,
        val label: String,
        val version: String,
        /** the version there now, null for a new app */
        val installed: String?,
        /** "new", "update", "same" or "older" */
        val kind: String,
        val size: Long,
        val problem: String?,
    )

    @Serializable
    data class Job(
        /** "installing", "optimising", "done" or "failed" */
        val phase: String,
        val label: String,
        val version: String,
        /** why it failed; done: what is to be known about it */
        val note: String? = null,
        /** how long the phase has run; done or failed: since when */
        @SerialName("phase_ms") val phaseMs: Long = 0,
    )

    private val dir = File(context.cacheDir, "app-install")
    /** The APK received, each under a name of its own: Android 8.1 tells of one read before under the same name (its
     *  resources are kept by path and second), so an update was shown with the version of the APK sent before it. */
    @Volatile var incoming = File(dir, "none.apk")
        private set
    private var offered: Offer? = null
    /** the icon of the APK looked at last, by its offer's id */
    private var icon: Pair<String, ByteArray>? = null
    private var job: Job? = null
    private var jobAt = 0L
    /** an APK being received, or installed: InstallLock is held for it */
    private var busy = false

    init { dir.deleteRecursively() }

    /** Whether an APK may be received now: null, and [received] is owed whatever happens; else why not. */
    @Synchronized fun begin(): String? {
        InstallLock.take(InstallLock.APP)?.let { return it }
        busy = true; offered = null; icon = null
        incoming = File(dir, "${java.util.UUID.randomUUID()}.apk")
        return null
    }
    /** What earlier ones left behind (the panel without power meanwhile). */
    fun clear() { dir.deleteRecursively(); Root.run("rm -f $STAGED") }

    /** Done receiving; [answered]: the offer went out, its APK (if it can be installed) waits for the answer. */
    @Synchronized fun received(answered: Boolean) {
        if (!answered) offered = null
        if (offered == null) incoming.delete()
        busy = false
        InstallLock.release()
    }

    @Synchronized fun job(): Job? = job?.copy(phaseMs = System.currentTimeMillis() - jobAt)
    @Synchronized private fun job(j: Job) { job = j; jobAt = System.currentTimeMillis() }
    @Synchronized fun icon(id: String): ByteArray? = icon?.takeIf { it.first == id }?.second

    /** The offer [id] declined, or never answered. */
    @Synchronized fun discard(id: String) { if (!busy && offered?.id == id) { offered = null; incoming.delete() } }

    /** The APK in [incoming] looked at; what cannot be read at all: its problem alone. */
    fun offer(): Result<Offer> = runCatching { look() }
        .onSuccess { if (it.problem == null) synchronized(this) { offered = it } }
        .onFailure { Log.w(TAG, "an APK refused: ${it.message}") }

    private fun look(): Offer {
        val apk = incoming
        val pm = context.packageManager
        val libs = runCatching { ZipFile(apk).use { z -> z.entries().asSequence().map { it.name }.toList() } }.getOrNull()
        if (libs == null || "AndroidManifest.xml" !in libs) throw IllegalArgumentException(ApkCheck.notAnApk(libs))
        val m = manifest(apk)
        val info = pm.getPackageArchiveInfo(apk.path, Packages.SIGNERS_FLAG)
            ?: throw IllegalArgumentException(ApkCheck.sdkProblem(m.minSdk, Build.VERSION.SDK_INT) ?: "Android cannot read this APK: damaged, or not signed")
        val there = runCatching { pm.getPackageInfo(info.packageName, Packages.SIGNERS_FLAG) }.getOrNull()
        val ai = info.applicationInfo?.apply { sourceDir = apk.path; publicSourceDir = apk.path }
        val label = ai?.let { runCatching { it.loadLabel(pm).toString() }.getOrNull() }?.trim().orEmpty().ifEmpty { info.packageName }
        val picture = ai?.let { runCatching { Apps.png(it.loadIcon(pm)) }.getOrNull() }
        val kind = ApkCheck.kind(info.build, there?.build)
        val problem = when {
            info.packageName == context.packageName -> "This is OHpanel itself: it is updated under Settings → Firmware."
            info.packageName == Apps.EWELINK -> "The eWeLink app is updated by the panel's own update."
            else -> ApkCheck.sdkProblem(m.minSdk, Build.VERSION.SDK_INT)
                ?: ApkCheck.abiProblem(libs, Build.SUPPORTED_ABIS.toList())
                ?: ApkCheck.splitProblem(m.split)
                ?: signerProblem(info, there)
                ?: if (kind == "older") "Older than the one on the panel (${there?.versionName}): uninstall that first." else null
                ?: ApkCheck.roomProblem(apk.length(), StatFs(context.cacheDir.path).availableBytes, ROOM)
        }
        val id = java.util.UUID.randomUUID().toString()
        synchronized(this) { icon = picture?.let { id to it } }
        return Offer(id, info.packageName, label, info.versionName ?: "${info.build}",
            there?.let { it.versionName ?: "${it.build}" }, kind, apk.length(), problem)
    }

    private fun signerProblem(new: PackageInfo, there: PackageInfo?): String? {
        if (there == null) return null
        return if (Packages.updates(new, there)) null
            else "Signed with another key than the one on the panel: Android does not take it as its update. " +
                if (Apps.isSystem(there.applicationInfo)) "It came with the panel." else "Uninstall that first; its data goes with it."
    }

    private class Manifest(val minSdk: Int, val split: Boolean)

    /** What Android tells nobody of an APK it does not take, read from its manifest; as if nothing were there where that fails. */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    private fun manifest(apk: File): Manifest {
        var min = 0; var split = false
        runCatching {
            val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
            val cookie = AssetManager::class.java.getMethod("addAssetPath", String::class.java).invoke(assets, apk.path) as Int
            assets.openXmlResourceParser(cookie, "AndroidManifest.xml").use { x ->
                while (x.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (x.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                    when (x.name) {
                        "manifest" -> if (x.getAttributeValue(null, "split") != null || x.getAttributeBooleanValue(ANDROID, "isSplitRequired", false)) split = true
                        "application" -> if (x.getAttributeBooleanValue(ANDROID, "isSplitRequired", false)) split = true
                        "uses-sdk" -> min = x.getAttributeIntValue(ANDROID, "minSdkVersion", 0)
                        "meta-data" -> if (x.getAttributeValue(ANDROID, "name") == "com.android.vending.splits.required" &&
                            x.getAttributeBooleanValue(ANDROID, "value", false)) split = true
                    }
                }
            }
        }.onFailure { Log.i(TAG, "manifest: $it") }
        return Manifest(min, split)
    }

    /** The offer [id] agreed to: null, and the rest is [run]'s; else why not. */
    @Synchronized fun agree(id: String): String? {
        val o = offered
        if (!busy && (o == null || o.id != id || !incoming.exists())) return "that APK is no longer there: send it again"
        InstallLock.take(InstallLock.APP)?.let { return it }
        busy = true
        job(Job("installing", o!!.label, o.version))   // busy: taken above, so not here
        return null
    }

    /** Installs what was agreed to; blocks until all is done. */
    fun run(optimise: Boolean) {
        val o = offered ?: return
        try {
            val apk = Root.quote(incoming.path)
            // moved, not copied: the panel may be nearly full
            val staged = Root.run("mv $apk $STAGED && chown shell:shell $STAGED && chmod 644 $STAGED && (chcon u:object_r:apk_data_file:s0 $STAGED 2>/dev/null || true)")
            if (!staged.ok) return job(Job("failed", o.label, o.version, staged.output.take(200)))
            Log.i(TAG, "installing ${o.`package`} ${o.version}")
            // from a file, so whole, not incrementally (that broke this panel); the package installer named as the one who
            // did: the eWeLink app's menu "Apps" lists it then (Installer)
            val r = Root.run("pm install -r -i ${Installer.PACKAGE_INSTALLER} $STAGED; rm -f $STAGED")
            val now = runCatching { context.packageManager.getPackageInfo(o.`package`, 0) }.getOrNull()
            if ("Success" !in r.output) return job(Job("failed", o.label, o.version, ApkCheck.refused(r.output)))
            apps.changed(o.`package`)
            val screen = if (now != null && !apps.canLaunch(o.`package`)) "It has no screen of its own to start, so it is not in the list." else null
            if (!optimise) return job(Job("done", o.label, o.version, screen))
            job(Job("optimising", o.label, o.version))
            val did = SelfCompile.speed(o.`package`)
            job(Job("done", o.label, o.version, listOfNotNull(if (did) null else "Android could not optimise it; it runs all the same.", screen).joinToString(" ").ifEmpty { null }))
        } catch (e: Exception) {
            Log.e(TAG, "install", e)
            job(Job("failed", o.label, o.version, e.message))
        } finally { received(false) }
    }
}

/** What is said about an APK, by what was read from it. */
internal object ApkCheck {
    private val NAMES = mapOf(26 to "8.0", 27 to "8.1", 28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16")
    private fun android(sdk: Int) = NAMES[sdk]?.let { "Android $it" } ?: "Android API $sdk"

    fun kind(new: Long, there: Long?) = when { there == null -> "new"; new > there -> "update"; new == there -> "same"; else -> "older" }

    /** [entries]: the names in the file, null where it is no zip. */
    fun notAnApk(entries: List<String>?) =
        if (entries != null && entries.any { it.endsWith(".apk") }) "A bundle of several APKs (.apks, .xapk): the panel takes a single APK. Look for a \"universal\" one."
        else "Not an APK."

    fun sdkProblem(min: Int, here: Int) = if (min > here) "Made for ${android(min)} or newer; this panel has ${android(here)}." else null

    fun abiProblem(entries: List<String>, here: List<String>): String? {
        val its = entries.mapNotNull { Regex("lib/([^/]+)/[^/]+\\.so").matchEntire(it)?.groupValues?.get(1) }.distinct()
        return if (its.isEmpty() || its.any { it in here }) null
            else "Made for another processor (${its.joinToString()}); this panel needs ${here.firstOrNull()}" + (if ("armeabi-v7a" in here) " or armeabi-v7a." else ".")
    }

    fun splitProblem(split: Boolean) = if (split) "Only a part of an app that comes in several APKs. Look for a single, \"universal\" APK." else null

    /** Moved, not copied: its size is needed once more, and what it unpacks. */
    fun roomProblem(size: Long, free: Long, keep: Long) =
        if (free >= size * 2 + keep) null else "Not enough room on the panel: ${free / 1048576} MB free, ${(size * 2 + keep) / 1048576} MB needed."

    /** pm's answer in short: "Failure [INSTALL_FAILED_X: why]", the last such line. */
    fun refused(output: String): String {
        val f = output.lines().lastOrNull { "Failure" in it || "INSTALL_" in it } ?: output.trim().lines().lastOrNull().orEmpty()
        return "Android did not take it: " + (Regex("\\[(.*)]").find(f)?.groupValues?.get(1) ?: f).trim().take(300).ifEmpty { "no reason told" }
    }
}
