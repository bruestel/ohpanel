package net.bruestel.ohpanel.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.screen.TimerPill
import net.bruestel.ohpanel.screen.TimerRing
import net.bruestel.ohpanel.voice.wake.WakeTraining

/**
 * The voice server's timers on the screen while another app is in front (the eWeLink app): the same pill and ringing
 * screen OHpanel draws over its own pages (screen/TimerLayer.kt), here in windows of their own over that app (as the
 * voice glow, [VoiceGlow]). While OHpanel is in front ([appInFront]) it draws them itself and these windows go.
 * A wake word's training covers OHpanel's own pages too ([TrainingOverlay]): the ringing in its window over it then.
 * A timer starting to ring turns the screen on ([onRing]), whichever draws it.
 */
class TimerOverlay(private val context: Context, private val scope: CoroutineScope, private val onRing: () -> Unit) {
    companion object {
        private const val TAG = "OHpanel.TimerOverlay"
        /** OHpanel's own screen is in front (MainActivity started) ... */
        val appInFront = MutableStateFlow(false)
        /** ... showing its pages, not the start screen (compiling after an update): it draws the timers itself */
        val pagesShown = MutableStateFlow(false)
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private var pill: OverlayView? = null
    private var ring: OverlayView? = null
    private var rungId: String? = null
    /** the pill's list opened, in its window */
    private val open = mutableStateOf(false)

    fun start() {
        scope.launch(Dispatchers.Main) {
            val training = WakeTraining.view.map { it != null }.distinctUntilChanged()
            combine(VoiceTimers.timers, appInFront, pagesShown, training) { list, front, pages, covered -> Triple(list, front && pages, covered) }.collectLatest { (list, front, covered) ->
                val ringing = list.firstOrNull { it.ringing }
                if (ringing != null && ringing.id != rungId) runCatching(onRing).onFailure { Log.w(TAG, "screen", it) }
                rungId = ringing?.id
                if (ringing != null && (!front || covered)) showRing() else { hide(ring); ring = null }
                if (ringing == null && !front && list.isNotEmpty()) showPill() else { hide(pill); pill = null; open.value = false }
            }
        }
    }

    private fun canDraw() = Settings.canDrawOverlays(context).also { if (!it) Log.w(TAG, "may not draw over other apps") }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPill() {
        if (pill != null || !canDraw()) return
        val s = OverlayView(context) { theme -> TimerPill(theme, open, scrim = false) }
        // a touch outside the pill and its list closes the list
        s.view.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) open.value = false; false }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; title = "OHpanel timers" }
        runCatching { wm.addView(s.view, lp); pill = s }.onFailure { Log.w(TAG, "pill", it); s.stop() }
    }

    private fun showRing() {
        if (ring != null || !canDraw()) return
        val s = OverlayView(context) { theme -> TimerRing(theme) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "OHpanel timer ringing" }
        runCatching { wm.addView(s.view, lp); ring = s }.onFailure { Log.w(TAG, "ring", it); s.stop() }
    }

    private fun hide(s: OverlayView?) {
        s ?: return
        runCatching { wm.removeView(s.view) }
        s.stop()
    }
}
