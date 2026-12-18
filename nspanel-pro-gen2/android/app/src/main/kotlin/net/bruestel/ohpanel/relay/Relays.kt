package net.bruestel.ohpanel.relay

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.system.Root
import net.bruestel.ohpanel.system.EwelinkBus

/**
 * The Gen2's two relays (the kernel driver st_relay: /sys/class/st_relay/relay1, relay2, "0" or "1"), kept in step
 * with the eWeLink app, which runs beside OHpanel and switches them too (its screen, its app, the cloud, Matter,
 * Home Assistant, its rules).
 *
 * - Switched: through the eWeLink app (EwelinkBus), so its rules hold and it shows the change. Without it running
 *   (stopped), written to the file directly, as root.
 * - Followed: the driver logs every write to the kernel's log ("relay1_value = 1"), whoever wrote it: `dmesg -w`
 *   (/dev/kmsg, each reader its own place: nothing taken from Android's logd), at once. The eWeLink app tells
 *   nothing of a change on its own. The files are read again every few seconds besides, should a line be missed.
 */
class Relays(private val scope: CoroutineScope, private val bus: EwelinkBus) {
    companion object {
        private const val TAG = "OHpanel.Relays"
        private const val DIR = RelayFiles.DIR
        private const val CHECK_MS = 5000L
        private const val EWELINK_CHECK_MS = 30_000L
        private const val EWELINK = "com.eWeLinkControlPanel"
        private val LINE = Regex("""^\[\s*([\d.]+)\].*relay(\d)_value = (\d)""")
    }

    @Serializable
    data class State(
        /** relay 1, relay 2: on */
        val relays: List<Boolean>,
        /** goes up with every change: GET /api/v1/relays?after= waits for the next */
        val version: Long,
    )

    /** How many there are: none on a panel without (Gen1). */
    val count: Int = RelayFiles.numbers.size

    private val state = MutableStateFlow(State(read(), 0))

    fun state(): State = state.value

    /** The state once it is newer than `after`, or as it is after `timeoutMs`. */
    suspend fun await(after: Long, timeoutMs: Long): State =
        withTimeoutOrNull(timeoutMs) { state.first { it.version > after } } ?: state.value

    private fun read(): List<Boolean> = (1..count).map { RelayFiles.read(it) ?: false }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(State) -> Unit>()

    /** Told every change (the panel's own screen: the relays' bars). */
    fun listen(l: (State) -> Unit) { listeners += l }

    private fun update(relays: List<Boolean>) {
        val now = state.value
        if (relays != now.relays) {
            val next = State(relays, now.version + 1)
            state.value = next
            listeners.forEach { it(next) }
        }
    }

    fun start() {
        if (count == 0) return
        // the kernel's log, followed
        scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching { follow() }.onFailure { Log.w(TAG, "following the kernel's log", it) }
                delay(5000)   // ended (it should not): again
            }
        }
        // whether the eWeLink app runs, for a press to know at once which way it switches
        scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching { checkEwelink() }
                delay(EWELINK_CHECK_MS)
            }
        }
        // and the files now and then
        scope.launch(Dispatchers.IO) {
            while (true) {
                delay(CHECK_MS)
                update(read())
            }
        }
    }

    private fun follow() {
        // the log from the panel's start comes first: only what is newer counts (the kernel's time is the uptime)
        val since = SystemClock.uptimeMillis() / 1000.0 - 1
        update(read())
        val p = Root.start("exec dmesg -w")
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                val m = LINE.find(line) ?: return@forEachLine
                if ((m.groupValues[1].toDoubleOrNull() ?: 0.0) < since) return@forEachLine
                val n = m.groupValues[2].toInt()
                if (n !in 1..count) return@forEachLine
                val relays = state.value.relays.toMutableList()
                relays[n - 1] = m.groupValues[3] == "1"
                update(relays)
            }
        } finally {
            p.destroy()
        }
    }

    /** Switches relay `n` (1, 2); null when done, else why not. */
    fun set(n: Int, on: Boolean): String? {
        if (n !in 1..count) return "no relay $n"
        // through the eWeLink app while it runs (known ahead: a root shell asked at each press took 0.1 s of it); not
        // answering, it is taken as gone: written directly
        var problem = if (ewelinkRunning) bus.switch(n, on) else null
        if (!ewelinkRunning || problem == "the eWeLink app did not answer") {
            if (ewelinkRunning) ewelinkRunning = false
            Log.i(TAG, "the eWeLink app is not running: relay $n written directly")
            val r = Root.run("echo ${if (on) 1 else 0} > $DIR/relay$n")
            problem = if (r.ok) null else "switching failed: ${r.output.take(200)}"
        }
        update(read())
        return problem
    }

    /** Whether the eWeLink app runs, looked at every EWELINK_CHECK_MS (start). */
    @Volatile private var ewelinkRunning = true

    private fun checkEwelink() { ewelinkRunning = Root.run("pidof $EWELINK").ok }
}
