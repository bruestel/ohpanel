package net.bruestel.ohpanel.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.screen.Design
import net.bruestel.ohpanel.screen.Format
import net.bruestel.ohpanel.screen.Geo
import net.bruestel.ohpanel.screen.Theme
import net.bruestel.ohpanel.screen.TimerPill
import net.bruestel.ohpanel.screen.TimerRing
import net.bruestel.ohpanel.screen.WithGeo

/**
 * The voice server's timers on the screen while another app is in front (the eWeLink app): the same pill and ringing
 * screen OHpanel draws over its own pages (screen/TimerLayer.kt), here in windows of their own over that app (as the
 * voice glow, [VoiceGlow]). While OHpanel is in front ([appInFront]) it draws them itself and these windows go.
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
    private class Shown(val view: ComposeView, val owner: Owner)
    private var pill: Shown? = null
    private var ring: Shown? = null
    private var rungId: String? = null
    /** the pill's list opened, in its window */
    private val open = mutableStateOf(false)

    fun start() {
        scope.launch(Dispatchers.Main) {
            combine(VoiceTimers.timers, appInFront, pagesShown) { list, front, pages -> list to (front && pages) }.collectLatest { (list, front) ->
                val ringing = list.firstOrNull { it.ringing }
                if (ringing != null && ringing.id != rungId) runCatching(onRing).onFailure { Log.w(TAG, "screen", it) }
                rungId = ringing?.id
                if (ringing != null && !front) showRing() else { hide(ring); ring = null }
                if (ringing == null && !front && list.isNotEmpty()) showPill() else { hide(pill); pill = null; open.value = false }
            }
        }
    }

    private fun canDraw() = Settings.canDrawOverlays(context).also { if (!it) Log.w(TAG, "may not draw over other apps") }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPill() {
        if (pill != null || !canDraw()) return
        val s = composeView { theme -> TimerPill(theme, open, scrim = false) }
        // a touch outside the pill and its list closes the list
        s.view.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) open.value = false; false }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; title = "OHpanel timers" }
        runCatching { wm.addView(s.view, lp); pill = s }.onFailure { Log.w(TAG, "pill", it); s.owner.stop() }
    }

    private fun showRing() {
        if (ring != null || !canDraw()) return
        val s = composeView { theme -> TimerRing(theme) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "OHpanel timer ringing" }
        runCatching { wm.addView(s.view, lp); ring = s }.onFailure { Log.w(TAG, "ring", it); s.owner.stop() }
    }

    private fun hide(s: Shown?) {
        s ?: return
        runCatching { wm.removeView(s.view) }
        s.owner.stop()
    }

    /** A window's Compose content in OHpanel's look: its design, the theme of its background, the screen's scale. */
    private fun composeView(content: @Composable (Theme) -> Unit): Shown {
        val owner = Owner().also { it.start() }
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val design = produceState(if (Design.ready) Design.get(context) else null) {
                    if (value == null) value = withContext(Dispatchers.IO) { Design.get(context) }
                }.value ?: return@setContent
                val config by PanelConfig.current.collectAsState()
                val display = Format.obj(config, "display")
                val background = Format.str(display, "background", design.defaultBackground)
                val theme = remember(background, display) { design.theme(background).with(display) }
                // the whole screen's scale, as OHpanel's pages have it (this window is smaller)
                val geo = remember {
                    val dm = DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }
                    Geo(dm.widthPixels, dm.heightPixels, dm.density, context.resources.configuration.fontScale)
                }
                WithGeo(geo, design) { content(theme) }
            }
        }
        return Shown(v, owner)
    }

    /** What Compose needs of a window that is no activity's: a lifecycle (resumed while shown), saved state. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val life = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = life
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        fun start() { saved.performRestore(null); life.currentState = Lifecycle.State.RESUMED }
        fun stop() { life.currentState = Lifecycle.State.DESTROYED }
    }
}
