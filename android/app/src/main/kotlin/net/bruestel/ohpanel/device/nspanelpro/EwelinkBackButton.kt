package net.bruestel.ohpanel.device.nspanelpro

import kotlinx.serialization.Serializable

/**
 * The eWeLink app's floating back button, its accessibility service's "❯" at the screen's edge (Back, and Home on a
 * long press): `ENABLE_ACCESSIBILITY_BUTTON` in its settings, on unless set. eWeLink reads it as it starts, so it is
 * set through EwelinkConfig, which restarts eWeLink (PanelSetup, with the rest). On when PanelMode's back button is
 * eWeLink's, else off -- and left as it is while the mode is unset.
 */
class EwelinkBackButton(private val mode: PanelMode) {
    companion object {
        private const val KEY = "ENABLE_ACCESSIBILITY_BUTTON"
        /** its accessibility service, in Android's list while it shows */
        const val SERVICE = "${EwelinkConfig.PACKAGE}/com.coolkit.nspanelpro.service.accessibility.BackButtonService"
    }

    @Serializable
    data class State(
        /** as chosen in OHpanel */
        val enabled: Boolean,
        /** as the eWeLink app has it; null without the eWeLink app */
        val shown: Boolean?,
    )

    val enabled: Boolean get() = mode.managed && mode.back == PanelMode.BACK_EWELINK

    fun state() = State(enabled, shown())

    private fun shown(): Boolean? = EwelinkConfig.read()?.let { EwelinkConfig.boolean(it, KEY) ?: true }

    /** What the eWeLink app's settings need for it as chosen; nothing while the mode is unset. */
    fun changes(): Map<String, Any?> {
        if (!mode.managed) return emptyMap()
        val shown = shown() ?: return emptyMap()
        return if (shown == enabled) emptyMap() else mapOf(KEY to enabled)
    }
}
