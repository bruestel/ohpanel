package net.bruestel.ohpanel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The web interface runs from the start, also before the eWeLink app opens this app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) OhpanelApp.startWebService(context)
    }
}
