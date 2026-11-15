package net.bruestel.ohpanel

import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import net.bruestel.ohpanel.settings.DeviceSettings
import java.net.Inet6Address
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.bruestel.ohpanel.web.ServerState
import net.bruestel.ohpanel.system.PanelMode
import net.bruestel.ohpanel.system.PanelLocale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

private val Orange = Color(0xFFE64A19)
private val Dim = Color(0xFF8E8E93)
private val Ok = Color(0xFF30D158)
private val Err = Color(0xFFFF453A)

/** The panel's screen for now: who it is and where its web interface is. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OhpanelApp.startWebService(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange)) {
                StartScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        window.insetsController?.let {
            it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun StartScreen() {
    val server by ServerState.flow.collectAsState()
    val context = LocalContext.current
    val device = remember { DeviceSettings(context) }
    var ip by remember { mutableStateOf(ipv4()) }
    var ip6 by remember { mutableStateOf(ipv6()) }
    var name by remember { mutableStateOf(device.name) }
    var dots by remember { mutableIntStateOf(0) }
    val mode by PanelMode.flow.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {          // the addresses may come or change after the start, the name too
            delay(400)
            dots = (dots + 1) % 4
            if (dots == 0) {
                ip = ipv4()
                ip6 = ipv6()
                name = device.name
            }
        }
    }
    // As the ESP32's boot page: a title, its dots running while it starts, and the rows that tell where the
    // panel is. The logo where the start window (splash.xml) and the eWeLink app's start screen have it.
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Image(
            painter = painterResource(R.drawable.logo),
            contentDescription = "OHpanel for NSPanel Pro",
            modifier = Modifier.offset(97.dp, 132.dp).size(287.dp, 64.dp),
        )
        if (mode == PanelMode.UNSET) {
            Choose(if (server.running && ip != null) "https://$ip:${server.httpsPort}" else null)
            return@Box
        }
        Column(Modifier.fillMaxWidth().offset(y = 222.dp).padding(start = 56.dp, end = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    server.running -> Dot(Ok)
                    server.error != null -> Dot(Err)
                    else -> {}
                }
                Text(
                    when {
                        server.running -> "Running"
                        server.error != null -> "Web interface failed"
                        else -> "Starting" + " .".repeat(dots)
                    },
                    color = Color.White, fontSize = 20.sp,
                )
            }
            Spacer(Modifier.height(14.dp))
            InfoRow("Version", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            InfoRow("Device", name)
            InfoRow("IPv4", ip ?: "–")
            InfoRow("IPv6", ip6 ?: "–")
            InfoRow(
                "Web",
                when {
                    server.error != null -> server.error!!
                    !server.running -> "starting…"
                    ip == null -> "no network"
                    else -> "https://$ip:${server.httpsPort}"
                },
                if (server.running && ip != null) Orange else if (server.error != null) Err else Color.White,
            )
        }
    }
}

/** After the install: how OHpanel is to run (PanelMode), as the web interface asks too -- in the panel's language. */
@Composable
private fun Choose(web: String?) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var res by remember { mutableStateOf(context) }
    var busy by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        var shown: java.util.Locale? = null
        while (true) {          // changed in the eWeLink app meanwhile: taken over
            val locale = withContext(Dispatchers.IO) { runCatching { PanelLocale.ewelink() }.getOrNull() }
            if (locale != null && locale != shown) {
                shown = locale
                res = PanelLocale.context(context, locale)
            }
            delay(10_000)
        }
    }
    fun pick(m: String) {
        if (busy != null) return
        busy = m
        problem = null
        scope.launch {
            val p = withContext(Dispatchers.IO) {
                PanelMode.setup?.choose(m) ?: res.getString(R.string.setup_not_started)
            }
            problem = p
            busy = null
        }
    }
    Column(Modifier.fillMaxWidth().offset(y = 214.dp).padding(horizontal = 40.dp)) {
        Text(res.getString(R.string.setup_title), color = Color.White, fontSize = 19.sp)
        Spacer(Modifier.height(10.dp))
        Choice(res.getString(R.string.setup_interface), res.getString(R.string.setup_interface_sub), busy == PanelMode.INTERFACE) { pick(PanelMode.INTERFACE) }
        Spacer(Modifier.height(8.dp))
        Choice(res.getString(R.string.setup_beside), res.getString(R.string.setup_beside_sub), busy == PanelMode.BESIDE) { pick(PanelMode.BESIDE) }
        Spacer(Modifier.height(10.dp))
        Text(
            problem ?: busy?.let { res.getString(R.string.setup_busy) } ?: web?.let { res.getString(R.string.setup_web, it) } ?: "",
            color = if (problem != null) Err else Dim, fontSize = 13.sp, maxLines = 2,
        )
    }
}

@Composable
private fun Choice(title: String, sub: String, busy: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .border(1.dp, if (busy) Orange else Color(0xFF3A3A3C), RoundedCornerShape(12.dp))
            .background(Color(0xFF1C1C1E), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(title, color = if (busy) Orange else Color.White, fontSize = 17.sp)
        Text(sub, color = Dim, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
    Spacer(Modifier.size(10.dp))
}

@Composable
private fun InfoRow(label: String, value: String, color: Color = Color.White) {
    Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Dim, fontSize = 15.sp, modifier = Modifier.width(70.dp))
        // addresses in monospace, a size smaller: a global IPv6 address (39 characters) fits the row
        val address = label != "Version" && label != "Device"
        Text(
            value, color = color, fontSize = if (address) 13.sp else 15.sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, fontFamily = if (address) FontFamily.Monospace else FontFamily.Default,
        )
    }
}

/** The address to reach it by over IPv6: a unique local one first, else a global one; no link-local. */
private fun ipv6(): String? = runCatching {
    val all = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet6Address>()
        .filter { !it.isLinkLocalAddress }
        .map { it.hostAddress!!.substringBefore('%') }
    all.firstOrNull { it.startsWith("fd") || it.startsWith("fc") } ?: all.firstOrNull()
}.getOrNull()

private fun ipv4(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()?.hostAddress
}.getOrNull()
