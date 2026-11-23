package net.bruestel.ohpanel.web

import android.content.Context
import android.util.Log
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import io.ktor.server.response.respondRedirect
import io.ktor.server.request.host
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.settings.DeviceSettings
import net.bruestel.ohpanel.system.AdbControl
import net.bruestel.ohpanel.system.Apps
import net.bruestel.ohpanel.tls.Tls
import io.ktor.server.request.receiveStream
import net.bruestel.ohpanel.update.Updater
import net.bruestel.ohpanel.update.Transfer
import io.ktor.server.response.respondText
import kotlinx.coroutines.withContext
import net.bruestel.ohpanel.system.Root
import net.bruestel.ohpanel.diag.LogcatBuffer
import net.bruestel.ohpanel.diag.Diagnostics
import net.bruestel.ohpanel.voice.VoiceAssistant
import net.bruestel.ohpanel.voice.VoiceToken
import net.bruestel.ohpanel.voice.wake.WakeWord
import net.bruestel.ohpanel.auth.WebAuth
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.request.path
import io.ktor.http.HttpHeaders
import net.bruestel.ohpanel.tls.TlsNames
import net.bruestel.ohpanel.system.EwelinkHome
import net.bruestel.ohpanel.system.EwelinkStartScreen
import net.bruestel.ohpanel.system.PanelSetup
import net.bruestel.ohpanel.system.PanelMode
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.relay.Relays
import net.bruestel.ohpanel.relay.RelayModes
import net.bruestel.ohpanel.sensor.PanelSensors
import net.bruestel.ohpanel.openhab.Openhab
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.openhab.OpenhabConfig
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.openhab.ItemList
import net.bruestel.ohpanel.maintenance.Backup
import net.bruestel.ohpanel.BuildConfig
import net.bruestel.ohpanel.system.PanelModel
import net.bruestel.ohpanel.sound.SoundConfig
import net.bruestel.ohpanel.system.Power
import net.bruestel.ohpanel.system.Service
import net.bruestel.ohpanel.system.Services
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import net.bruestel.ohpanel.system.Https
import net.bruestel.ohpanel.system.SystemInfo
import java.io.FileNotFoundException

/**
 * The web interface: the Vue app from the APK's assets (www/) and the API under
 * /api/v1, on https (8443) and http (8888) -- the usual ports are the eWeLink app's
 * (80 is redirected to its 8082, 8080-8082 are its own).
 */
class WebServer(
    private val context: Context,
    private val info: SystemInfo,
    private val device: DeviceSettings,
    private val adb: AdbControl,
    private val apps: Apps,
    private val tls: Tls,
    private val auth: WebAuth,
    private val setup: PanelSetup,
    private val startScreen: EwelinkStartScreen,
    private val panel: PanelConfig,
    private val relays: Relays,
    private val relayModes: RelayModes,
    private val sensors: PanelSensors,
    private val openhabConfig: OpenhabConfig,
    private val openhab: Openhab,
    private val openhabClient: OpenhabClient,
    private val itemList: ItemList,
    private val sound: SoundConfig,
    private val onNameChanged: () -> Unit,
) {
    /** Settings → Maintenance: backup, restore, factory reset */
    private val backup by lazy {
        Backup(context, "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", PanelModel.detect(context).model,
            device, auth, openhabConfig, tls, panel, setup.mode, adb, setup)
    }

    /** an update being received or installed (POST /api/v1/ota): one at a time */
    private val otaBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    companion object {
        private const val TAG = "OHpanel.Web"
        const val HTTPS_PORT = 8443
        const val HTTP_PORT = 8888
    }

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val logcat = LogcatBuffer(background)
    private val updater = Updater(context)
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    private val json = Json { encodeDefaults = true; explicitNulls = true }

    /** Starts both servers; again with a new certificate when the names or the CA changed (checkTls). */
    /** The panel's state as the status page has it (the panel's own info page). */
    fun panelInfo() = info.collect(Https(true, HTTPS_PORT, HTTP_PORT, tls.forceHttps), auth.state(), Transfer.state(context), setup.mode.reported, openhabClient.status())

    @Synchronized
    fun start() {
        val (material, _) = tls.ensure(TlsNames.current(context, device.name, tls, device.hostname()), device.name)
        val store = material.keyStore()

        server = embeddedServer(Netty, configure = {
            connector { port = HTTP_PORT }
            sslConnector(store, Tls.ALIAS, { material.password }, { material.password }) {
                port = HTTPS_PORT
            }
            // ALPN for HTTP/2 needs more than Android's TLS gives Netty; HTTP/1.1 is plenty here
            enableHttp2 = false
        }) {
            install(ContentNegotiation) { json(json) }
            // before every route: "Always use https" for the page (before any password goes over http), then the
            // password -- basic auth, any user name; only the health check stays open (monitoring)
            intercept(ApplicationCallPipeline.Plugins) {
                val path = context.request.path()
                if (tls.forceHttps && context.request.local.localPort == HTTP_PORT && !path.startsWith("/api/") &&
                    '.' !in path.substringAfterLast('/')
                ) {
                    val host = context.request.host().let { if (':' in it && !it.startsWith("[")) "[$it]" else it }
                    context.respondRedirect("https://$host:$HTTPS_PORT$path", permanent = false)
                    return@intercept finish()
                }
                // answers of the API are never kept by a browser (the page is no-cache, its assets immutable)
                if (path.startsWith("/api/")) context.response.header(HttpHeaders.CacheControl, "no-store")
                if (path == "/api/v1/health") return@intercept
                val given = context.request.header(HttpHeaders.Authorization)
                if (!auth.allows(given)) {
                    // as the ESP32's deny()
                    context.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"ohpanel\"")
                    context.respond(HttpStatusCode.Unauthorized, buildJsonObject { put("error", "unauthorized") })
                    return@intercept finish()
                }
            }
            routing {
                get("/api/v1/info") {
                    call.respond(info.collect(Https(true, HTTPS_PORT, HTTP_PORT, tls.forceHttps), auth.state(), Transfer.state(context), setup.mode.reported, openhabClient.status()))
                }
                get("/api/v1/health") {
                    call.respond(mapOf("ok" to true))
                }
                /* The Device page, as the ESP32's: {"name"} -- empty for the default; the mDNS name follows at
                   once, the https certificate with it (the network hostname is the firmware's and stays) */
                post("/api/v1/config/device") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val name = body["name"]?.jsonPrimitive?.contentOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("name required"))
                    val saved = device.setName(name)
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail(DeviceSettings.NAME_RULE))
                    call.respond(buildJsonObject { put("ok", true); put("name", saved) })
                    background.launch { onNameChanged() }
                }
                /* {"tz_name", "ntp_server"} (either), the ESP32's names; ntp_server empty: Android's own */
                post("/api/v1/config/clock") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val tz = body["tz_name"]?.jsonPrimitive?.contentOrNull
                    val ntp = body["ntp_server"]?.jsonPrimitive?.contentOrNull
                    if (tz != null && !device.setTimeZone(tz))
                        return@post call.respond(HttpStatusCode.BadRequest, fail("unknown timezone: $tz"))
                    if (ntp != null && !device.setNtpServer(ntp))
                        return@post call.respond(HttpStatusCode.BadRequest, fail("invalid time server: $ntp"))
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* The panel's config, as the ESP32's (PanelConfig): the Panel page loads it and saves it whole */
                get("/api/v1/panel") {
                    // root reads (the eWeLink app's screen settings): not on the server's own threads
                    call.respond(withContext(Dispatchers.IO) { panel.get() })
                }
                post("/api/v1/panel") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("not a JSON object"))
                    withContext(Dispatchers.IO) { panel.set(body) }?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* The relays (Gen2): their state; ?after=<version> waits up to 25 s for the next change (the page
                   follows them so) */
                get("/api/v1/relays") {
                    val after = call.request.queryParameters["after"]?.toLongOrNull()
                    val st = if (after == null) relays.state() else relays.await(after, 25_000)
                    call.respond(json.encodeToJsonElement(Relays.State.serializer(), st))
                }
                /* {"relay": 1 | 2, "on": true | false}: switched through the eWeLink app (its rules hold, it shows it) */
                post("/api/v1/relays") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val n = body["relay"]?.jsonPrimitive?.intOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("relay: 1 or 2"))
                    val on = body["on"]?.jsonPrimitive?.booleanOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("on: true or false"))
                    val problem = withContext(Dispatchers.IO) { relays.set(n, on) }
                    if (problem != null) return@post call.respond(HttpStatusCode.BadGateway, fail(problem))
                    call.respond(json.encodeToJsonElement(Relays.State.serializer(), relays.state()))
                }
                /* How the eWeLink app drives the relays (RelayModes): interlock, pulse, power-on, separation; the
                   thermostats that use one */
                get("/api/v1/relays/modes") {
                    if (relays.count == 0) return@get call.respond(HttpStatusCode.NotFound, fail("no relays"))
                    call.respond(json.encodeToJsonElement(RelayModes.Modes.serializer(), withContext(Dispatchers.IO) { relayModes.read() }))
                }
                /* {"interlock", "relays": [{"pulse", "pulse_ms", "power_on", "separated"}, ...]}: set, the eWeLink app
                   restarted to take them */
                post("/api/v1/relays/modes") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    if (relays.count == 0) return@post call.respond(HttpStatusCode.NotFound, fail("no relays"))
                    val m = runCatching { json.decodeFromString(RelayModes.Modes.serializer(), call.receiveText()) }.getOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val problem = withContext(Dispatchers.IO) { relayModes.set(m) }
                    if (problem != null) return@post call.respond(HttpStatusCode.BadRequest, fail(problem))
                    call.respond(json.encodeToJsonElement(RelayModes.Modes.serializer(), withContext(Dispatchers.IO) { relayModes.read() }))
                }
                /* What the panel senses and how its screen is (PanelSensors); ?after=<version> waits up to 25 s for
                   the next change */
                get("/api/v1/sensors") {
                    val after = call.request.queryParameters["after"]?.toLongOrNull()
                    val st = if (after == null) sensors.state() else sensors.await(after, 25_000)
                    call.respond(json.encodeToJsonElement(PanelSensors.State.serializer(), st))
                }
                /* openHAB, as the ESP32's page has it: its settings (the token never sent back, only whether one is
                   stored), a test of settings, https at an address, openHAB in the network */
                get("/api/v1/config/openhab") {
                    call.respond(withContext(Dispatchers.IO) { openhabConfig.view() })
                }
                post("/api/v1/config/openhab") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("invalid JSON"))
                    val c = openhabConfig.from(body).getOrElse { return@post call.respond(HttpStatusCode.BadRequest, fail(it.message ?: "bad settings")) }
                    withContext(Dispatchers.IO) { openhabConfig.save(c) }
                    openhabClient.reconfigure()
                    call.respond(buildJsonObject { put("ok", true); put("url", c.url) })
                }
                post("/api/v1/openhab/test") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("invalid JSON"))
                    val c = openhabConfig.from(body).getOrElse { return@post call.respond(HttpStatusCode.BadRequest, fail(it.message ?: "bad settings")) }
                    call.respond(json.encodeToJsonElement(Openhab.Probe.serializer(), withContext(Dispatchers.IO) { openhab.probe(c) }))
                }
                /* {"url"}: whether openHAB answers over https at its host, and with which certificate */
                post("/api/v1/openhab/discover") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val url = body(call)?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val hostPort = url.substringAfter("://").substringBefore('/')
                    val bracket = hostPort.indexOf(']')
                    val colon = hostPort.lastIndexOf(':')
                    val (host, port) = if (colon > bracket && colon >= 0) hostPort.substring(0, colon) to (hostPort.substring(colon + 1).toIntOrNull() ?: 0)
                        else hostPort to 0
                    call.respond(json.encodeToJsonElement(Openhab.Discovery.serializer(), withContext(Dispatchers.IO) { openhab.discover(host, port) }))
                }
                /* openHAB in the network (mDNS), each checked; the last search kept a while, ?refresh=1 anew */
                get("/api/v1/openhab/scan") {
                    val refresh = call.request.queryParameters["refresh"] == "1"
                    val found = withContext(Dispatchers.IO) { openhab.scan(refresh) }
                    call.respond(buildJsonObject {
                        put("servers", json.encodeToJsonElement(ListSerializer(Openhab.Found.serializer()), found))
                    })
                }
                /* openHAB's items for an item field, as the ESP32's: ?q=<words>&type=<types>&offset=<n>&refresh=1 --
                   {"matches", "items": [{name, label, type}]} (50 at a time); 502 with the error when openHAB did not
                   answer */
                get("/api/v1/openhab/items") {
                    val p = call.request.queryParameters
                    val r = withContext(Dispatchers.IO) {
                        itemList.search(p["q"].orEmpty(), p["type"].orEmpty(), p["offset"]?.toIntOrNull() ?: 0, p["refresh"] == "1")
                    }
                    r.fold({ f ->
                        call.respond(buildJsonObject {
                            put("matches", f.matches)
                            put("items", json.encodeToJsonElement(ListSerializer(ItemList.Info.serializer()), f.items))
                        })
                    }, { call.respond(HttpStatusCode.BadGateway, buildJsonObject { put("error", it.message ?: "openHAB failed") }) })
                }
                /* the items subscribed and the states that came; POST /api/v1/openhab/items {"items": [...]} sets what
                   the web interface (or a script) follows -- kept until OHpanel restarts --; a command or a state update */
                get("/api/v1/openhab/states") {
                    val states = openhabClient.states()
                    call.respond(buildJsonObject {
                        put("subscribed", JsonArray(openhabClient.subscribedItems().map { JsonPrimitive(it) }))
                        put("states", buildJsonObject {
                            states.toSortedMap().forEach { (k, v) -> put(k, json.encodeToJsonElement(ItemState.serializer(), v)) }
                        })
                    })
                }
                post("/api/v1/openhab/items") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val list = (body(call)?.get("items") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("items must be a list of item names"))
                    list.firstOrNull { !OpenhabClient.validName(it) }?.let {
                        return@post call.respond(HttpStatusCode.BadRequest, fail("not an item name: $it"))
                    }
                    openhabClient.want("web", list)
                    call.respond(buildJsonObject { put("ok", true) })
                }
                post("/api/v1/openhab/command") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val b = body(call)
                    val item = b?.get("item")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val command = (b?.get("command") as? JsonPrimitive)?.contentOrNull
                    val state = (b?.get("state") as? JsonPrimitive)?.contentOrNull
                    if (!OpenhabClient.validName(item) || (command == null) == (state == null))
                        return@post call.respond(HttpStatusCode.BadRequest, fail("needs an item and a command or a state"))
                    val queued = if (command != null) openhabClient.command(item, command) else openhabClient.update(item, state!!)
                    if (!queued) return@post call.respond(HttpStatusCode.ServiceUnavailable, fail("too many requests waiting"))
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* A tone on the panel, as the ESP32's: {"tone": a tone's name, an own melody's or a melody (RTTTL),
                   "none" stops what plays; "volume": 1 to 100} -- the web interface's ▶ */
                post("/api/v1/sound") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val b = body(call)
                    val tone = (b?.get("tone") as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val volume = (b?.get("volume") as? JsonPrimitive)?.intOrNull ?: 50
                    if (volume !in 1..100) return@post call.respond(HttpStatusCode.BadRequest, fail("volume: 1 to 100"))
                    sound.play(tone, volume)?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* The services beside OHpanel, for the status page */
                get("/api/v1/services") {
                    val list = Services.list(context, adb.state())
                    call.respond(buildJsonObject {
                        put("services", json.encodeToJsonElement(ListSerializer(Service.serializer()), list))
                    })
                }
                /* Settings → Android: ADB over the network and the apps that can be started */
                get("/api/v1/android") {
                    call.respond(buildJsonObject {
                        put("adb", json.encodeToJsonElement(AdbControl.State.serializer(), adb.state()))
                        put("apps", json.encodeToJsonElement(ListSerializer(Apps.App.serializer()), apps.list()))
                        put("home_app", EwelinkHome.get())
                        put("setup", json.encodeToJsonElement(PanelSetup.State.serializer(), setup.state()))
                    })
                }
                /* {"enabled", "port"} (either); kept and set again at every start */
                post("/api/v1/android/adb") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val on = body["enabled"]?.jsonPrimitive?.booleanOrNull
                    val port = body["port"]?.jsonPrimitive?.let {
                        it.intOrNull ?: return@post call.respond(HttpStatusCode.BadRequest, fail("port: a number"))
                    }
                    if (on == null && port == null)
                        return@post call.respond(HttpStatusCode.BadRequest, fail("enabled or port required"))
                    port?.let { adb.portProblem(it) }?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    adb.set(on, port)
                    call.respond(buildJsonObject {
                        put("ok", true)
                        put("adb", json.encodeToJsonElement(AdbControl.State.serializer(), adb.state()))
                    })
                }
                /* {"package"}: brings the app to the front on the panel */
                post("/api/v1/android/launch") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val pkg = body["package"]?.jsonPrimitive?.contentOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("package required"))
                    val problem = apps.launch(pkg)
                    if (problem != null) call.respond(HttpStatusCode.BadRequest, fail(problem))
                    else call.respond(buildJsonObject { put("ok", true) })
                }
                /* {"mode": "interface" | "beside" | "custom"}: how OHpanel runs, all its parts set (PanelMode); the eWeLink app restarts */
                post("/api/v1/android/mode") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val m = body["mode"]?.jsonPrimitive?.contentOrNull
                    if (m !in PanelMode.MODES) return@post call.respond(HttpStatusCode.BadRequest, fail("mode: interface, beside or custom"))
                    respondSetup(call, setup.choose(m!!))
                }
                /* Custom: {"home", "start_screen", "back"} (any of them), set together in one restart of the eWeLink app */
                post("/api/v1/android/custom") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    if (!setup.mode.custom) return@post call.respond(HttpStatusCode.Conflict, fail("only with \"Custom\" (How OHpanel runs)"))
                    val home = body["home"]?.jsonPrimitive?.contentOrNull
                    val startScreen = body["start_screen"]?.let { it.jsonPrimitive.booleanOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("start_screen: true or false")) }
                    val back = body["back"]?.jsonPrimitive?.contentOrNull
                    if (back != null && back !in PanelMode.BACKS) return@post call.respond(HttpStatusCode.BadRequest, fail("back: ohpanel, ewelink or none"))
                    if (home != null && !apps.canLaunch(home)) return@post call.respond(HttpStatusCode.BadRequest, fail("no app to start: $home"))
                    val problem = setup.setCustom(home, startScreen, back)
                    delay(1000)   // Android binds OHpanel's service (or lets it go)
                    respondSetup(call, problem)
                }
                /* the start screen as OHpanel sets it, for the page's preview */
                get("/api/v1/android/start-screen.png") {
                    call.respondBytes(startScreen.render(), ContentType.Image.PNG)
                }
                /* {"package"}: force-stops the app */
                post("/api/v1/android/stop") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val pkg = body["package"]?.jsonPrimitive?.contentOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("package required"))
                    val problem = apps.stop(pkg)
                    if (problem != null) call.respond(HttpStatusCode.BadRequest, fail(problem))
                    else call.respond(buildJsonObject { put("ok", true) })
                }
                get("/api/v1/android/icon/{package}") {
                    val pkg = call.parameters["package"].orEmpty().removeSuffix(".png")
                    val png = apps.icon(pkg) ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.response.header("Cache-Control", "max-age=86400")
                    call.respondBytes(png, ContentType.Image.PNG)
                }
                /* The password protection, as the ESP32's: {"user", "password", "enabled"} (any of them); an empty
                   password clears it and switches protection off */
                post("/api/v1/config/auth") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val problem = auth.update(
                        body["user"]?.jsonPrimitive?.contentOrNull,
                        body["password"]?.jsonPrimitive?.contentOrNull,
                        body["enabled"]?.jsonPrimitive?.booleanOrNull,
                    )
                    if (problem != null) return@post call.respond(HttpStatusCode.BadRequest, fail(problem))
                    val st = auth.state()
                    call.respond(buildJsonObject {
                        put("ok", true); put("enabled", st.enabled); put("has_password", st.hasPassword)
                    })
                }
                /* Everything OHpanel is set up with, as the ESP32's backup: ?panel=1 with the panel configuration,
                   ?secrets=1 with the openHAB token and the web password's hash */
                get("/api/v1/backup") {
                    val p = call.request.queryParameters
                    val b = withContext(Dispatchers.IO) { backup.make(p["panel"] == "1", p["secrets"] == "1") }
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${device.name}-backup.json\"")
                    call.respondText(json.encodeToString(JsonObject.serializer(), b), ContentType.Application.Json)
                }
                /* A backup back in (the ESP32's too): checked whole first, then stored; the panel reboots */
                post("/api/v1/backup") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val b = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("not an OHpanel backup"))
                    when (val r = withContext(Dispatchers.IO) { backup.restore(b) }) {
                        is Backup.Restored.Refused -> call.respond(HttpStatusCode.BadRequest, fail(r.why))
                        is Backup.Restored.Done -> {
                            call.respond(buildJsonObject {
                                put("ok", true); put("restarting", true)
                                put("skipped", JsonArray(r.skipped.map { JsonPrimitive(it) }))
                            })
                            background.launch { delay(1500); runCatching { Power.reboot() }.onFailure { Log.e(TAG, "reboot failed", it) } }
                        }
                    }
                }
                /* The wipe, the ESP32's factory reset (what goes: Backup.wipe); {"android": true} also undoes how OHpanel
                   is set in Android; the panel reboots */
                post("/api/v1/reset") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val android = (body(call)?.get("android") as? JsonPrimitive)?.booleanOrNull == true
                    val problem = withContext(Dispatchers.IO) { backup.wipe(android) }
                    call.respond(buildJsonObject { put("ok", problem == null); problem?.let { put("error", it) } })
                    background.launch { delay(1000); runCatching { Power.reboot() }.onFailure { Log.e(TAG, "reboot failed", it) } }
                }
                post("/api/v1/restart") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "foreign origin"))
                    call.respond(mapOf("ok" to true))
                    // once the answer has gone out, as the ESP32 does (restart_soon)
                    background.launch {
                        delay(500)
                        runCatching { Power.reboot() }.onFailure { Log.e(TAG, "reboot failed", it) }
                    }
                }
                /* Settings → Security, as the ESP32's: the CA and the server certificate, "Always use https",
                   the names added */
                get("/api/v1/tls") {
                    val i = tls.info()
                    call.respond(buildJsonObject {
                        put("ca", i.ca?.let { json.encodeToJsonElement(Tls.CaInfo.serializer(), it) } ?: JsonNull)
                        put("server", i.server?.let { json.encodeToJsonElement(Tls.ServerInfo.serializer(), it) } ?: JsonNull)
                        put("running", server != null)
                        put("port", HTTPS_PORT)
                        put("force", tls.forceHttps)
                        put("hosts", JsonArray(tls.extraHosts.map { JsonPrimitive(it) }))
                    })
                }
                /* {"force": bool}; {"hosts": [...]}: names and prefixes added (a new CA certificate, same key);
                   {"renew": true}: new keys, a new CA every browser must trust anew */
                post("/api/v1/tls") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    body["force"]?.jsonPrimitive?.booleanOrNull?.let { tls.forceHttps = it }
                    var remake = false
                    (body["hosts"] as? JsonArray)?.let { list ->
                        val hosts = list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        tls.setExtraHosts(hosts)?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                        remake = true
                    }
                    if (body["renew"]?.jsonPrimitive?.booleanOrNull == true) {
                        tls.renew()
                        remake = true
                    }
                    call.respond(buildJsonObject { put("ok", true) })
                    if (remake) remakeTls()
                }
                /* {"cert": PEM, "key": PEM}: an own CA instead of the panel's (one CA for every panel of a house,
                   trusted once). Only in: neither this nor anything else hands its key out again. */
                post("/api/v1/tls/ca") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val cert = body["cert"]?.jsonPrimitive?.contentOrNull
                    val key = body["key"]?.jsonPrimitive?.contentOrNull
                    if (cert == null || key == null) return@post call.respond(HttpStatusCode.BadRequest, fail("needs \"cert\" and \"key\""))
                    tls.setCa(cert, key)?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(buildJsonObject { put("ok", true) })
                    remakeTls()   // the server certificate issued by it, the servers restarted
                }
                /* {"cert": PEM, "key": PEM}: an own server certificate (with its chain, the server's first), e.g.
                   from Let's Encrypt -- "cert" alone keeps the key the panel holds (a renewal script);
                   {"remove": true}: back to the one the panel issues */
                post("/api/v1/tls/server") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    if (body["remove"]?.jsonPrimitive?.booleanOrNull == true) {
                        tls.clearServer()
                    } else {
                        val cert = body["cert"]?.jsonPrimitive?.contentOrNull
                            ?: return@post call.respond(HttpStatusCode.BadRequest, fail("needs \"cert\""))
                        tls.setServer(cert, body["key"]?.jsonPrimitive?.contentOrNull)
                            ?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    }
                    call.respond(buildJsonObject { put("ok", true) })
                    remakeTls()
                }
                get("/api/v1/tls/ca.crt") {
                    val pem = tls.caPem() ?: return@get call.respond(HttpStatusCode.NotFound, fail("no CA yet"))
                    call.response.header("Content-Disposition", "attachment; filename=\"ohpanel-ca.crt\"")
                    call.respondBytes(pem.toByteArray(), ContentType("application", "x-pem-file"))
                }
                /* Diagnostics: how the panel started and what crashed; Android's log, followed (?since= the last
                   line seen, level, process, q); the kernel's log; a crash report's text */
                get("/api/v1/diag") {
                    call.respond(withContext(Dispatchers.IO) { Diagnostics.overview() })
                }
                get("/api/v1/diag/log") {
                    val q = call.request.queryParameters
                    call.respond(logcat.read(q["since"]?.toLongOrNull() ?: 0, q["level"] ?: "V", q["process"], q["q"], q["audit"] == "1"))
                }
                get("/api/v1/diag/log.txt") {
                    val q = call.request.queryParameters
                    call.response.header("Content-Disposition", "attachment; filename=\"ohpanel-logcat.txt\"")
                    call.respondText(logcat.text(q["level"] ?: "V", q["process"], q["q"], q["audit"] == "1"), ContentType.Text.Plain)
                }
                get("/api/v1/diag/kernel") {
                    val q = call.request.queryParameters
                    call.respond(withContext(Dispatchers.IO) { Diagnostics.kernel(q["all"] == "1", q["problems"] != "0") })
                }
                get("/api/v1/diag/kernel.txt") {
                    val text = withContext(Dispatchers.IO) { Root.run("dmesg").output }
                    call.response.header("Content-Disposition", "attachment; filename=\"ohpanel-dmesg.txt\"")
                    call.respondText(text, ContentType.Text.Plain)
                }
                get("/api/v1/diag/file") {
                    val kind = call.request.queryParameters["kind"].orEmpty()
                    val name = call.request.queryParameters["name"].orEmpty()
                    val text = withContext(Dispatchers.IO) { Diagnostics.file(kind, name) }
                        ?: return@get call.respond(HttpStatusCode.NotFound, fail("no such file"))
                    call.response.header("Content-Disposition", "attachment; filename=\"$kind-$name.txt\"")
                    call.respondText(text, ContentType.Text.Plain)
                }
                /* {"kind": "tombstone" | "anr" | "pstore" | "all", "name"}: deletes a crash report; "all" without a name
                   every tombstone and ANR */
                post("/api/v1/diag/delete") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val kind = body["kind"]?.jsonPrimitive?.contentOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("kind required"))
                    val name = body["name"]?.jsonPrimitive?.contentOrNull
                    val problem = withContext(Dispatchers.IO) { Diagnostics.delete(kind, name) }
                    if (problem != null) return@post call.respond(HttpStatusCode.BadRequest, fail(problem))
                    call.respond(withContext(Dispatchers.IO) { Diagnostics.overview() })
                }
                /* Settings → Voice: the voice assistant's setup: {"provider": one of /api/v1/voice/providers (empty: off),
                   "server": "http://host:port", "room", "volume": 0..100, "context": free text for the model, 500
                   characters at most, "voice", "speaker"} */
                get("/api/v1/voice/providers") {
                    call.respond(VoiceAssistant.providersJson())
                }
                /* the wake words to choose ([{id, wake_word, cutoff, built_in}]) and what the listening does now
                   ({model, listening, detections, last_detection, peak: the highest mean of the last seconds}) */
                get("/api/v1/voice/wake/models") {
                    call.respond(WakeWord.modelsJson(context))
                }
                get("/api/v1/voice/wake/state") {
                    call.respond(WakeWord.stateJson())
                }
                get("/api/v1/voice/config") {
                    call.respond(VoiceAssistant.configJson(context))
                }
                post("/api/v1/voice/config") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    VoiceAssistant.setConfig(context, body["provider"]?.jsonPrimitive?.contentOrNull, body["server"]?.jsonPrimitive?.contentOrNull,
                        body["room"]?.jsonPrimitive?.contentOrNull, body["volume"]?.jsonPrimitive?.intOrNull,
                        body["context"]?.jsonPrimitive?.contentOrNull, body["voice"]?.jsonPrimitive?.contentOrNull,
                        body["speaker"]?.jsonPrimitive?.contentOrNull, body["wake_word"]?.jsonPrimitive?.contentOrNull,
                        body["wake_sensitivity"]?.jsonPrimitive?.contentOrNull,
                        body["glow_effect"]?.jsonPrimitive?.contentOrNull, body["glow_color"]?.jsonPrimitive?.contentOrNull,
                        body["glow_state_colors"]?.jsonPrimitive?.booleanOrNull, body["glow_dim"]?.jsonPrimitive?.booleanOrNull,
                        body["voices"]?.jsonPrimitive?.contentOrNull, body["persona"]?.jsonPrimitive?.contentOrNull,
                        body["server_ca"]?.jsonPrimitive?.contentOrNull, body["tls_verify"]?.jsonPrimitive?.contentOrNull,
                        body["timer_sound"]?.jsonPrimitive?.contentOrNull, body["timer_volume"]?.jsonPrimitive?.intOrNull,
                        body["timer_rising"]?.jsonPrimitive?.booleanOrNull, body["show_text"]?.jsonPrimitive?.booleanOrNull,
                        body["glow_thinking_color"]?.jsonPrimitive?.contentOrNull, body["glow_speaking_color"]?.jsonPrimitive?.contentOrNull,
                        body["show_transcript"]?.jsonPrimitive?.booleanOrNull, body["say_item"]?.jsonPrimitive?.contentOrNull,
                        body["show_status"]?.jsonPrimitive?.booleanOrNull,
                        body["heard_tone"]?.jsonPrimitive?.contentOrNull, body["wait_tone"]?.jsonPrimitive?.contentOrNull,
                        body["timer_ring_max"]?.jsonPrimitive?.intOrNull)
                        ?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(VoiceAssistant.configJson(context))
                }
                /* the timer sounds ([{id, name}]) and one played once on the panel ({sound, volume}) */
                get("/api/v1/voice/timer-sounds") {
                    call.respond(kotlinx.serialization.json.JsonArray(net.bruestel.ohpanel.voice.TimerSounds.ALL.map { (id, name) ->
                        buildJsonObject { put("id", id); put("name", name) } }))
                }
                post("/api/v1/voice/timer-sounds/preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val sound = body["sound"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val volume = body["volume"]?.jsonPrimitive?.intOrNull ?: 80
                    if (sound !in net.bruestel.ohpanel.voice.TimerSounds.ALL || volume !in 0..100)
                        return@post call.respond(HttpStatusCode.BadRequest, fail("sound: one of the timer sounds, volume: 0 to 100"))
                    net.bruestel.ohpanel.voice.VoiceTimers.preview(sound, volume)
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* the glow shown on the panel a few seconds, as given ({glow_effect, glow_color, glow_state_colors,
                   glow_dim, glow_thinking_color, glow_speaking_color}, not stored) or as set */
                post("/api/v1/voice/glow/preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: JsonObject(emptyMap())
                    val effect = body["glow_effect"]?.jsonPrimitive?.contentOrNull
                    val color = body["glow_color"]?.jsonPrimitive?.contentOrNull
                    val thinking = body["glow_thinking_color"]?.jsonPrimitive?.contentOrNull
                    val speaking = body["glow_speaking_color"]?.jsonPrimitive?.contentOrNull
                    net.bruestel.ohpanel.voice.VoiceGlow.problem(effect, color, thinking, speaking)
                        ?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    val glow = net.bruestel.ohpanel.voice.VoiceGlow.instance
                        ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, fail("not running"))
                    val set = net.bruestel.ohpanel.voice.VoiceGlow.look(context)
                    glow.preview(net.bruestel.ohpanel.voice.VoiceGlow.Companion.Look(effect ?: set.effect, color ?: set.color,
                        body["glow_state_colors"]?.jsonPrimitive?.booleanOrNull ?: set.stateColors,
                        body["glow_dim"]?.jsonPrimitive?.booleanOrNull ?: set.dim,
                        (effect ?: set.effect) == net.bruestel.ohpanel.voice.VoiceGlow.GENIE,
                        thinking ?: set.thinkingColor, speaking ?: set.speakingColor))
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* {server}: the CA an https voice server shows, for pairing ({pem, sha256, subject, not_after}); not trusted
                   until stored as server_ca with the config */
                post("/api/v1/voice/server-ca") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val server = body["server"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val r = withContext(Dispatchers.IO) { runCatching { VoiceAssistant.fetchServerCa(server) } }
                    r.fold({ call.respond(it) }, { call.respond(HttpStatusCode.BadGateway, fail(it.message ?: "no certificate")) })
                }
                /* the voice server as the panel reaches it: {ok, model, items} or {ok: false, error} */
                get("/api/v1/voice/health") {
                    call.respond(withContext(Dispatchers.IO) { VoiceAssistant.health(context) })
                }
                /* pairing with the voice server: a request its web interface approves (the code shown here):
                   {token, code?, left?}; GET as it stands, DELETE given up */
                post("/api/v1/voice/register") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val r = withContext(Dispatchers.IO) { runCatching { VoiceAssistant.pair(context); VoiceAssistant.pairing(context) } }
                    r.fold({ call.respond(it) }, { call.respond(HttpStatusCode.BadGateway, fail(it.message ?: "the voice server failed")) })
                }
                get("/api/v1/voice/register") { call.respond(VoiceAssistant.pairing(context)) }
                delete("/api/v1/voice/register") {
                    if (!sameOrigin(call)) return@delete call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    VoiceToken.cancelPair()
                    call.respond(VoiceAssistant.pairing(context))
                }
                /* {"text"}: a sentence (empty: a plain one) spoken by the panel in its voice, the voice server's for it
                   (its /v1/tts: speech only, nothing switched) */
                post("/api/v1/voice/preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val text = body["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.length > VoiceAssistant.MAX_SAMPLE) return@post call.respond(HttpStatusCode.BadRequest, fail("text: ${VoiceAssistant.MAX_SAMPLE} characters at most"))
                    val r = withContext(Dispatchers.IO) { runCatching { VoiceAssistant.preview(context, text) } }
                    r.fold({ used -> call.respond(buildJsonObject { put("ok", true); put("voice", used) }) },
                        { call.respond(HttpStatusCode.BadGateway, fail(it.message ?: "the voice server failed")) })
                }
                /* {"tone": "short" | "genie" | "quiet" | "breath" | "sparkle" | "musicbox"}: the feedback tone played on the panel at its volume */
                post("/api/v1/voice/tone-preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val tone = body(call)?.get("tone")?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (!VoiceAssistant.previewTone(context, tone)) return@post call.respond(HttpStatusCode.BadRequest, fail("tone: short, genie, quiet, breath, sparkle or musicbox"))
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* what the voice assistant does now: {state: idle | listening | thinking | speaking | told, ...} */
                get("/api/v1/voice/state") {
                    call.respond(VoiceAssistant.stateJson())
                }
                /* from here, as on the wake word: the panel listens (or ends listening, or stops its answer) */
                post("/api/v1/voice/listen") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    VoiceAssistant.tap(context)
                    call.respond(VoiceAssistant.stateJson())
                }
                /* Updating OHpanel, as the ESP32's firmware update: the APK as the body (curl --data-binary @app.apk);
                   ?downgrade=1 for an older one. Checked, answered, then installed: the app stops for that and
                   starts again (UpdateReceiver); /ota/status tells the outcome. */
                /* the update running, or ended a short while ago, as the ESP32's: every page shows it */
                get("/api/v1/transfer") {
                    call.respond(buildJsonObject {
                        put("transfer", Transfer.state(context)?.let { json.encodeToJsonElement(Transfer.State.serializer(), it) } ?: JsonNull)
                    })
                }
                get("/api/v1/ota/status") {
                    call.respond(updater.status())
                }
                post("/api/v1/ota") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    // one at a time: they share the file the APK is received into
                    if (!otaBusy.compareAndSet(false, true))
                        return@post call.respond(HttpStatusCode.Conflict, fail("an update is running already"))
                    var installing = false
                    try {
                        val downgrade = call.request.queryParameters["downgrade"] == "1"
                        val apk = updater.incoming
                        Transfer.upload(call.request.header(HttpHeaders.ContentLength)?.toLongOrNull() ?: 0)
                        val size = try {
                            withContext(Dispatchers.IO) {
                                apk.parentFile?.mkdirs()
                                var n = 0L
                                call.receiveStream().use { input ->
                                    apk.outputStream().use { out ->
                                        val buf = ByteArray(64 * 1024)
                                        while (true) {
                                            val r = input.read(buf)
                                            if (r < 0) break
                                            n += r
                                            Transfer.received(n)
                                            if (n > Updater.MAX_BYTES) break
                                            out.write(buf, 0, r)
                                        }
                                    }
                                }
                                n
                            }
                        } catch (e: Exception) {
                            // broken off (the page closed, the network gone): not left "running" for every page
                            apk.delete(); Transfer.failed("the upload broke off")
                            throw e
                        }
                        if (size > Updater.MAX_BYTES) {
                            apk.delete(); Transfer.failed("larger than 100 MB")
                            return@post call.respond(HttpStatusCode.PayloadTooLarge, fail("larger than 100 MB"))
                        }
                        val problem = withContext(Dispatchers.IO) { updater.check(apk, downgrade) }
                        if (problem != null) {
                            apk.delete(); Transfer.failed(problem)
                            return@post call.respond(HttpStatusCode.BadRequest, fail(problem))
                        }
                        Transfer.installing(context, updater.describe(apk) ?: "?")
                        installing = true
                        // after the answer: the install stops this app
                        background.launch {
                            try {
                                delay(800)
                                updater.install(apk, downgrade)?.let { Transfer.failed(it) }   // returns only when it failed
                            } finally {
                                otaBusy.set(false)
                            }
                        }
                        call.respond(buildJsonObject {
                            put("ok", true); put("installing", updater.describe(apk) ?: "?"); put("bytes", size)
                        })
                    } finally {
                        if (!installing) otaBusy.set(false)
                    }
                }
                get("/api/{rest...}") {
                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "not found"))
                }
                get("/{path...}") {
                    val path = call.parameters.getAll("path").orEmpty().joinToString("/")
                    serveAsset(path)
                }
            }
        }.also { it.start(wait = false) }
        ServerState.update { it.copy(running = true, error = null) }
        Log.i(TAG, "listening on https :$HTTPS_PORT and http :$HTTP_PORT")
    }

    /**
     * The certificate for the names the panel goes by now: a name or an address new, the CA new
     * (Settings → Security), or the server certificate near its end -- the servers restart with
     * the new one. Called now and then and after a change.
     */
    @Synchronized
    fun checkTls() {
        if (server == null) return
        val (_, changed) = tls.ensure(TlsNames.current(context, device.name, tls, device.hostname()), device.name)
        if (!changed) return
        Log.i(TAG, "new certificate: restarting the servers")
        stop()
        start()
    }

    /** The certificate made anew in the background, the servers restarted with it -- after the answer went out. */
    private fun remakeTls() {
        background.launch {
            delay(500)
            runCatching { checkTls() }.onFailure { Log.e(TAG, "new certificate failed", it) }
        }
    }

    @Synchronized
    fun stop() {
        server?.stop(500, 2000)
        server = null
        ServerState.update { it.copy(running = false) }
    }

    /**
     * There is no login yet: at least a page from elsewhere may not make the browser change
     * anything here (a form or fetch to the panel from another site). A browser names the
     * page's origin on such a request; curl and other tools send none.
     */
    private fun sameOrigin(call: RoutingCall): Boolean {
        val origin = call.request.header("Origin") ?: return true
        val host = call.request.header("Host") ?: return false
        return origin.substringAfter("://") == host
    }

    /** The setup's state after a change, with why not where it failed (the rest set all the same). */
    private suspend fun respondSetup(call: RoutingCall, problem: String?) {
        val state = json.encodeToJsonElement(PanelSetup.State.serializer(), setup.state())
        call.respond(if (problem == null) HttpStatusCode.OK else HttpStatusCode.InternalServerError, buildJsonObject {
            put("ok", problem == null)
            problem?.let { put("error", it) }
            put("setup", state)
        })
    }

    private fun fail(error: String) = buildJsonObject { put("ok", false); put("error", error) }

    private suspend fun body(call: RoutingCall): JsonObject? =
        runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrNull()

    /** A file of the built web app; any other path is the app itself (index.html). */
    private suspend fun io.ktor.server.routing.RoutingContext.serveAsset(path: String) {
        if (path.split('/').any { it == ".." }) {
            call.respond(HttpStatusCode.BadRequest)
            return
        }
        val name = path.ifEmpty { "index.html" }
        val direct = readAsset(name)
        // a path without a file extension is a page of the app (#/... or a reload deep inside)
        val (file, bytes) = when {
            direct != null -> name to direct
            '.' !in name.substringAfterLast('/') -> "index.html" to readAsset("index.html")
            else -> name to null
        }
        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound)
            return
        }
        // Vite puts a hash in the names under assets/: those never change
        call.response.header(
            "Cache-Control",
            if (file.startsWith("assets/")) "public, max-age=31536000, immutable" else "no-cache",
        )
        call.respondBytes(bytes, ContentType.defaultForFilePath(file))
    }

    private fun readAsset(name: String): ByteArray? = try {
        context.assets.open("www/$name").use { it.readBytes() }
    } catch (_: FileNotFoundException) {
        null
    }
}
