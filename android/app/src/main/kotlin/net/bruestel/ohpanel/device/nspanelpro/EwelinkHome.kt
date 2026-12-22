package net.bruestel.ohpanel.device.nspanelpro

import android.content.Context

/**
 * The eWeLink app's "Home App": the app it starts after its own start and on Home and Back
 * (`LAUNCHABLE_HOME_APP` in its plain_config.xml; missing = eWeLink itself). Set through
 * EwelinkConfig, which restarts eWeLink -- it then brings the chosen app to the front itself
 * (LaunchAppSelectFragment.checkLaunchAppSet).
 */
object EwelinkHome {
    const val EWELINK = EwelinkConfig.PACKAGE
    private const val KEY = "LAUNCHABLE_HOME_APP"
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** The chosen app's package, null when the eWeLink app is not there. */
    fun get(): String? {
        val xml = EwelinkConfig.read() ?: return null
        return EwelinkConfig.string(xml, KEY)?.takeIf { it.isNotEmpty() } ?: EWELINK
    }

    fun valid(pkg: String) = PACKAGE.matches(pkg)

    /** Makes `pkg` the Home App; null when done, else why not. */
    fun set(context: Context, pkg: String): String? {
        if (!PACKAGE.matches(pkg)) return "not a package name: $pkg"
        return EwelinkConfig.put(context, change(pkg))
    }

    /** The change in the eWeLink app's settings that makes `pkg` the Home App (PanelSetup, with the rest). */
    fun change(pkg: String): Map<String, Any?> = mapOf(KEY to pkg)
}
