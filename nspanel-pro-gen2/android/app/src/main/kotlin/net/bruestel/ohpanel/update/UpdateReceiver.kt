package net.bruestel.ohpanel.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.bruestel.ohpanel.OhpanelApp
import net.bruestel.ohpanel.system.Root

/**
 * After an update (from the web interface, or adb install): Android stopped this app and wakes it with
 * MY_PACKAGE_REPLACED. The web interface's service starts again, the screen comes to the front again (as root:
 * a receiver may not start an activity), and the update's outcome is noted.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        OhpanelApp.startWebService(context)
        val pending = goAsync()
        Thread {
            try {
                Updater(context).installed()
                Root.run("am start -n ${context.packageName}/.MainActivity")
            } finally {
                pending.finish()
            }
        }.start()
    }
}
