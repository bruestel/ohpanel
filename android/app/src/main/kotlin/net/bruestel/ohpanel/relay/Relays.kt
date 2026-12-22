package net.bruestel.ohpanel.relay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * The panel's relays: their state for the screen and the web interface, switched and followed by the device's driver
 * (null: a device without). Read again every few seconds besides, should the driver miss a change.
 */
class Relays(private val scope: CoroutineScope, private val driver: RelayDriver?) {
    companion object {
        private const val CHECK_MS = 5000L
    }

    @Serializable
    data class State(
        /** relay 1, relay 2: on */
        val relays: List<Boolean>,
        /** goes up with every change: GET /api/v1/relays?after= waits for the next */
        val version: Long,
    )

    /** How many there are: none on a panel without (Gen1). */
    val count: Int = driver?.count ?: 0

    private val state = MutableStateFlow(State(read(), 0))

    fun state(): State = state.value

    /** The state once it is newer than `after`, or as it is after `timeoutMs`. */
    suspend fun await(after: Long, timeoutMs: Long): State =
        withTimeoutOrNull(timeoutMs) { state.first { it.version > after } } ?: state.value

    private fun read(): List<Boolean> = driver?.read().orEmpty()

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(State) -> Unit>()

    /** Told every change (the panel's own screen: the relays' bars). */
    fun listen(l: (State) -> Unit) { listeners += l }

    private fun update(relays: List<Boolean>) {
        val now = state.value
        if (relays != now.relays) {
            val next = State(relays, now.version + 1)
            state.value = next
            listeners.forEach { it(next) }
        }
    }

    fun start() {
        val d = driver ?: return
        d.start(scope, refresh = { update(read()) }) { n, on ->
            update(state.value.relays.toMutableList().also { it[n - 1] = on })
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                delay(CHECK_MS)
                update(read())
            }
        }
    }

    /** Switches relay `n` (1, 2); null when done, else why not. */
    fun set(n: Int, on: Boolean): String? {
        if (driver == null || n !in 1..count) return "no relay $n"
        val problem = driver.set(n, on)
        update(read())
        return problem
    }
}
