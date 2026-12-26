package net.bruestel.ohpanel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import android.os.Bundle
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import net.bruestel.ohpanel.settings.DeviceSettings
import java.net.Inet6Address
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Typography
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.bruestel.ohpanel.web.ServerState
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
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
import net.bruestel.ohpanel.system.SelfCompile
import net.bruestel.ohpanel.ui.BootTexts
import net.bruestel.ohpanel.ui.VoiceTexts
import net.bruestel.ohpanel.voice.VoiceAssistant
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign

private typealias ScreenItems = net.bruestel.ohpanel.screen.ScreenItems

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
        val dm = android.util.DisplayMetrics().also {
            @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(it)
        }
        net.bruestel.ohpanel.screen.Design.preload(this, 
            net.bruestel.ohpanel.screen.Format.obj(PanelConfig.current.value, "display"),
            dm.widthPixels, dm.heightPixels)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange), typography = UbuntuTypography) {
                Screen()
            }
        }
    }

    // in front: the timers drawn here, over the pages, not in windows of their own (TimerOverlay)
    override fun onStart() {
        super.onStart()
        net.bruestel.ohpanel.voice.TimerOverlay.appInFront.value = true
        if (ScreenItems.dark) { ScreenItems.dark = false; ScreenItems.woken.intValue++ }
    }
    override fun onStop() {
        // stopped by the screen going off, not by another app
        ScreenItems.dark = !getSystemService(android.os.PowerManager::class.java).isInteractive
        net.bruestel.ohpanel.voice.TimerOverlay.appInFront.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            // Android 8.1 (the NSPanel Pro's first generation): the bars hidden the old way, a swipe shows them briefly
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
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
    /** without a network (its access point still starting after a power cut): the relays' buttons do without it */
    const val MAX_WITHOUT_NETWORK_MS = 30_000L
}

@Composable
private fun Screen() {
    var home by remember { mutableStateOf(Boot.done) }
    // the start screen draws no timers: they come over it as over another app
    androidx.compose.runtime.DisposableEffect(home) {
        net.bruestel.ohpanel.voice.TimerOverlay.pagesShown.value = home
        onDispose { net.bruestel.ohpanel.voice.TimerOverlay.pagesShown.value = false }
    }
    Crossfade(targetState = home, animationSpec = tween(700, easing = FastOutSlowInEasing), label = "start") { atHome ->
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
    // the window's own background (the splash: black, the logo) no longer drawn under the screen, nor black here:
    // the screen fills it itself (PanelScreen), a fill of the whole screen fewer each
    val activity = LocalContext.current as? android.app.Activity
    LaunchedEffect(Unit) { activity?.window?.setBackgroundDrawable(null) }
    Box(Modifier.fillMaxSize()) {
        // the panel's configuration drawn as the ESP32 draws its display
        net.bruestel.ohpanel.screen.PanelScreen()
        if (!enabled) return@Box
        val (upper, lower) = when (val s = state) {
            is VoiceAssistant.State.Idle -> "" to ""
            is VoiceAssistant.State.Listening -> (if (showText) s.prompt ?: "" else "") to (if (showStatus) t.listening else "")
            is VoiceAssistant.State.Thinking -> (if (showTranscript) s.transcript ?: "" else "") to (if (showStatus) t.thinking else "")
            // (a ringing timer's announcement: its own screen shows it)
            is VoiceAssistant.State.Speaking -> if (s.quiet) "" to "" else (if (showTranscript) s.transcript else "") to (if (showText) s.reply else "")
            is VoiceAssistant.State.Told -> "" to when (s.notice) {
                VoiceAssistant.Notice.NOTHING_HEARD -> t.nothingHeard
                VoiceAssistant.Notice.MIC_BUSY -> t.micBusy
                VoiceAssistant.Notice.MIC_FAILED -> t.micFailed
                VoiceAssistant.Notice.SERVER_UNREACHABLE -> t.serverUnreachable
                VoiceAssistant.Notice.SERVER_FAILED -> t.serverFailed
            }
        }
        // the assistant's words over the page: the page dimmed under them
        androidx.compose.animation.AnimatedVisibility(upper.isNotEmpty() || lower.isNotEmpty(),
            enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)))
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
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // when each step began waiting (0: not waiting): a step waiting long says why
    var netSince by remember { mutableLongStateOf(0L) }
    var ohSince by remember { mutableLongStateOf(0L) }
    var finishing by remember { mutableStateOf(false) }
    val mode by PanelMode.flow.collectAsState()
    val server by ServerState.flow.collectAsState()
    val compilingSince by SelfCompile.compilingSince.collectAsState()
    // how long compiling takes here (as it took the last time on this panel)
    val compileTakes = remember { SelfCompile.estimateMs(context) }
    LaunchedEffect(Unit) {
        if (Boot.shownAt == 0L) Boot.shownAt = System.currentTimeMillis()
        SelfCompile.startScreenShown = true
        while (true) {          // a few times a second: the screen is to go as soon as it can
            delay(250)
            ip = ipv4()
            ip6 = ipv6()
            name = device.name
            val oh = OpenhabClient.instance?.status()
            openhab = oh
            now = System.currentTimeMillis()
            if (ip != null && Boot.joinedAt == 0L) Boot.joinedAt = now
            if (ip == null) Boot.joinedAt = 0L
            netSince = if (ip == null) netSince.takeIf { it > 0 } ?: now else 0L
            ohSince = if (ip != null && oh != null && oh.url.isNotEmpty() && !oh.connected) ohSince.takeIf { it > 0 } ?: now else 0L
            if (PanelMode.flow.value == PanelMode.UNSET || oh == null) continue
            val states = oh.url.isEmpty() || (oh.connected && oh.received * 10 >= oh.subscribed * 9)
            // the design loaded too (Design.preload): home drawn at once, not black a while
            // and after an install or update compiled fully (SelfCompile: it starts anew then, behind this screen)
            val compiled = SelfCompile.compilingSince.value == 0L &&
                (SelfCompile.checked.value || now - Boot.shownAt > COMPILE_CHECK_MS)
            if ((Boot.joinedAt > 0 || now - Boot.shownAt >= Boot.MAX_WITHOUT_NETWORK_MS) && now - Boot.shownAt >= Boot.MIN_MS && net.bruestel.ohpanel.screen.Design.ready && compiled &&
                (states || Boot.joinedAt == 0L || now - Boot.joinedAt >= Boot.MAX_AFTER_JOIN_MS)) {
                // every step's mark seen a moment, then over to home
                finishing = true
                delay(450)
                SelfCompile.startScreenShown = false
                onStarted()
                return@LaunchedEffect
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // still while OHpanel compiles itself: its glow would take the CPU from that
        Logo(animated = mode != PanelMode.UNSET && compilingSince == 0L)
        if (mode == PanelMode.UNSET) {
            Choose(if (server.running && ip != null) "https://$ip:${server.httpsPort}" else null)
            return@Box
        }
        val oh = openhab
        val ohSet = oh != null && oh.url.isNotEmpty()
        val net = if (ip != null) Step.DONE else Step.BUSY
        val compiling = compilingSince > 0
        val conn = when {
            !ohSet -> Step.SKIPPED
            oh!!.connected -> Step.DONE
            net != Step.DONE || compiling -> Step.WAITING   // compiling: openHAB after it (SelfCompile)
            ohSince > 0 && now - ohSince > STALLED_MS && oh.lastError != null -> Step.FAILED
            else -> Step.BUSY
        }
        val loaded = oh != null && oh.subscribed > 0 && oh.received * 10 >= oh.subscribed * 9
        val items = when {
            !ohSet -> Step.SKIPPED
            conn != Step.DONE -> Step.WAITING
            loaded || oh!!.subscribed == 0 || finishing -> Step.DONE
            else -> Step.BUSY
        }
        // why it waits: the step that has waited long says so
        val why = when {
            netSince > 0 && now - netSince > STALLED_MS -> t.network + ": " + t.connecting
            // Java's address as "/10.0.0.2:8443": without the slash
            conn == Step.FAILED -> oh?.lastError?.replace(" /", " ")
            else -> null
        }
        // the logo first (Logo, at LOGO_TOP), under it one line of what the panel is doing and how far, the three
        // steps small; at the bottom what it is and where
        // after an install or update a fourth: compiling (SelfCompile), its share by the time it usually takes
        val steps = listOf(net to t.network, conn to "openHAB", items to t.items) +
            if (compiling) listOf(Step.BUSY to t.optimizing) else emptyList()
        val itemsShare = if (oh != null && oh.subscribed > 0) (oh.received.toFloat() / oh.subscribed).coerceIn(0f, 1f) else 0f
        val compileShare = if (compiling) ((now - compilingSince).toFloat() / compileTakes).coerceIn(0f, 0.95f) else 0f
        // each step a share; one at work as far as it came (the items' states); while it compiles that alone (openHAB
        // and the items wait for it, the bar would hardly move)
        val share = if (compiling) compileShare else steps.withIndex().sumOf { (i, step) ->
            when (step.first) {
                Step.DONE, Step.SKIPPED -> 1.0
                Step.BUSY -> when { i == 3 -> compileShare.toDouble(); i == 2 -> itemsShare.toDouble(); else -> 0.0 }
                else -> 0.0
            }
        }.toFloat() / steps.size
        // from 0 as the screen appears, also where all is done already (the service started first): it fills
        val bar = remember { Animatable(0f) }
        LaunchedEffect(share) { bar.animateTo(share, tween(if (bar.value == 0f) 600 else 400)) }
        val progress = bar.value
        // the step at work (or the one that failed) as the status line: its name and what it says
        val (line, lineColor) = when {
            // how long still, by the time it usually takes (whole minutes, rounded up), past that "almost done"
            compiling -> (compileTakes - (now - compilingSince)).let { left ->
                "${t.optimizing} · " + if (left > 0) t.left.format((left + 59_999) / 60_000) else t.soon
            } to Color.White
            net == Step.BUSY -> "${t.network} · ${t.connecting}" to Color.White
            conn == Step.FAILED -> "openHAB · ${t.connecting}" to Color.White
            conn == Step.BUSY -> "openHAB · ${t.connecting}" to Color.White
            items == Step.BUSY && oh != null -> "${t.items} · ${oh.received} / ${oh.subscribed}" to Color.White
            oh == null -> t.starting to Color.White        // the service not there yet: nothing to say of openHAB
            conn == Step.SKIPPED -> "openHAB · ${t.undefined}" to Dim
            else -> "openHAB · ${t.connected}" to Ok
        }
        Column(Modifier.fillMaxWidth().offset(y = (LOGO_TOP + LOGO_H + 36).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(line, color = lineColor, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(progress = { progress }, Modifier.width(240.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = Orange, trackColor = Color(0xFF2C2C2E), drawStopIndicator = {})
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                for ((s, label) in steps) StepMark(s, label)
            }
            // the reason a step waits, in the error's color; room kept so nothing moves -- while it compiles, why the
            // start waits (once after an update), dim
            Text(if (compiling && why == null) t.optimizingNote else why.orEmpty(), color = if (compiling && why == null) Dim else Err, fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp).height(44.dp))
        }
        // what it is and where, small at the bottom: the name and the firmware, the addresses
        val v6 = ip6.firstOrNull()?.let { shortIpv6(it) }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$name · ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", color = Dim, fontSize = 14.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(listOfNotNull(ip, v6).joinToString(" · ").ifEmpty { t.undefined }, color = Color(0xFF6E6E73), fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

/** An IPv6 address short enough for the bottom line: a long one cut in its middle, its network and its end kept. */
private fun shortIpv6(a: String): String {
    if (a.length <= 30) return a
    val g = a.split(':')
    return if (g.size < 6) a else g.take(3).joinToString(":") + ":…:" + g.takeLast(2).joinToString(":")
}

/** A step small in the row under the progress: its mark and its name, coloured by how it stands. */
@Composable
private fun StepMark(step: Step, label: String) {
    val (mark, color) = when (step) {
        Step.DONE -> "✓" to Ok
        Step.BUSY -> "●" to Color.White
        Step.FAILED -> "✕" to Err
        Step.WAITING -> "○" to Color(0xFF6E6E73)
        Step.SKIPPED -> "–" to Color(0xFF6E6E73)
    }
    val c by animateColorAsState(color, tween(300), label = "mark")
    Text("$mark $label", color = c, fontSize = 14.sp, maxLines = 1)
}

/** A start step's state. */
private enum class Step { WAITING, BUSY, DONE, FAILED, SKIPPED }
/** a step this long without getting on: why, shown */
private const val STALLED_MS = 5_000L
/** waited this long at most for SelfCompile to tell whether it compiles (should its check not run at all) */
private const val COMPILE_CHECK_MS = 15_000L

/** Where the logo is: first, in the upper part, what the panel does under it (the start screen's layout E); the start
    window (res/drawable/splash.xml) and the eWeLink app's start screen (EwelinkStartScreen) have it there too, so it
    stays put from one to the other. Across the middle of the screen (on the Gen2's 480 dp at 97). */
const val LOGO_TOP = 120
const val LOGO_W = 287
const val LOGO_H = 64

/** The logo's left edge in dp: in the middle of the screen's width. */
@Composable
private fun logoLeft(): Int = (LocalConfiguration.current.screenWidthDp - LOGO_W) / 2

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
        modifier = Modifier.offset(logoLeft().dp, LOGO_TOP.dp).size(LOGO_W.dp, LOGO_H.dp),
    )
}

@Composable
private fun GlowingLogo() {
    val glow = rememberInfiniteTransition(label = "glow")
    val breath by glow.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val shine by glow.animateFloat(0f, 1f, infiniteRepeatable(tween(4800, easing = LinearEasing), RepeatMode.Restart), label = "shine")
    // the light behind it: an ellipse of the accent fading out, breathing
    val left = logoLeft()
    Canvas(Modifier.offset((left - 60).dp, (LOGO_TOP - 30).dp).size((LOGO_W + 120).dp, (LOGO_H + 60).dp)) {
        val a = 0.10f + 0.22f * breath
        scale(scaleX = size.width / size.height, scaleY = 1f) {
            drawCircle(
                Brush.radialGradient(listOf(Orange.copy(alpha = a), Orange.copy(alpha = a * 0.4f), Color.Transparent)),
                radius = size.height / 2,
            )
        }
    }
    Box(
        Modifier.offset(left.dp, LOGO_TOP.dp).size(LOGO_W.dp, LOGO_H.dp)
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
    // under the logo (where the start screen has it)
    Column(Modifier.fillMaxWidth().offset(y = (LOGO_TOP + LOGO_H + 22).dp).padding(horizontal = 40.dp)) {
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

internal fun ipv4(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()?.hostAddress
}.getOrNull()
