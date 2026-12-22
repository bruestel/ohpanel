package net.bruestel.ohpanel.device

import android.content.Context
import net.bruestel.ohpanel.device.nspanelpro.EwelinkBus
import net.bruestel.ohpanel.device.nspanelpro.EwelinkRelayModes
import net.bruestel.ohpanel.device.nspanelpro.StRelayDriver
import net.bruestel.ohpanel.relay.RelayDriver
import net.bruestel.ohpanel.relay.RelayModes

/**
 * What differs by the device OHpanel runs on, each device's own in a package here (nspanelpro). Decided by the hardware
 * found, not by the model's name. Another device with relays: its RelayDriver, asked for here.
 */
object Device {
    /** How many relays there are; the one place that says so. */
    val relayCount: Int get() = StRelayDriver.present

    /** How each relay is now, null for one that cannot be read (the status page). */
    fun relayStates(): List<Boolean?> = StRelayDriver.states()

    /** The relays' driver, null on a device without relays. */
    fun relays(bus: EwelinkBus): RelayDriver? = if (StRelayDriver.present > 0) StRelayDriver(bus) else null

    /** The relays' modes, null where there is nothing to set. */
    fun relayModes(context: Context): RelayModes? = if (StRelayDriver.present > 0) EwelinkRelayModes(context, StRelayDriver.present) else null
}
