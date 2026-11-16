package net.bruestel.ohpanel.voice

import android.content.Context
import android.content.pm.PackageManager
import net.bruestel.ohpanel.system.Root

/** The panel's microphone: who has it (the voice assistant, one at a time), and the permission for it. */
object MicRecorder {
    /** the microphone taken by the voice assistant */
    val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** RECORD_AUDIO given by root, and allowed while OHpanel is not in front (the app op, not only in the foreground). */
    fun grant(context: Context): String? {
        val pkg = context.packageName
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val r = Root.run("pm grant $pkg android.permission.RECORD_AUDIO")
            if (!r.ok) return "permission: ${r.output}"
            Root.run("appops set $pkg RECORD_AUDIO allow")
        }
        return null
    }
}
