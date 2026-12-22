package net.bruestel.ohpanel

import android.app.Application
import android.content.Context
import android.content.Intent
import net.bruestel.ohpanel.web.WebService

class OhpanelApp : Application() {
    companion object {
        /** Starts the web interface's service; starting it again while it runs does nothing. */
        fun startWebService(context: Context) {
            context.startForegroundService(Intent(context, WebService::class.java))
        }
    }
}
