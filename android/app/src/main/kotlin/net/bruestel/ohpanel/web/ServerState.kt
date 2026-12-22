package net.bruestel.ohpanel.web

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The web server as the app's screen shows it. */
data class ServerState(
    val running: Boolean = false,
    val httpsPort: Int = WebServer.HTTPS_PORT,
    val httpPort: Int = WebServer.HTTP_PORT,
    val error: String? = null,
) {
    companion object {
        private val state = MutableStateFlow(ServerState())
        val flow: StateFlow<ServerState> get() = state
        fun update(change: (ServerState) -> ServerState) {
            state.value = change(state.value)
        }
    }
}
