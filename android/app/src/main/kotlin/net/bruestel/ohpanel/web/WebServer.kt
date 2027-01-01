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
import io.ktor.server.response.respondOutputStream
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.utils.io.core.remaining
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.settings.DeviceSettings
import net.bruestel.ohpanel.system.AdbControl
import net.bruestel.ohpanel.system.AppInstall
import net.bruestel.ohpanel.system.Apps
import net.bruestel.ohpanel.system.InstallLock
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
import net.bruestel.ohpanel.voice.wake.Take
import net.bruestel.ohpanel.voice.wake.TrainingTexts
import net.bruestel.ohpanel.voice.wake.WakeTraining
import net.bruestel.ohpanel.voice.wake.WakeWord
import net.bruestel.ohpanel.auth.WebAuth
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.request.path
import io.ktor.http.HttpHeaders
import net.bruestel.ohpanel.tls.TlsNames
import net.bruestel.ohpanel.device.nspanelpro.EwelinkHome
import net.bruestel.ohpanel.device.nspanelpro.EwelinkStartScreen
import net.bruestel.ohpanel.device.nspanelpro.PanelSetup
import net.bruestel.ohpanel.system.Orientation
import net.bruestel.ohpanel.device.nspanelpro.PanelMode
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
import net.bruestel.ohpanel.device.nspanelpro.PanelModel
import net.bruestel.ohpanel.sound.SoundConfig
import net.bruestel.ohpanel.spotify.SpotifyAccounts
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
    private val relayModes: RelayModes?,
    private val sensors: PanelSensors,
    private val openhabConfig: OpenhabConfig,
    private val openhab: Openhab,
    private val openhabClient: OpenhabClient,
    private val itemList: ItemList,
    private val sound: SoundConfig,
    private val spotify: SpotifyAccounts,
    private val onNameChanged: () -> Unit,
) {
    /** Settings → Maintenance: backup, restore, factory reset */
    private val backup by lazy {
        Backup(context, "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", PanelModel.detect(context).model,
            device, auth, openhabConfig, tls, panel, setup.mode, adb, setup, spotify)
    }

    companion object {
        private const val TAG = "OHpanel.Web"
        const val HTTPS_PORT = 8443
        const val HTTP_PORT = 8888
        /** a request's body at most: a backup with a background picture (8 MB, a third more as base64) and room */
        private const val MAX_BODY = 16L * 1024 * 1024
        private const val OTA_SILENCE_MS = 60_000L
    }

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val logcat = LogcatBuffer(background)
    private val updater = Updater(context)
    /** Settings → Android: other apps installed from an APK */
    private val appInstall = AppInstall(context, apps)
    private val previews = net.bruestel.ohpanel.screen.PreviewStore(context).also { it.warm(background, PanelConfig.current) }
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
    private var wanted = false   // started, not stopped: checkTls starts it again where it is not there

    private val json = Json { encodeDefaults = true; explicitNulls = true }

    /** Starts both servers; again with a new certificate when the names or the CA changed (checkTls). */
    /** The panel's state as the status page has it (the panel's own info page). */
    fun panelInfo() = info.collect(Https(true, HTTPS_PORT, HTTP_PORT, tls.forceHttps), auth.state(), Transfer.state(context), setup.mode.reported, openhabClient.status())

    @Synchronized
    fun start() {
        val (material, _) = tls.ensure(TlsNames.current(context, device.name, tls, device.hostname()), device.name)
        val store = material.keyStore()

        wanted = true
        server = embeddedServer(Netty, configure = {
            tcpKeepAlive = true   // a phone gone without a word: its connection ends, not kept for good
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
                // (not the design's files, cached by serveDesign: the icon set, the weather icons' Lottie)
                if (path.startsWith("/api/") && !path.startsWith("/api/v1/assets") && !path.startsWith("/api/v1/weather-lottie/"))
                    context.response.header(HttpHeaders.CacheControl, "no-store")
                if (path == "/api/v1/health") return@intercept
                if (!auth.state().enabled && context.request.local.localPort == HTTP_PORT) {
                    val asked = context.request.header(HttpHeaders.Host)
                    if (!HostCheck.allowed(asked) { tls.allowed(it) || tls.ownServerCovers(it) }) {
                        if (path.startsWith("/api/")) context.respond(HttpStatusCode.Forbidden, fail(HostCheck.refused(asked)))
                        else context.respondText(HostCheck.page(asked, "${context.request.local.localAddress}:$HTTP_PORT"),
                            ContentType.Text.Html, HttpStatusCode.Forbidden)
                        return@intercept finish()
                    }
                }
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
                    val (cfg, version) = withContext(Dispatchers.IO) { panel.versioned() }
                    // its version (as the ESP32's): a save with If-Match is refused once it changed meanwhile
                    // (PanelConfig.versioned: read with the config, together)
                    call.response.header(HttpHeaders.ETag, etagOf(version))   // (no-store: as every /api/ answer)
                    // ?download=1: as a file named as the panel (the ESP32 page's Download)
                    if (call.request.queryParameters["download"] == "1") {
                        val name = device.name.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }.ifEmpty { "ohpanel" }
                        call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name.json\"")
                    }
                    call.respond(cfg)
                }
                post("/api/v1/panel") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("not a JSON object"))
                    withContext(Dispatchers.IO) { panel.set(body) }?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* The ESP32's way (its page's panel editor, shown on the Panel page): PUT, with If-Match the version
                   it loaded -- 412 when the panel's has changed since (saved elsewhere, or the panel's own settings) */
                put("/api/v1/panel") {
                    if (!sameOrigin(call)) return@put call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@put call.respond(HttpStatusCode.BadRequest, fail("not a JSON object"))
                    val expected = call.request.headers[HttpHeaders.IfMatch]
                    val problem = withContext(Dispatchers.IO) {
                        if (expected == null) panel.set(body) else panel.setIfUnchanged(body) { etagOf(it) == expected }
                    }
                    if (problem == PanelConfig.CHANGED) return@put call.respond(HttpStatusCode.PreconditionFailed, fail(problem))
                    problem?.let { return@put call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* The stored configuration deleted, the first start's in its place (the ESP32 page's Reset) */
                delete("/api/v1/panel") {
                    if (!sameOrigin(call)) return@delete call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val problem = withContext(Dispatchers.IO) { if (!panel.reset()) "could not delete it" else panel.set(panel.saved()) }
                    if (problem != null) return@delete call.respond(HttpStatusCode.InternalServerError, fail(problem))
                    call.respond(buildJsonObject { put("ok", true) })
                }
                /* A picture of one's own behind the pages, its bytes as they are: kept, {"id"} is what
                   display.background_picture names it by */
                post("/api/v1/background") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val max = net.bruestel.ohpanel.screen.OwnBackground.MAX_BYTES
                    val answer = withContext(Dispatchers.IO) {
                        val bytes = call.receiveStream().use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(64 * 1024)
                            while (out.size() <= max) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                            out.toByteArray()
                        }
                        if (bytes.size > max) return@withContext HttpStatusCode.PayloadTooLarge to fail("larger than 8 MB")
                        val display = net.bruestel.ohpanel.screen.Format.obj(panel.saved(), "display")
                        val inUse = net.bruestel.ohpanel.screen.Format.str(display, "background_picture", "")
                        runCatching { net.bruestel.ohpanel.screen.OwnBackground.store(context, bytes, inUse) }.fold(
                            { id -> if (id == null) HttpStatusCode.BadRequest to fail("not a picture the panel can read")
                                else HttpStatusCode.OK to buildJsonObject { put("ok", true); put("id", id) } },
                            { HttpStatusCode.InternalServerError to fail(it.message ?: "could not be stored") })
                    }
                    call.respond(answer.first, answer.second)
                }
                get("/api/v1/background/{id}") {
                    val f = net.bruestel.ohpanel.screen.OwnBackground.file(context, call.parameters["id"].orEmpty())
                        ?: return@get call.respond(HttpStatusCode.NotFound, fail("not found"))
                    call.response.header("Cache-Control", "max-age=86400")
                    call.respondBytes(withContext(Dispatchers.IO) { f.readBytes() }, ContentType.Image.Any)
                }
                /* The ESP32's page as the Panel page shows it (its panel editor and preview); its layout and icon set */
                /* with this panel's screen in the layout it starts with: the preview's place sized so at once */
                get("/esp32/") {
                    val text = runCatching { context.assets.open("design/esp32/index.html").use { it.readBytes().decodeToString() } }.getOrNull()
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                    val (w, h) = screenSize()
                    call.response.header("Cache-Control", "no-cache")
                    // the editor copy's LAYOUT start as written there (panel-editor/index.html): said loudly once it is not
                    val start = "screen: [480, 320], visible: [450, 320]};"
                    if (start !in text) Log.w(TAG, "esp32 page: the LAYOUT start to put the screen size in is not there")
                    call.respondText(text.replace(start, "screen: [$w, $h], visible: [$w, $h]};"), ContentType.Text.Html)
                }
                /* the layout with this panel's screen (what the preview draws at): the editor's empty preview sized
                   so before the panel's first drawing comes */
                get("/api/v1/layout") {
                    val text = runCatching { context.assets.open("design/esp32/layout.json").use { it.readBytes().decodeToString() } }.getOrNull()
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                    val (w, h) = screenSize()
                    val size = buildJsonArray { add(w); add(h) }
                    val layout = JsonObject(Json.parseToJsonElement(text).jsonObject + mapOf("screen" to size, "visible" to size))
                    call.response.header("Cache-Control", "no-cache")
                    call.respondText(layout.toString(), ContentType.Application.Json)
                }
                /* a weather icon's Lottie (Meteocons, as the screen draws it): the preview's moving one, played by the browser */
                get("/api/v1/weather-lottie/{name}") {
                    val name = call.parameters["name"].orEmpty()
                    if (!Regex("[a-z0-9-]{1,40}").matches(name)) return@get call.respond(HttpStatusCode.NotFound)
                    serveDesign("design/weather-lottie/$name.json", "max-age=3600")
                }
                get("/api/v1/assets") { serveDesign("design/esp32/icon_set.bin", "max-age=3600") }
                get("/esp32/lottie.js") { serveDesign("design/esp32/lottie.js", "max-age=86400") }
                /* {"config", "page", "sheet", "edit", "anim"?, "relays"?}: the page drawn by the panel as it would show it with that configuration
                   (Preview: the screen's own code, at its size) -- {"width", "height", "image": a JPEG as a data: URL,
                   "parts": {name: [x, y, w, h]}}, the editor's preview */
                post("/api/v1/preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val cfg = body["config"] as? JsonObject ?: return@post call.respond(HttpStatusCode.BadRequest, fail("config: an object"))
                    val page = (body["page"] as? JsonPrimitive)?.contentOrNull ?: "home"
                    val sheet = (body["sheet"] as? JsonPrimitive)?.intOrNull ?: 0
                    val edit = (body["edit"] as? JsonPrimitive)?.booleanOrNull ?: false
                    val anim = (body["anim"] as? JsonPrimitive)?.booleanOrNull ?: false
                    // "relays": [false, true]: the buttons drawn off and on as given, whatever they are (the looks' pictures)
                    val relays = (body["relays"] as? JsonArray)?.map { (it as? JsonPrimitive)?.booleanOrNull == true }
                    val shot = net.bruestel.ohpanel.screen.Preview.render(context, cfg, page, sheet, edit, anim, relays)
                        ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, fail("could not draw it"))
                    val answer = net.bruestel.ohpanel.screen.PreviewStore.answer(shot)
                    call.respond(answer)
                    if (!edit && relays == null) withContext(Dispatchers.IO) { previews.keep(cfg, PanelConfig.current.value, page, sheet, anim, answer) }
                }
                /* ?page=<id>&sheet=<n>&anim=1: the page as the panel drew it last with the configuration saved (as POST
                   /preview answers it), to show until it is drawn anew; 404: never drawn at the screen's size */
                get("/api/v1/preview/last") {
                    val q = call.request.queryParameters
                    val last = withContext(Dispatchers.IO) { previews.last(q["page"] ?: "home", q["sheet"]?.toIntOrNull() ?: 0, q["anim"] == "1") }
                    if (last == null) call.respond(HttpStatusCode.NotFound, fail("not drawn yet")) else call.respond(last)
                }
                /* {"config", "style"?}: the home buttons' looks (home.relay_style) with example buttons, {"pictures": {style:
                   data: URL}} -- with "style" that one, drawn where it is not kept; without, those kept, none drawn */
                post("/api/v1/preview/styles") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val cfg = body["config"] as? JsonObject ?: return@post call.respond(HttpStatusCode.BadRequest, fail("config: an object"))
                    val style = (body["style"] as? JsonPrimitive)?.contentOrNull
                    if (style != null && style !in net.bruestel.ohpanel.screen.PreviewStore.STYLES)
                        return@post call.respond(HttpStatusCode.BadRequest, fail("style: ${net.bruestel.ohpanel.screen.PreviewStore.STYLES.joinToString()}"))
                    val pictures = withContext(Dispatchers.IO) {
                        if (style == null) previews.stylesKept(cfg)
                        else previews.style(cfg, style)?.let { buildJsonObject { put(style, it) } }
                    } ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, fail("could not draw it"))
                    call.respond(buildJsonObject { put("pictures", pictures) })
                }
                /* {"text", "ecc"}: a QR code's modules as the ESP32 answers them ({"size", "modules": "0101..."}),
                   for the preview of a qr page; low, medium, quartile, high; too long: {"error"} */
                post("/api/v1/qr") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val text = (body["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (text.isEmpty()) return@post call.respond(buildJsonObject { put("error", "no text") })
                    val ecc = when ((body["ecc"] as? JsonPrimitive)?.contentOrNull) {
                        "low" -> com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.L
                        "quartile" -> com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.Q
                        "high" -> com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.H
                        else -> com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M
                    }
                    val code = runCatching {
                        com.google.zxing.qrcode.encoder.Encoder.encode(text, ecc,
                            mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"))
                    }.getOrNull()
                    // as the display shows it: version 10 at most
                    if (code == null || code.version.versionNumber > 10)
                        return@post call.respond(buildJsonObject { put("error", "too long for the card") })
                    val m = code.matrix
                    val modules = buildString(m.width * m.height) {
                        for (y in 0 until m.height) for (x in 0 until m.width) append(if (m.get(x, y).toInt() == 1) '1' else '0')
                    }
                    call.respond(buildJsonObject { put("size", m.width); put("modules", modules) })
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
                    val modes = relayModes ?: return@get call.respond(HttpStatusCode.NotFound, fail("no relays"))
                    call.respond(json.encodeToJsonElement(RelayModes.Modes.serializer(), withContext(Dispatchers.IO) { modes.read() }))
                }
                /* {"interlock", "relays": [{"pulse", "pulse_ms", "power_on", "separated"}, ...]}: set, the eWeLink app
                   restarted to take them */
                post("/api/v1/relays/modes") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val modes = relayModes ?: return@post call.respond(HttpStatusCode.NotFound, fail("no relays"))
                    val m = runCatching { json.decodeFromString(RelayModes.Modes.serializer(), call.receiveText()) }.getOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    val problem = withContext(Dispatchers.IO) { modes.set(m) }
                    if (problem != null) return@post call.respond(HttpStatusCode.BadRequest, fail(problem))
                    call.respond(json.encodeToJsonElement(RelayModes.Modes.serializer(), withContext(Dispatchers.IO) { modes.read() }))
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
                    net.bruestel.ohpanel.screen.ScreenItems.forgetStates()
                    call.respond(buildJsonObject { put("ok", true); put("url", c.url) })
                }
                post("/api/v1/openhab/test") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("invalid JSON"))
                    val c = openhabConfig.from(body).getOrElse { return@post call.respond(HttpStatusCode.BadRequest, fail(it.message ?: "bad settings")) }
                    call.respond(json.encodeToJsonElement(Openhab.Probe.serializer(), withContext(Dispatchers.IO) { openhab.probe(c) }))
                }
                /* Settings → Spotify (SpotifyAccounts.kt): the client ID and the accounts, never their tokens. A login:
                   its address asked for with the page's own ({"origin"}), Spotify's answer handed over with its state */
                get("/api/v1/spotify") {
                    call.respond(withContext(Dispatchers.IO) { spotify.view() })
                }
                post("/api/v1/spotify") {
                    spotifyCall(call) { b ->
                        spotify.setClient(b("client_id"))
                        if (spotify.accounts.isEmpty()) net.bruestel.ohpanel.spotify.SpotifyHistory.clear(context, null)
                        null
                    }
                }
                /* the speakers the Spotify page plays on: {"address": one of them, set by hand, "rooms": those found} */
                get("/api/v1/spotify/speakers") {
                    val account = call.request.queryParameters["account"].orEmpty()
                    call.respond(withContext(Dispatchers.IO) {
                        val sonos = net.bruestel.ohpanel.spotify.SpotifySpeakers.of(context).view()
                        // ({"devices"}: the Spotify Connect devices of the account asked for)
                        if (spotify.accounts.none { it.id == account }) sonos else {
                            val devices = runCatching { net.bruestel.ohpanel.screen.SpotifyShelves.connect(context).devices(account) }
                                .onFailure { Log.w(TAG, "spotify devices: ${it.message}") }.getOrDefault(emptyList())
                            JsonObject(sonos + ("devices" to buildJsonArray { devices.map { it.name }.distinct().forEach { add(JsonPrimitive(it)) } }))
                        }
                    })
                }
                post("/api/v1/spotify/speakers") {
                    spotifyCall(call) { b -> net.bruestel.ohpanel.spotify.SpotifySpeakers.of(context).setAddress(b("address")); null }
                }
                post("/api/v1/spotify/login") {
                    spotifyCall(call) { b -> "url" to spotify.begin(b("origin")) }
                }
                post("/api/v1/spotify/finish") {
                    spotifyCall(call) { b -> "name" to spotify.finish(b("state"), b("code"), b("error")).name }
                }
                post("/api/v1/spotify/remove") {
                    spotifyCall(call) { b ->
                        if (!spotify.remove(b("id"))) throw SpotifyAccounts.Refused("no such account")
                        net.bruestel.ohpanel.spotify.SpotifyHistory.clear(context, b("id"))
                        null
                    }
                }
                /* the playlists the accounts have on the panel beside their own (SpotifyKept.kt): Spotify's own once played, others by
                   their link: {"account", "link"}, taken away: {"account", "uri"} */
                get("/api/v1/spotify/playlists") {
                    call.respond(withContext(Dispatchers.IO) { buildJsonObject {
                        spotify.accounts.forEach { a -> put(a.id, buildJsonArray {
                            net.bruestel.ohpanel.screen.SpotifyShelves.kept(context, a.id).forEach { e ->
                                add(buildJsonObject { put("uri", e.uri); put("name", e.name); put("by", e.by); put("cover", e.cover) })
                            }
                        }) }
                    } })
                }
                post("/api/v1/spotify/playlists") {
                    spotifyCall(call) { b -> "name" to net.bruestel.ohpanel.screen.SpotifyShelves.keep(context, spotify, b("account"), b("link")).name }
                }
                post("/api/v1/spotify/playlists/remove") {
                    spotifyCall(call) { b -> net.bruestel.ohpanel.screen.SpotifyShelves.drop(context, b("account"), b("uri")); null }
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
                /* ?item=: what the ESP32's preview knows of an item (its options, label, icon, range, a group's
                   members and the "ohpanel" metadata), as the ESP32 answers it (WebOpenhab.cpp get_openhab_options) */
                get("/api/v1/openhab/options") {
                    val item = call.request.queryParameters["item"].orEmpty()
                    call.respond(withContext(Dispatchers.IO) { itemOptions(item) })
                }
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
                /* Settings → Device: how the panel hangs, {"orientation": "landscape" | "portrait", "supported"} */
                get("/api/v1/orientation") {
                    call.respond(json.encodeToJsonElement(Orientation.State.serializer(), Orientation.state(context)))
                }
                /* {"orientation"}: turned at once, kept over a restart; answered once it is */
                post("/api/v1/orientation") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val to = (body(call)?.get("orientation") as? JsonPrimitive)?.contentOrNull
                    if (to != Orientation.LANDSCAPE && to != Orientation.PORTRAIT)
                        return@post call.respond(HttpStatusCode.BadRequest, fail("orientation: landscape or portrait"))
                    val turned = Orientation.state(context).orientation != to
                    withContext(Dispatchers.IO) { Orientation.set(context, to) }
                        ?.let { return@post call.respond(HttpStatusCode.Conflict, fail(it)) }
                    if (turned) { previews.turned(); background.launch { startScreen.turned() } }
                    call.respond(buildJsonObject { put("ok", true); put("orientation", to) })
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
                /* {"package"}: uninstalls an app installed besides, its data with it */
                post("/api/v1/android/uninstall") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val pkg = (body(call)?.get("package") as? JsonPrimitive)?.contentOrNull
                        ?: return@post call.respond(HttpStatusCode.BadRequest, fail("package required"))
                    val problem = withContext(Dispatchers.IO) { apps.uninstall(pkg, EwelinkHome.get()) }
                    if (problem != null) call.respond(HttpStatusCode.BadRequest, fail(problem))
                    else call.respond(buildJsonObject { put("ok", true) })
                }
                /* Another app's APK (the body): received and looked at, answered with what it is ("offer", with its
                   "problem" where it cannot be installed here); installed by /apk/install, or let go by /apk/discard */
                post("/api/v1/android/apk") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    appInstall.begin()?.let { return@post call.respond(HttpStatusCode.Conflict, fail(it)) }
                    var answered = false
                    try {
                        withContext(Dispatchers.IO) { appInstall.clear() }
                        val room = android.os.StatFs(context.cacheDir.path).availableBytes - AppInstall.ROOM
                        val most = minOf(AppInstall.MAX_BYTES, room.coerceAtLeast(0))
                        val told = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull() ?: 0
                        val large = "larger than the panel has room for (${most / 1048576} MB)"
                        if (told > most) return@post call.respond(HttpStatusCode.PayloadTooLarge, fail(large))
                        if (receive(call, appInstall.incoming, most) > most) return@post call.respond(HttpStatusCode.PayloadTooLarge, fail(large))
                        val offer = withContext(Dispatchers.IO) { appInstall.offer() }
                            .getOrElse { return@post call.respond(HttpStatusCode.BadRequest, fail(it.message ?: "not an APK")) }
                        background.launch { delay(AppInstall.OFFER_MS); appInstall.discard(offer.id) }
                        // free before the answer: the install may be asked for at once
                        appInstall.received(true); answered = true
                        call.respond(buildJsonObject { put("ok", true); put("offer", json.encodeToJsonElement(AppInstall.Offer.serializer(), offer)) })
                    } finally {
                        if (!answered) appInstall.received(false)
                    }
                }
                /* the install running, or the last one's outcome; null: none since OHpanel started */
                get("/api/v1/android/apk") {
                    call.respond(buildJsonObject { put("job", appInstall.job()?.let { json.encodeToJsonElement(AppInstall.Job.serializer(), it) } ?: JsonNull) })
                }
                get("/api/v1/android/apk/icon/{id}") {
                    val png = appInstall.icon(call.parameters["id"].orEmpty()) ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.respondBytes(png, ContentType.Image.PNG)
                }
                /* {"id": the offer's, "optimise": compiled ahead of time after it} */
                post("/api/v1/android/apk/install") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    appInstall.agree((body["id"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                        ?.let { return@post call.respond(HttpStatusCode.Conflict, fail(it)) }
                    val optimise = (body["optimise"] as? JsonPrimitive)?.booleanOrNull == true
                    background.launch { appInstall.run(optimise) }
                    call.respond(buildJsonObject { put("ok", true) })
                }
                post("/api/v1/android/apk/discard") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    appInstall.discard((body(call)?.get("id") as? JsonPrimitive)?.contentOrNull.orEmpty())
                    call.respond(buildJsonObject { put("ok", true) })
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
                /* a wake word of one's own: {"id": [a-z0-9_], "json": its description (ESPHome's micro .json, as text),
                   "tflite": the model, base64}; checked, kept, listened for at once if chosen. The models again, or {error} */
                post("/api/v1/voice/wake/models") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val answer = withContext(Dispatchers.IO) {
                        // the model at most, as base64, and its description
                        val max = WakeWord.MAX_MODEL_BYTES * 4 / 3 + 64 * 1024
                        val text = call.receiveStream().use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(64 * 1024)
                            while (out.size() <= max) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                            out.toByteArray()
                        }
                        if (text.size > max) return@withContext HttpStatusCode.PayloadTooLarge to fail("the .tflite: larger than 1 MB")
                        val body = runCatching { Json.parseToJsonElement(text.decodeToString()).jsonObject }.getOrNull()
                            ?: return@withContext HttpStatusCode.BadRequest to fail("bad body")
                        val id = body["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = body["json"]?.jsonPrimitive?.contentOrNull
                            ?: return@withContext HttpStatusCode.BadRequest to fail("json required")
                        val model = runCatching { android.util.Base64.decode(body["tflite"]?.jsonPrimitive?.contentOrNull.orEmpty(), android.util.Base64.DEFAULT) }
                            .getOrNull() ?: return@withContext HttpStatusCode.BadRequest to fail("tflite: not base64")
                        WakeWord.addOwn(context, id, desc, model)?.let { HttpStatusCode.BadRequest to fail(it) }
                            ?: (HttpStatusCode.OK to null)
                    }
                    answer.second?.let { return@post call.respond(answer.first, it) }
                    call.respond(WakeWord.modelsJson(context))
                }
                delete("/api/v1/voice/wake/models/{id}") {
                    if (!sameOrigin(call)) return@delete call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val problem = withContext(Dispatchers.IO) { WakeWord.deleteOwn(context, call.parameters["id"].orEmpty()) }
                    if (problem != null) return@delete call.respond(HttpStatusCode.BadRequest, fail(problem))
                    call.respond(WakeWord.modelsJson(context))
                }
                get("/api/v1/voice/wake/state") {
                    call.respond(WakeWord.stateJson())
                }
                /* Recordings to train a wake word with (WakeTraining): {"view": what the panel shows now, null: nothing is
                   recorded, "error": why the last one broke off, "sessions": those kept, the newest first, "language": the texts'} */
                get("/api/v1/voice/wake/training") {
                    val v = WakeTraining.view.value
                    val kept = withContext(Dispatchers.IO) { WakeTraining.sessions(context) }
                    call.respond(buildJsonObject {
                        put("view", if (v == null) JsonNull else buildJsonObject {
                            put("id", v.id); put("person", v.person); put("word", v.word); put("index", v.index); put("total", v.total)
                            put("phase", v.phase.name.lowercase()); put("seconds", v.seconds); put("why", v.why?.name?.lowercase())
                            v.take?.let { put("take", it.slug); put("text", it.text) }
                        })
                        put("error", WakeTraining.error)
                        put("language", TrainingTexts.language())
                        put("sessions", json.encodeToJsonElement(ListSerializer(WakeTraining.Session.serializer()), kept))
                    })
                }
                /* {"person", "word", "similar": [phrases not to wake it]}: the panel leads through it, once "Start" is touched there */
                post("/api/v1/voice/wake/training") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: return@post call.respond(HttpStatusCode.BadRequest, fail("bad body"))
                    fun text(k: String) = (body[k] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                    val similar = (body["similar"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.orEmpty()
                    val problem = withContext(Dispatchers.IO) {
                        WakeTraining.start(context, text("person"), text("word"), similar, device.name, PanelModel.detect(context).model)
                    }
                    if (problem != null) call.respond(HttpStatusCode.Conflict, fail(problem)) else call.respond(buildJsonObject { put("ok", true) })
                }
                /* {"do": "go" | "pause" | "back" | "cancel"}: as its keys on the screen */
                post("/api/v1/voice/wake/training/do") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val problem = WakeTraining.command((body(call)?.get("do") as? JsonPrimitive)?.contentOrNull.orEmpty())
                    if (problem != null) call.respond(HttpStatusCode.Conflict, fail(problem)) else call.respond(buildJsonObject { put("ok", true) })
                }
                /* this one once more, led through by the panel as above; the old one stays until the new one is good */
                post("/api/v1/voice/wake/training/{id}/{file}/again") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val problem = withContext(Dispatchers.IO) { WakeTraining.again(context, call.parameters["id"].orEmpty(), call.parameters["file"].orEmpty()) }
                    if (problem != null) call.respond(HttpStatusCode.Conflict, fail(problem)) else call.respond(buildJsonObject { put("ok", true) })
                }
                /* all of them as a ZIP, or ?id= one person's */
                get("/api/v1/voice/wake/training.zip") {
                    val id = call.request.queryParameters["id"]
                    val list = withContext(Dispatchers.IO) { if (id == null) WakeTraining.sessions(context) else listOfNotNull(WakeTraining.session(context, id)) }
                    if (list.isEmpty()) return@get call.respond(HttpStatusCode.NotFound, fail("no recordings"))
                    val name = "wake-word-" + Take.slug(device.name) + if (id == null) "" else "-" + Take.slug(list[0].person)
                    call.response.header("Content-Disposition", "attachment; filename=\"$name.zip\"")
                    call.respondOutputStream(ContentType.Application.Zip) { WakeTraining.zip(context, list, this) }
                }
                get("/api/v1/voice/wake/training/{id}/{file}") {
                    val f = withContext(Dispatchers.IO) { WakeTraining.clip(context, call.parameters["id"].orEmpty(), call.parameters["file"].orEmpty()) }
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.response.header("Cache-Control", "no-store")
                    val wav = withContext(Dispatchers.IO) { f.readBytes() }
                    // in parts where asked for: Safari plays nothing from a server that cannot
                    call.response.header("Accept-Ranges", "bytes")
                    val range = Regex("bytes=(\\d+)-(\\d*)").matchEntire(call.request.header("Range").orEmpty())?.groupValues
                    val from = range?.get(1)?.toIntOrNull() ?: 0
                    val to = minOf(range?.get(2)?.toIntOrNull() ?: Int.MAX_VALUE, wav.size - 1)
                    if (range == null || from > to) return@get call.respondBytes(wav, ContentType("audio", "wav"))
                    call.response.header("Content-Range", "bytes $from-$to/${wav.size}")
                    call.respondBytes(wav.copyOfRange(from, to + 1), ContentType("audio", "wav"), HttpStatusCode.PartialContent)
                }
                /* ?model=: how sure this wake word's model is of each: {"cutoff", "scores": {file: 0..1}} */
                get("/api/v1/voice/wake/training/{id}/scores") {
                    val id = call.parameters["id"].orEmpty()
                    val s = WakeTraining.session(context, id) ?: return@get call.respond(HttpStatusCode.NotFound, fail("no such recordings"))
                    val r = withContext(Dispatchers.Default) {
                        WakeWord.scores(context, call.request.queryParameters["model"].orEmpty(), s.clips.mapNotNull { WakeTraining.clip(context, id, it.file) })
                    } ?: return@get call.respond(HttpStatusCode.NotFound, fail("no such wake word"))
                    call.respond(buildJsonObject {
                        put("cutoff", r.first); put("scores", buildJsonObject { r.second.forEach { (f, v) -> put(f, v) } })
                    })
                }
                delete("/api/v1/voice/wake/training/{id}/{file?}") {
                    if (!sameOrigin(call)) return@delete call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val problem = withContext(Dispatchers.IO) { WakeTraining.delete(context, call.parameters["id"].orEmpty(), call.parameters["file"]) }
                    if (problem != null) call.respond(HttpStatusCode.Conflict, fail(problem)) else call.respond(buildJsonObject { put("ok", true) })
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
                        body["timer_ring_max"]?.jsonPrimitive?.intOrNull, glowDarken = body["glow_darken"]?.jsonPrimitive?.contentOrNull,
                        toneVolume = body["tone_volume"]?.jsonPrimitive?.intOrNull)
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
                   glow_darken, glow_thinking_color, glow_speaking_color}, not stored) or as set */
                post("/api/v1/voice/glow/preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val body = body(call) ?: JsonObject(emptyMap())
                    val effect = body["glow_effect"]?.jsonPrimitive?.contentOrNull
                    val color = body["glow_color"]?.jsonPrimitive?.contentOrNull
                    val thinking = body["glow_thinking_color"]?.jsonPrimitive?.contentOrNull
                    val speaking = body["glow_speaking_color"]?.jsonPrimitive?.contentOrNull
                    val darken = body["glow_darken"]?.jsonPrimitive?.contentOrNull
                    net.bruestel.ohpanel.voice.VoiceGlow.problem(effect, color, thinking, speaking, darken)
                        ?.let { return@post call.respond(HttpStatusCode.BadRequest, fail(it)) }
                    val glow = net.bruestel.ohpanel.voice.VoiceGlow.instance
                        ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, fail("not running"))
                    val set = net.bruestel.ohpanel.voice.VoiceGlow.look(context)
                    glow.preview(net.bruestel.ohpanel.voice.VoiceGlow.Companion.Look(effect ?: set.effect, color ?: set.color,
                        body["glow_state_colors"]?.jsonPrimitive?.booleanOrNull ?: set.stateColors,
                        darken ?: set.darken,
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
                /* {"tone": "short" | "genie" | "quiet" | "breath" | "sparkle" | "musicbox"}: the feedback tone played on the panel, at "volume" (0 to 100) or as set */
                post("/api/v1/voice/tone-preview") {
                    if (!sameOrigin(call)) return@post call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
                    val b = body(call)
                    val tone = b?.get("tone")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val volume = b?.get("volume")?.jsonPrimitive?.intOrNull ?: VoiceAssistant.toneVolume(context)
                    if (volume !in 0..100) return@post call.respond(HttpStatusCode.BadRequest, fail("volume: 0 to 100"))
                    if (!VoiceAssistant.previewTone(context, tone, volume)) return@post call.respond(HttpStatusCode.BadRequest, fail("tone: short, genie, quiet, breath, sparkle or musicbox"))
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
                    InstallLock.take(InstallLock.UPDATE)?.let { return@post call.respond(HttpStatusCode.Conflict, fail(it)) }
                    var installing = false
                    try {
                        val downgrade = call.request.queryParameters["downgrade"] == "1"
                        val apk = updater.incoming
                        Transfer.upload(call.request.header(HttpHeaders.ContentLength)?.toLongOrNull() ?: 0)
                        val size = try {
                            receive(call, apk, Updater.MAX_BYTES) { Transfer.received(it) }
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
                                InstallLock.release()
                            }
                        }
                        call.respond(buildJsonObject {
                            put("ok", true); put("installing", updater.describe(apk) ?: "?"); put("bytes", size)
                        })
                    } finally {
                        if (!installing) InstallLock.release()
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
        if (server == null) {   // it did not start (its port not free yet, no certificate): tried again
            if (wanted) { Log.i(TAG, "starting the servers again"); start() }
            return
        }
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
        wanted = false
        server?.stop(500, 2000)
        server = null
        ServerState.update { it.copy(running = false) }
    }

    /**
     * With or without a password: a page from elsewhere may not make the browser change
     * anything here (a form or fetch to the panel from another site). A browser names the
     * page's origin on such a request; curl and other tools send none.
     */
    private fun sameOrigin(call: RoutingCall): Boolean {
        val origin = call.request.header("Origin") ?: return true
        val host = call.request.header("Host") ?: return false
        return origin.substringAfter("://") == host
    }

    /** A change on the Spotify page: [what] with the body's texts, its answer beside "ok". */
    private suspend fun spotifyCall(call: RoutingCall, what: ((String) -> String) -> Pair<String, String>?) {
        if (!sameOrigin(call)) return call.respond(HttpStatusCode.Forbidden, fail("foreign origin"))
        val body = body(call) ?: return call.respond(HttpStatusCode.BadRequest, fail("invalid JSON"))
        val r = withContext(Dispatchers.IO) { runCatching { what { k -> (body[k] as? JsonPrimitive)?.contentOrNull.orEmpty() } } }
        r.fold({ extra -> call.respond(buildJsonObject { put("ok", true); extra?.let { put(it.first, it.second) } }) }, { e ->
            when (e) {
                is SpotifyAccounts.Refused -> call.respond(HttpStatusCode.BadRequest, fail(e.message!!))
                is java.io.IOException -> { Log.w(TAG, "spotify", e); call.respond(HttpStatusCode.BadGateway, fail("Spotify was not reached: ${e.message}")) }
                else -> throw e
            }
        })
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

    /** The request's body into [file], [progress] told as it comes; how much it was -- more than [most]: broken off there. */
    private suspend fun receive(call: RoutingCall, file: java.io.File, most: Long, progress: (Long) -> Unit = {}): Long = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        var n = 0L
        val input = call.receiveChannel()
        file.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                // nothing for a minute: whoever sends is gone (its WiFi lost)
                val r = withTimeoutOrNull(OTA_SILENCE_MS) { input.readAvailable(buf, 0, buf.size) }
                    ?: throw java.io.IOException("nothing came for ${OTA_SILENCE_MS / 1000} s")
                if (r < 0) break
                n += r
                progress(n)
                if (n > most) break
                out.write(buf, 0, r)
            }
        }
        n
    }

    private fun fail(error: String) = buildJsonObject { put("ok", false); put("error", error) }

    private suspend fun body(call: RoutingCall): JsonObject? = runCatching {
        // no more than a backup with a background picture needs: it is held in memory
        val packet = call.receiveChannel().readRemaining(MAX_BODY + 1)
        if (packet.remaining > MAX_BODY) { packet.close(); return null }
        Json.parseToJsonElement(packet.readByteArray().decodeToString()).jsonObject
    }.getOrNull()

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

    /** GET /api/v1/openhab/options: the item from openHAB with its members and "ohpanel" metadata, put as the ESP32 does. */
    private fun itemOptions(item: String): JsonObject {
        val cfg = openhabConfig.cfg()
        if (!cfg.configured || !net.bruestel.ohpanel.openhab.OpenhabClient.validName(item))
            return buildJsonObject { put("known", false); put("options", JsonArray(emptyList())); put("members", JsonArray(emptyList())) }
        val r = net.bruestel.ohpanel.openhab.OpenhabHttp.get(cfg, "/rest/items/$item?recursive=true&metadata=ohpanel", 15_000, 1024 * 1024)
        val o = if (r.status == 200) runCatching { json.parseToJsonElement(r.body) as? JsonObject }.getOrNull() else null
        fun str(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun obj(x: JsonObject?, k: String) = x?.get(k) as? JsonObject
        fun metadata(x: JsonObject?): JsonObject = buildJsonObject {
            obj(x, "metadata")?.forEach { (ns, v) ->
                val m = v as? JsonObject ?: return@forEach
                put(ns, buildJsonObject {
                    put("value", str(m, "value"))
                    put("config", buildJsonObject {
                        obj(m, "config")?.forEach { (k, cv) ->
                            put(k, (cv as? JsonPrimitive)?.takeIf { it.isString }?.content ?: cv.toString())
                        }
                    })
                })
            }
        }
        return buildJsonObject {
            put("known", o != null)
            if (o == null) { put("options", JsonArray(emptyList())); put("members", JsonArray(emptyList())); return@buildJsonObject }
            str(o, "label").takeIf { it.isNotEmpty() }?.let { put("label", it) }
            str(o, "category").takeIf { it.isNotEmpty() }?.let { put("category", it) }
            val sd = obj(o, "stateDescription")
            for ((from, to) in listOf("minimum" to "min", "maximum" to "max", "step" to "step"))
                (sd?.get(from) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { put(to, it) }
            // its command options, else its state options; for a station catalogue what the "stations" say of a key
            val commands = (obj(o, "commandDescription")?.get("commandOptions") as? JsonArray)?.takeIf { it.isNotEmpty() }
            val list = commands ?: (sd?.get("options") as? JsonArray)
            val conf = obj(obj(obj(o, "metadata"), "ohpanel"), "config")
            val stations = when (val v = conf?.get("stations")) {
                is JsonObject -> v
                is JsonPrimitive -> if (v.isString) runCatching { json.parseToJsonElement(v.content) as? JsonObject }.getOrNull() else null
                else -> null
            }
            put("options", JsonArray(list.orEmpty().mapNotNull { e ->
                val opt = e as? JsonObject ?: return@mapNotNull null
                val value = str(opt, if (commands != null) "command" else "value")
                if (value.isEmpty()) return@mapNotNull null
                val label = str(opt, "label").ifEmpty { value }
                val st = obj(stations, label)
                buildJsonObject {
                    put("value", value); put("label", label)
                    str(st, "icon").takeIf { it.isNotEmpty() }?.let { put("icon", it) }
                    str(st, "logo").takeIf { it.isNotEmpty() }?.let { put("image", it) }
                    str(st, "short").takeIf { it.isNotEmpty() }?.let { put("short", it) }
                    str(st, "name").takeIf { it.isNotEmpty() }?.let { put("name", it) }
                }
            }))
            put("members", JsonArray((o["members"] as? JsonArray).orEmpty().mapNotNull { e ->
                val m = e as? JsonObject ?: return@mapNotNull null
                buildJsonObject {
                    put("name", str(m, "name")); put("label", str(m, "label")); put("type", str(m, "type"))
                    str(m, "category").takeIf { it.isNotEmpty() }?.let { put("category", it) }
                    put("metadata", metadata(m))
                }
            }))
            put("metadata", metadata(o))
        }
    }

    /** The screen's size in px, as the preview draws it (Preview.Session). */
    private fun screenSize(): Pair<Int, Int> {
        val dm = Orientation.screen(context)
        return dm.widthPixels to dm.heightPixels
    }

    /** A file of the design in the APK (CopyDesign), as it is. */
    private suspend fun io.ktor.server.routing.RoutingContext.serveDesign(asset: String, cache: String) {
        val bytes = runCatching { context.assets.open(asset).use { it.readBytes() } }.getOrNull()
            ?: return call.respond(HttpStatusCode.NotFound)
        call.response.header("Cache-Control", cache)
        call.respondBytes(bytes, ContentType.defaultForFilePath(asset))
    }

    /** A panel configuration's version: its content's hash, quoted (an ETag). */
    private fun etagOf(cfg: JsonElement): String {
        val md = java.security.MessageDigest.getInstance("SHA-1").digest(cfg.toString().toByteArray())
        return "\"" + md.take(10).joinToString("") { "%02x".format(it) } + "\""
    }

    private fun readAsset(name: String): ByteArray? = try {
        context.assets.open("www/$name").use { it.readBytes() }
    } catch (_: FileNotFoundException) {
        null
    }
}

