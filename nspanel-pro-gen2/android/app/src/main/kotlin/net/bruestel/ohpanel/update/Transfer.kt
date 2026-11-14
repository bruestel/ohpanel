package net.bruestel.ohpanel.update

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * An update of OHpanel as the panel itself tells it, the ESP32's /api/v1/transfer: every open page shows it in its
 * navbar, not only the one that sent the APK (and a curl upload too). The upload's bytes as they come; then the
 * install, until Android stops this app; after the start of the new version its outcome for a while (kept in the
 * Updater's preferences: this process is a new one then).
 */
object Transfer {
    private const val SHOWN_AFTER_MS = 20_000L

    @Serializable
    data class State(
        val kind: String = "app",
        /** "upload" or "install" */
        val phase: String,
        val running: Boolean,
        val done: Long,
        val total: Long,
        @SerialName("elapsed_ms") val elapsedMs: Long,
        /** how long the phase has run: the install tells nothing else */
        @SerialName("phase_ms") val phaseMs: Long,
        val ok: Boolean,
        val error: String? = null,
        val version: String? = null,
        @SerialName("ended_ago_ms") val endedAgoMs: Long = 0,
    )

    @Volatile private var phase = "upload"
    @Volatile private var running = false
    @Volatile private var done = 0L
    @Volatile private var total = 0L
    @Volatile private var startedAt = 0L
    @Volatile private var phaseAt = 0L
    @Volatile private var endedAt = 0L
    @Volatile private var ok = false
    @Volatile private var error: String? = null
    @Volatile private var version: String? = null

    fun upload(size: Long) {
        phase = "upload"; running = true; done = 0; total = size; ok = false; error = null; version = null
        startedAt = System.currentTimeMillis(); phaseAt = startedAt; endedAt = 0
    }

    fun received(bytes: Long) { done = bytes; if (total < bytes) total = bytes }

    fun installing(context: Context, what: String) {
        phase = "install"; version = what; phaseAt = System.currentTimeMillis(); done = total
        // for the new version's process: when this began and what it installs
        context.getSharedPreferences("update", Context.MODE_PRIVATE).edit()
            .putLong("started_at", startedAt).putString("version", what).commit()
    }

    fun failed(why: String) {
        running = false; ok = false; error = why; endedAt = System.currentTimeMillis()
    }

    /** Running or ended a short while ago; null when there is nothing to show. */
    fun state(context: Context): State? {
        val now = System.currentTimeMillis()
        if (running || (endedAt > 0 && now - endedAt < SHOWN_AFTER_MS)) {
            return State(phase = phase, running = running, done = done, total = total, elapsedMs = now - startedAt,
                phaseMs = now - phaseAt, ok = ok, error = error, version = version,
                endedAgoMs = if (running) 0 else now - endedAt)
        }
        // this process came up from the install: what the one before began
        val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
        val last = prefs.getString("last", null) ?: return null
        val at = prefs.getLong("last_at", 0)
        if (last == "installing" || now - at >= SHOWN_AFTER_MS) return null
        val began = prefs.getLong("started_at", at)
        return State(phase = "install", running = false, done = 0, total = 0, elapsedMs = at - began, phaseMs = 0,
            ok = last == "done", error = last.removePrefix("failed: ").takeIf { last != "done" },
            version = prefs.getString("version", null), endedAgoMs = now - at)
    }
}
