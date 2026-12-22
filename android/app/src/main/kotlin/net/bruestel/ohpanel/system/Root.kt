package net.bruestel.ohpanel.system

import android.os.Build
import android.util.Log

/**
 * A shell command as root. On the NSPanel Pro su works for any app (AOSP's su). The command goes to the root shell on
 * its input, not as `sh -c` arguments: the first generation's su (Android 8.1) joins its arguments anew, so
 * `su 0 sh -c "settings put …"` ran `settings` alone.
 */
object Root {
    private const val TAG = "OHpanel.Root"

    data class Result(val code: Int, val output: String) {
        val ok get() = code == 0
    }

    fun run(command: String): Result {
        val p = start(command)
        val out = p.inputStream.bufferedReader().readText().trim()
        val code = p.waitFor()
        if (code != 0) Log.w(TAG, "`$command`: exit $code $out")
        return Result(code, out)
    }

    /** A root shell running [command], its output to be read as it comes (with its errors, unless [errors] is false). */
    fun start(command: String, errors: Boolean = true): Process {
        val p = ProcessBuilder("su", "0", "sh").redirectErrorStream(errors).start()
        p.outputStream.bufferedWriter().use { it.write(command); it.write("\n") }
        return p
    }

    /**
     * As [run], in init's mount namespace: there /data/data shows every app's data. An app's own
     * namespace (and su started from it) shows only its own (Android 11's app data isolation). Android 8.1 (the
     * first generation) has no such isolation, nor nsenter: there the command runs as it is.
     */
    fun runGlobal(command: String): Result =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) run("nsenter -t 1 -m -- sh -c ${quote(command)}") else run(command)

    /** A value safe inside single quotes in a shell command. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
