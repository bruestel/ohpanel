package net.bruestel.ohpanel.system

import android.util.Log

/**
 * Restarting the panel. Always through Android's PowerManager -- `svc power reboot`, as the
 * eWeLink app does it (SmatekManager.reboot) -- with its shutdown broadcasts and a clean
 * unmount, never a bare `reboot`. An app may not call PowerManager.reboot itself (REBOOT is
 * a system permission), so it runs as root.
 */
object Power {
    fun reboot() {
        Log.i("OHpanel.Power", "rebooting through the PowerManager")
        Root.run("svc power reboot")
    }
}
