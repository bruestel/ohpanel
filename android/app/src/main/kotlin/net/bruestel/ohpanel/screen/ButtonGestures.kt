package net.bruestel.ohpanel.screen

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A press as the ESP32's front buttons count them (ESP32 0.28.0, forum #179). */
enum class Press(val event: String) { SINGLE("SINGLE"), DOUBLE("DOUBLE"), TRIPLE("TRIPLE"), HOLD("HOLD"), CLEAR("CLEAR") }

/** after a tap: how long another may follow (a third of a second, as the ESP32's) */
private const val MORE_MS = 333L
/** held this long: a hold (0.8 s, as the ESP32's) */
private const val HOLD_MS = 800L

private class Taps { var n = 0; var job: Job? = null }

/**
 * A relay's button touched as the ESP32's front button is pressed: a tap, two or three in a row, or held. A single tap
 * waits a third of a second only where more is wanted ([wantsMore]: the entry has a double or triple); a hold counts
 * after 0.8 s and ends with [Press.CLEAR] as it is let go. Each tap has its tone at once, as it is let go, not only when
 * it is known what it does; a hold as it counts. [press] shows the button pressed while the finger is on it.
 */
fun Modifier.buttonPresses(wantsMore: Boolean, press: MutableInteractionSource, pressed: (Press) -> Unit): Modifier = composed {
    val scope = rememberCoroutineScope()
    val taps = remember { Taps() }
    // the action as configured now (the configuration may change while the button stays)
    val pressed by rememberUpdatedState(pressed)
    pointerInput(wantsMore) {
        awaitEachGesture {
            val down = awaitFirstDown()
            // a tap more on its way: the count waits for this one's end (the time runs from each release)
            taps.job?.cancel()
            val p = PressInteraction.Press(down.position)
            scope.launch { press.emit(p) }
            var gone = false   // the finger moved off (or another gesture took it): nothing pressed
            val up = withTimeoutOrNull(HOLD_MS) { waitForUpOrCancellation().also { if (it == null) gone = true } }
            if (gone) { scope.launch { press.emit(PressInteraction.Cancel(p)) }; return@awaitEachGesture }
            if (up == null) {
                // held: whatever was counted before goes, the hold is what counts
                taps.job?.cancel(); taps.n = 0
                ScreenItems.touched()
                pressed(Press.HOLD)
                try {
                    // until every finger is up, the moves kept from the pager: a hold ends as it is let go
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                } finally {
                    // also where the gesture is cut off (the button gone, its configuration changed): CLEAR goes
                    scope.launch { press.emit(PressInteraction.Release(p)) }
                    pressed(Press.CLEAR)
                }
                return@awaitEachGesture
            }
            scope.launch { press.emit(PressInteraction.Release(p)) }
            ScreenItems.touched()
            if (!wantsMore) { pressed(Press.SINGLE); return@awaitEachGesture }
            taps.n++
            taps.job = scope.launch {
                delay(MORE_MS)
                val n = taps.n
                taps.n = 0
                pressed(when (n) { 1 -> Press.SINGLE; 2 -> Press.DOUBLE; else -> Press.TRIPLE })
            }
        }
    }
}
