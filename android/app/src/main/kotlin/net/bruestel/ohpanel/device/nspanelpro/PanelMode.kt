package net.bruestel.ohpanel.device.nspanelpro

import net.bruestel.ohpanel.system.AppSwitchAnimations
import net.bruestel.ohpanel.system.OhpanelBackButton
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How OHpanel runs on the panel, chosen once after the install (on the panel's screen or in the web interface):
 *
 * - **interface**: OHpanel is the panel's interface -- the eWeLink app's Home App, its start screen in OHpanel's
 *   look, OHpanel's back button over other apps
 * - **beside**: beside the eWeLink app, which stays the interface -- its Home App itself, its own start screen and
 *   its own back button
 * - **custom**: each part as set in Settings → Android, starting from how they are as it is chosen
 *
 * Until chosen ("unset") OHpanel changes nothing of the eWeLink app's and shows no back button of its own. Once
 * chosen, the parts are set again at every start (the Home App too, except with custom: there it is the eWeLink
 * app's own setting).
 *
 * Only one back button at a time: OHpanel's, the eWeLink app's or none -- one choice, so both are never on.
 */
class PanelMode(private val context: Context) {
    companion object {
        private const val TAG = "OHpanel.Mode"
        const val UNSET = "unset"
        const val INTERFACE = "interface"
        const val BESIDE = "beside"
        const val CUSTOM = "custom"
        const val BACK_OHPANEL = "ohpanel"
        const val BACK_EWELINK = "ewelink"
        const val BACK_NONE = "none"
        val MODES = setOf(INTERFACE, BESIDE, CUSTOM)
        val BACKS = setOf(BACK_OHPANEL, BACK_EWELINK, BACK_NONE)

        private val current = MutableStateFlow<String?>(null)
        /** The mode for the panel's screen (MainActivity): null until the web service has read it. */
        val flow: StateFlow<String?> = current

        /** The running one, for the panel's screen to choose with. */
        @Volatile var setup: PanelSetup? = null
    }

    private val prefs = context.getSharedPreferences("panel", Context.MODE_PRIVATE)

    val mode: String get() = prefs.getString("mode", UNSET)!!
    val managed: Boolean get() = mode != UNSET
    val custom: Boolean get() = mode == CUSTOM
    val back: String get() = prefs.getString("back", BACK_NONE)!!
    val startScreen: Boolean get() = prefs.getBoolean("start_screen", false)

    /** Taken once (migrate): until then nothing is set, nor asked. */
    val decided: Boolean get() = prefs.contains("mode")

    /** What /api/v1/info tells: "pending" until decided, so no page asks yet. */
    val reported: String get() = if (decided) mode else "pending"

    fun publish() { current.value = if (decided) mode else null }

    internal fun save(mode: String? = null, back: String? = null, startScreen: Boolean? = null) {
        prefs.edit().apply {
            mode?.let { putString("mode", it) }
            back?.let { putString("back", it) }
            startScreen?.let { putBoolean("start_screen", it) }
        }.commit()
        publish()
    }

    /**
     * A version before this one (its settings without a mode): with OHpanel as the Home App it ran as the interface,
     * its other settings kept. Else, and after a fresh install: unset. Taken only once the eWeLink app's settings
     * could be read (or are surely not there): a failed read early at boot is no answer. True once decided.
     */
    fun migrate(): Boolean {
        if (decided) return true
        val home = EwelinkHome.get()
        if (home == null && EwelinkConfig.present() != false) return false   // not readable yet: again later
        if (home == context.packageName) {
            val nav = context.getSharedPreferences("nav", Context.MODE_PRIVATE)
            val ewelink = context.getSharedPreferences("ewelink", Context.MODE_PRIVATE)
            val back = when {
                nav.getBoolean("back_button", true) -> BACK_OHPANEL
                ewelink.getBoolean("back_button", false) -> BACK_EWELINK
                else -> BACK_NONE
            }
            Log.i(TAG, "from an earlier version: interface, back button $back")
            save(INTERFACE, back, ewelink.getBoolean("start_screen", false))
        } else {
            prefs.edit().putString("mode", UNSET).commit()
        }
        publish()
        return true
    }
}

/** Sets the eWeLink app and Android as PanelMode says: in one restart of the eWeLink app where it can. */
class PanelSetup(
    private val context: Context,
    val mode: PanelMode,
    private val startScreen: EwelinkStartScreen,
    private val ewelinkBack: EwelinkBackButton,
    private val ohpanelBack: OhpanelBackButton,
) {
    companion object { private const val TAG = "OHpanel.Mode" }

    @Serializable
    data class State(
        val mode: String,
        val back: String,
        @SerialName("start_screen") val startScreen: EwelinkStartScreen.State,
        @SerialName("ohpanel_back") val ohpanelBack: OhpanelBackButton.State,
        @SerialName("ewelink_back") val ewelinkBack: EwelinkBackButton.State,
    )

    private val lock = Any()

    fun state() = State(mode.reported, mode.back, startScreen.state(), ohpanelBack.state(), ewelinkBack.state())

    /** Chooses a mode, all its parts set; null when done, else why not. */
    fun choose(m: String): String? {
        if (m !in PanelMode.MODES) return "mode: interface, beside or custom"
        Log.i(TAG, "mode $m")
        return synchronized(lock) {
            when (m) {
                PanelMode.INTERFACE -> mode.save(m, PanelMode.BACK_OHPANEL, true)
                PanelMode.BESIDE -> mode.save(m, PanelMode.BACK_EWELINK, false)
                // custom: the parts as they are now -- after another mode its settings, else as the panel has them
                else -> if (mode.managed) mode.save(m) else {
                    val back = when {
                        ewelinkBack.state().shown == true -> PanelMode.BACK_EWELINK
                        ohpanelBack.state().listed -> PanelMode.BACK_OHPANEL
                        else -> PanelMode.BACK_NONE
                    }
                    mode.save(m, back, startScreen.state().active)
                }
            }
            apply()
        }
    }

    private fun customOnly(): String? = if (mode.custom) null else "only with \"Custom\" (How OHpanel runs)"

    /**
     * Custom: the parts set together, as saved on the page (null: left as it is) -- in one restart of the eWeLink
     * app. Null when done, else why not.
     */
    fun setCustom(home: String?, startScreen: Boolean?, back: String?): String? {
        customOnly()?.let { return it }
        if (back != null && back !in PanelMode.BACKS) return "back: ohpanel, ewelink or none"
        if (home != null && !EwelinkHome.valid(home)) return "not a package name: $home"
        return synchronized(lock) { mode.save(back = back, startScreen = startScreen); apply(home) }
    }

    /**
     * As chosen, should the eWeLink app or Android have it otherwise -- with interface and beside the Home App too
     * (with custom `customHome`, when saved), in the same restart. While unset only OHpanel's own back button, off. Null when done or nothing to do.
     */
    fun apply(customHome: String? = null): String? = synchronized(lock) {
        if (!mode.decided) return "not decided yet"
        val home = when (mode.mode) {
            PanelMode.INTERFACE -> context.packageName
            PanelMode.BESIDE -> EwelinkHome.EWELINK
            else -> customHome
        }
        // unset: OHpanel's own off, nothing else (the animations between apps as Android has them)
        if (!mode.managed) { AppSwitchAnimations.apply(context, false); return ohpanelBack.apply() }
        // OHpanel's own first: off before eWeLink's comes on, so never both
        ohpanelBack.apply()?.let { return it }
        val change = mutableMapOf<String, Any?>()
        val problem = runCatching { change += startScreen.changes() }.exceptionOrNull()?.message
        change += ewelinkBack.changes()
        if (home != null && EwelinkHome.get() != home) change += EwelinkHome.change(home)
        if (change.isNotEmpty()) {
            Log.i(TAG, "eWeLink: $change")
            EwelinkConfig.put(context, change)?.let { return it }
            startScreen.changed(change)
        }
        // no gliding from the eWeLink app to OHpanel while OHpanel is the Home App
        runCatching { AppSwitchAnimations.apply(context, EwelinkHome.get() == context.packageName) }
        // eWeLink rewrites Android's list as it starts again
        ohpanelBack.apply()?.let { return it }
        problem
    }
}
