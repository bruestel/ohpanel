package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.screen.Format.has
import net.bruestel.ohpanel.screen.Format.int
import net.bruestel.ohpanel.screen.Format.num
import net.bruestel.ohpanel.screen.Format.obj
import net.bruestel.ohpanel.screen.Format.str
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * What a page draws with, as the ESP32's Engine has it (components/app_display/src/Engine.cpp): the configuration,
 * the theme, the formats, the time, the items' states -- and its questions of an entry of the configuration (a tile,
 * an indicator, a value row): its state, whether it is on, shown, styled by its rules, its value written out.
 * Reading a state here reads Compose state: what asks is drawn again when that item changes.
 */
class Ctx(
    val config: JsonObject,
    val design: Design,
    val theme: Theme,
    val formats: Formats,
    /** the time, read where it is shown: only those parts drawn anew as it ticks, not every page each second */
    private val clock: androidx.compose.runtime.State<ZonedDateTime>,
    private val states: Map<String, ItemState>,
    private val info: Map<String, ScreenItems.Info> = emptyMap(),
) {
    val now: ZonedDateTime get() = clock.value

    /** What openHAB says of an item (label, category, type); null while not known. */
    fun infoOf(item: String): ScreenItems.Info? = info[item]

    /** A row's name: its own label, else its item's in openHAB, else its item's name (Engine::row_label). */
    fun label(row: JsonObject?): String {
        if (row?.get("label") is JsonPrimitive) return str(row, "label")
        val item = str(row, "item")
        return infoOf(item)?.label?.ifEmpty { null } ?: item
    }

    val zone: ZoneId get() = now.zone
    val lang: Lang get() = formats.lang

    fun stateOf(item: String): ItemState? = if (item.isEmpty()) null else states[item]
    fun stateOf(ref: JsonObject?): ItemState? = stateOf(str(ref, "item"))
    val lookup: Lookup = { stateOf(it) }

    /** Its item is on: the states its "on" names, a limit, a date near -- or ON, OPEN, PLAY, a number above 0. */
    fun on(ref: JsonObject?): Boolean {
        val s = stateOf(ref) ?: return false
        return when (val want = ref?.get("on")) {
            is JsonObject -> Format.ruleMatchesAt(want, s, { now })
            is JsonPrimitive -> want.isString && s.state == want.content
            is JsonArray -> want.any { (it as? JsonPrimitive)?.content == s.state }
            else -> Format.isOn(s)
        }
    }

    /** "visible": shown only while another item is on or its condition holds; not known: hidden. */
    fun visible(ref: JsonObject?): Boolean {
        val v = obj(ref, "visible") ?: return true
        val st = stateOf(str(v, "item")) ?: return false
        if (st.undefined) return false
        if (listOf("equals", "above", "below", "at_most", "at_least", "within_days").any { has(v, it) })
            return Format.ruleMatchesAt(v, st, { now }, obj(ref, "meta"), lookup)
        return Format.isOn(st)
    }

    /** An indicator shows: as "show" says, by default while its item is on (always without one). */
    fun shown(ind: JsonObject): Boolean {
        if (!visible(ind)) return false
        return str(ind, "show", if (has(ind, "item")) "when_on" else "always") == "always" || on(ind)
    }

    /** The first matching rule of its value_style: nothing without a state, unless a rule names an item of its own. */
    fun styleOf(ref: JsonObject?, rules: JsonArray? = null): RuleStyle {
        val list = Format.arr(ref, "value_style") ?: rules ?: return RuleStyle.NONE
        val own = stateOf(ref)
        if (own == null && list.none { (it as? JsonObject)?.let { r -> has(r, "item") } == true }) return RuleStyle.NONE
        return Format.ruleStyleAt(list, own, { now }, theme, obj(ref, "meta"), lookup)
    }

    /** An icon's glyph: its own (an animation's first), or "openhab": its item's icon in openHAB (Engine::icon_name). */
    fun glyph(ref: JsonObject?, key: String = "icon"): String {
        val v = ref?.get(key)
        val name = if (v is JsonArray) (v.firstOrNull() as? JsonPrimitive)?.content else (v as? JsonPrimitive)?.content
        return design.glyph(iconName(ref, name))
    }

    fun iconName(ref: JsonObject?, name: String?): String? {
        if (name != "openhab") return name
        val category = str(ref, "category").ifEmpty { infoOf(str(ref, "item"))?.category.orEmpty() }
        if (category.isEmpty()) return null
        return design.ohIcon(category, stateOf(ref))
    }

    /** The frames of an indicator's icon: its rule's, its list (every "interval" ms), or its one -- blinking adds a blank. */
    fun frames(ref: JsonObject, style: RuleStyle): Pair<List<String>, Int> {
        val icon = ref["icon"]
        var interval = 500
        val frames = when {
            style.icon.isNotEmpty() -> listOf(design.glyph(style.icon))
            icon is JsonArray && icon.size >= 2 -> {
                interval = (int(ref, "interval") ?: 500).coerceIn(200, 5000)
                icon.map { design.glyph((it as? JsonPrimitive)?.content) }
            }
            else -> listOf(glyph(ref))
        }
        val blink = if (style.blink > 0) style.blink else int(ref, "blink") ?: 0
        if (frames.size == 1 && blink > 0) return listOf(frames[0], "") to blink.coerceIn(200, 2000)
        return frames to interval
    }

    /** Its value as text (Engine::value_of): its own text, or its item's state formatted. */
    fun valueOf(ref: JsonObject?, style: RuleStyle? = null, dflt: JsonObject? = null): String {
        ref ?: return ""
        if (has(ref, "text")) return str(ref, "text")
        val s = stateOf(ref) ?: return ""
        if (style != null && style.format.isNotEmpty()) return Format.state(s, style.format, formats, zone, style.factor)
        fun from(k: String) = if (has(ref, k)) ref else dflt
        return Format.state(s, str(from("format"), "format"), formats, zone, num(from("factor"), "factor") ?: 1.0, int(from("decimals"), "decimals") ?: 0)
    }

    /** A number and its unit apart (Engine::number_and_unit): the unit small beside it; a format writes the whole text. */
    fun numberAndUnit(ref: JsonObject?, style: RuleStyle? = null): Pair<String, String> {
        val s = stateOf(ref)
        val n = s?.numeric
        val numeric = n != null && (s.type == "Quantity" || s.type == "Decimal" || s.type == "Percent")
        if (!numeric || has(ref, "format") || has(ref, "text") || (style != null && style.format.isNotEmpty())) {
            return valueOf(ref, style) to if (has(ref, "text")) str(ref, "unit") else ""
        }
        val decimals = (int(ref, "decimals") ?: 0).coerceIn(0, 3)
        val factor = num(ref, "factor") ?: 1.0
        return Format.number(n!! * factor, decimals, false, lang.decimal) to if (factor == 1.0) Format.unitOf(s) else ""
    }

    /** The command that flips an item (Engine::toggle_command): ON / OFF by the state where the type takes them. */
    fun toggleCommand(ref: JsonObject): String {
        val s = stateOf(ref) ?: return "TOGGLE"
        return if (s.type == "OnOff" || s.type == "Percent" || s.type == "HSB") (if (Format.isOn(s)) "OFF" else "ON") else "TOGGLE"
    }

    fun color(ref: JsonObject?, key: String, fallback: Int): Int = theme.color(str(ref, key).ifEmpty { null }) ?: fallback

    /** The page of an id. */
    fun page(id: String): JsonObject? = madePages[id]
        ?: Format.arr(config, "pages")?.firstOrNull { (it as? JsonObject)?.let { p -> str(p, "id") == id } == true } as? JsonObject
        ?: BUILT_IN[id]

    companion object {
        /** the pages always there: the settings, the panel info (a page "info" of the configuration names it otherwise) */
        val BUILT_IN = mapOf(
            "settings" to JsonObject(mapOf("id" to JsonPrimitive("settings"), "type" to JsonPrimitive("settings"))),
            "info" to JsonObject(mapOf("id" to JsonPrimitive("info"), "type" to JsonPrimitive("system"))),
            "network" to JsonObject(mapOf("id" to JsonPrimitive("network"), "type" to JsonPrimitive("network"))),
        )
    }
}
