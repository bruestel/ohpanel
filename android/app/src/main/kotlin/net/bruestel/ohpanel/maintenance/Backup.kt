package net.bruestel.ohpanel.maintenance

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import net.bruestel.ohpanel.auth.WebAuth
import net.bruestel.ohpanel.openhab.OpenhabConfig
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.settings.DeviceSettings
import net.bruestel.ohpanel.settings.TzPosix
import net.bruestel.ohpanel.system.AdbControl
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
import net.bruestel.ohpanel.device.nspanelpro.PanelSetup
import net.bruestel.ohpanel.screen.Format
import net.bruestel.ohpanel.screen.OwnBackground
import net.bruestel.ohpanel.screen.PreviewStore
import net.bruestel.ohpanel.screen.VideoSource
import net.bruestel.ohpanel.sensor.ScreenSettings
import net.bruestel.ohpanel.spotify.SpotifyAccounts
import net.bruestel.ohpanel.tls.Tls
import net.bruestel.ohpanel.voice.OhpanelVoice
import net.bruestel.ohpanel.voice.VoiceAssistant
import java.util.TimeZone

/**
 * Settings → Maintenance, as the ESP32's (GET/POST /api/v1/backup, POST /api/v1/reset): everything OHpanel is set up
 * with in one file, the ESP32's format ("ohpanel_backup": 1) -- a backup of one panel goes to the other: the device
 * name, the password protection (the same derivation on both: its hash goes), openHAB, the clock (with the POSIX
 * rule the ESP32 needs), "Always use https", the panel configuration. The NSPanel Pro's own -- how OHpanel runs, ADB --
 * under "nspanel_pro", which the ESP32 leaves; what only the ESP32 has (WiFi, the temperature sensor) is left here.
 */
class Backup(
    private val context: Context,
    private val firmware: String,
    private val model: String,
    private val device: DeviceSettings,
    private val auth: WebAuth,
    private val openhab: OpenhabConfig,
    private val tls: Tls,
    private val panel: PanelConfig,
    private val mode: PanelMode,
    private val adb: AdbControl,
    private val setup: PanelSetup,
    private val spotify: SpotifyAccounts,
) {
    companion object {
        private const val TAG = "OHpanel.Backup"
        private val lenient = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        /** zones renamed in the time zone database, one name for the other: an older Android knows only the old */
        private val ALIASES = mapOf("Europe/Kyiv" to "Europe/Kiev", "Europe/Kiev" to "Europe/Kyiv")
    }

    /** The file: with the panel configuration (`withPanel`), with the passwords and the token (`secrets`). */
    fun make(withPanel: Boolean, secrets: Boolean): JsonObject = buildJsonObject {
        put("ohpanel_backup", 1)
        put("firmware", firmware)
        put("model", model)
        putJsonObject("device") { put("name", device.name) }
        putJsonObject("auth") {
            put("enabled", auth.enabled)
            put("user", auth.user)
            if (secrets) auth.secret()?.let { (salt, hash) -> put("salt", salt); put("hash", hash) }
        }
        val o = openhab.cfg()
        putJsonObject("openhab") {
            put("url", o.url)
            put("tls", o.tls)
            put("ca", o.ca)
            put("check_name", o.checkName)
            if (secrets) put("token", o.token)
        }
        putJsonObject("clock") {
            put("ntp_server", device.ntpServer)
            // the ESP32 takes a zone with its rule only: one it does not know is left out
            val tz = device.chosenTimeZone ?: TimeZone.getDefault().id
            val known = tz.takeIf { it in TzPosix.RULES } ?: ALIASES[tz]?.takeIf { it in TzPosix.RULES }
            known?.let { put("tz_name", it); put("tz_posix", TzPosix.RULES.getValue(it)) }
        }
        putJsonObject("https") {
            put("force", tls.forceHttps)
            putJsonArray("hosts") { tls.extraHosts.forEach { add(JsonPrimitive(it)) } }
        }
        putJsonObject("nspanel_pro") {
            put("mode", mode.mode)
            put("back", mode.back)
            put("start_screen", mode.startScreen)
            putJsonObject("adb") { put("enabled", adb.wanted); put("port", adb.port) }
            // the voice assistant: its provider and its settings
            put("voice", VoiceAssistant.configJson(context))
            // the Spotify app's ID, not the accounts: their logins hold on one panel only (SpotifyAccounts)
            putJsonObject("spotify") { put("client_id", spotify.clientId); put("speaker", net.bruestel.ohpanel.spotify.SpotifySpeakers.of(context).address) }
            // the picture of one's own behind the pages, which the panel configuration names
            if (withPanel) ownBackground()?.let { put("background_picture", Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)) }
        }
        if (withPanel) put("panel", if (secrets) panel.saved() else VideoSource.withoutPasswords(panel.saved()))
    }

    private fun ownBackground() = OwnBackground.file(context, Format.str(Format.obj(panel.saved(), "display"), "background_picture", ""))

    sealed class Restored {
        data class Done(val skipped: List<String>) : Restored()
        data class Refused(val why: String) : Restored()
    }

    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun obj(e: JsonElement?) = e as? JsonObject

    /**
     * A backup back in, as the ESP32 takes one: everything checked first -- nothing changes if anything is wrong --,
     * the panel configuration (its own check may still say no), then the settings. What it leaves out stays: the
     * passwords and the token it does not hold, the panel configuration. The panel is rebooted then (the caller).
     */
    fun restore(b: JsonObject): Restored {
        if ((b["ohpanel_backup"] as? JsonPrimitive)?.intOrNull == null) return Restored.Refused("not an OHpanel backup")
        val skipped = mutableListOf<String>()

        // check everything
        val name = str(obj(b["device"])?.get("name"))?.trim()?.lowercase()
        if (name != null && !DeviceSettings.validName(name)) return Restored.Refused("device name: ${DeviceSettings.NAME_RULE}")
        val oh = obj(b["openhab"])?.let { o ->
            openhab.from(o).getOrElse { return Restored.Refused("openHAB: ${it.message}") }
        }
        val clock = obj(b["clock"])
        val ntp = str(clock?.get("ntp_server"))?.trim()
        if (ntp != null && !DeviceSettings.validHost(ntp)) return Restored.Refused("invalid time server or timezone")
        // a zone this Android does not know (by its name or its other one) is left out, not the whole backup
        val zones = TimeZone.getAvailableIDs().toSet()
        val tzGiven = str(clock?.get("tz_name"))
        val tz = tzGiven?.let { z -> z.takeIf { it in zones } ?: ALIASES[z]?.takeIf { it in zones } }
        val a = obj(b["auth"])
        val salt = str(a?.get("salt"))
        val hash = str(a?.get("hash"))
        if ((salt == null) != (hash == null)) return Restored.Refused("auth: salt and hash go together")
        val pro = obj(b["nspanel_pro"])
        // "unset" (a panel that has not chosen, or one wiped with Android's settings): the panel's own stays
        val m = str(pro?.get("mode"))?.takeIf { it != PanelMode.UNSET }
        if (m != null && m !in PanelMode.MODES) return Restored.Refused("nspanel_pro.mode: interface, beside, custom or unset")
        val back = str(pro?.get("back"))
        if (back != null && back !in PanelMode.BACKS) return Restored.Refused("nspanel_pro.back: ohpanel, ewelink or none")
        val adbPort = (obj(pro?.get("adb"))?.get("port") as? JsonPrimitive)?.intOrNull
        if (adbPort != null) adb.portProblem(adbPort)?.let { return Restored.Refused("nspanel_pro.adb.port: $it") }
        val voice = obj(pro?.get("voice"))
        val voiceServer = str(voice?.get("server"))
        val voiceVolume = (voice?.get("volume") as? JsonPrimitive)?.intOrNull
        // a backup from before there was a choice: a server set is one's own voice server
        val voiceProvider = voice?.let { str(it["provider"]) ?: if (!voiceServer.isNullOrBlank()) OhpanelVoice.id else "" }
        VoiceAssistant.problem(voiceProvider, voiceServer, voiceVolume, str(voice?.get("context")))?.let { return Restored.Refused("nspanel_pro.voice.$it") }

        val picture = str(pro?.get("background_picture"))?.let { text ->
            runCatching { Base64.decode(text, Base64.DEFAULT) }.getOrNull()?.takeIf { it.size <= OwnBackground.MAX_BYTES }
                ?: return Restored.Refused("nspanel_pro.background_picture: not a picture")
        }

        // the panel configuration first: its own check may still say no, and nothing has changed yet
        val p = obj(b["panel"])
        // (its background before it: there as the screen shows it)
        if (p != null && picture != null && runCatching { OwnBackground.store(context, picture,
                Format.str(Format.obj(panel.saved(), "display"), "background_picture", "")) }.getOrNull() == null)
            skipped += "the background picture (could not be stored)"
        // (the cameras' passwords it was saved without: the panel's own stay)
        val stored = if (p != null) VideoSource.keepPasswords(p, panel.saved()) else null
        if (stored != null) panel.set(stored)?.let { return Restored.Refused("panel configuration: $it") }
        else skipped += "the panel configuration (not in the backup)"

        // then the settings; one that cannot be stored is reported with the skipped ones
        fun stored(ok: Boolean, what: String) { if (!ok) skipped += "$what (could not be stored)" }
        if (name != null) stored(device.setName(name) != null, "the device name")
        if (oh != null) runCatching { openhab.save(oh) }.onFailure { skipped += "openHAB (could not be stored)" }
        if (ntp != null) device.setNtpServer(ntp)
        if (tz != null) stored(device.setTimeZone(tz), "the timezone")
        else if (tzGiven != null) skipped += "the timezone $tzGiven (this Android does not know it)"
        (obj(b["https"])?.get("force") as? JsonPrimitive)?.booleanOrNull?.let { tls.forceHttps = it }
        (obj(b["https"])?.get("hosts") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { str(it) }?.let { hosts ->
            tls.setExtraHosts(hosts)?.let { skipped += "the panel's names ($it)" }
        }
        if (a != null) {
            val user = str(a["user"]) ?: auth.user
            if (salt != null && hash != null) { if (!auth.setHash(user, salt, hash)) skipped += "the web password (not readable)" }
            (a["enabled"] as? JsonPrimitive)?.booleanOrNull?.let { if (!auth.setEnabled(it)) skipped += "password protection (no password)" }
        }
        if (m != null) mode.save(m, back, (pro?.get("start_screen") as? JsonPrimitive)?.booleanOrNull)
        obj(pro?.get("adb"))?.let { d -> adb.set((d["enabled"] as? JsonPrimitive)?.booleanOrNull, adbPort) }
        if (voice != null) VoiceAssistant.setConfig(context, voiceProvider, voiceServer, str(voice["room"]), voiceVolume, str(voice["context"]),
            str(voice["voice"]), str(voice["speaker"]), str(voice["wake_word"])?.let { net.bruestel.ohpanel.voice.wake.WakeWord.effective(context, it) }, str(voice["wake_sensitivity"]),
            str(voice["glow_effect"]), str(voice["glow_color"]),
            (voice["glow_state_colors"] as? JsonPrimitive)?.booleanOrNull, (voice["glow_dim"] as? JsonPrimitive)?.booleanOrNull,
            str(voice["voices"]), str(voice["persona"]), str(voice["server_ca"]), str(voice["tls_verify"]),
            str(voice["timer_sound"]), (voice["timer_volume"] as? JsonPrimitive)?.intOrNull,
            (voice["timer_rising"] as? JsonPrimitive)?.booleanOrNull, (voice["show_text"] as? JsonPrimitive)?.booleanOrNull,
            str(voice["glow_thinking_color"]), str(voice["glow_speaking_color"]),
            (voice["show_transcript"] as? JsonPrimitive)?.booleanOrNull, str(voice["say_item"]),
            (voice["show_status"] as? JsonPrimitive)?.booleanOrNull,
            str(voice["heard_tone"]), str(voice["wait_tone"]),
            (voice["timer_ring_max"] as? JsonPrimitive)?.intOrNull, glowDarken = str(voice["glow_darken"]),
            // (a backup from before it was one of its own: as loud as the speech, as they were then)
            toneVolume = (voice["tone_volume"] as? JsonPrimitive)?.intOrNull ?: voiceVolume)
            ?.let { skipped += "the voice assistant ($it)" }

        // (one set: the accounts logged in on this panel with the same ID stay)
        str(obj(pro?.get("spotify"))?.get("speaker"))?.let { runCatching { net.bruestel.ohpanel.spotify.SpotifySpeakers.of(context).setAddress(it) } }
        str(obj(pro?.get("spotify"))?.get("client_id"))?.takeIf { it.isNotEmpty() }?.let { id ->
            runCatching { spotify.setClient(id) }.onFailure { skipped += "Spotify (${it.message})" }
        }

        // what only the ESP32 has
        if (str(obj(b["wifi"])?.get("ssid")).orEmpty().isNotEmpty())
            skipped += "WiFi (the NSPanel Pro's network is set in Android)"
        if (obj(b["sensor"]).let { it != null && (str(it["item"]).orEmpty().isNotEmpty() || ((it["offset_tenths"] as? JsonPrimitive)?.intOrNull ?: 0) != 0) })
            skipped += "the temperature sensor (the NSPanel Pro has none)"
        Log.i(TAG, "restored${if (skipped.isEmpty()) "" else ", not taken: $skipped"}")
        return Restored.Done(skipped)
    }

    /**
     * The wipe, the ESP32's factory reset: the password protection, openHAB, the Spotify accounts, the device name, timezone and time
     * server, an own server certificate and the panel configuration go. With `android` also how OHpanel is set in
     * Android: the eWeLink app as without OHpanel (its own start app, start screen and back button; its screen
     * settings as before OHpanel held them, else its own defaults), OHpanel's back button off, and OHpanel asks
     * again how it runs. ADB stays: the way back to the panel. The panel is rebooted then (the caller). Null when
     * done, else what could not be done.
     */
    fun wipe(android: Boolean): String? {
        Log.w(TAG, "wipe: erasing OHpanel's settings${if (android) ", undoing how it is set in Android" else ""}")
        val problems = mutableListOf<String>()
        if (android) {
            // the eWeLink app as with OHpanel beside it: its start app, its start screen, its back button
            setup.choose(PanelMode.BESIDE)?.let { problems += "the eWeLink app: $it" }
        }
        var ok = auth.reset()
        ok = openhab.reset() && ok
        ok = device.reset() && ok
        ok = panel.reset() && ok   // the screen let go too
        ok = OwnBackground.clear(context) && ok
        ok = PreviewStore.clear(context) && ok
        ok = VoiceAssistant.reset(context) && ok
        ok = spotify.reset() && ok
        ok = net.bruestel.ohpanel.voice.wake.WakeTraining.clear(context) && ok
        net.bruestel.ohpanel.spotify.SpotifySpeakers.of(context).reset()
        net.bruestel.ohpanel.spotify.SpotifyHistory.clear(context, null)
        runCatching { tls.clearServer() }.onFailure { ok = false }
        if (!ok) problems += "not all of OHpanel's settings could be erased"
        if (android) {
            Thread.sleep(500)   // the screen let go first: it would hold the eWeLink app's settings again
            val saved = runCatching {
                context.getSharedPreferences("screen", Context.MODE_PRIVATE).getString("ewelink_before", null)
                    ?.let { lenient.decodeFromString(ScreenSettings.Screen.serializer(), it) }
            }.getOrNull()
            val give = saved ?: ScreenSettings.Screen(100, autoBrightness = false, wakeOnApproach = true, offAfter = 300)
            panel.setEwelinkScreen(give)?.let { problems += "the eWeLink app's screen: $it" }
            // unset: OHpanel's own back button off, nothing else set; the panel's screen asks again
            mode.save(PanelMode.UNSET)
            setup.apply()?.let { if (it != "not decided yet") problems += "OHpanel's back button: $it" }
        }
        return problems.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }
}
