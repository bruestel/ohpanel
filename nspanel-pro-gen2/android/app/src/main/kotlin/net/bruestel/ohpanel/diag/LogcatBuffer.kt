package net.bruestel.ohpanel.diag

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.system.Root
import java.util.concurrent.TimeUnit

/**
 * Android's log (logcat: main, system, crash), followed for the Diagnostics page: a root logcat (an app reads its
 * own lines only) into a ring of the last lines, each numbered, so the page asks for what came since it last looked.
 * Runs while the page asks: started by the first request, ended two minutes after the last.
 *
 * Each line gets the name of its process (the panel's `ps`, looked at every few seconds): the eWeLink app runs
 * under Android's own user id, so a filter by app goes by process, not by uid.
 */
class LogcatBuffer(private val scope: CoroutineScope) {
    companion object {
        private const val TAG = "OHpanel.Logcat"
        private const val KEEP = 5000
        private const val IDLE_MS = 120_000L
        private val LINE = Regex("""^\s*(\d+\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*: (.*)$""")
        val LEVELS = "VDIWEF"
    }

    @Serializable
    data class Line(val seq: Long, val t: Long, val level: String, val tag: String, val pid: Int, val process: String, val msg: String)

    @Serializable
    data class Answer(val next: Long, val lines: List<Line>, val more: Boolean, val processes: List<String>, val running: Boolean)

    private val lines = ArrayDeque<Line>()
    private var seq = 0L
    private var lastAsked = 0L
    private var job: Job? = null
    @Volatile private var names: Map<Int, String> = emptyMap()

    /**
     * Lines since `since` at `level` or above, of `process` (its name, or the name before a ":" as an app's), with `q`
     * in them; without the SELinux audit's ("type=1400 audit(…): avc: denied", every process logs them here: SELinux
     * is permissive and logs each access it would deny) unless `audit`.
     */
    fun read(since: Long, level: String, process: String?, q: String?, audit: Boolean = false, max: Int = 1000): Answer {
        ensureRunning()
        val min = LEVELS.indexOf(level.uppercase().firstOrNull() ?: 'V').coerceAtLeast(0)
        val needle = q?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        synchronized(lines) {
            val all = lines.filter { it.seq > since }
            val hits = all.filter { l ->
                LEVELS.indexOf(l.level[0]).coerceAtLeast(0) >= min && (audit || !l.msg.startsWith("type=1400 audit(")) &&
                    (process.isNullOrEmpty() || l.process == process || l.process.startsWith("$process:")) &&
                    (needle == null || l.msg.lowercase().contains(needle) || l.tag.lowercase().contains(needle))
            }
            val out = hits.take(max)
            val next = if (hits.size > max) out.last().seq else (lines.lastOrNull()?.seq ?: since).coerceAtLeast(since)
            val processes = lines.map { it.process.substringBefore(':') }.filter { '.' in it }.distinct().sorted()
            return Answer(next, out, hits.size > max, processes, job?.isActive == true)
        }
    }

    /** Everything kept, as logcat writes it, for a download. */
    fun text(level: String, process: String?, q: String?, audit: Boolean): String =
        read(0, level, process, q, audit, Int.MAX_VALUE).lines.joinToString("\n") { l ->
            "%s %5d %s %s/%s: %s".format(java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT).format(l.t),
                l.pid, l.level, l.process, l.tag, l.msg)
        }

    @Synchronized
    private fun ensureRunning() {
        lastAsked = System.currentTimeMillis()
        if (job?.isActive == true) return
        job = scope.launch { refreshNames(); follow() }
    }

    private suspend fun follow() {
        Log.i(TAG, "following")
        // the last thousand lines first, then what comes; its pid first: it runs as root, so only root can end it
        // (a signal from this app to it is refused without a word)
        val p = ProcessBuilder("su", "0", "sh", "-c", "echo \$\$; exec logcat -v epoch -b main,system,crash -T 1000")
            .redirectErrorStream(true).start()
        val reader = p.inputStream.bufferedReader()
        val pid = reader.readLine()?.trim()?.toIntOrNull()
        fun end() { pid?.let { Root.run("kill $it") }; p.destroy() }
        try {
            val watchdog = scope.launch {
                while (isActive) {
                    delay(10_000)
                    if (System.currentTimeMillis() - lastAsked > IDLE_MS) {
                        Log.i(TAG, "nobody asked for two minutes: ending")
                        end(); break
                    }
                    refreshNames()
                }
            }
            while (true) {
                val raw = reader.readLine() ?: break
                val m = LINE.find(raw) ?: continue
                val (t, pid, _, lvl, tag, msg) = m.destructured
                val id = pid.toInt()
                val line = Line(0, (t.toDouble() * 1000).toLong(), lvl, tag, id, names[id] ?: "pid $id", msg)
                synchronized(lines) {
                    lines.addLast(line.copy(seq = ++seq))
                    while (lines.size > KEEP) lines.removeFirst()
                }
            }
            watchdog.cancel()
        } finally {
            end()
            p.waitFor(2, TimeUnit.SECONDS)
            Log.i(TAG, "ended")
        }
    }

    /** pid -> process name, from the panel's ps (as root: an app sees only its own processes). */
    private fun refreshNames() {
        val out = Root.run("ps -A -o PID=,NAME=").output
        val now = out.lines().mapNotNull { l ->
            val parts = l.trim().split(Regex("\\s+"), limit = 2)
            parts.getOrNull(0)?.toIntOrNull()?.let { it to (parts.getOrNull(1) ?: "?") }
        }.toMap()
        names = names + now   // ended ones kept: their last lines still name them
    }
}
