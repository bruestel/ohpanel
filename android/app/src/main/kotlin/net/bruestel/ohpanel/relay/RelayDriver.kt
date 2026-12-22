package net.bruestel.ohpanel.relay

import kotlinx.coroutines.CoroutineScope

/**
 * A device's relays: how they are read, switched and followed. Each device with relays has its own (device/), chosen by
 * the hardware found (Device); what OHpanel makes of them is the same everywhere (Relays).
 */
interface RelayDriver {
    /** How many there are, at least one. */
    val count: Int

    /** How they are now, relay 1 first. */
    fun read(): List<Boolean>

    /** Switches relay `n` (1 to [count]); null when done, else why not. */
    fun set(n: Int, on: Boolean): String?

    /**
     * Follows changes whoever makes them, until `scope` ends: `changed` for one relay as told, `refresh` to have them
     * all read again. Relays reads them every few seconds besides: a driver that is told nothing does nothing here.
     */
    fun start(scope: CoroutineScope, refresh: () -> Unit, changed: (n: Int, on: Boolean) -> Unit) {}
}
