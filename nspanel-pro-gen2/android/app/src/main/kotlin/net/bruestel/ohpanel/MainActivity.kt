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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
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
import net.bruestel.ohpanel.ui.VoiceTexts
import net.bruestel.ohpanel.voice.VoiceAssistant
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign

private val Orange = Color(0xFFE64A19)

/** The panel's text font, the one the ESP32's display has: Ubuntu Regular (res/font, its licence in assets/licenses/UFL.txt). */
private val Ubuntu = FontFamily(Font(R.font.ubuntu_regular))
private val UbuntuTypography = Typography().let { t ->
    // no letter spacing of Material's own (0.5 sp on body text): the ESP32's display has none -- a whole IPv6 address
    // fits its row so
    fun TextStyle.u() = copy(fontFamily = Ubuntu, letterSpacing = 0.sp)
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
        VoiceAssistant.load(this)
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

/**
 * Home: for now only what the voice assistant does -- what was said and its answer (each as text only when set: show_transcript, show_text), "listening" while it listens (the
 * question it asked back above it); its glow (VoiceGlow) shows it over any app. A tap while it answers stops it.
 */
@Composable
private fun Home() {
    val enabled by VoiceAssistant.enabled.collectAsState()
    val state by VoiceAssistant.state.collectAsState()
    // the answers as text, what was understood: each only when set (show_text, show_transcript)
    val showText by VoiceAssistant.showText.collectAsState()
    val showTranscript by VoiceAssistant.showTranscript.collectAsState()
    val showStatus by VoiceAssistant.showStatus.collectAsState()
    val language by PanelConfig.language.collectAsState()
    val t = VoiceTexts.of(language)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!enabled) return@Box
        val (upper, lower) = when (val s = state) {
            is VoiceAssistant.State.Idle -> "" to ""
            is VoiceAssistant.State.Listening -> (if (showText) s.prompt ?: "" else "") to (if (showStatus) t.listening else "")
            is VoiceAssistant.State.Thinking -> (if (showTranscript) s.transcript ?: "" else "") to (if (showStatus) t.thinking else "")
            is VoiceAssistant.State.Speaking -> (if (showTranscript) s.transcript else "") to (if (showText) s.reply else "")
            is VoiceAssistant.State.Told -> "" to when (s.notice) {
                VoiceAssistant.Notice.NOTHING_HEARD -> t.nothingHeard
                VoiceAssistant.Notice.MIC_BUSY -> t.micBusy
                VoiceAssistant.Notice.MIC_FAILED -> t.micFailed
                VoiceAssistant.Notice.SERVER_UNREACHABLE -> t.serverUnreachable
                VoiceAssistant.Notice.SERVER_FAILED -> t.serverFailed
            }
        }
        val asked = showText && (state as? VoiceAssistant.State.Listening)?.prompt != null
        // the genie on the screen: the text below him
        val genie by net.bruestel.ohpanel.voice.VoiceGlow.genieShown.collectAsState()
        Column(
            Modifier.align(if (genie) Alignment.BottomCenter else Alignment.Center).fillMaxWidth()
                .padding(start = 32.dp, end = 32.dp, bottom = if (genie) 26.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // the character answering, small above (the genie)
            val persona = (state as? VoiceAssistant.State.Speaking)?.persona.orEmpty().takeIf { showText }.orEmpty()
            if (persona.isNotEmpty()) {
                Text(persona, color = Orange, fontSize = 13.sp, letterSpacing = 1.5.sp)
                Spacer(Modifier.height(6.dp))
            }
            // the question asked back as large as an answer: its choices are to be read
            Text(upper, color = if (asked) Color.White else Dim, fontSize = if (asked) 21.sp else 16.sp,
                maxLines = if (asked) 4 else 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Spacer(Modifier.height(if (asked) 14.dp else 6.dp))
            val failed = (state as? VoiceAssistant.State.Told)?.notice.let { it != null && it != VoiceAssistant.Notice.NOTHING_HEARD }
            Text(lower, color = if (failed) Err else if (asked) Dim else Color.White, fontSize = if (asked) 16.sp else 21.sp,
                maxLines = 4, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            // an answer in another language than the display's: which one, small ("EN")
            val spoken = (state as? VoiceAssistant.State.Speaking)?.language.orEmpty()
            if (showText && spoken.isNotEmpty() && !spoken.equals(language.substringBefore('-').substringBefore('_'), ignoreCase = true)) {
                Spacer(Modifier.height(10.dp))
                Text(spoken.uppercase(), color = Dim, fontSize = 13.sp, letterSpacing = 1.5.sp,
                    modifier = Modifier.border(1.dp, Dim, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
        }
    }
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
        // each IPv6 address a row of its own, in the size of the others; three at most, so it all fits
        val six = ip6.take(3).ifEmpty { listOf(t.undefined) }
        val rowHeight = 30.dp
        // the labels' column as wide as this language's widest label and a gap: the values as far left as they can
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val labelWidth = remember(t) {
            val widest = listOf("Firmware", t.device, "IPv4", "IPv6", "openHAB")
                .maxOf { measurer.measure(it, TextStyle(fontFamily = Ubuntu, fontSize = 19.sp)).size.width }
            with(density) { widest.toDp() } + 12.dp
        }
        // as the ESP32's boot page: the text at the top, its title's capitals as far below the top as the logo's
        // bottom is above the bottom (34 px)
        Column(Modifier.fillMaxWidth().offset(y = 26.dp).padding(start = 20.dp)) {
            Text(t.starting + " .".repeat(dots), color = Color.White, fontSize = 26.sp)
            Spacer(Modifier.height(12.dp))
            InfoRow("Firmware", "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", labelWidth, rowHeight)
            InfoRow(t.device, name, labelWidth, rowHeight)
            InfoRow("IPv4", ip ?: t.undefined, labelWidth, rowHeight)
            six.forEachIndexed { i, a -> InfoRow(if (i == 0) "IPv6" else "", a, labelWidth, rowHeight) }
            InfoRow("openHAB", when {
                openhab == null || openhab?.url.isNullOrEmpty() -> t.undefined
                openhab?.connected == true -> t.connected
                else -> t.connecting
            }, labelWidth, rowHeight, color = if (openhab?.connected == true) Ok else Color.White)
        }
    }
}

/** Where the logo is: below the text, as the ESP32's boot page has it -- in the middle of the room the text leaves
    (its rows end at about 279), so it does not sit lost at the bottom; the start window (res/drawable/splash.xml)
    and the eWeLink app's start screen (EwelinkStartScreen) have it there too. A dp is a pixel here. */
const val LOGO_LEFT = 97
const val LOGO_TOP = 344

/**
 * The logo, where the start window has it; while the panel starts it glows -- a warm light breathing behind it, now
 * and then a shine passing over it -- and its mark is at work: the lines on its little screen written in one after
 * the other, its two buttons switching like relays. The mark's places in its own units (64: the logo's height,
 * logo/ohpanel-logo-nspanel-dark.svg).
 */
@Composable
private fun Logo(animated: Boolean) {
    if (animated) return GlowingLogo()
    // still (the setup's choice): no animation running unseen
    Image(
        painter = painterResource(R.drawable.logo),
        contentDescription = "OHpanel for NSPanel Pro",
        modifier = Modifier.offset(LOGO_LEFT.dp, LOGO_TOP.dp).size(287.dp, 64.dp),
    )
}

@Composable
private fun GlowingLogo() {
    val glow = rememberInfiniteTransition(label = "glow")
    val breath by glow.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val shine by glow.animateFloat(0f, 1f, infiniteRepeatable(tween(4800, easing = LinearEasing), RepeatMode.Restart), label = "shine")
    // the light behind it: an ellipse of the accent fading out, breathing
    Canvas(Modifier.offset((LOGO_LEFT - 60).dp, (LOGO_TOP - 30).dp).size(407.dp, 124.dp)) {
        val a = 0.10f + 0.22f * breath
        scale(scaleX = size.width / size.height, scaleY = 1f) {
            drawCircle(
                Brush.radialGradient(listOf(Orange.copy(alpha = a), Orange.copy(alpha = a * 0.4f), Color.Transparent)),
                radius = size.height / 2,
            )
        }
    }
    Box(
        Modifier.offset(LOGO_LEFT.dp, LOGO_TOP.dp).size(287.dp, 64.dp)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                // the shine: a band of light crossing the logo in the first third of each turn, on the logo only
                val t = (shine * 3f).coerceAtMost(1f)
                if (t >= 1f) return@drawWithContent
                val x = -80f + (size.width + 160f) * t
                drawRect(
                    Brush.linearGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent),
                        start = Offset(x - 40f, 0f), end = Offset(x + 40f, size.height),
                    ),
                    blendMode = BlendMode.SrcAtop,
                )
            },
    ) {
        Image(
            painter = painterResource(R.drawable.logo),
            contentDescription = "OHpanel for NSPanel Pro",
            modifier = Modifier.fillMaxSize(),
        )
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
    // at the top, the logo below (as the start screen)
    Column(Modifier.fillMaxWidth().offset(y = 26.dp).padding(horizontal = 40.dp)) {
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
private fun InfoRow(label: String, value: String, labelWidth: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp = 30.dp, color: Color = Color.White) {
    // the ESP32 boot page's proportions
    Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Dim, fontSize = 19.sp, modifier = Modifier.width(labelWidth), maxLines = 1)
        Text(value, color = color, fontSize = 19.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Every IPv6 address of the network the panel is in: unique local ones first, then global ones (as Android lists
 * them), link-local last -- of the interfaces with an address beyond link-local (not WiFi Direct's, say).
 */
private fun ipv6(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .filter { i -> i.inetAddresses.toList().any { !it.isLinkLocalAddress } }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet6Address>()
        .sortedBy { a ->
            when {
                a.isLinkLocalAddress -> 3
                (a.address[0].toInt() and 0xfe) == 0xfc -> 0
                else -> 1
            }
        }
        .map { it.hostAddress!!.substringBefore('%') }
        .distinct()
}.getOrElse { emptyList() }

private fun ipv4(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()?.hostAddress
}.getOrNull()
