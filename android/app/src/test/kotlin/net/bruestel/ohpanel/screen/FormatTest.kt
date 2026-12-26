package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import net.bruestel.ohpanel.openhab.ItemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The ESP32's formatting (esp32/components/app_display/src/Format.cpp) as the panel's own screen does it. */
class FormatTest {
    private val de = Lang("de", decimal = ',', group = '.', date = "%a, %e. %b",
        weekdaysShort = listOf("So", "Mo", "Di", "Mi", "Do", "Fr", "Sa"),
        monthsShort = listOf("Jan.", "Feb.", "März", "Apr.", "Mai", "Jun.", "Jul.", "Aug.", "Sept.", "Okt.", "Nov.", "Dez."))
    private val zone = ZoneId.of("Europe/Berlin")
    private val t = ZonedDateTime.of(2026, 11, 23, 9, 5, 0, 0, zone)
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun arr(s: String) = Json.parseToJsonElement(s) as JsonArray

    @Test fun time() {
        assertEquals("Mo, 23. Nov.", Format.time("%a, %e. %b", t, de))
        assertEquals("09:05", Format.time("%H:%M", t, de))
        assertEquals("9:05 AM", Format.time("%-I:%M %p", t, de))
        assertEquals("23.11.26", Format.time("%d.%m.%y", t, de))
    }

    @Test fun numbers() {
        assertEquals("12.345,6", Format.number(12345.6, 1, true, ',', '.'))
        assertEquals("0", Format.number(-0.2, 0, false, '.'))
        assertEquals("1,234.5", Format.number(1234.5, 1, true, '.'))
    }

    @Test fun patterns() {
        val s = ItemState("21.456 °C", "21.456 °C", "Quantity", "°C", 21.456)
        val f = Formats(de)
        assertEquals("21,5 °C", Format.pattern("%.1f %unit%", s, f))
        assertEquals("Battery 87%", Format.pattern("Battery %d%%", ItemState("87", "87", "Decimal", "", 87.0), f))
        assertEquals("12,35 kW", Format.pattern("%.2f kW", ItemState("12345.6", "12345.6", "Decimal", "", 12345.6), f, 0.001))
        assertEquals("21,456 °C", Format.state(s, "", f, zone))
        assertEquals("–", Format.state(ItemState("NULL", "NULL", "UnDef"), "", f, zone))
    }

    @Test fun rules() {
        val warm = ItemState("23", "23", "Decimal", "", 23.0)
        assertTrue(Format.ruleMatches(obj("""{"above": 22}"""), warm, t))
        assertFalse(Format.ruleMatches(obj("""{"below": 22}"""), warm, t))
        assertTrue(Format.ruleMatches(obj("""{"equals": "23"}"""), warm, t))
        val style = Format.ruleStyle(arr("""[{"below": 10, "color": "blue"}, {"above": 22, "color": "red", "active": true}]"""), warm, t, Theme.AURORA)
        assertEquals(Theme.PALETTE["red"], style.color)
        assertEquals(1, style.active)
        // a date near: the bin's collection tomorrow, from 15:00 the day before
        val tomorrow = ItemState("2026-11-24T00:00:00.000+0100", "", "DateTime")
        assertFalse(Format.ruleMatches(obj("""{"within_days": 1, "from": "15:00"}"""), tomorrow, t))
        assertTrue(Format.ruleMatches(obj("""{"within_days": 1, "from": "15:00"}"""), tomorrow, t.withHour(16)))
        // a field without a state of its own: a rule by another item, else the fallback; a comparison never
        val other = arr("""[{"item": "Burner", "equals": "ON", "color": "red"}, {"above": 0, "color": "blue"}, {"color": "green"}]""")
        val on: Lookup = { ItemState("ON", "ON", "OnOff") }
        assertEquals(Theme.PALETTE["red"], Format.ruleStyle(other, null, t, Theme.AURORA, null, on).color)
        assertEquals(Theme.PALETTE["green"], Format.ruleStyle(other, null, t, Theme.AURORA, null) { null }.color)
    }
}
