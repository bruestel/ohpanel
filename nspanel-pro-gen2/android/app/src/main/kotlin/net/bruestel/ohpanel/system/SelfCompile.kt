package net.bruestel.ohpanel.system

import android.content.Context
import android.util.Log

/**
 * OHpanel compiled ahead of time. Installed with adb it runs from its APK, interpreted (dexopt
 * "run-from-apk"): its screen took 7.5 s to come up, compiled 1.5 s (a debuggable build "quicken", a release
 * build "speed"). Android would compile it some
 * night when idle; after every update it is slow until then. So at the start, when it is not compiled,
 * it asks for that itself (as root, in the background; it takes effect at the next start).
 */
object SelfCompile {
    private const val TAG = "OHpanel.Compile"

    fun ensure(context: Context) {
        val pkg = context.packageName
        // its own block: "[pkg]", "path: …", then "arm64: [status=…]"
        val status = Root.run("dumpsys package dexopt | grep -A2 '\\[$pkg\\]' | grep -o 'status=[a-z-]*'").output.trim()
        // a debuggable build gets no further than "quicken" (ART compiles no more of it): anything but running from
        // the APK will do, else it would compile again at every start
        if (status.isEmpty() || "run-from-apk" !in status) return
        Log.i(TAG, "not compiled ($status): compiling")
        val r = Root.run("cmd package compile -m speed -f $pkg")
        Log.i(TAG, "compiled: ${r.output.ifEmpty { "exit ${r.code}" }}")
    }
}
