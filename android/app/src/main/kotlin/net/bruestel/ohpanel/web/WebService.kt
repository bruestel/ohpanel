package net.bruestel.ohpanel.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.bruestel.ohpanel.R
import net.bruestel.ohpanel.net.MdnsAnnouncer
import net.bruestel.ohpanel.settings.DeviceSettings
import net.bruestel.ohpanel.system.AdbControl
import net.bruestel.ohpanel.device.nspanelpro.EwelinkConfig
import net.bruestel.ohpanel.device.nspanelpro.EwelinkStartScreen
import net.bruestel.ohpanel.device.nspanelpro.EwelinkBackButton
import net.bruestel.ohpanel.system.OhpanelBackButton
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
import net.bruestel.ohpanel.system.Installer
import net.bruestel.ohpanel.device.nspanelpro.PanelSetup
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.relay.Relays
import net.bruestel.ohpanel.device.Device
import net.bruestel.ohpanel.sensor.PanelSensors
import net.bruestel.ohpanel.openhab.Openhab
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.openhab.ItemList
import net.bruestel.ohpanel.sound.SoundConfig
import net.bruestel.ohpanel.openhab.OpenhabConfig
import net.bruestel.ohpanel.sensor.ScreenSettings
import net.bruestel.ohpanel.sensor.ScreenKeeper
import net.bruestel.ohpanel.device.nspanelpro.EwelinkBus
import net.bruestel.ohpanel.system.SelfCompile
import net.bruestel.ohpanel.system.Apps
import net.bruestel.ohpanel.tls.Tls
import net.bruestel.ohpanel.auth.WebAuth
import net.bruestel.ohpanel.system.SystemInfo

/** Keeps the web server running, also while another app is in front. */
class WebService : Service() {
    companion object {
        private const val TAG = "OHpanel.Web"
        private const val ADB_CHECK_MS = 20_000L
        private const val TLS_CHECK_MS = 60_000L
        private const val CHANNEL = "web"
        private const val NOTIFICATION_ID = 1
        /** restarts of the eWeLink app at the start for what it does not keep (two for each try) */
        private const val MAX_RESTARTS = 4
        /** tries in a row to switch its back button off again */
        private const val MAX_FAILED = 3
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: WebServer? = null
    private var mdns: MdnsAnnouncer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification())
        if (server == null) {
            // compiled fully ahead of time after an install or update, first of all: the start screen shows it as a
            // step and waits for it, openHAB's stream and the wake word wait too (SelfCompile)
            Thread {
                runCatching { SelfCompile.relaunch(applicationContext) }.onFailure { Log.w(TAG, "relaunch", it) }
                // installed anew first where that is due (Installer): Android would compile it anew after it
                if (runCatching { Installer.reinstalls(applicationContext) }.getOrDefault(false)) {
                    SelfCompile.skip()
                    runCatching { Installer.ensure(applicationContext) }.onFailure { Log.w(TAG, "installer", it) }
                } else runCatching { SelfCompile.ensure(applicationContext) }.onFailure { Log.w(TAG, "compile", it) }
            }.apply { name = "self-compile" }.start()
            // the voice assistant as set: the wake word listened for from here, without the activity
            net.bruestel.ohpanel.voice.VoiceAssistant.load(applicationContext)
            val device = DeviceSettings(applicationContext)
            // the panel's name as the source of what it sends to openHAB (read once: a new name from the next start)
            net.bruestel.ohpanel.openhab.OpenhabHttp.source = device.name.ifEmpty { "ohpanel" }
            val info = SystemInfo(applicationContext, device).also { it.startSampling(scope) }
            val announcer = MdnsAnnouncer(applicationContext) { device.name }.also { mdns = it }
            val adb = AdbControl(applicationContext)
            val mode = PanelMode(applicationContext)
            val startScreen = EwelinkStartScreen(applicationContext, mode)
            val ohpanelBack = OhpanelBackButton(applicationContext, mode)
            val setup = PanelSetup(applicationContext, mode, startScreen, EwelinkBackButton(mode), ohpanelBack)
            PanelMode.setup = setup
            // the eWeLink app's broker: the relays and the screen set through it
            val bus = EwelinkBus()
            val sensors = PanelSensors(applicationContext).also { it.start() }
            // openHAB: its settings, finding and testing it, and its items (the state stream, commands)
            val openhabConfig = OpenhabConfig(applicationContext)
            val openhab = Openhab(announcer)
            val openhabClient = OpenhabClient(openhabConfig, scope).also { it.start() }
            // an item the panel speaks (Settings → Voice)
            net.bruestel.ohpanel.voice.SayItem.start(applicationContext, openhabClient)
            // the screen, driven by OHpanel as the ESP32's (when OHpanel is the interface, or so chosen)
            val keeper = ScreenKeeper(applicationContext, scope, ScreenSettings(applicationContext, bus), sensors, mode)
            // the tones (display.sound): the speaker as the ESP32's buzzer
            val sound = SoundConfig(openhabClient)
            val panel = PanelConfig(applicationContext, keeper, openhabClient, sound).also { it.applyScreen() }
            keeper.start()
            // the voice assistant seen on the screen, over any app; the screen on when it starts
            net.bruestel.ohpanel.voice.VoiceGlow(applicationContext, scope) { scope.launch { keeper.voiceStarted() } }.start()
            // the voice server's timers: a countdown while they run, the whole screen while one rings
            net.bruestel.ohpanel.voice.TimerOverlay(applicationContext, scope) { scope.launch { keeper.voiceStarted() } }.start()
            // a wake word's training: led through on the screen, over any app
            net.bruestel.ohpanel.voice.TrainingOverlay(applicationContext, scope) { scope.launch { keeper.voiceStarted() } }.start()
            // the relays, followed and switched through the eWeLink app
            val relays = Relays(scope, Device.relays(bus)).also { it.start() }
            // the panel's own screen: the items its configuration names, the relays' bars
            net.bruestel.ohpanel.screen.ScreenItems.start(openhabClient, relays.takeIf { it.count > 0 }, sound, openhabConfig)
            scope.launch { PanelConfig.current.collect { net.bruestel.ohpanel.screen.ScreenItems.follow(it) } }
            val web = WebServer(applicationContext, info, device, adb, Apps(applicationContext), Tls(applicationContext), WebAuth(applicationContext), setup, startScreen, panel, relays, Device.relayModes(applicationContext),
                sensors, openhabConfig, openhab, openhabClient, ItemList(openhabConfig), sound, net.bruestel.ohpanel.spotify.SpotifyAccounts.of(applicationContext)) {
                announcer.refresh()
                server?.checkTls()   // the new name into the certificate
            }
            server = web
            // what the panel's own pages ask of it: the info page, the settings page
            net.bruestel.ohpanel.screen.ScreenItems.panel = object : net.bruestel.ohpanel.screen.ScreenItems.Panel {
                override fun info() = web.panelInfo()
                override fun screenNumber(key: String) = panel.screenNumber(key)
                override fun setScreenNumber(key: String, value: Int) { panel.setScreenNumber(key, value)?.let { Log.w(TAG, "screen $key: $it") } }
                override fun restart() { scope.launch { kotlinx.coroutines.delay(300); runCatching { net.bruestel.ohpanel.system.Power.reboot() } } }
                override fun wake() { scope.launch { keeper.voiceStarted() } }
                override fun notifyTone(level: String) { Thread { runCatching { sound.notification(level) } }.start() }
            }
            scope.launch {
                runCatching { device.applyNtpServer() }.onFailure { Log.w(TAG, "time server", it) }
                runCatching { device.applyTimeZone() }.onFailure { Log.w(TAG, "timezone", it) }
                // ADB as the web interface last set it: on, it is back after every restart
                runCatching { adb.applyWanted() }.onFailure { Log.w(TAG, "adb", it) }
                announcer.start()
            }
            // the eWeLink app, unless "rooted", switches network ADB off at each of its starts (its
            // RootManager): at boot, after the Home App changed, after a crash. Switched on here, it
            // comes back; off is set at the start only, so wireless debugging switched on at the
            // panel stays until the next start.
            // how OHpanel runs (PanelMode): its parts set again, should the eWeLink app or Android have them otherwise
            // -- nothing while unset. The start screen's image needs eWeLink's server, at boot up after OHpanel: tried
            // again for a while.
            scope.launch {
                // the panel's config: at the first start its language from the eWeLink app's (PanelConfig)
                runCatching { panel.get() }.onFailure { Log.w(TAG, "panel config", it) }
                // recorded as installed by Android's package installer: the eWeLink app's menu "Apps" lists it then
                runCatching { Installer.ensure(applicationContext) }.onFailure { Log.w(TAG, "installer", it) }
                val restarts = EwelinkConfig.restarts
                for (i in 0 until 30) {
                    // decided once the eWeLink app's settings can be read (early at boot root may not be ready)
                    runCatching { mode.migrate() }.onFailure { Log.w(TAG, "mode", it) }
                    mode.publish()
                    val problem = runCatching { setup.apply() }.getOrElse { it.message }
                    if (problem == null) break
                    Log.i(TAG, "setup: $problem")
                    // the eWeLink app restarted for it and kept its own values: not over and over (EwelinkConfig.put
                    // restarts it twice at most); what waits for root or for its server costs no restart
                    if (EwelinkConfig.restarts - restarts >= MAX_RESTARTS) { Log.w(TAG, "setup: given up until the next start"); break }
                    delay(10_000)
                }
            }
            // only one back button: the eWeLink app's switched on in it, where it is not the one chosen, off again
            var foreignAt = 0L
            var failed = 0
            ohpanelBack.watch(scope) {
                val now = System.currentTimeMillis()
                if (failed >= MAX_FAILED || now - foreignAt < 60_000) return@watch   // once a minute at most: each restarts the eWeLink app
                foreignAt = now
                scope.launch {
                    delay(2000)   // its setting written first
                    val problem = runCatching { setup.apply() }.getOrElse { it.message ?: it.toString() }
                    failed = if (problem == null) 0 else failed + 1
                    problem?.let { Log.w(TAG, "back button: $it" + if (failed >= MAX_FAILED) ", given up until the next start" else "") }
                }
            }
            // a new address (another network, a new IPv6 prefix) or the server certificate near its end
            scope.launch {
                while (true) {
                    delay(TLS_CHECK_MS)
                    runCatching { web.checkTls() }.onFailure { Log.w(TAG, "tls check", it) }
                }
            }
            scope.launch {
                while (true) {
                    delay(ADB_CHECK_MS)
                    runCatching { adb.keepOn() }.onFailure { Log.w(TAG, "adb check", it) }
                }
            }
            scope.launch {
                runCatching { web.start() }.onFailure { e ->
                    Log.e(TAG, "web server did not start", e)
                    ServerState.update { it.copy(running = false, error = e.message ?: e.toString()) }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        mdns?.stop()
        mdns = null
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.service_channel), NotificationManager.IMPORTANCE_MIN),
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.service_running, ":${WebServer.HTTPS_PORT}"))
            .setOngoing(true)
            .build()
    }
}
