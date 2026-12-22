package net.bruestel.ohpanel.device.nspanelpro

import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.relay.RelayDriver
import net.bruestel.ohpanel.system.Root
import java.io.File

/**
 * The Gen2's two relays (the kernel driver st_relay: /sys/class/st_relay/relay1, relay2, "0" or "1"), kept in step
 * with the eWeLink app, which runs beside OHpanel and switches them too (its screen, its app, the cloud, Matter,
 * Home Assistant, its rules).
 *
 * - Switched: through the eWeLink app (EwelinkBus), so its rules hold and it shows the change. Without it running
 *   (stopped), written to the file directly, as root.
 * - Followed: the driver logs every write to the kernel's log ("relay1_value = 1"), whoever wrote it: `dmesg -w`
 *   (/dev/kmsg, each reader its own place: nothing taken from Android's logd), at once. The eWeLink app tells
 *   nothing of a change on its own.
 */
class StRelayDriver(private val bus: EwelinkBus) : RelayDriver {
    companion object {
        private const val TAG = "OHpanel.Relays"
        private const val DIR = "/sys/class/st_relay"
        private const val EWELINK_CHECK_MS = 30_000L
        private val LINE = Regex("""^\[\s*([\d.]+)\].*relay(\d)_value = (\d)""")

        /**
         * How many there are, counted once: the files present, up to the first one missing. None on the first
         * generation (NSPanel Pro, Pro 120, Android 8.1): its firmware has the driver too, with relay1 to relay4 and
         * nothing behind them.
         */
        val present: Int by lazy {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) 0 else (1..8).takeWhile { file(it).exists() }.size
        }

        private fun file(n: Int) = File("$DIR/relay$n")

        /** How each is, null for one that cannot be read. */
        fun states(): List<Boolean?> = (1..present).map { n -> runCatching { file(n).readText().trim() == "1" }.getOrNull() }
    }

    override val count: Int = present

    /** A file that cannot be read: off. */
    override fun read(): List<Boolean> = states().map { it ?: false }

    override fun start(scope: CoroutineScope, refresh: () -> Unit, changed: (Int, Boolean) -> Unit) {
        // the kernel's log, followed
        scope.launch(Dispatchers.IO) {
            while (true) {
                runCatching { follow(refresh, changed) }.onFailure { Log.w(TAG, "following the kernel's log", it) }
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
    }

    private fun follow(refresh: () -> Unit, changed: (Int, Boolean) -> Unit) {
        // the log from the panel's start comes first: only what is newer counts (the kernel's time is the uptime)
        val since = SystemClock.uptimeMillis() / 1000.0 - 1
        refresh()
        val p = Root.start("exec dmesg -w")
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                val m = LINE.find(line) ?: return@forEachLine
                if ((m.groupValues[1].toDoubleOrNull() ?: 0.0) < since) return@forEachLine
                val n = m.groupValues[2].toInt()
                if (n in 1..count) changed(n, m.groupValues[3] == "1")
            }
        } finally {
            p.destroy()
        }
    }

    override fun set(n: Int, on: Boolean): String? {
        // through the eWeLink app while it runs (known ahead: a root shell asked at each press took 0.1 s of it); not
        // answering (gone, starting anew) or its broker not there (Termux stopped): written directly -- but never past
        // the interlock (two relays of one motor on together): with it, only what switches off, or one with the
        // others off
        if (ewelinkRunning) {
            val problem = bus.switch(n, on)
            if (problem == null || problem.startsWith(EwelinkBus.REFUSED)) return problem
            if (problem == EwelinkBus.NO_ANSWER) ewelinkRunning = false
            Log.w(TAG, problem)
        }
        if (on && read().withIndex().any { (i, other) -> other && i != n - 1 } && EwelinkRelayModes.interlock())
            return "interlocked, and the eWeLink app is not there to switch the other relay off"
        Log.i(TAG, "past the eWeLink app: relay $n written directly")
        val r = Root.run("echo ${if (on) 1 else 0} > $DIR/relay$n")
        return if (r.ok) null else "switching failed: ${r.output.take(200)}"
    }

    /** Whether the eWeLink app runs, looked at every EWELINK_CHECK_MS (start). */
    @Volatile private var ewelinkRunning = true

    private fun checkEwelink() { ewelinkRunning = Root.run("pidof ${EwelinkConfig.PACKAGE}").ok }
}
