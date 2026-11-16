package net.bruestel.ohpanel.voice

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.panel.PanelConfig

/**
 * The voice server's timers on the screen, over whatever app is in front (as the voice glow, [VoiceGlow]):
 * - while timers run, a small chip at the top right, untouchable: each one's label and what is left (the next three);
 * - while one rings, the whole screen: its label, its announcement, a Stop button (DELETE on the server). The screen
 *   comes on ([onRing]).
 */
class TimerOverlay(private val context: Context, private val scope: CoroutineScope, private val onRing: () -> Unit) {
    companion object {
        private const val TAG = "OHpanel.TimerOverlay"
        private const val SHOWN = 3
        private val STOP = mapOf("de" to "Stopp", "fr" to "Arrêter", "es" to "Parar", "it" to "Ferma", "nl" to "Stop",
            "pt" to "Parar", "da" to "Stop", "sv" to "Stoppa", "nb" to "Stopp", "fi" to "Pysäytä", "bg" to "Спри",
            "cs" to "Zastavit", "el" to "Διακοπή", "et" to "Peata", "ga" to "Stop", "hr" to "Zaustavi", "hu" to "Leállítás",
            "lt" to "Sustabdyti", "lv" to "Apturēt", "mt" to "Waqqaf", "pl" to "Zatrzymaj", "ro" to "Oprește",
            "sk" to "Zastaviť", "sl" to "Ustavi")
        private val TIMER = mapOf("de" to "Timer", "fr" to "Minuteur", "es" to "Temporizador", "it" to "Timer",
            "nl" to "Timer", "pt" to "Temporizador", "pl" to "Minutnik", "cs" to "Časovač", "sk" to "Časovač")

        /** 4:05, 1:02:03 */
        fun left(ms: Long): String {
            val s = ((ms + 999) / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val dp = context.resources.displayMetrics.density
    private var chip: TextView? = null
    private var ringView: View? = null
    private var ringLabel: TextView? = null
    private var ringText: TextView? = null
    private var ringButton: Button? = null
    private var ringingId: String? = null

    fun start() {
        scope.launch(Dispatchers.Main) {
            VoiceTimers.timers.collectLatest { list ->
                val ringing = list.firstOrNull { it.ringing }
                if (ringing != null) showRing(ringing) else hideRing()
                val running = list.filter { !it.ringing }
                if (running.isEmpty()) { hideChip(); return@collectLatest }
                // counted down each second until the list changes
                while (true) {
                    showChip(running.take(SHOWN).joinToString("\n") { t ->
                        "⏱ " + (t.label.ifEmpty { TIMER[lang()] ?: "Timer" }) + "  " + left(t.due - VoiceTimers.serverNow())
                    })
                    delay(1000 - System.currentTimeMillis() % 1000)
                }
            }
        }
    }

    private fun lang() = PanelConfig.language.value.substringBefore('-').substringBefore('_')

    private fun canDraw() = Settings.canDrawOverlays(context).also { if (!it) Log.w(TAG, "may not draw over other apps") }

    private fun showChip(text: String) {
        chip?.let { it.text = text; return }
        if (!canDraw()) return
        val v = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(0xCC202124.toInt()) }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END; x = (16 * dp).toInt(); y = (16 * dp).toInt(); title = "OHpanel timers" }
        runCatching { wm.addView(v, lp); chip = v }.onFailure { Log.w(TAG, "chip", it) }
    }

    private fun hideChip() {
        chip?.let { runCatching { wm.removeView(it) } }
        chip = null
    }

    private fun showRing(t: VoiceTimers.Timer) {
        val label = t.label.ifEmpty { TIMER[lang()] ?: "Timer" }
        if (ringView != null) {
            ringingId = t.id
            ringLabel?.text = "⏰ $label"
            ringText?.text = t.announce
            ringButton?.text = STOP[lang()] ?: "Stop"
            return
        }
        if (!canDraw()) return
        runCatching(onRing).onFailure { Log.w(TAG, "screen", it) }
        ringingId = t.id
        val head = TextView(context).apply {
            text = "⏰ $label"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val sub = TextView(context).apply {
            text = t.announce
            setTextColor(0xFFDDDDDD.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setPadding(0, (12 * dp).toInt(), 0, (36 * dp).toInt())
        }
        val stop = Button(context).apply {
            text = STOP[lang()] ?: "Stop"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            isAllCaps = false
            background = GradientDrawable().apply { cornerRadius = 40 * dp; setColor(0xFFE53935.toInt()) }
            setPadding((56 * dp).toInt(), (18 * dp).toInt(), (56 * dp).toInt(), (18 * dp).toInt())
            setOnClickListener {
                // every one ringing: one Stop for all
                VoiceTimers.timers.value.filter { it.ringing }.forEach { VoiceTimers.stop(it.id) }
            }
        }
        val v = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xE6101114.toInt())
            setPadding((24 * dp).toInt(), 0, (24 * dp).toInt(), 0)
            addView(head); addView(sub)
            addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "OHpanel timer ringing" }
        runCatching { wm.addView(v, lp); ringView = v; ringLabel = head; ringText = sub; ringButton = stop }
            .onFailure { Log.w(TAG, "ring", it) }
    }

    private fun hideRing() {
        ringView?.let { runCatching { wm.removeView(it) } }
        ringView = null; ringLabel = null; ringText = null; ringButton = null; ringingId = null
    }
}
