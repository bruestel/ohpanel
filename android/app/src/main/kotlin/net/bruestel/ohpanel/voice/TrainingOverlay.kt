package net.bruestel.ohpanel.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.screen.TrainingScreen
import net.bruestel.ohpanel.voice.wake.WakeTraining

/** The wake word's training on the whole screen, over whatever is in front, while it is recorded; the screen kept on ([onShow]: as touched). */
class TrainingOverlay(private val context: Context, private val scope: CoroutineScope, private val onShow: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)

    @SuppressLint("ClickableViewAccessibility")
    fun start() {
        scope.launch(Dispatchers.Main) {
            WakeTraining.view.map { it?.id }.distinctUntilChanged().collectLatest { id ->
                if (id == null) return@collectLatest
                val s = OverlayView(context) { theme -> TrainingScreen(theme) }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.OPAQUE,
                ).apply { title = "OHpanel wake word training" }
                try {
                    wm.addView(s.view, lp)
                    while (true) { runCatching(onShow); delay(5_000) }
                } catch (e: WindowManager.BadTokenException) {
                    Log.w("OHpanel.Training", "screen", e); WakeTraining.command("cancel", "the overlay")
                } finally {
                    runCatching { wm.removeView(s.view) }
                    s.stop()
                }
            }
        }
    }
}
