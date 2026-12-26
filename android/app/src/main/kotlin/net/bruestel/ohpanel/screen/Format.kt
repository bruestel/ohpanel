package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import net.bruestel.ohpanel.openhab.ItemState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

/**
 * A display language's words and how it writes numbers and dates (shared/texts/texts.json, the ESP32's).
 * [group]: the thousands' separator; null: the other one of `.` and `,`.
 */
data class Lang(
    val code: String,
    val decimal: Char = '.',
    val group: Char? = null,
    val date: String = "%a, %e %b",
    val on: String = "On",
    val off: String = "Off",
    val undefined: String = "–",
    val weekdays: List<String> = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"),
    val weekdaysShort: List<String> = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"),
    val months: List<String> = listOf("January", "February", "March", "April", "May", "June", "July", "August",
        "September", "October", "November", "December"),
    val monthsShort: List<String> = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct",
        "Nov", "Dec"),
    val confirmOn: String = "Switch on?",
    val confirmOff: String = "Switch off?",
    val confirmDo: String = "Carry this out?",
    val confirmYes: String = "Yes",
    val confirmNo: String = "Cancel",
    /** all of the language's texts by their key (texts.json), for those not named above */
    val texts: Map<String, String> = emptyMap(),
    /** the language's entry as it is (its lists: cover_words, light_views, ...) */
    val raw: JsonObject = JsonObject(emptyMap()),
) {
    fun t(key: String, fallback: String = key): String = texts[key] ?: fallback

    /** A list of the language's (["a", "b"]), or of lists ([["a"], ["b"]]) at [i]. */
    fun list(key: String, i: Int = -1): List<String> {
        val v = raw[key] as? JsonArray ?: return emptyList()
        val l = if (i >= 0) v.getOrNull(i) as? JsonArray ?: return emptyList() else v
        return l.mapNotNull { (it as? JsonPrimitive)?.content }
    }
}

/** display's formats as the configuration sets them over the language's (esp32/components/app_display/src/Format.cpp). */
data class Formats(val lang: Lang, val dateFormat: String = lang.date, val timeFormat: String = "%H:%M")

/** What the first matching value_style rule sets (Format.cpp's RuleStyle); null / -1: not set. */
data class RuleStyle(
    val color: Int? = null,
    val blink: Int = 0,
    val icon: String = "",
    val iconColor: Int? = null,
    val format: String = "",
    /** 1 active, 0 not, -1 as its state */
    val active: Int = -1,
    val layout: String = "",
    val factor: Double = 1.0,
) {
    companion object { val NONE = RuleStyle() }
}

/** Looks up another item's state (a rule's or a "visible"'s own item); null: not known. */
typealias Lookup = (String) -> ItemState?

/**
 * The ESP32's value formatting and rules (esp32/components/app_display/src/Format.cpp), the same on the panel's own screen:
 * dates and times in the language's words, numbers with its separators, openHAB-style patterns, value_style rules.
 */
object Format {
    // ------------------------------------------------------------ json helpers
    fun str(o: JsonObject?, key: String, fallback: String = ""): String =
        ((o?.get(key)) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fallback

    fun obj(o: JsonObject?, key: String): JsonObject? = o?.get(key) as? JsonObject
    fun arr(o: JsonObject?, key: String): JsonArray? = o?.get(key) as? JsonArray
    fun num(o: JsonObject?, key: String): Double? = (o?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    fun int(o: JsonObject?, key: String): Int? = (o?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    fun flag(o: JsonObject?, key: String): Boolean = (o?.get(key) as? JsonPrimitive)?.booleanOrNull == true
    fun bool(o: JsonObject?, key: String): Boolean? = (o?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    fun has(o: JsonObject?, key: String): Boolean = o?.get(key).let { it != null && it !is kotlinx.serialization.json.JsonNull }

    /** Slot i of an array member: null for a JSON null, a missing slot or one that is no object. */
    fun slot(o: JsonObject?, key: String, i: Int): JsonObject? = arr(o, key)?.getOrNull(i) as? JsonObject

    // ------------------------------------------------------------ time
    /** strftime as the ESP32's format_time: %a %A %b %B %d %e %m %y %Y %H %I %M %p %%, "%-H" without a leading zero. */
    fun time(format: String, t: ZonedDateTime, x: Lang): String {
        val out = StringBuilder()
        var i = 0
        while (i < format.length) {
            val ch = format[i]
            if (ch != '%' || i + 1 >= format.length) { out.append(ch); i++; continue }
            var c = format[++i]
            val bare = c == '-' && i + 1 < format.length
            if (bare) c = format[++i]
            fun number(v: Int) { out.append(if (bare) v.toString() else "%02d".format(v)) }
            val wday = t.dayOfWeek.value % 7   // Sunday 0
            when (c) {
                'a' -> out.append(x.weekdaysShort.getOrElse(wday) { "" })
                'A' -> out.append(x.weekdays.getOrElse(wday) { "" })
                'b' -> out.append(x.monthsShort.getOrElse(t.monthValue - 1) { "" })
                'B' -> out.append(x.months.getOrElse(t.monthValue - 1) { "" })
                'd' -> number(t.dayOfMonth)
                'e' -> out.append(t.dayOfMonth)
                'm' -> number(t.monthValue)
                'y' -> out.append("%02d".format(t.year % 100))
                'Y' -> out.append(t.year)
                'H' -> number(t.hour)
                'I' -> number((t.hour + 11) % 12 + 1)
                'M' -> number(t.minute)
                'p' -> out.append(if (t.hour < 12) "AM" else "PM")
                '%' -> out.append('%')
                else -> { out.append('%'); if (bare) out.append('-'); out.append(c) }
            }
            i++
        }
        return out.toString()
    }

    // ------------------------------------------------------------ numbers
    fun number(v: Double, decimals: Int, thousands: Boolean, decimal: Char, group: Char? = null): String {
        var s = "%.${decimals.coerceIn(0, 6)}f".format(java.util.Locale.ROOT, v)
        if (s.startsWith("-") && s.all { it == '-' || it == '0' || it == '.' }) s = s.drop(1)   // no "-0"
        val dot = s.indexOf('.')
        val chars = StringBuilder(s)
        if (dot >= 0) chars.setCharAt(dot, decimal)
        if (thousands) {
            val sep = group ?: if (decimal == ',') '.' else ','
            val start = if (chars.startsWith("-")) 1 else 0
            var at = if (dot < 0) chars.length else dot
            while (at > start + 3) { at -= 3; chars.insert(at, sep) }
        }
        return chars.toString()
    }

    fun unitOf(s: ItemState): String {
        if (s.type == "Percent") return "%"
        if (s.unit.isNotEmpty()) return s.unit
        val end = s.display.indexOfFirst { it !in "+-0123456789.,eE " }
        return if (s.numeric != null && end > 0) s.display.substring(end) else ""
    }

    fun pattern(pattern: String, s: ItemState, f: Formats, factor: Double = 1.0): String {
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            if (pattern[i] != '%') { out.append(pattern[i]); i++; continue }
            if (pattern.startsWith("%%", i)) { out.append('%'); i += 2; continue }
            if (pattern.startsWith("%unit%", i)) { out.append(unitOf(s)); i += 6; continue }
            var j = i + 1
            val thousands = j < pattern.length && pattern[j] == ','
            if (thousands) j++
            var decimals = -1
            if (j < pattern.length && pattern[j] == '.') {
                var k = j + 1
                decimals = 0
                while (k < pattern.length && pattern[k].isDigit() && k < j + 3) decimals = decimals * 10 + (pattern[k++] - '0')
                j = k
            }
            val conv = pattern.getOrNull(j)
            when (conv) {
                's' -> out.append(s.state)
                'f', 'd' -> {
                    val n = s.numeric
                    if (n != null) out.append(number(n * factor, if (conv == 'd') 0 else if (decimals < 0) 6 else decimals, thousands, f.lang.decimal, f.lang.group))
                    else out.append(s.display)
                }
                else -> { out.append('%'); i++; continue }
            }
            i = j + 1
        }
        return out.toString()
    }

    fun localize(text: String, decimal: Char, group: Char?): String {
        if (decimal == '.' && (group == null || group == ',')) return text
        val thousands = group ?: if (decimal == ',') '.' else ','
        val out = StringBuilder(text)
        for (i in 1 until text.length - 1)
            if ((text[i] == '.' || text[i] == ',') && text[i - 1].isDigit() && text[i + 1].isDigit())
                out.setCharAt(i, if (text[i] == '.') decimal else thousands)
        return out.toString()
    }

    /** A Unix time from a DateTime state or a number (seconds); null without one. */
    fun epoch(s: ItemState): Long? {
        if (s.type == "DateTime") return runCatching {
            // "2026-10-05T12:33:59.045289479+0200"
            val fixed = Regex("""([+-]\d{2})(\d{2})$""").replace(s.state) { "${it.groupValues[1]}:${it.groupValues[2]}" }
            java.time.OffsetDateTime.parse(fixed).toEpochSecond()
        }.getOrNull()
        val n = s.numeric
        return if (n != null && n > 0) n.toLong() else null
    }

    fun state(s: ItemState, format: String, f: Formats, zone: ZoneId, factor: Double = 1.0, decimals: Int = 0): String {
        if (s.undefined) return f.lang.undefined
        if (format.isNotEmpty() && format != "date" && format != "time" && format != "datetime") return pattern(format, s, f, factor)
        val n = s.numeric
        if (format.isEmpty() && factor != 1.0 && n != null) return number(n * factor, decimals, false, f.lang.decimal)
        if (format.isNotEmpty()) {
            val e = epoch(s)
            if (e != null && e >= 0) {
                val t = Instant.ofEpochSecond(e).atZone(zone)
                return when (format) {
                    "date" -> time(f.dateFormat, t, f.lang)
                    "time" -> time(f.timeFormat, t, f.lang)
                    else -> time(f.dateFormat, t, f.lang) + " " + time(f.timeFormat, t, f.lang)
                }
            }
        }
        val isNumber = s.type == "Quantity" || s.type == "Decimal" || s.type == "Percent"
        return if (isNumber) localize(s.display, f.lang.decimal, f.lang.group) else s.display
    }

    // ------------------------------------------------------------ rules
    fun isOn(s: ItemState): Boolean {
        if (s.state == "ON" || s.state == "OPEN" || s.state == "PLAY") return true
        val n = s.numeric
        return n != null && !s.undefined && n > 0
    }

    /** "HH:MM" as minutes of the day; -1 if it is not one. */
    fun clockMinutes(v: String?): Int {
        val m = Regex("""^(\d{1,2}):(\d{1,2})$""").find(v ?: return -1) ?: return -1
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h in 0..23 && mi in 0..59) h * 60 + mi else -1
    }

    private fun threshold(t: JsonElement?, vars: JsonObject?): Double? {
        val p = t as? JsonPrimitive ?: return null
        if (!p.isString) return p.doubleOrNull
        if (!p.content.startsWith("@")) return null
        val v = vars?.get(p.content.drop(1)) as? JsonPrimitive ?: return null
        return v.content.trim().toDoubleOrNull()
    }

    fun ruleMatches(r: JsonObject, own: ItemState?, now: ZonedDateTime, vars: JsonObject? = null, lookup: Lookup? = null): Boolean =
        ruleMatchesAt(r, own, { now }, vars, lookup)

    /** As [ruleMatches], the time asked for only by a rule that needs it (within_days): the screen's clock is read there only. */
    fun ruleMatchesAt(r: JsonObject, own: ItemState?, clock: () -> ZonedDateTime, vars: JsonObject? = null, lookup: Lookup? = null): Boolean {
        val item = str(r, "item")
        // no state of its own: an empty one, so that a fallback without a condition matches (Format.cpp rule_matches)
        val s = if (item.isNotEmpty()) lookup?.invoke(item) ?: return false else own ?: ItemState("", "")
        val op = listOf("below", "above", "at_most", "at_least").firstOrNull { r.containsKey(it) }
        if (op != null) {
            val t = threshold(r[op], vars) ?: return false
            val v = s.numeric?.takeIf { !s.undefined } ?: return false
            return when (op) { "below" -> v < t; "above" -> v > t; "at_most" -> v <= t; else -> v >= t }
        }
        r["equals"]?.let { e -> return (e as? JsonPrimitive)?.isString == true && s.state == e.content }
        val within = int(r, "within_days")
        if (r.containsKey("within_days")) {
            within ?: return false
            val e = epoch(s) ?: return false
            val now = clock()
            val days = ChronoUnit.DAYS.between(now.toLocalDate(), Instant.ofEpochSecond(e).atZone(now.zone).toLocalDate()).toInt()
            val minute = now.hour * 60 + now.minute
            val from = clockMinutes(str(r, "from").ifEmpty { null })
            val until = clockMinutes(str(r, "until").ifEmpty { null })
            return days in 0..within && !(days == within && from >= 0 && minute < from) && !(days == 0 && until >= 0 && minute >= until)
        }
        return true
    }

    fun ruleStyle(rules: JsonArray?, s: ItemState?, now: ZonedDateTime, theme: Theme, vars: JsonObject? = null, lookup: Lookup? = null): RuleStyle =
        ruleStyleAt(rules, s, { now }, theme, vars, lookup)

    fun ruleStyleAt(rules: JsonArray?, s: ItemState?, clock: () -> ZonedDateTime, theme: Theme, vars: JsonObject? = null, lookup: Lookup? = null): RuleStyle {
        for (e in rules ?: return RuleStyle.NONE) {
            val r = e as? JsonObject ?: continue
            if (!ruleMatchesAt(r, s, clock, vars, lookup)) continue
            return RuleStyle(
                color = theme.color(str(r, "color").ifEmpty { null }),
                blink = int(r, "blink") ?: 0,
                icon = str(r, "icon"),
                iconColor = theme.color(str(r, "icon_color").ifEmpty { null }),
                format = str(r, "format"),
                active = bool(r, "active")?.let { if (it) 1 else 0 } ?: -1,
                layout = str(r, "layout"),
                factor = num(r, "factor")?.takeIf { it != 0.0 } ?: 1.0,
            )
        }
        return RuleStyle.NONE
    }

    fun days(from: LocalDate, to: LocalDate) = ChronoUnit.DAYS.between(from, to)

    /** "3.0" or " 3" as "3" (a weather code from a Number item); null when it is no whole number. */
    fun wholeNumber(s: String): String? = s.trim().toDoubleOrNull()?.takeIf { it == Math.floor(it) && !it.isInfinite() }?.roundToLong()?.toString()
}
