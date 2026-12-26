package net.bruestel.ohpanel.system

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/**
 * OHpanel compiled ahead of time, all of it ("speed"). As Android installs it, it is compiled in part or not at all:
 * from adb "run-from-apk" (its screen took 7.5 s to come up, compiled 1.5 s), from an update on the Gen2
 * "speed-profile" (only what its baseline profile names), on the first generation "quicken" -- the rest interpreted:
 * swiping spent half its time in the interpreter (simpleperf), a frame's composing took 7.6 ms instead of 2.5 on the
 * first generation, 1.8 instead of 1.1 on the Gen2. Android would compile it some night when idle, maybe.
 *
 * So at its first start after an install it asks for "speed" itself (as root: 1.5 min on the Gen2, 2.5 on the first
 * generation) while the start screen shows it as a step of its own (MainActivity), and since compiled code is taken
 * up only by a new process, it starts itself anew at once, behind the start screen still. Should home be shown
 * already, it waits for the screen to be off for that. Meanwhile what would take the CPU from it waits ([clear]):
 * openHAB's stream, the wake word, the logo's glow -- on the first generation it took 5 min beside them, 2.5 alone. A debuggable build gets no further than "quicken": left alone.
 */
object SelfCompile {
    private const val TAG = "OHpanel.Compile"

    private val checkedNow = MutableStateFlow(false)
    /** Whether it is known yet if it compiles: the start screen waits for that (a second or two). */
    val checked: StateFlow<Boolean> = checkedNow

    private val since = MutableStateFlow(0L)
    /** When it began compiling, 0 while it does not: the start screen's step "optimising" and how long it takes. */
    val compilingSince: StateFlow<Long> = since

    /** Known not to compile now: what would slow it down beside it (openHAB's stream, the wake word) may start. */
    val clear: Boolean get() = checkedNow.value && since.value == 0L

    /** Waits until [clear]: while it compiles that is never (the app starts anew after it). */
    suspend fun awaitClear() {
        kotlinx.coroutines.flow.combine(checkedNow, since) { c, s -> c && s == 0L }.first { it }
    }

    /** [block] once [clear] (at once when it is), on a thread of its own while it waits. */
    fun whenClear(block: () -> Unit) {
        if (clear) return block()
        Thread {
            while (!clear) Thread.sleep(500)
            block()
        }.apply { name = "after-compile" }.start()
    }

    /** compiling tried this often in a row before it is left for the next start */
    private const val ATTEMPTS = 3

    /** Set by the start screen while it shows: a restart then goes unseen. */
    @Volatile var startScreenShown = false

    /** The compiler filter Android has for it: Android 11 "status=speed-profile", 8.1 "compilation_filter=quicken". */
    private fun filter(pkg: String): String {
        // Android 8.1 breaks its lines anywhere ("compilatio" / "n_filter=quicken"): read without them
        val block = Root.run("dumpsys package dexopt | grep -A6 '\\[$pkg\\]'").output
            .substringAfter("[$pkg]").substringBefore("\n  [").replace(Regex("\\s+"), "")
        Regex("""compilation_filter=([a-z-]+)""").find(block)?.let { return it.groupValues[1] }
        return Regex("""status=([a-z-]+)""").find(block)?.groupValues?.get(1).orEmpty()
    }

    /** Not compiled in this process (it is installed anew, Installer): what waits for it may start. */
    fun skip() { checkedNow.value = true }

    /** All of [pkg] compiled, some minutes for a large app; whether it is ([filter]: not a debuggable one, nor one without code). */
    fun speed(pkg: String): Boolean {
        // Android's compiler now and then falls over on the panel (dex2oat, SIGSEGV in its code generator) and does
        // it right the next time: tried again, a few times
        for (attempt in 1..ATTEMPTS) {
            val r = runCatching { Root.run("cmd package compile -m speed -f ${Root.quote(pkg)}") }.getOrNull()
            Log.i(TAG, "$pkg compiled: ${r?.output?.ifEmpty { "exit ${r.code}" } ?: "failed"}")
            if (runCatching { filter(pkg) }.getOrNull() == "speed") return true
            if (attempt < ATTEMPTS) { Log.w(TAG, "not compiled (try $attempt of $ATTEMPTS): again"); Thread.sleep(5_000) }
        }
        return false
    }

    fun ensure(context: Context) {
        val pkg = context.packageName
        val now = runCatching {
            if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) "" else filter(pkg)
        }.getOrDefault("")
        // while developing: left as Android installed it where the panel has the marker file (adb shell touch
        // /data/local/tmp/ohpanel-no-compile), each install then up in seconds, not minutes -- slower to use
        val dev = runCatching { Root.run("[ -e $NO_COMPILE ]").code == 0 }.getOrDefault(false)
        if (dev) Log.i(TAG, "$NO_COMPILE there: not compiled (compiled as \"$now\")")
        val needed = !dev && now.isNotEmpty() && now != "speed" && now != "everything"
        // compiling marked before it is known as checked: the start screen never goes in between
        if (needed) since.value = System.currentTimeMillis()
        checkedNow.value = true
        if (!needed) return
        Log.i(TAG, "compiled as \"$now\": compiling all of it")
        if (!speed(pkg)) { since.value = 0L; return }
        // how long it took here: the start screen's estimate next time (each panel its own)
        val took = System.currentTimeMillis() - since.value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(TOOK, took).commit()
        Log.i(TAG, "took ${took / 1000} s")
        // taken up by a new process: at once behind the start screen, else once the screen is off
        if (!startScreenShown) {
            val pm = context.getSystemService(PowerManager::class.java)
            while (pm.isInteractive && !startScreenShown) Thread.sleep(30_000)
        }
        InstallLock.await(InstallLock.RESTART)   // an app being installed, an update: not broken off
        Log.i(TAG, "starting anew with the compiled code")
        // the screen brought back by the service as Android restarts it (relaunch): a command started from here
        // for that dies with this app on Android 11 (its whole process group is ended)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(RELAUNCH, true).commit()
        Root.run("(nohup sh -c 'sleep 1; am start -n $pkg/.MainActivity' >/dev/null 2>&1 &)")
        Process.killProcess(Process.myPid())
    }

    private const val PREFS = "compile"
    /** Where it is, nothing is compiled after an install: for development (adb can write there, root reads it). */
    private const val NO_COMPILE = "/data/local/tmp/ohpanel-no-compile"
    private const val RELAUNCH = "relaunch"
    private const val TOOK = "took_ms"

    /**
     * How long compiling is likely to take on this panel: as long as it took here the last time; before that as
     * measured on the Gen2 (Android 11, 2 min) and the US NSPanel Pro (Android 8.1, 4:20, openHAB and the wake word
     * held back) -- the other first generation panels have the same chip, a smaller display: likely no longer.
     */
    fun estimateMs(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(TOOK, 0L).takeIf { it > 0 }
            ?: if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) 120_000L else 260_000L

    /** At the service's start: the screen again, should this app have ended itself after compiling. */
    fun relaunch(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(RELAUNCH, false)) return
        prefs.edit().remove(RELAUNCH).commit()
        Log.i(TAG, "started anew after compiling: the screen again")
        Root.run("am start -n ${context.packageName}/.MainActivity")
    }
}
