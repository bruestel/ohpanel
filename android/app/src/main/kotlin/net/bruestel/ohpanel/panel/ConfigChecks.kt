package net.bruestel.ohpanel.panel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import net.bruestel.ohpanel.sound.Sound

/**
 * What docs/panel-config.schema.json cannot say, checked as the ESP32's Schema.cpp checks it (its paths and words):
 * page ids (once each, not "settings", "next" or "previous", "info" only for the info page), a page that is opened
 * exists (a relay's "next" / "previous" step through the swipe row), the swipe row's page types, a rule without a
 * condition last, a thermostat's max above its min, each melody plays, a tone names a melody that exists. Run on a
 * config the schema took.
 */
class ConfigChecks(private val root: JsonObject) {
    private val issues = mutableListOf<ConfigSchema.Issue>()
    private val ids = mutableSetOf<String>()
    private val types = mutableMapOf<String, String>()

    private fun fail(path: String, message: String) { issues += ConfigSchema.Issue(path, message) }
    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun obj(e: JsonElement?) = e as? JsonObject
    private fun arr(e: JsonElement?) = e as? JsonArray

    companion object {
        private const val SETTINGS = "settings"
        private const val INFO = "info"
        private val SWIPE_TYPES = setOf("buttons", "entities", "weather", "qr", "system", "thermostat", "keypad", "image", "video")
        private val CONDITIONS = listOf("below", "above", "at_most", "at_least", "within_days", "equals")
    }

    fun run(): List<ConfigSchema.Issue> {
        val pages = arr(root["pages"]).orEmpty()
        pages.forEachIndexed { i, p ->
            val id = str(obj(p)?.get("id")) ?: return@forEachIndexed
            val type = str(obj(p)?.get("type"))
            when {
                id == SETTINGS -> fail("pages[$i].id", "\"settings\" is the panel's settings page, which is built in")
                id == "next" || id == "previous" ->
                    fail("pages[$i].id", "\"$id\" is what a hardware button's \"open\" steps through the swipe row with")
                id == INFO && type != "system" -> fail("pages[$i].id", "\"info\" is the panel's info page, which is built in (of type \"system\")")
                !ids.add(id) -> fail("pages[$i].id", "\"$id\" is used by another page")
                type != null -> types[id] = type
            }
        }
        pages.forEachIndexed { i, p -> obj(p)?.let { page(it, "pages[$i]") } }
        obj(root["home"])?.let { home(it) }
        arr(root["swipe"])?.forEachIndexed { i, s ->
            val id = str(s) ?: return@forEachIndexed
            if (id == "home") return@forEachIndexed
            pageRef(s, "swipe[$i]")
            val type = if (id == INFO) "system" else if (id == SETTINGS) "settings" else types[id].orEmpty()
            if (type.isNotEmpty() && type !in SWIPE_TYPES)
                fail("swipe[$i]", "only buttons, entities, weather, qr, image, video, thermostat, keypad and info pages can be in the swipe row; a page " +
                    "of type \"$type\" opens from a tile or a shortcut")
        }
        obj(obj(root["display"])?.get("sound"))?.let { sound(it, "display.sound") }
        rules(root, "")
        return issues
    }

    private fun pageRef(v: JsonElement?, path: String) {
        val id = str(v) ?: return
        if (id !in ids && id != SETTINGS && id != INFO) fail(path, "no page with id \"$id\"")
    }

    private fun home(h: JsonObject) {
        pageRef(h["weather_page"], "home.weather_page")
        pageRef(h["clock_page"], "home.clock_page")
        // a hardware button's "next" / "previous": the swipe row's next page or the one before
        arr(h["relays"])?.forEachIndexed { i, r ->
            val open = obj(r)?.get("open")
            if (str(open) != "next" && str(open) != "previous") pageRef(open, "home.relays[$i].open")
        }
        arr(h["shortcuts"])?.forEachIndexed { i, r -> pageRef(obj(r)?.get("open"), "home.shortcuts[$i].open") }
    }

    private fun page(p: JsonObject, path: String) {
        when (str(p["type"])) {
            "buttons" -> arr(p["buttons"])?.forEachIndexed { j, b -> pageRef(obj(b)?.get("open"), "$path.buttons[$j].open") }
            "media" -> pageRef(p["favorites"], "$path.favorites")
            "media_favorites" -> pageRef(p["player"], "$path.player")
            "thermostat" -> {
                val lo = (p["min"] as? JsonPrimitive)?.doubleOrNull
                val hi = (p["max"] as? JsonPrimitive)?.doubleOrNull
                if (lo != null && hi != null && hi <= lo) fail("$path.max", "must be above \"min\"")
            }
        }
    }

    /** every value_style: a rule without a condition always matches, so it must be the last one */
    private fun rules(e: JsonElement, path: String) {
        when (e) {
            is JsonObject -> for ((k, v) in e) {
                val p = if (path.isEmpty()) k else "$path.$k"
                if (k == "value_style" && v is JsonArray) {
                    v.forEachIndexed { i, r ->
                        val rule = obj(r) ?: return@forEachIndexed
                        if (CONDITIONS.none { it in rule } && i < v.size - 1)
                            fail("$p[$i]", "a rule without a condition always matches, so it must be the last one")
                    }
                } else rules(v, p)
            }
            is JsonArray -> e.forEachIndexed { i, x -> rules(x, "$path[$i]") }
            else -> {}
        }
    }

    private fun sound(s: JsonObject, path: String) {
        val own = mutableListOf<String>()
        obj(s["melodies"])?.forEach { (name, v) ->
            val text = str(v) ?: return@forEach
            when (val m = Sound.melodyNotes(text)) {
                is Sound.Parsed.Error -> fail("$path.melodies.$name", "is no melody (RTTTL): ${m.why}")
                is Sound.Parsed.Ok -> own += name
            }
        }
        val names = listOf("none") + Sound.toneNames + own
        fun tone(v: JsonElement?, p: String) {
            val t = str(v) ?: return
            if (t !in names) fail(p, "must be one of: ${names.joinToString(", ")}")
        }
        tone(s["touch"], "$path.touch")
        obj(s["notifications"])?.forEach { (level, v) -> tone(v, "$path.notifications.$level") }
    }
}
