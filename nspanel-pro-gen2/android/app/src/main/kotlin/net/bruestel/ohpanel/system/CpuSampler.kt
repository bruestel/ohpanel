package net.bruestel.ohpanel.system

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * The CPU's load over the last interval, per core and for all of them, from /proc/stat
 * (its "cpu" line and one "cpuN" line per core).
 */
class CpuSampler(private val intervalMs: Long = 2000) {
    @Volatile
    var loadPct: Double? = null
        private set

    /** per core, in the kernel's order (cpu0, cpu1, ...) */
    @Volatile
    var coresPct: List<Double> = emptyList()
        private set

    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            var last = read()
            while (isActive) {
                delay(intervalMs)
                val now = read() ?: continue
                val prev = last
                last = now
                if (prev == null) continue
                loadPct = load(prev["cpu"], now["cpu"])
                coresPct = now.keys.filter { it != "cpu" }.sortedBy { it.removePrefix("cpu").toInt() }
                    .mapNotNull { load(prev[it], now[it]) }
            }
        }
    }

    private fun load(a: Ticks?, b: Ticks?): Double? {
        if (a == null || b == null) return null
        val total = b.total - a.total
        val idle = b.idle - a.idle
        return if (total > 0) Math.round(1000.0 * (total - idle) / total) / 10.0 else null
    }

    private data class Ticks(val total: Long, val idle: Long)

    /** "cpu", "cpu0", ... to their ticks: all, and idle with iowait */
    private fun read(): Map<String, Ticks>? = runCatching {
        File("/proc/stat").readLines().filter { it.startsWith("cpu") }.associate { line ->
            val f = line.trim().split(Regex("\\s+"))
            val n = f.drop(1).map { it.toLong() }
            f[0] to Ticks(n.sum(), n[3] + n.getOrElse(4) { 0 })
        }
    }.getOrNull()
}
