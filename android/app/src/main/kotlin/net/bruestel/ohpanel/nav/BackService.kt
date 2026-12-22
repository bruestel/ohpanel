package net.bruestel.ohpanel.nav

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import net.bruestel.ohpanel.MainActivity

/**
 * OHpanel's back button over other apps: a small handle at the screen's left edge while another app than OHpanel
 * is in front (the panel has no keys, its navigation bar is hidden, and the eWeLink app's own button may be off).
 * A tap is Back, a long press brings OHpanel up. Over OHpanel itself it is not shown.
 *
 * An accessibility service (switched on by OHpanel, system/OhpanelBackButton): told only which window comes to the
 * front (TYPE_WINDOW_STATE_CHANGED), reading nothing of any; drawn as an accessibility overlay, which needs no
 * other permission.
 */
class BackService : AccessibilityService() {
    companion object {
        private const val TAG = "OHpanel.Back"
        /** connected now: for the web interface's state */
        @Volatile var running = false
            private set
        // in dp: on the Gen2 (density 160) as many pixels, on the first generation (240) half as many more
        private const val WIDTH = 30
        private const val HEIGHT = 72
    }

    private var handle: View? = null
    private var front: String? = null

    override fun onServiceConnected() {
        running = true
        val wm = getSystemService(WindowManager::class.java)
        val d = resources.displayMetrics.density
        val view = TextView(this).apply {
            text = "‹"
            textSize = 28f
            setTextColor(Color.rgb(0xE6, 0x4A, 0x19))   // OHpanel's orange
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                setColor(Color.argb(0xD9, 0x1C, 0x1C, 0x1E))
                cornerRadii = floatArrayOf(0f, 0f, 14 * d, 14 * d, 14 * d, 14 * d, 0f, 0f)   // round on the screen's side away from the edge
            }
            visibility = View.GONE
            contentDescription = "Back (hold: OHpanel)"
        }
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                performGlobalAction(GLOBAL_ACTION_BACK)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                startActivity(Intent(this@BackService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        view.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
        val params = WindowManager.LayoutParams(
            (WIDTH * d).toInt(), (HEIGHT * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        runCatching { wm.addView(view, params) }.onFailure { Log.e(TAG, "overlay", it) }
        handle = view
        Log.i(TAG, "connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // an app's activity coming up -- not a dialog, a toast, the keyboard or the system's bars
        val activity = runCatching { packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.getOrNull() ?: return
        front = activity.packageName
        handle?.visibility = if (front == packageName) View.GONE else View.VISIBLE
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        handle?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        handle = null
        super.onDestroy()
    }
}
