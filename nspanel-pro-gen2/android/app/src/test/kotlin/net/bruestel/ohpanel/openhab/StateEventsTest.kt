package net.bruestel.ohpanel.openhab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StateEventsTest {
    private val states = mutableListOf<Pair<String, ItemState>>()
    private val events = mutableListOf<Pair<String, String>>()
    private fun parser(max: Int = StateEvents.MAX_TEXT) = StateEvents(max, { i, s -> states += i to s }, { e, d -> events += e to d })

    private fun feed(p: StateEvents, text: String) = text.split("\n").forEach { p.line(it.removeSuffix("\r")) }

    @Test fun readyAndAlive() {
        val p = parser()
        feed(p, "event: ready\ndata: abc-123\n\nevent: alive\ndata: {\"type\":\"ALIVE\",\"interval\":10}\n\n")
        assertEquals(listOf("ready" to "abc-123", "alive" to "{\"type\":\"ALIVE\",\"interval\":10}"), events)
        assertEquals(0, states.size)
    }

    @Test fun statesOfOneEvent() {
        val p = parser()
        feed(p, "data: {\"Light\":{\"state\":\"ON\",\"type\":\"OnOff\"},\"Temp\":{\"state\":\"21.5 °C\",\"displayState\":\"21.5 °C\"," +
            "\"numericState\":\"21.5\",\"unit\":\"°C\",\"type\":\"Quantity\"}}\r\n\r\n")
        assertEquals("Light", states[0].first)
        assertEquals(ItemState("ON", "ON", "OnOff"), states[0].second)
        assertEquals(ItemState("21.5 °C", "21.5 °C", "Quantity", "°C", 21.5), states[1].second)
    }

    @Test fun numberWithoutNumericState() {
        val p = parser()
        feed(p, "data: {\"T\":{\"state\":\"8.6 °C\",\"type\":\"Quantity\"},\"D\":{\"state\":\"0x1F\",\"type\":\"Decimal\"},\"P\":{\"state\":\"42\",\"type\":\"Percent\"}}\n\n")
        assertEquals(8.6, states[0].second.numeric)
        assertEquals("°C", states[0].second.unit)
        assertNull(states[1].second.numeric)
        assertEquals(42.0, states[2].second.numeric)
    }

    @Test fun largeStateLeftOut() {
        val p = parser(max = 10)
        feed(p, "data: {\"Pic\":{\"state\":\"data:image/png;base64,AAAAAAAAAA\",\"type\":\"Raw\"}}\n\n")
        assertEquals("", states[0].second.state)
        assertEquals(32, states[0].second.large)
    }

    @Test fun badEventCountedStreamGoesOn() {
        val p = parser()
        feed(p, "data: {not json\n\ndata: {\"A\":{\"state\":\"1\",\"type\":\"Decimal\"}}\n\n")
        assertEquals(1, p.badEvents)
        assertEquals(1.0, states[0].second.numeric)
    }

    @Test fun multiLineData() {
        val p = parser()
        feed(p, "data: {\"A\":\ndata: {\"state\":\"x\",\"type\":\"String\"}}\n\n")
        assertEquals("x", states[0].second.state)
    }
}
