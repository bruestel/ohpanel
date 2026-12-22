package net.bruestel.ohpanel.system

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import kotlinx.serialization.Serializable

/**
 * How the panel hangs: across or upright, for one whose screen is not square (the NSPanel Pro 120). Turned as the
 * eWeLink app's own setting turns it (Display, Screen direction): through the firmware's "smatek" service, whose
 * setRotation -- asked of no permission -- locks Android's rotation and, on the first generation, notes it for the
 * bootloader (the partition keypart), so the panel starts turned as well. Not by Android's user_rotation alone: what
 * that counts from changes with the bootloader's note at the next start. The eWeLink app takes the direction from
 * the screen as it starts, so the two never disagree.
 */
object Orientation {
    private const val TAG = "OHpanel.Orientation"
    const val LANDSCAPE = "landscape"
    const val PORTRAIT = "portrait"

    @Serializable
    data class State(
        /** as the screen is now */
        val orientation: String,
        /** whether it can be turned here: not a square one, nor without the firmware's service */
        val supported: Boolean,
    )

    /** The screen as it is turned now (the application's WindowManager may still have it as the app started). */
    fun screen(context: Context) = DisplayMetrics().also {
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
    }

    fun state(context: Context): State {
        val dm = screen(context)
        return State(if (dm.heightPixels > dm.widthPixels) PORTRAIT else LANDSCAPE,
            dm.widthPixels != dm.heightPixels && service(context) != null)
    }

    /** The firmware's SmatekManager (in its framework, not in the SDK), null without it. */
    @SuppressLint("WrongConstant")
    private fun service(context: Context): Any? = runCatching { context.getSystemService("smatek") }.getOrNull()

    /** Turns the screen and waits until it is; why not, or null. Not on the main thread. */
    fun set(context: Context, to: String): String? {
        val now = state(context)
        if (!now.supported) return "this panel's screen cannot be turned"
        if (now.orientation == to) return null
        val smatek = service(context) ?: return "this panel's screen cannot be turned"
        runCatching {
            smatek.javaClass.getMethod("setRotation", String::class.java).invoke(smatek, if (to == PORTRAIT) "0" else "90")
        }.onFailure {
            Log.w(TAG, "setRotation", it)
            return "the firmware's service did not take it"
        }
        val until = SystemClock.elapsedRealtime() + 5000
        while (state(context).orientation != to) {
            if (SystemClock.elapsedRealtime() > until) return "the screen did not turn"
            Thread.sleep(100)
        }
        Log.i(TAG, to)
        return null
    }
}
