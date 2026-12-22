package net.bruestel.ohpanel.system

import net.bruestel.ohpanel.device.nspanelpro.EwelinkBackButton
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.nav.BackService

/**
 * Switches OHpanel's back button over other apps (nav.BackService): on when PanelMode's back button is OHpanel's,
 * set again at every start; off while the mode is unset. Only one back button at a time: as long as the eWeLink
 * app's is not the one chosen, its service is taken out of the list too, and `watch` has it switched off in eWeLink
 * should it come back (switched on in the eWeLink app). An accessibility service is switched on in Android's secure settings
 * (enabled_accessibility_services, a list split by ":") -- as root, the eWeLink app's entry left in it.
 *
 * The eWeLink app rewrites that list itself, with its own back button switched on: as it goes to the background
 * it sets it to its own service alone, as it comes to the front it empties it (MainApplication's foreground
 * listener). OHpanel's entry would go with it: `watch` puts it back as the setting changes.
 */
class OhpanelBackButton(private val context: Context, private val mode: PanelMode) {
    companion object {
        private const val TAG = "OHpanel.BackSwitch"
    }

    @Serializable
    data class State(
        /** as chosen in OHpanel */
        val enabled: Boolean,
        /** in Android's list of the accessibility services switched on */
        val listed: Boolean,
        /** connected: it shows over other apps */
        val running: Boolean,
    )

    private val component = "${context.packageName}/${BackService::class.java.name}"

    val enabled: Boolean get() = mode.managed && mode.back == PanelMode.BACK_OHPANEL

    private fun ewelinkUnwanted() = mode.managed && mode.back != PanelMode.BACK_EWELINK

    private fun services(): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }

    private fun listed() = services().any { it == component || it == "${context.packageName}/.nav.BackService" }

    fun state() = State(enabled, listed(), BackService.running)

    /**
     * Puts OHpanel's entry back whenever the list changes without it (the eWeLink app's rewrites); the eWeLink app's
     * entry, where its button is not the one chosen, out at once, and `foreign` to switch it off in eWeLink.
     */
    fun watch(scope: CoroutineScope, foreign: () -> Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val theirs = ewelinkUnwanted() && EwelinkBackButton.SERVICE in services()
                if (!theirs && (!enabled || listed())) return
                scope.launch {
                    runCatching { apply() }.onFailure { Log.w(TAG, "put back", it) }
                    if (theirs) foreign()
                }
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer,
        )
    }

    /** As chosen, should Android have it otherwise (after an install, a reset). Null when done or nothing to do. */
    fun apply(): String? {
        val others = services().filter {
            it != component && it != "${context.packageName}/.nav.BackService" && !(ewelinkUnwanted() && it == EwelinkBackButton.SERVICE)
        }
        val want = if (enabled) others + component else others
        if (want == services()) return null
        Log.i(TAG, "accessibility services: $want")
        val list = Root.quote(want.joinToString(":"))
        val r = Root.run(
            (if (want.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $list") +
                "; settings put secure accessibility_enabled ${if (want.isEmpty()) 0 else 1}"
        )
        return if (r.ok) null else "switching it failed: ${r.output.take(200)}"
    }
}
