package net.bruestel.ohpanel.system

import android.util.Log

/** A shell command as root. On the NSPanel Pro su works for any app (`su 0 sh -c`, AOSP's su). */
object Root {
    private const val TAG = "OHpanel.Root"

    data class Result(val code: Int, val output: String) {
        val ok get() = code == 0
    }

    fun run(command: String): Result {
        val p = ProcessBuilder("su", "0", "sh", "-c", command).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        val code = p.waitFor()
        if (code != 0) Log.w(TAG, "`$command`: exit $code $out")
        return Result(code, out)
    }

    /**
     * As [run], in init's mount namespace: there /data/data shows every app's data. An app's own
     * namespace (and su started from it) shows only its own (Android 11's app data isolation).
     */
    fun runGlobal(command: String): Result = run("nsenter -t 1 -m -- sh -c ${quote(command)}")

    /** A value safe inside single quotes in a shell command. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
