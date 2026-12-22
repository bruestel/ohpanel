package net.bruestel.ohpanel.relay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The relays' state from any device's driver: switched, followed, refused; and a device without relays. */
class RelaysTest {
    private class Fake(override val count: Int = 2) : RelayDriver {
        val on = MutableList(count) { false }
        var problem: String? = null
        lateinit var changed: (Int, Boolean) -> Unit
        override fun read() = on.toList()
        override fun set(n: Int, on: Boolean): String? = problem ?: run { this.on[n - 1] = on; null }
        override fun start(scope: CoroutineScope, refresh: () -> Unit, changed: (Int, Boolean) -> Unit) { this.changed = changed }
    }

    private val scope = CoroutineScope(SupervisorJob())

    @Test fun switched() {
        val relays = Relays(scope, Fake())
        val told = mutableListOf<Relays.State>()
        relays.listen { told += it }
        assertNull(relays.set(2, true))
        assertEquals(Relays.State(listOf(false, true), 1), relays.state())
        assertNull(relays.set(2, true))   // no change: not told again
        assertEquals(listOf(Relays.State(listOf(false, true), 1)), told)
    }

    @Test fun refused() {
        val driver = Fake()
        val relays = Relays(scope, driver)
        assertEquals("no relay 0", relays.set(0, true))
        assertEquals("no relay 3", relays.set(3, true))
        driver.problem = "interlock"
        assertEquals("interlock", relays.set(1, true))
        assertEquals(Relays.State(listOf(false, false), 0), relays.state())
    }

    @Test fun followed() {
        val driver = Fake()
        val relays = Relays(scope, driver).also { it.start() }
        driver.on[0] = true
        driver.changed(1, true)
        assertEquals(Relays.State(listOf(true, false), 1), relays.state())
        scope.cancel()
    }

    @Test fun none() {
        val relays = Relays(scope, null).also { it.start() }
        assertEquals(0, relays.count)
        assertEquals("no relay 1", relays.set(1, true))
        assertEquals(Relays.State(emptyList(), 0), relays.state())
    }
}
