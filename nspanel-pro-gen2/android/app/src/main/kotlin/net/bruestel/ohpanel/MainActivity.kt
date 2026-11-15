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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.Typography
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
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.ui.BootTexts

private val Orange = Color(0xFFE64A19)

/** The panel's text font, the one the ESP32's display has: Ubuntu Regular (res/font, its licence in assets/licenses/UFL.txt). */
private val Ubuntu = FontFamily(Font(R.font.ubuntu_regular))
private val UbuntuTypography = Typography().let { t ->
    fun TextStyle.u() = copy(fontFamily = Ubuntu)
    t.copy(
        displayLarge = t.displayLarge.u(), displayMedium = t.displayMedium.u(), displaySmall = t.displaySmall.u(),
        headlineLarge = t.headlineLarge.u(), headlineMedium = t.headlineMedium.u(), headlineSmall = t.headlineSmall.u(),
        titleLarge = t.titleLarge.u(), titleMedium = t.titleMedium.u(), titleSmall = t.titleSmall.u(),
        bodyLarge = t.bodyLarge.u(), bodyMedium = t.bodyMedium.u(), bodySmall = t.bodySmall.u(),
        labelLarge = t.labelLarge.u(), labelMedium = t.labelMedium.u(), labelSmall = t.labelSmall.u(),
    )
}
private val Dim = Color(0xFF8E8E93)
private val Ok = Color(0xFF30D158)
private val Err = Color(0xFFFF453A)
private val Peach = Color(0xFFF3A486)

/**
 * The panel's screen: the start screen while OHpanel starts (as the ESP32's boot page), then home -- empty for now.
 * After the install, before it is chosen how OHpanel runs, the choice in place of the start screen's rows.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OhpanelApp.startWebService(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange), typography = UbuntuTypography) {
                Screen()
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

/** Whether the start is over, for the whole process: the screen opened again (home pressed) shows home at once. */
private object Boot {
    @Volatile var done = false
    /** when the start screen first showed, and when the panel first had an address (joined the network) */
    var shownAt = 0L
    var joinedAt = 0L
    /** the start screen stays this long at least, so what it says can be read (the ESP32's kBootPageMinMs) */
    const val MIN_MS = 3_000L
    /** and goes this long after the network came at the latest, openHAB there or not (kBootPageMaxUs) */
    const val MAX_AFTER_JOIN_MS = 10_000L
}

@Composable
private fun Screen() {
    var home by remember { mutableStateOf(Boot.done) }
    Crossfade(targetState = home, animationSpec = tween(500), label = "start") { atHome ->
        if (atHome) Home() else StartScreen(onStarted = { Boot.done = true; home = true })
    }
}

/** Home: empty for now. */
@Composable
private fun Home() {
    Box(Modifier.fillMaxSize().background(Color.Black))
}

/**
 * As the ESP32's boot page: what the panel is doing (its dots running while it starts) and the rows that say what
 * and where it is -- firmware, device, IPv4, IPv6, openHAB --, in the display's language; the logo where the start
 * window (splash.xml) and the eWeLink app's start screen have it, its mark at work while it starts. It goes once
 * openHAB is connected and (nearly) all its states came, or none is set up, or 10 s after the network came -- shown
 * 3 s at least.
 */
@Composable
private fun StartScreen(onStarted: () -> Unit) {
    val context = LocalContext.current
    val device = remember { DeviceSettings(context) }
    val language by PanelConfig.language.collectAsState()
    val t = BootTexts.of(language)
    var ip by remember { mutableStateOf(ipv4()) }
    var ip6 by remember { mutableStateOf(ipv6()) }
    var name by remember { mutableStateOf(device.name) }
    var openhab by remember { mutableStateOf(OpenhabClient.instance?.status()) }
    var dots by remember { mutableIntStateOf(0) }
    val mode by PanelMode.flow.collectAsState()
    val server by ServerState.flow.collectAsState()
    LaunchedEffect(Unit) {
        if (Boot.shownAt == 0L) Boot.shownAt = System.currentTimeMillis()
        var tick = 0
        while (true) {          // a few times a second: the screen is to go as soon as it can
            delay(250)
            tick++
            if (tick % 2 == 0) dots = (dots + 1) % 4
            ip = ipv4()
            ip6 = ipv6()
            name = device.name
            val oh = OpenhabClient.instance?.status()
            openhab = oh
            val now = System.currentTimeMillis()
            if (ip != null && Boot.joinedAt == 0L) Boot.joinedAt = now
            if (ip == null) Boot.joinedAt = 0L
            if (PanelMode.flow.value == PanelMode.UNSET || oh == null) continue
            val states = oh.url.isEmpty() || (oh.connected && oh.received * 10 >= oh.subscribed * 9)
            if (Boot.joinedAt > 0 && now - Boot.shownAt >= Boot.MIN_MS &&
                (states || now - Boot.joinedAt >= Boot.MAX_AFTER_JOIN_MS)) {
                onStarted()
                return@LaunchedEffect
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Logo(animated = mode != PanelMode.UNSET)
        if (mode == PanelMode.UNSET) {
            Choose(if (server.running && ip != null) "https://$ip:${server.httpsPort}" else null)
            return@Box
        }
        Column(Modifier.fillMaxWidth().offset(y = 216.dp).padding(start = 32.dp, end = 8.dp)) {
            Text(t.starting + " .".repeat(dots), color = Color.White, fontSize = 26.sp)
            Spacer(Modifier.height(12.dp))
            InfoRow("Firmware", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            InfoRow(t.device, name)
            InfoRow("IPv4", ip ?: t.undefined)
            InfoRow("IPv6", ip6 ?: t.undefined)
            InfoRow("openHAB", when {
                openhab == null || openhab?.url.isNullOrEmpty() -> t.undefined
                openhab?.connected == true -> t.connected
                else -> t.connecting
            }, color = if (openhab?.connected == true) Ok else Color.White)
        }
    }
}

/**
 * The logo, where the start window has it (a dp is a pixel here); while the panel starts its mark at work: the lines
 * on its little screen written in one after the other, its two buttons switching like relays. The mark's places in
 * its own units (64: the logo's height, logo/ohpanel-logo-nspanel-dark.svg).
 */
@Composable
private fun Logo(animated: Boolean) {
    Box(Modifier.offset(97.dp, 132.dp).size(287.dp, 64.dp)) {
        Image(
            painter = painterResource(R.drawable.logo),
            contentDescription = "OHpanel for NSPanel Pro",
            modifier = Modifier.fillMaxSize(),
        )
        if (!animated) return@Box
        val p by rememberInfiniteTransition(label = "mark").animateFloat(
            0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "p",
        )
        Canvas(Modifier.size(64.dp)) {
            val u = size.height / 64f
            fun bar(x: Float, y: Float, w: Float, h: Float, c: Color) {
                if (w <= 0f) return
                drawRoundRect(c, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(h / 2 * u))
            }
            fun ramp(from: Float, to: Float) = ((p - from) / (to - from)).coerceIn(0f, 1f)
            // the lines: the screen's white over them, then each written in from the left, gone again at the end
            drawRect(Color.White, Offset(13.5f * u, 21.5f * u), Size(23f * u, 10f * u))
            val fade = 1f - ramp(0.85f, 0.97f)
            bar(14f, 22f, 22f * ramp(0.05f, 0.35f), 3f, Peach.copy(alpha = fade))
            bar(14f, 28f, 17f * ramp(0.35f, 0.6f), 3f, Peach.copy(alpha = fade))
            // the buttons' bars: one on (the accent), the other off, changing over halfway and at the end
            val left = 1f - ramp(0.45f, 0.55f) + ramp(0.9f, 1f)
            bar(15f, 51.5f, 10f, 1.8f, lerp(Peach, Orange, left))
            bar(39f, 51.5f, 10f, 1.8f, lerp(Peach, Orange, 1f - left))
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
private fun InfoRow(label: String, value: String, color: Color = Color.White) {
    // the ESP32 boot page's proportions: rows a little more than one and a half times the text apart, the title
    // one and a half rows above the first
    Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Dim, fontSize = 19.sp, modifier = Modifier.width(112.dp), maxLines = 1)
        // a long value (a global IPv6 address: 39 characters) smaller, so it fits the row
        Text(
            value, color = color, fontSize = if (value.length > 24) 16.sp else 19.sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis,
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
