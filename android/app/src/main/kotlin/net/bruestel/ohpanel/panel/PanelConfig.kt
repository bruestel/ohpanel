package net.bruestel.ohpanel.panel

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.system.PanelLocale
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.sound.SoundConfig
import kotlinx.serialization.json.intOrNull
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
 *
 * As the ESP32's, brightness, idle_brightness and idle_after are each a number or {"value", "item"}: the item (a
 * Dimmer or Number) kept in step with it -- what openHAB says wins (and is kept here), a change on the page is sent
 * to the item. night is {"from", "to"} or {"item"}: off at night while that Switch item is ON; wake {"item"}:
 * on while that one is ON. So are display.sound's
 * touch_volume and notification_volume ([SoundConfig]: the tones, the play item, the melodies).
 */
class PanelConfig(
    private val context: Context,
    private val keeper: ScreenKeeper,
    private val openhab: OpenhabClient,
    private val sound: SoundConfig,
) {
    companion object {
        /** setIfUnchanged's answer when the configuration changed meanwhile */
        const val CHANGED = "changed elsewhere"
        private const val TAG = "OHpanel.Panel"
        /** the configuration's version, the ESP32's (docs/panel-config.schema.json) */
        const val VERSION = 1
        /** the ESP32's languages (its texts: src/Texts), in its order; the first is the default */
        val LANGUAGES = listOf(
            "en", "de", "fr", "es", "it", "nl", "pt", "da", "sv", "nb", "fi", "bg", "cs", "el", "et", "ga",
            "hr", "hu", "lt", "lv", "mt", "pl", "ro", "sk", "sl", "uk",
        )
        private val json = Json { prettyPrint = true; encodeDefaults = true; explicitNulls = false }
        private val lenient = Json { ignoreUnknownKeys = true }

        private val languageNow = kotlinx.coroutines.flow.MutableStateFlow(LANGUAGES[0])
        /** display.language as saved (the panel's own screen draws in it) */
        val language: kotlinx.coroutines.flow.StateFlow<String> get() = languageNow

        /** display.screen's numbers that can have an item */
        private val LINKED = listOf("brightness" to (1..100), "idle_brightness" to (0..100), "idle_after" to (0..3600))

        /** {"value", "item"} of the ESP32's config as ScreenKeeper.Driven has them: the number, and <key>_item */
        private fun flatten(sc: JsonObject): JsonObject {
            val out = sc.toMutableMap()
            for ((k, _) in LINKED) {
                val v = sc[k] as? JsonObject ?: continue
                out.remove(k)
                v["value"]?.let { out[k] = it }
                v["item"]?.let { out[k + "_item"] = it }
            }
            return JsonObject(out)
        }

        /** ScreenKeeper.Driven as the ESP32's config has it: a number with an item as {"value", "item"}, the night by
            an item as {"item"} */
        private fun fold(d: JsonObject): JsonObject {
            val out = d.toMutableMap()
            for ((k, _) in LINKED) {
                val item = (out.remove(k + "_item") as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (item.isNotEmpty()) out[k] = buildJsonObject { d[k]?.let { put("value", it) }; put("item", item) }
            }
            val night = d["night"] as? JsonObject
            val nightItem = (night?.get("item") as? JsonPrimitive)?.contentOrNull
            if (nightItem != null) out["night"] = buildJsonObject { put("item", nightItem) }
            return JsonObject(out)
        }

        /** a number of display.<parent> that can be kept in step with an item: its range and default */
        private data class Linked(val parent: String, val key: String, val range: IntRange, val dflt: Int)
        private val LINKED_ALL = listOf(
            Linked("screen", "brightness", 1..100, 85), Linked("screen", "idle_brightness", 0..100, 60),
            Linked("screen", "idle_after", 0..3600, 60),
            Linked("sound", "touch_volume", 0..100, SoundConfig.TOUCH_VOLUME),
            Linked("sound", "notification_volume", 0..100, SoundConfig.NOTIFICATION_VOLUME),
        )

        private fun partOf(config: JsonObject, parent: String) = (config["display"] as? JsonObject)?.get(parent) as? JsonObject

        /** a linked number's value and item ("" none) as the config has it */
        private fun numberIn(config: JsonObject, l: Linked): Pair<Int, String> = when (val v = partOf(config, l.parent)?.get(l.key)) {
            is JsonObject -> ((v["value"] as? JsonPrimitive)?.intOrNull ?: l.dflt) to ((v["item"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            is JsonPrimitive -> (v.intOrNull ?: l.dflt) to ""
            else -> l.dflt to ""
        }

        /** the config with a linked number's value set, its item kept */
        private fun withNumber(config: JsonObject, l: Linked, value: Int): JsonObject {
            val part = partOf(config, l.parent).orEmpty()
            val old = part[l.key]
            val now = if (old is JsonObject) JsonObject(old + ("value" to JsonPrimitive(value))) else JsonPrimitive(value)
            val display = (config["display"] as? JsonObject).orEmpty() + (l.parent to JsonObject(part + (l.key to now)))
            return JsonObject(config + ("display" to JsonObject(display)))
        }

        private val configNow = kotlinx.coroutines.flow.MutableStateFlow(JsonObject(emptyMap()))
        /** the configuration as saved: the panel's own screen draws it (screen/Screen.kt) */
        val current: kotlinx.coroutines.flow.StateFlow<JsonObject> get() = configNow

        private fun publish(config: JsonObject) {
            configNow.value = config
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

    /** The config as saved, for a backup. */
    fun saved(): JsonObject = stored()

    /**
     * The config as [get] gives it, and what its version (the web page's ETag) is made of, read together: what is
     * stored, and the eWeLink app's own screen settings and who drives the screen -- changed there, a save from a page
     * that loaded the old ones is refused (412) and merged instead of putting them back. The eWeLink app's as last
     * read where reading them fails for a moment (it alone would change the version otherwise).
     */
    fun versioned(): Pair<JsonObject, JsonObject> = synchronized(lock) {
        val s = stored()
        withScreen(s) to versionOf(s)
    }

    /** the eWeLink app's screen settings as last read (withScreen) */
    @Volatile private var lastEwelink: JsonElement = JsonNull

    private fun versionOf(stored: JsonObject) = JsonObject(mapOf(
        "stored" to stored, "ewelink" to lastEwelink, "control" to JsonPrimitive(keeper.control())))

    /** The wipe: the config gone (the first start's comes back), the screen let go as without one. */
    fun reset(): Boolean = synchronized(lock) {
        val ok = !file.exists() || file.delete()
        keeper.configure(null, ScreenKeeper.Driven(), asUse = false)
        ok
    }

    /** The eWeLink app's own screen settings, set where they live (the wipe gives them back). */
    fun setEwelinkScreen(s: ScreenSettings.Screen): String? = keeper.settings.set(s)

    private fun stored(): JsonObject = synchronized(lock) {
        val read = if (!file.exists()) first() else runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrElse {
            Log.e(TAG, "panel.json does not parse: left as it is until saved anew", it)
            JsonObject(emptyMap())
        }
        // the schema's version, which a config saved before it came lacks
        val config = if ("version" in read) read else JsonObject(mapOf("version" to JsonPrimitive(VERSION)) + read)
        publish(config)
        config
    }

    /** display.screen: OHpanel's settings and who drives, the eWeLink app's as it has them (or gets them back) */
    private fun withScreen(config: JsonObject): JsonObject {
        val sc = runCatching { (config["display"] as? JsonObject)?.get("screen") as? JsonObject }.getOrNull()
        val driven = driven(sc)
        val ewelink = runCatching { keeper.settings.read() }.getOrNull()
        if (ewelink != null) lastEwelink = json.encodeToJsonElement(ScreenSettings.Screen.serializer(), ewelink)
        val screen = fold(json.encodeToJsonElement(ScreenKeeper.Driven.serializer(), driven) as JsonObject) +
            ("control" to JsonPrimitive(keeper.control())) +
            ("proximity" to JsonPrimitive(keeper.hasProximity)) +
            ("light" to JsonPrimitive(keeper.hasLight)) +
            (if (ewelink != null) mapOf("ewelink" to json.encodeToJsonElement(ScreenSettings.Screen.serializer(), ewelink)) else emptyMap())
        val display = (config["display"] as? JsonObject).orEmpty() + ("screen" to JsonObject(screen))
        return JsonObject(config + ("display" to JsonObject(display)))
    }

    private fun driven(sc: JsonObject?): ScreenKeeper.Driven =
        sc?.let { runCatching { lenient.decodeFromJsonElement(ScreenKeeper.Driven.serializer(), flatten(it)) }.getOrNull() } ?: ScreenKeeper.Driven()

    private fun screenOf(config: JsonObject) = (config["display"] as? JsonObject)?.get("screen") as? JsonObject
    private fun controlOf(sc: JsonObject?) = (sc?.get("control") as? JsonPrimitive)?.contentOrNull

    /** At the start: OHpanel's screen settings to the keeper, the sound's to it, their items followed. */
    fun applyScreen() {
        keeper.stateOf = { openhab.state(it)?.state }
        openhab.listen { item, st -> runCatching { itemChanged(item, st) }.onFailure { Log.w(TAG, "item $item", it) } }
        openhab.onConnected { sound.connected() }
        val config = stored()
        val sc = screenOf(config)
        keeper.configure(controlOf(sc), driven(sc))
        sound.configure(partOf(config, "sound"))
        follow(config)
    }

    /** the items of display.screen and the volumes (not the play item: SoundConfig's), whose changes are looked at */
    @Volatile private var watched: Set<String> = emptySet()

    /** the items the config names (screen, sound): subscribed */
    private fun follow(config: JsonObject) {
        val mine = (driven(screenOf(config)).items() + LINKED_ALL.map { numberIn(config, it).second }).filter { it.isNotEmpty() }
        watched = mine.toSet()
        openhab.want("panel", mine + sound.items())
    }

    /** The number of an item's state for a screen number: null while it has none (NULL, UNDEF, not a number). */
    private fun numberOf(st: ItemState?): Int? = st?.takeIf { !it.undefined }?.numeric?.let { Math.round(it).toInt() }

    /**
     * An item changed in openHAB: a linked number takes its number (openHAB wins) and keeps it in the config, as the
     * ESP32's Engine::screen_item; the night's Switch and the one that wakes looked at; the play item plays.
     */
    private fun itemChanged(item: String, st: ItemState) {
        // every subscribed item's change comes here (the web interface's too): the config read only for its own
        if (item !in watched) return sound.itemChanged(item, st)
        val switch = synchronized(lock) {
            var config = stored()
            val v = numberOf(st)
            val changed = mutableSetOf<String>()
            if (v != null) for (l in LINKED_ALL) {
                val (now, it) = numberIn(config, l)
                if (it != item) continue
                val to = v.coerceIn(l.range)
                if (to != now) { config = withNumber(config, l, to); changed += l.parent; Log.i(TAG, "display.${l.parent}.${l.key} = $to from $item") }
            }
            if (changed.isNotEmpty()) {
                write(config)
                if ("screen" in changed) screenOf(config).let { keeper.configure(controlOf(it), driven(it), asUse = false) }
            }
            driven(screenOf(config)).let { it.night?.item == item || it.wake?.item == item }
        }
        if (switch) keeper.switchChanged()
        sound.itemChanged(item, st)
    }

    /**
     * Saved from the page, as the ESP32's Engine::screen_config: a number with the same item as before that was
     * changed here goes to the item (the commands, sent once it is saved); else what openHAB says wins.
     */
    private fun linked(before: JsonObject, given: JsonObject): Pair<JsonObject, List<Pair<String, String>>> {
        var out = given
        val commands = mutableListOf<Pair<String, String>>()
        for (l in LINKED_ALL) {
            val (value, item) = numberIn(given, l)
            if (item.isEmpty()) continue
            val (was, wasItem) = numberIn(before, l)
            val known = numberOf(openhab.state(item))?.coerceIn(l.range)
            if (item == wasItem && value != was) {
                if (known != value) commands += item to value.toString()
            } else if (known != null && known != value) out = withNumber(out, l, known)
        }
        return out to commands
    }

    /**
     * display.screen's number [key] (brightness, idle_brightness, idle_after) set on the panel itself (its settings
     * page, as the ESP32's): kept as a change in the web interface is, and sent to its item.
     */
    fun setScreenNumber(key: String, value: Int): String? {
        val l = LINKED_ALL.firstOrNull { it.parent == "screen" && it.key == key } ?: return "no such setting"
        val config = synchronized(lock) { withNumber(stored(), l, value.coerceIn(l.range)) }
        return set(config)
    }

    /** display.screen's number [key] as kept (its default without one). */
    fun screenNumber(key: String): Int {
        val l = LINKED_ALL.firstOrNull { it.parent == "screen" && it.key == key } ?: return 0
        return numberIn(stored(), l).first.takeIf { partOf(stored(), "screen")?.containsKey(key) == true } ?: l.dflt
    }

    /** Saves it as given; null when done, else why not. */
    fun set(given: JsonObject): String? {
        problem(given)?.let { return it }
        // under the lock to the end: an item's number coming meanwhile is not overwritten by the one read before
        return synchronized(lock) { save(given) }
    }

    /**
     * [set], only while the configuration is still the one [unchanged] accepts (its version, as the editor loaded it):
     * checked and saved under the same lock, so two saves of the same version cannot both pass. [CHANGED] when it was
     * changed meanwhile.
     */
    fun setIfUnchanged(given: JsonObject, unchanged: (JsonObject) -> Boolean): String? {
        problem(given)?.let { return it }
        // (its version as the web page was given it: versioned; the eWeLink app's settings read anew first)
        runCatching { keeper.settings.read() }.getOrNull()?.let { lastEwelink = json.encodeToJsonElement(ScreenSettings.Screen.serializer(), it) }
        return synchronized(lock) { if (!unchanged(versionOf(stored()))) CHANGED else save(given) }
    }

    private fun save(given: JsonObject): String? {
        val (config, commands) = runCatching { linked(stored(), given) }.getOrElse { given to emptyList() }
        // display.screen: OHpanel's settings kept here, the eWeLink app's own set where they live when it drives
        val display = config["display"] as? JsonObject
        var rest = config
        (display?.get("screen") as? JsonObject)?.let { sc ->
            val control = (sc["control"] as? JsonPrimitive)?.content ?: keeper.control()
            if (control != ScreenKeeper.OHPANEL && control != ScreenKeeper.EWELINK) return "display.screen.control: ohpanel or ewelink"
            // checked by the schema already
            val driven = runCatching { lenient.decodeFromJsonElement(ScreenKeeper.Driven.serializer(), flatten(JsonObject(sc - setOf("proximity", "light", "ewelink", "control")))) }.getOrNull()
                ?: return "display.screen: not as the schema has it"
            // kept: OHpanel's settings, and the choice only when it is not the default
            val chosen = control.takeIf { it != keeper.defaultControl() }
            val keep = fold(json.encodeToJsonElement(ScreenKeeper.Driven.serializer(), driven) as JsonObject) +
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
        return runCatching { write(rest) }.fold(
            {
                Log.i(TAG, "saved: ${config.keys}")
                follow(rest)
                commands.forEach { (item, value) -> openhab.command(item, value) }
                null
            },
            { Log.e(TAG, "saving", it); "saving failed: ${it.message}" },
        )
    }

    /**
     * As the ESP32 takes it: checked against docs/panel-config.schema.json and what a schema cannot say
     * ([ConfigSchema]) -- what the page sends beside the config left out (display.screen's proximity and light, which
     * it shows; ewelink, the eWeLink app's own settings, set where they live). The first issues, or null.
     */
    private fun problem(given: JsonObject): String? {
        val display = given["display"] as? JsonObject
        val screen = display?.get("screen") as? JsonObject
        val config = if (screen == null) given else JsonObject(given + ("display" to JsonObject(display +
            ("screen" to JsonObject(screen - setOf("proximity", "light", "ewelink"))))))
        val issues = runCatching { schema.validate(config) }.getOrElse { return "checking failed: ${it.message}" }
        if (issues.isEmpty()) return null
        return issues.take(5).joinToString("; ") + if (issues.size > 5) " (and ${issues.size - 5} more)" else ""
    }

    private val schema by lazy { ConfigSchema(context.assets.open("panel-config.schema.json").bufferedReader().readText()) }

    /**
     * The first start: the eWeLink app's language, if OHpanel has it; written, so it stays OHpanel's own. Its
     * settings not readable now (early at boot): the default for now, nothing written -- asked again next time.
     */
    private fun first(): JsonObject {
        val locale = runCatching { PanelLocale.ewelink() }.getOrNull()
        val lang = locale?.language
            ?.let { if (it == "no" || it == "nn") "nb" else it }
            ?.takeIf { it in LANGUAGES && it != "en" }
        // a panel with relays (the Gen2): their buttons on every page from the start, as the eWeLink app has its
        // switches always at hand; without (the first generation) home's buttons on home only, the default
        val relays = net.bruestel.ohpanel.device.Device.relayCount > 0
        val config = buildJsonObject {
            put("version", VERSION)
            if (lang != null) put("display", buildJsonObject { put("language", lang) })
            if (relays) put("home", buildJsonObject { put("relays_on", "all") })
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
        sound.configure(partOf(config, "sound"))
    }
}
