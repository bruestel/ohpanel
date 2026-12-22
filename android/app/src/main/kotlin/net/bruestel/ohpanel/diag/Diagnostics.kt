package net.bruestel.ohpanel.diag

import android.os.SystemClock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.system.Root

/**
 * What the Diagnostics page shows beside the log: how the panel last started, what crashed, the kernel's log.
 * All read as root (an app sees none of it).
 *
 * The boot counter: the bootloader counts every start in vendor storage (user_reboot_count) and init's
 * clean_vendor_storage sets it back to 0 once the panel has been up a while; at 5 the panel restores its factory
 * firmware (docs/nspanel-pro-gen2.md, "Boot loop and factory restore"). Read from the log, where both write it.
 * An Incremental FS mount (/data/incremental) is what caused those boot loops: an app installed incrementally.
 */
object Diagnostics {
    private val FILE = Regex("^[A-Za-z0-9_.-]{1,80}$")
    private val DIRS = mapOf("tombstone" to "/data/tombstones", "anr" to "/data/anr", "pstore" to "/sys/fs/pstore")
    private val DMESG = Regex("""^<(\d+)>\[\s*([\d.]+)\]\s?(.*)$""")
    private val ESCAPED = Regex("""\\x[0-9a-fA-F]{2}""")

    /** The boot counter of this start, once found: it does not change while the panel runs (the log rolls over). */
    @Volatile private var bootCounter: Int? = null

    @Serializable
    data class Crash(val kind: String, val name: String, val time: Long, val size: Long, val process: String?)

    @Serializable
    data class Overview(
        @SerialName("boot_reason") val bootReason: String?,
        @SerialName("uptime_s") val uptimeS: Long,
        /** the starts the bootloader counted, null when the log no longer tells */
        @SerialName("boot_counter") val bootCounter: Int?,
        /** apps installed incrementally: what made the kernel panic at every start */
        val incremental: Int,
        /** what the kernel kept of the start before (pstore): a crash report when it panicked */
        val pstore: List<Crash>,
        val crashes: List<Crash>,
    )

    @Serializable
    data class KernelLine(val t: Double, val level: Int, val msg: String)

    @Serializable
    data class Kernel(val lines: List<KernelLine>, val total: Int, val errors: Int, val warnings: Int)

    fun overview(): Overview {
        val first = Root.run("getprop sys.boot.reason; ls /data/incremental 2>/dev/null | wc -l").output.lines()
        val reason = first.getOrNull(0)?.trim()?.ifEmpty { null }
        val incremental = first.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        // the whole log searched once (1.5 s), then kept
        val counter = bootCounter ?: Root.run("logcat -b all -d | grep -o 'user_reboot_count[^0-9]*[0-9]*' | tail -1").output
            .trim().takeLast(3).filter { it.isDigit() }.toIntOrNull()?.also { bootCounter = it }
        return Overview(reason, SystemClock.elapsedRealtime() / 1000, counter, incremental, list("pstore"), list("tombstone") + list("anr"))
    }

    /**
     * Deletes a crash report (a tombstone, an ANR, the kernel's report of a panic), or all of `kind` when `name` is
     * null ("all": tombstones and ANRs). Null when done, else why not.
     */
    fun delete(kind: String, name: String?): String? {
        val kinds = if (kind == "all") listOf("tombstone", "anr") else listOf(kind)
        if (kinds.any { it !in DIRS }) return "kind: tombstone, anr, pstore or all"
        if (name != null && (kind == "all" || !FILE.matches(name))) return "not a report: $name"
        if (kind == "pstore" && name != null && !name.startsWith("dmesg-ramoops")) return "only the kernel's crash report"
        val files = if (name != null) listOf("${DIRS.getValue(kind)}/$name")
            else kinds.flatMap { k -> list(k).map { "${DIRS.getValue(k)}/${it.name}" } }
        if (files.isEmpty()) return null
        val r = Root.run("rm -f " + files.joinToString(" ") { Root.quote(it) })
        return if (r.ok) null else "deleting failed: ${r.output.take(200)}"
    }

    /** The files of a kind, newest first, with the process each tells of. */
    private fun list(kind: String): List<Crash> {
        val dir = DIRS.getValue(kind)
        // name, mtime, size, and the process: a tombstone's ">>> name <<<", an ANR's "Cmd line:"
        // (the kernel's reports name no process: not searched, 0.8 s for nothing)
        val process = if (kind == "pstore") "p=; " else
            """p=${'$'}(grep -m1 -oE '>>> [^<]+ <<<|Cmd line: .*' "${'$'}f" 2>/dev/null | sed -E 's/^>>> | <<<${'$'}|^Cmd line: //g'); """
        val script = """for f in $dir/*; do [ -f "${'$'}f" ] || continue; """ + process +
            """echo "${'$'}(basename "${'$'}f")|${'$'}(stat -c %Y "${'$'}f")|${'$'}(stat -c %s "${'$'}f")|${'$'}p"; done"""
        return Root.run(script).output.lines().mapNotNull { l ->
            val p = l.split('|', limit = 4)
            if (p.size < 4 || !FILE.matches(p[0])) return@mapNotNull null
            Crash(kind, p[0], (p[1].toLongOrNull() ?: 0) * 1000, p[2].toLongOrNull() ?: 0, p[3].trim().ifEmpty { null })
        }.sortedByDescending { it.time }
    }

    /** A file listed above, its text; null if there is no such. */
    fun file(kind: String, name: String): String? {
        val dir = DIRS[kind] ?: return null
        if (!FILE.matches(name)) return null
        val r = Root.run("cat ${Root.quote("$dir/$name")}")
        return if (r.ok) r.output else null
    }

    /**
     * The kernel's log (dmesg): its own lines (facility 0), not what the system writes into it (init, the
     * SELinux audit) nor the audit's own complaints that it drops some ("audit: rate limit exceeded", hundreds an
     * hour -- SELinux is permissive here and logs every access it would deny); `all` takes those too. `problems`:
     * errors and warnings only (level 4 and below).
     */
    fun kernel(all: Boolean, problems: Boolean, max: Int = 1500): Kernel {
        val parsed = Root.run("dmesg -r").output.lines().mapNotNull { l ->
            val m = DMESG.find(l) ?: return@mapNotNull null
            val pri = m.groupValues[1].toInt()
            // dmesg -r escapes control characters (tabs, carriage returns) as \xNN
            val msg = m.groupValues[3].let { if ("\\x" in it) it.replace(ESCAPED, " ") else it }.trimEnd()
            // the WiFi driver (AIC) writes its own info and trace lines at warning level: taken at its word
            val level = if ("(LOGINFO)" in msg || "(LOGTRACE)" in msg) 6 else pri % 8
            Triple(pri / 8, KernelLine(m.groupValues[2].toDouble(), level, msg), Unit)
        }
        val own = parsed.filter { all || (it.first == 0 && !it.second.msg.startsWith("audit:") && "avc:" !in it.second.msg) }
            .map { it.second }
        val shown = own.filter { !problems || it.level <= 4 }
        return Kernel(shown.takeLast(max), own.size, own.count { it.level <= 3 }, own.count { it.level == 4 })
    }
}
