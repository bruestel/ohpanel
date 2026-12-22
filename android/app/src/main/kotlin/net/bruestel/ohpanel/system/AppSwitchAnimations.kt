package net.bruestel.ohpanel.system

import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * Android's animations between apps and of their windows, off while OHpanel is the panel's Home App: the eWeLink app
 * hands over to OHpanel as the panel starts, and its screen glided out sideways (an animation Android takes from the
 * eWeLink app's theme, not OHpanel's; OHpanel's own are off in its theme). Animations inside the apps
 * (animator_duration_scale) stay: OHpanel's own screen moves by them.
 *
 * Set back to Android's own only where OHpanel set them off (another Home App chosen, OHpanel's settings erased).
 */
object AppSwitchAnimations {
    private const val TAG = "OHpanel.Animations"
    private val KEYS = listOf("transition_animation_scale", "window_animation_scale")

    fun apply(context: Context, off: Boolean) {
        val prefs = context.getSharedPreferences("panel", Context.MODE_PRIVATE)
        val set = prefs.getBoolean("app_switch_animations_off", false)
        if (off) {
            val now = KEYS.all { Settings.Global.getString(context.contentResolver, it) == "0" || Settings.Global.getString(context.contentResolver, it) == "0.0" }
            if (now && set) return
            val r = Root.run(KEYS.joinToString("; ") { "settings put global $it 0" })
            if (r.ok) { prefs.edit().putBoolean("app_switch_animations_off", true).apply(); Log.i(TAG, "off") }
        } else if (set) {
            val r = Root.run(KEYS.joinToString("; ") { "settings delete global $it" })
            if (r.ok) { prefs.edit().putBoolean("app_switch_animations_off", false).apply(); Log.i(TAG, "Android's own again") }
        }
    }
}
