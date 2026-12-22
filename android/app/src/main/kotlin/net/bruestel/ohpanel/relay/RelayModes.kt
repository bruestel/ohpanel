package net.bruestel.ohpanel.relay

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How a device drives its relays beyond on and off (interlock, pulse, after a power cut), where it can be set. */
interface RelayModes {
    companion object {
        val POWER_ON = listOf("off", "on", "stay")
    }

    @Serializable
    data class Relay(
        val pulse: Boolean,
        /** ms */
        @SerialName("pulse_ms") val pulseMs: Int,
        /** after a power cut: off, on, stay */
        @SerialName("power_on") val powerOn: String,
        val separated: Boolean,
        /** the eWeLink thermostat that drives it, null when none */
        val thermostat: String? = null,
    )

    @Serializable
    data class Modes(val interlock: Boolean, val relays: List<Relay>)

    fun read(): Modes

    /** Checks and sets them; null when done, else why not. */
    fun set(m: Modes): String?
}
