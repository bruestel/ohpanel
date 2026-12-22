package net.bruestel.ohpanel.sound

import android.util.Log
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.openhab.OpenhabClient

/**
 * display.sound, as the ESP32's (docs/panel-config.md, its schema's sound_settings, Engine::sound and play_state):
 * the tone of a touch and of each notification's level, their two volumes (each a number or {"value", "item"}: the
 * item kept in step by PanelConfig), the item that plays a tone, melodies of one's own.
 *
 * The touch and the notifications sound once the panel's own screen has them; the play item and the web interface's
 * ▶ play now.
 */
class SoundConfig(private val openhab: OpenhabClient) {
    companion object {
        private const val TAG = "OHpanel.Sound"
        const val TOUCH_VOLUME = 12
        const val NOTIFICATION_VOLUME = 65
        /** the notifications' tones when none is set */
        val NOTIFICATION_TONES = mapOf("info" to "rising", "warning" to "falling", "alert" to "alarm")

        private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        /** a volume: the number, or {"value", "item"}'s */
        private fun volume(e: JsonElement?, dflt: Int): Int = when (e) {
            is JsonObject -> (e["value"] as? JsonPrimitive)?.intOrNull ?: dflt
            is JsonPrimitive -> e.intOrNull ?: dflt
            else -> dflt
        }
    }

    data class Settings(
        val touch: String = "click",
        val touchVolume: Int = TOUCH_VOLUME,
        val notifications: Map<String, String> = emptyMap(),
        val notificationVolume: Int = NOTIFICATION_VOLUME,
        val playItem: String = "",
        val melodies: Map<String, String> = emptyMap(),
    )

    @Volatile private var settings = Settings()
    /** the play item's first state since it was set: left (it was set while the panel was away), only cleared */
    @Volatile private var playKnown = false

    /** display.sound as saved (checked). */
    fun configure(s: JsonObject?) {
        val n = s?.get("notifications") as? JsonObject
        val next = Settings(
            touch = str(s?.get("touch")) ?: "click",   // as the ESP32 0.27: the soft click by default, "none" silent
            touchVolume = volume(s?.get("touch_volume"), TOUCH_VOLUME),
            notifications = n?.mapNotNull { (k, v) -> str(v)?.let { k to it } }?.toMap().orEmpty(),
            notificationVolume = volume(s?.get("notification_volume"), NOTIFICATION_VOLUME),
            playItem = str((s?.get("play") as? JsonObject)?.get("item")).orEmpty(),
            melodies = (s?.get("melodies") as? JsonObject)?.mapNotNull { (k, v) -> str(v)?.let { k to it } }?.toMap().orEmpty(),
        )
        if (next.playItem != settings.playItem) playKnown = false
        settings = next
        // the touch's tone made ready, so that the first touch is heard as soon as the others
        Thread { runCatching { touchNotes(next)?.let { Player.prepareTouch(it, next.touchVolume) } } }.start()
    }

    /**
     * The stream open anew: the play item's state that comes again is one set while the panel was away from openHAB
     * -- cleared, not played (as at the start), so a doorbell does not ring long after.
     */
    fun connected() { playKnown = false }

    /** the items it follows itself (the volumes' are PanelConfig's) */
    fun items(): List<String> = listOf(settings.playItem).filter { it.isNotEmpty() }

    /** A tone, an own melody by its name, or a melody, at `volume`; "none" stops what plays. Why not, or null. */
    fun play(tone: String, volume: Int): String? {
        if (tone == "none") { Player.stop(); return null }
        val text = settings.melodies[tone] ?: tone
        return when (val p = Sound.soundNotes(text)) {
            is Sound.Parsed.Ok -> { Player.play(p.notes, volume); null }
            is Sound.Parsed.Error -> p.why
        }
    }

    /** A touch that acts (the panel's own screen). */
    fun touch() = settings.let { s -> touchNotes(s)?.let { Player.touch(it, s.touchVolume) } }

    private fun touchNotes(s: Settings): List<Sound.Note>? {
        if (s.touch.isEmpty() || s.touch == "none" || s.touchVolume <= 0) return null
        return (Sound.soundNotes(s.melodies[s.touch] ?: s.touch) as? Sound.Parsed.Ok)?.notes
    }

    /** A notification of `level` showing (the panel's own screen). */
    fun notification(level: String) = settings.let {
        val t = it.notifications[level] ?: NOTIFICATION_TONES[level] ?: return@let
        if (t != "none" && it.notificationVolume > 0) play(t, it.notificationVolume)
    }

    /**
     * The play item changed: a tone's name, an own melody or one in RTTTL plays, at notification_volume or at the
     * volume after a "|" ("ding-dong|30"); the item then set to NULL. What the panel does not know stays on it.
     */
    fun itemChanged(item: String, st: ItemState) {
        val s = settings
        if (item.isEmpty() || item != s.playItem) return
        val value = if (st.undefined) "" else st.state
        val first = !playKnown
        playKnown = true
        if (value.isEmpty()) return
        if (!first) {
            val bar = value.indexOf('|')
            val tone = (if (bar < 0) value else value.substring(0, bar)).trimEnd()
            var volume = s.notificationVolume
            if (bar >= 0) {
                volume = value.substring(bar + 1).trim().toIntOrNull()?.takeIf { it in 0..100 } ?: return
            }
            if (s.melodies[tone] == null && Sound.soundNotes(tone) !is Sound.Parsed.Ok) return
            Log.i(TAG, "$item plays $tone at $volume %")
            if (volume > 0) play(tone, volume)
        }
        openhab.update(item, "NULL")
    }
}
