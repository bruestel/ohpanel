package net.bruestel.ohpanel.openhab

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * An item's state as openHAB's state stream gives it: the raw state ("80", "ON", "21.5 °C", "NULL"), the text openHAB
 * formats from it (pattern, transformation, option label; the state where it sends none), its type ("OnOff",
 * "Percent", "Quantity", "Decimal", "DateTime", "HSB", "String", "Raw", "UnDef", ...), a quantity's unit and the
 * number of a number's state. A state too large to keep (`large`: its size) comes without it -- a picture is then
 * fetched from openHAB on its own (rest/items/<item>/state) when it is shown.
 */
@Serializable
data class ItemState(
    val state: String,
    val display: String,
    val type: String = "",
    val unit: String = "",
    val numeric: Double? = null,
    val large: Int? = null,
) {
    val undefined: Boolean get() = type == "UnDef"
}

/**
 * openHAB's state stream (/rest/events/states, server-sent events) line by line: "ready" carries the connection id
 * the subscription is sent for, "alive" comes every 10 s, an event without a name carries states,
 * {"Item": {"state": ..., "displayState": ..., "numericState": ..., "unit": ..., "type": ...}, ...} -- the snapshot
 * after subscribing every subscribed item in one, a change one. Free of Android so it can be tested on the host.
 */
class StateEvents(
    private val maxText: Int = MAX_TEXT,
    private val onState: (item: String, state: ItemState) -> Unit,
    private val onEvent: (event: String, data: String) -> Unit,
) {
    companion object {
        /** The longest state (or display text) kept as it is (a list, a weather feed: a few KB). */
        const val MAX_TEXT = 64 * 1024
        private val json = Json { ignoreUnknownKeys = true }
    }

    private var event = ""
    private val data = StringBuilder()
    private var hasData = false

    /** States events whose data was no states (each ends at its blank line, the stream goes on). */
    var badEvents = 0
        private set

    /** One line of the stream, without its line end. */
    fun line(line: String) {
        if (line.isEmpty()) return dispatch()
        if (line.startsWith(":")) return   // a comment
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
        }
    }

    private fun dispatch() {
        val name = event
        val text = data.toString()
        val had = hasData
        event = ""
        data.setLength(0)
        hasData = false
        if (!had) return
        if (name.isNotEmpty() && name != "message") return onEvent(name, text)
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        if (obj == null) {
            badEvents++
            return
        }
        for ((item, v) in obj) {
            val o = v as? JsonObject ?: continue
            onState(item, read(o))
        }
    }

    private fun str(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun read(o: JsonObject): ItemState {
        val type = str(o, "type") ?: ""
        val raw = str(o, "state") ?: "NULL"
        val display = str(o, "displayState")
        val large = raw.length > maxText
        val state = if (large) "" else raw
        val shown = when {
            large -> ""
            display == null -> raw          // openHAB leaves it out where it would equal the state
            display.length > maxText -> raw.take(maxText)
            else -> display
        }
        return finish(ItemState(state, shown, type, str(o, "unit") ?: "", null, if (large) raw.length else null),
            str(o, "numericState"))
    }
}

/**
 * The number of a number's state: openHAB's numericState, or -- an openHAB that sends none (older ones) -- read from
 * the state, which openHAB writes with a dot and a quantity's unit after a space ("8.6 °C"), the unit taken from
 * there too.
 */
fun finish(s: ItemState, numericText: String?): ItemState {
    numericText?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return s.copy(numeric = it) }
    if (s.type != "Decimal" && s.type != "Quantity" && s.type != "Percent") return s
    val m = Regex("^([-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?)(?:\\s+(.*))?$").find(s.state.trim()) ?: return s
    val v = m.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return s
    val unit = m.groupValues[2].trim()
    if (unit.isNotEmpty() && s.type != "Quantity") return s
    return s.copy(numeric = v, unit = s.unit.ifEmpty { unit })
}
