package net.bruestel.ohpanel.system

/**
 * One at a time: an app sent and installed (AppInstall), OHpanel's own update (POST /api/v1/ota), and OHpanel ending
 * itself to start anew (SelfCompile, Installer) -- which would break the other two off.
 */
object InstallLock {
    const val APP = "an app is being sent or installed: try again when it is done"
    const val UPDATE = "an update of OHpanel is running"
    const val RESTART = "OHpanel is about to start again: try again in a minute"

    private var by: String? = null

    /** Taken for [what]: null, and [release] is owed; else what holds it. */
    @Synchronized fun take(what: String): String? { by?.let { return it }; by = what; return null }
    @Synchronized fun release() { by = null }

    /** Waits for what runs, then takes it. */
    fun await(what: String) { while (take(what) != null) Thread.sleep(500) }
}
