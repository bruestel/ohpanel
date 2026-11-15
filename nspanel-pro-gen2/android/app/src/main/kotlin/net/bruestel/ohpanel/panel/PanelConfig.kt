package net.bruestel.ohpanel.panel

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.system.PanelLocale
import net.bruestel.ohpanel.sensor.ScreenSettings
import net.bruestel.ohpanel.sensor.ScreenKeeper
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What the panel shows and how, as the ESP32's panel config (GET/POST /api/v1/panel, its JSON as the ESP32's
 * docs/panel-config.md): so far `display.language`. Kept as the page saved it, in the app's files.
 *
 * The language, as the ESP32's (en when missing), is taken from the eWeLink app's once, at the first start: from
 * then on it is OHpanel's own, a change in eWeLink leaves it.
 *
 * `display.screen`, the screen (ScreenKeeper): `control` "ohpanel" or "ewelink" (kept only when chosen other than its
 * default: OHpanel when it is the panel's interface), the ESP32's settings for OHpanel's driving (brightness,
 * idle_brightness, idle_after, night, wake_on_approach, ...; kept here), and `ewelink` {brightness, auto_brightness,
 * wake_on_approach, off_after}: the eWeLink app's own, which live in it and Android (ScreenSettings) -- read from there,
 * set there when the eWeLink app drives (while OHpanel drives they are held, and not touched as it lets go).
 */
class PanelConfig(private val context: Context, private val keeper: ScreenKeeper) {
    companion object {
        private const val TAG = "OHpanel.Panel"
        /** the ESP32's languages (its texts: src/Texts), in its order; the first is the default */
        val LANGUAGES = listOf(
            "en", "de", "fr", "es", "it", "nl", "pt", "da", "sv", "nb", "fi", "bg", "cs", "el", "et", "ga",
            "hr", "hu", "lt", "lv", "mt", "pl", "ro", "sk", "sl",
        )
        private val json = Json { prettyPrint = true; encodeDefaults = true; explicitNulls = false }
        private val lenient = Json { ignoreUnknownKeys = true }

        private val languageNow = kotlinx.coroutines.flow.MutableStateFlow(LANGUAGES[0])
        /** display.language as saved (the panel's own screen draws in it) */
        val language: kotlinx.coroutines.flow.StateFlow<String> get() = languageNow

        private fun publish(config: JsonObject) {
            val code = ((config["display"] as? JsonObject)?.get("language") as? JsonPrimitive)?.contentOrNull
            languageNow.value = code?.takeIf { it in LANGUAGES } ?: LANGUAGES[0]
        }
    }

    private val file = File(context.filesDir, "panel.json")
    private val lock = Any()

    /**
     * The config as saved. None saved yet: the first start's (the eWeLink app's language), written once it could be
     * read. A file that does not parse (cut short) is not overwritten: {} until the page saves anew.
     */
    fun get(): JsonObject = withScreen(stored())

    private fun stored(): JsonObject = synchronized(lock) {
        val config = if (!file.exists()) first() else runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrElse {
            Log.e(TAG, "panel.json does not parse: left as it is until saved anew", it)
            JsonObject(emptyMap())
        }
        publish(config)
        config
    }

    /** display.screen: OHpanel's settings and who drives, the eWeLink app's as it has them (or gets them back) */
    private fun withScreen(config: JsonObject): JsonObject {
        val sc = runCatching { (config["display"] as? JsonObject)?.get("screen") as? JsonObject }.getOrNull()
        val driven = driven(sc)
        val ewelink = runCatching { keeper.settings.read() }.getOrNull()
        val screen = (json.encodeToJsonElement(ScreenKeeper.Driven.serializer(), driven) as JsonObject) +
            ("control" to JsonPrimitive(keeper.control())) +
            ("proximity" to JsonPrimitive(keeper.hasProximity)) +
            ("light" to JsonPrimitive(keeper.hasLight)) +
            (if (ewelink != null) mapOf("ewelink" to json.encodeToJsonElement(ScreenSettings.Screen.serializer(), ewelink)) else emptyMap())
        val display = (config["display"] as? JsonObject).orEmpty() + ("screen" to JsonObject(screen))
        return JsonObject(config + ("display" to JsonObject(display)))
    }

    private fun driven(sc: JsonObject?): ScreenKeeper.Driven =
        sc?.let { runCatching { lenient.decodeFromJsonElement(ScreenKeeper.Driven.serializer(), it) }.getOrNull() } ?: ScreenKeeper.Driven()

    /** At the start: OHpanel's screen settings to the keeper. */
    fun applyScreen() {
        val sc = (stored()["display"] as? JsonObject)?.get("screen") as? JsonObject
        keeper.configure(sc?.get("control")?.let { (it as? JsonPrimitive)?.content }, driven(sc))
    }

    /** Saves it as given; null when done, else why not. */
    fun set(config: JsonObject): String? {
        problem(config)?.let { return it }
        // display.screen: OHpanel's settings kept here, the eWeLink app's own set where they live when it drives
        val display = config["display"] as? JsonObject
        var rest = config
        (display?.get("screen") as? JsonObject)?.let { sc ->
            val control = (sc["control"] as? JsonPrimitive)?.content ?: keeper.control()
            if (control != ScreenKeeper.OHPANEL && control != ScreenKeeper.EWELINK) return "display.screen.control: ohpanel or ewelink"
            val driven = runCatching { lenient.decodeFromJsonElement(ScreenKeeper.Driven.serializer(), sc) }.getOrNull()
                ?: return "display.screen: brightness, idle_brightness, idle_after, night {from, to}, wake_on_approach"
            driven.night?.let { n ->
                val ok = listOf(n.from, n.to).all { t -> Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(t) }
                if (!ok) return "display.screen.night: from and to as HH:MM"
            }
            if (driven.brightness !in 1..100 || driven.idleBrightness !in 0..100 || driven.idleAfter < 0 ||
                driven.brightnessDark !in 1..100 || driven.brightnessBright !in 1..100)
                return "display.screen: brightness, brightness_dark, brightness_bright 1..100, idle_brightness 0..100, idle_after from 0"
            // kept: OHpanel's settings, and the choice only when it is not the default
            val chosen = control.takeIf { it != keeper.defaultControl() }
            val keep = (json.encodeToJsonElement(ScreenKeeper.Driven.serializer(), driven) as JsonObject) +
                (if (chosen != null) mapOf("control" to JsonPrimitive(chosen)) else emptyMap())
            rest = JsonObject(config + ("display" to JsonObject(display + ("screen" to JsonObject(keep)))))
            // the keeper first: letting go before the eWeLink app's own are set (it would set its brightness after)
            keeper.configure(chosen, driven)
            if (control == ScreenKeeper.EWELINK) {
                repeat(20) { if (keeper.driving) Thread.sleep(50) }
                sc["ewelink"]?.let { e ->
                    val ew = runCatching { json.decodeFromJsonElement(ScreenSettings.Screen.serializer(), e) }.getOrNull()
                        ?: return "display.screen.ewelink: brightness, auto_brightness, wake_on_approach, off_after"
                    keeper.settings.set(ew)?.let { return "display.screen: $it" }
                }
            }
        }
        return runCatching { synchronized(lock) { write(rest) } }.fold(
            { Log.i(TAG, "saved: ${config.keys}"); null },
            { Log.e(TAG, "saving", it); "saving failed: ${it.message}" },
        )
    }

    private fun problem(config: JsonObject): String? {
        val display = config["display"] ?: return null
        val d = runCatching { display.jsonObject }.getOrNull() ?: return "display: an object"
        val lang = d["language"] ?: return null
        val code = (lang as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return "display.language: a string"
        if (code !in LANGUAGES) return "display.language: one of ${LANGUAGES.joinToString(", ")}"
        return null
    }

    /**
     * The first start: the eWeLink app's language, if OHpanel has it; written, so it stays OHpanel's own. Its
     * settings not readable now (early at boot): the default for now, nothing written -- asked again next time.
     */
    private fun first(): JsonObject {
        val locale = runCatching { PanelLocale.ewelink() }.getOrNull()
        val lang = locale?.language
            ?.let { if (it == "no" || it == "nn") "nb" else it }
            ?.takeIf { it in LANGUAGES && it != "en" }
        val config = buildJsonObject {
            if (lang != null) put("display", buildJsonObject { put("language", lang) })
        }
        if (locale == null) return config
        Log.i(TAG, "first start: language ${lang ?: "en"} (the eWeLink app's)")
        runCatching { write(config) }.onFailure { Log.e(TAG, "writing the first config", it) }
        return config
    }

    /** Whole or not at all: written beside it, flushed to the disk, then moved over it in one step. */
    private fun write(config: JsonObject) {
        val tmp = File(file.path + ".new")
        FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(JsonObject.serializer(), config).toByteArray())
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        publish(config)
    }
}
