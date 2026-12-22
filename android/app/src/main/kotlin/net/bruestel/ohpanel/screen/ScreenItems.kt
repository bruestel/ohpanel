package net.bruestel.ohpanel.screen

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.bruestel.ohpanel.openhab.ItemState
import net.bruestel.ohpanel.openhab.OpenhabClient
import net.bruestel.ohpanel.relay.Relays

/**
 * What the panel's own screen shows of openHAB: the states of the items its configuration names (subscribed as
 * "screen"), kept as Compose state, a state of its own each (ItemStates) -- a change draws only what shows that
 * item -- and the commands its touches send.
 * The service starts it with its openHAB connection and the relays.
 */
object ScreenItems {
    private const val OWNER = "screen"
    /** a picture's source: the state of an item, "ITEM name#which one" */
    const val ITEM = "ohpanel-item:"
    private val main = Handler(Looper.getMainLooper())

    /** item -> its state, as openHAB last said */
    val states = ItemStates()
    /** the relays (Gen2): on or not, 1 and 2; empty on a panel without */
    val relays = mutableStateOf<List<Boolean>>(emptyList())
    /** whether the panel has relays (the Gen2): without, home's buttons act on their items only -- by the relays the
     *  panel has, not their state (which comes a moment after the start) */
    val hasRelays: Boolean get() = (relaySwitch?.count ?: 0) > 0
    /** how many relays the panel has */
    val relayCount: Int get() = relaySwitch?.count ?: 0

    /** an item as openHAB describes it: its label, its category (its icon in openHAB), its type */
    data class Info(val label: String, val category: String, val type: String)

    /** a group's member, with its metadata in a namespace (value, config) */
    data class Member(val name: String, val label: String, val category: String, val type: String,
                      val metaValue: String?, val meta: Map<String, String>,
                      /** its state description's minimum and maximum (a lamp's colour temperature) */
                      val min: Double? = null, val max: Double? = null, val step: Double? = null)

    /** item -> what openHAB says of it (asked as the panel starts, and as a page opens when older than a minute) */
    val info = mutableStateMapOf<String, Info>()
    /** "group|namespace" -> its members, as openHAB listed them when its page opened */
    val groups = mutableStateMapOf<String, List<Member>>()
    @Volatile private var infoAt = 0L
    @Volatile private var openhabConfig: net.bruestel.ohpanel.openhab.OpenhabConfig? = null
    @Volatile private var configured: Set<String> = emptySet()
    private val extra = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    /** What the panel's own pages ask of the service: its state (the info page), its screen's settings, a restart. */
    interface Panel {
        fun info(): net.bruestel.ohpanel.system.Info
        fun screenNumber(key: String): Int
        fun setScreenNumber(key: String, value: Int)
        fun restart()
        /** the screen on, as a touch (a notification that wakes it) */
        fun wake()
        /** a notification's tone (display.sound.notifications: info, warning, alert) */
        fun notifyTone(level: String)
    }
    @Volatile var panel: Panel? = null

    /** The screen was off (MainActivity), counted each time it is on again: what a page does as it opens is done anew. */
    val woken = androidx.compose.runtime.mutableIntStateOf(0)
    @Volatile var dark = false

    private val lastSeen = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val changed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether [item]'s state is the one it had when first seen: from before the panel started, nobody asks now. */
    fun fromBefore(item: String): Boolean = item !in changed

    /** A page openHAB asked for (display.open_page), at [at] (elapsedRealtime). */
    class Asked(val id: String, val at: Long)
    /**
     * Kept here as it came, until the screen opens it: another panel sharing the item sets it back to NULL before
     * this one, woken for it, has drawn anything.
     */
    val asked = mutableStateOf<Asked?>(null)

    private fun openItem() = Format.str(Format.obj(Format.obj(net.bruestel.ohpanel.panel.PanelConfig.current.value, "display"), "open_page"), "item")

    /** A page asked for while the panel was away: too late now, and in the way of the same one asked for again. */
    private fun dropOld(item: String, st: ItemState) {
        if (item == openItem() && !st.undefined && st.state.isNotEmpty() && st.state != "NULL") update(item, "NULL")
    }

    /** Whether [id] is a page the panel has. */
    private fun hasPage(id: String): Boolean = id == "home" || id in Ctx.BUILT_IN ||
        Format.arr(net.bruestel.ohpanel.panel.PanelConfig.current.value, "pages")
            ?.any { Format.str(it as? JsonObject, "id") == id } == true

    /**
     * A notification that wakes the screen, a page openHAB opens: the screen on here, not where they are drawn --
     * nothing is composed while the screen is off.
     */
    private fun wakeFor(item: String, st: ItemState) {
        val display = Format.obj(net.bruestel.ohpanel.panel.PanelConfig.current.value, "display")
        if (st.undefined || st.state.isEmpty() || st.state == "NULL") return
        val notes = Format.obj(display, "notifications")
        val wake = when (item) {
            openItem() -> hasPage(st.state).also { if (it) main.post { asked.value = Asked(st.state, android.os.SystemClock.elapsedRealtime()) } }
            Format.str(notes, "item") -> noteWakes(parseNote(st.state).level, notes)
            else -> false
        }
        if (wake) panel?.wake()
    }

    @Volatile private var client: OpenhabClient? = null
    @Volatile private var relaySwitch: Relays? = null
    @Volatile private var wanted: Set<String> = emptySet()

    @Volatile private var sound: net.bruestel.ohpanel.sound.SoundConfig? = null

    /** When the screen was touched last (any touch): what can wait waits while it is used (PreviewStore). */
    @Volatile var touchedAt = 0L

    /** A touch that acts: its tone (display.sound.touch), off the main thread. */
    fun touched() { sound?.let { s -> touchTone.execute { runCatching { s.touch() } } } }
    private val touchTone = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); r.run() }, "ohpanel-touch")
    }

    fun start(openhab: OpenhabClient, relays: Relays?, sound: net.bruestel.ohpanel.sound.SoundConfig,
              config: net.bruestel.ohpanel.openhab.OpenhabConfig) {
        this.sound = sound
        openhabConfig = config
        openhab.onConnected { askInfo(0) }
        client = openhab
        relaySwitch = relays
        openhab.listen { name, st ->
            if (name in wanted) {
                val before = lastSeen.put(name, st.state)
                if (before != null && before != st.state) { changed += name; wakeFor(name, st) }
                else if (before == null) main.post { dropOld(name, st) }
                main.post { states.came(name, st) }
            }
        }
        relays?.let { r -> r.listen { st -> main.post { this.relays.value = st.relays } }; main.post { this.relays.value = r.state().relays } }
        if (wanted.isNotEmpty()) follow(wanted)
    }

    /** The configuration's items: subscribed, their states known so far taken at once. */
    fun follow(config: JsonObject) { configured = itemsOf(config); follow(configured + extra.values.flatten()) }

    private fun follow(items: Set<String>) {
        wanted = items
        val c = client ?: return
        c.want(OWNER, items)
        val now = c.states()
        main.post {
            states.retainAll(items)
            for (i in items) now[i]?.let { states[i] = it }
        }
    }

    /** Another openHAB: what the one before said is gone (its items may not be there). */
    fun forgetStates() { lastSeen.clear(); changed.clear(); main.post { states.retainAll(emptySet()) } }

    fun command(item: String, value: String) { client?.command(item, value) }

    /** A state update of an item alone (an open_page item set back to NULL once its page is open). */
    fun update(item: String, value: String) { client?.update(item, value) }

    /** A command whose value stays out of the log (a keypad's code). */
    fun secretCommand(item: String, value: String) { client?.secretCommand(item, value) }

    /** The items' labels, categories and types from openHAB, when what is known is older than [maxAgeS]. */
    fun askInfo(maxAgeS: Int) {
        val cfg = openhabConfig?.cfg() ?: return
        if (!cfg.configured || System.currentTimeMillis() - infoAt < maxAgeS * 1000L) return
        infoAt = System.currentTimeMillis()
        Thread {
            val r = net.bruestel.ohpanel.openhab.OpenhabHttp.get(cfg, "/rest/items?recursive=false&metadata=&fields=name,label,category,type", 15_000, 2 * 1024 * 1024)
            val arr = runCatching { json.parseToJsonElement(r.body) as? JsonArray }.getOrNull() ?: run { infoAt = 0; return@Thread }
            val all = arr.mapNotNull { e -> (e as? JsonObject)?.let { o ->
                Format.str(o, "name") to Info(Format.str(o, "label"), Format.str(o, "category"), Format.str(o, "type")) } }.toMap()
            main.post { info.putAll(all) }
        }.start()
    }

    /** "item|namespace" -> the item with its metadata there (a cover's look: style, presets ...) */
    val metas = mutableStateMapOf<String, Member>()

    /** An item's metadata in [namespace], asked anew (openHAB tells nobody when it changes). */
    fun askMeta(item: String, namespace: String) {
        val cfg = openhabConfig?.cfg() ?: return
        if (!cfg.configured || !OpenhabClient.validName(item)) return
        Thread {
            val ns = java.net.URLEncoder.encode(namespace.ifEmpty { "none" }, "UTF-8")
            val r = net.bruestel.ohpanel.openhab.OpenhabHttp.get(cfg, "/rest/items/$item?recursive=false&metadata=$ns", 10_000, 256 * 1024)
            val m = runCatching { json.parseToJsonElement(r.body) as? JsonObject }.getOrNull() ?: return@Thread
            val md = Format.obj(Format.obj(m, "metadata"), namespace)
            val sd = Format.obj(m, "stateDescription")
            val member = Member(item, Format.str(m, "label"), Format.str(m, "category"), Format.str(m, "type"),
                md?.let { Format.str(it, "value") },
                Format.obj(md, "config")?.mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() }.orEmpty(),
                Format.num(sd, "minimum"), Format.num(sd, "maximum"), Format.num(sd, "step")?.takeIf { it > 0 })
            main.post { metas["$item|$namespace"] = member }
        }.start()
    }

    /** A group's members (with their metadata in [namespace]), asked anew; their states followed. */
    fun askGroup(group: String, namespace: String) {
        val cfg = openhabConfig?.cfg() ?: return
        if (!cfg.configured || !OpenhabClient.validName(group)) return
        Thread {
            val ns = if (namespace.isEmpty()) "" else "&metadata=" + java.net.URLEncoder.encode(namespace, "UTF-8")
            val r = net.bruestel.ohpanel.openhab.OpenhabHttp.get(cfg, "/rest/items/$group?recursive=true${ns}", 15_000, 1024 * 1024)
            val o = runCatching { json.parseToJsonElement(r.body) as? JsonObject }.getOrNull() ?: return@Thread
            val members = (o["members"] as? JsonArray)?.mapNotNull { e -> (e as? JsonObject)?.let { m ->
                val md = Format.obj(Format.obj(m, "metadata"), namespace)
                // (a group of switches as what it is a group of, as the ESP32 has it)
                val type = Format.str(m, "type").let { if (it == "Group") Format.str(m, "groupType") else it }
                Member(Format.str(m, "name"), Format.str(m, "label"), Format.str(m, "category"), type,
                    md?.let { Format.str(it, "value") },
                    Format.obj(md, "config")?.mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() }.orEmpty())
            } }.orEmpty().sortedBy { it.label.lowercase() }
            extra["$group|$namespace"] = members.map { it.name }.toSet()
            follow(configured + extra.values.flatten())
            main.post { groups["$group|$namespace"] = members }
        }.start()
    }

    /**
     * An option of an item (appoh::Option): what to send ([value], its command option's command or its state option's
     * value) and its [label] -- for a station catalogue the station's key --, with what the item's "ohpanel" metadata,
     * "stations", says of that key: its name, its short name (a tile's), its icon, its logo's code.
     */
    data class Option(val value: String, val label: String, val name: String = "", val short: String = "",
                      val icon: String = "", val logo: String = "")

    /** item -> its options (its command options, else its state options), as openHAB last listed them */
    val options = mutableStateMapOf<String, List<Option>>()

    /**
     * An item's options asked anew (openHAB tells nobody when options or metadata change, so a page showing them asks
     * each time it opens); what is known stays meanwhile, and is replaced only when it differs (no redraw for nothing).
     */
    fun askOptions(item: String) {
        val cfg = openhabConfig?.cfg() ?: return
        if (!cfg.configured || !OpenhabClient.validName(item)) return
        Thread {
            val r = net.bruestel.ohpanel.openhab.OpenhabHttp.get(cfg, "/rest/items/$item?recursive=false&metadata=ohpanel", 15_000, 1024 * 1024)
            if (r.status != 200) return@Thread
            val o = runCatching { json.parseToJsonElement(r.body) as? JsonObject }.getOrNull() ?: return@Thread
            val commands = (Format.obj(o, "commandDescription")?.get("commandOptions") as? JsonArray)?.takeIf { it.isNotEmpty() }
            val list = commands ?: (Format.obj(o, "stateDescription")?.get("options") as? JsonArray)
            // the "stations": a JSON object -- as a string (an .items file), or an object (YAML in the Main UI)
            val conf = Format.obj(Format.obj(Format.obj(o, "metadata"), "ohpanel"), "config")
            val stations = when (val v = conf?.get("stations")) {
                is JsonObject -> v
                is JsonPrimitive -> if (v.isString) runCatching { json.parseToJsonElement(v.content) as? JsonObject }.getOrNull() else null
                else -> null
            }
            val out = list?.mapNotNull { e ->
                val opt = e as? JsonObject ?: return@mapNotNull null
                val value = Format.str(opt, if (commands != null) "command" else "value")
                if (value.isEmpty()) return@mapNotNull null
                val label = Format.str(opt, "label").ifEmpty { value }
                val s = Format.obj(stations, label)
                Option(value, label, Format.str(s, "name"), Format.str(s, "short"), Format.str(s, "icon"), Format.str(s, "logo"))
            }.orEmpty()
            main.post { if (options[item] != out) options[item] = out }
        }.start()
    }

    private val plainHttp by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /**
     * A picture's bytes (a speaker's cover): a path on the openHAB server ("/...") or an address on it fetched with the
     * panel's token, any other http(s) address without; a "data:" address decoded. Null when it did not come or is
     * larger than [maxBytes]. Blocks: call it off the main thread.
     */
    fun pictureBytes(source: String, maxBytes: Int = 8 * 1024 * 1024): ByteArray? = runCatching {
        // an Image item's, too large for the event stream: its state asked for, a data: address
        if (source.startsWith(ITEM)) {
            val b = pictureBytes("/rest/items/" + source.removePrefix(ITEM).substringBefore('#') + "/state", maxBytes) ?: return null
            val data = b.size > 5 && String(b, 0, 5, Charsets.ISO_8859_1) == "data:"
            return if (data) pictureBytes(String(b, Charsets.ISO_8859_1), maxBytes) else b
        }
        if (source.startsWith("data:")) {
            val comma = source.indexOf(',').takeIf { it > 0 } ?: return null
            val body = source.substring(comma + 1)
            return if (source.substring(0, comma).endsWith(";base64")) android.util.Base64.decode(body, android.util.Base64.DEFAULT)
                else java.net.URLDecoder.decode(body, "UTF-8").toByteArray(Charsets.ISO_8859_1)
        }
        val cfg = openhabConfig?.cfg()?.takeIf { it.configured }
        val base = cfg?.url?.trimEnd('/')
        val own = base != null && (source.startsWith("/") || source.startsWith("$base/"))
        val url = if (source.startsWith("/")) (base ?: return null) + source else source
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val req = okhttp3.Request.Builder().url(url).header("X-OpenHAB-Source", net.bruestel.ohpanel.openhab.OpenhabHttp.source)
            .apply { if (own && cfg!!.token.isNotEmpty()) header("Authorization", "Bearer ${cfg.token}") }.build()
        val client = if (own) net.bruestel.ohpanel.openhab.Transports.of(cfg!!).client.newBuilder()
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build() else plainHttp
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val body = r.body ?: return null
            if (body.contentLength() > maxBytes) return null
            body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) return null
                }
                out.toByteArray()
            }
        }
    }.getOrNull()

    /** Relay n (1, 2) switched; false where there is none. */
    /**
     * A relay button's state as a press asks for it (index 0, 1), shown at once until the relay or its item says so
     * (or EXPECT_MS have passed without: what it is shows again); null: none asked for.
     */
    val expected = List(2) { mutableStateOf<Boolean?>(null) }
    const val EXPECT_MS = 3000L

    fun relay(n: Int, on: Boolean): Boolean = relaySwitch?.let { it.set(n, on) == null } ?: false

    /** Every "item" the configuration names, anywhere in it (as the ESP32's panel_config items()). */
    fun itemsOf(config: JsonObject): Set<String> {
        val out = HashSet<String>()
        fun walk(e: JsonElement?) {
            when (e) {
                is JsonObject -> for ((k, v) in e) {
                    if (k == "item" && v is JsonPrimitive && v.isString && OpenhabClient.validName(v.content)) out += v.content
                    else walk(v)
                }
                is JsonArray -> e.forEach { walk(it) }
                else -> {}
            }
        }
        walk(config["home"]); walk(config["pages"])
        (config["display"] as? JsonObject)?.let { d -> for (k in listOf("open_page", "current_page", "notifications", "start_page")) walk(d[k]) }
        return out
    }
}

/**
 * The items' states, each a Compose state of its own: what reads one is composed anew when that one changes. A
 * state map (mutableStateMapOf) is followed as a whole -- any item's change composed anew all that read any (the
 * three pages kept composed, 10 ms a frame on the first generation while a swipe met a change). Main thread only.
 */
class ItemStates {
    private val each = HashMap<String, androidx.compose.runtime.MutableState<ItemState?>>()
    private fun of(item: String) = each.getOrPut(item) { androidx.compose.runtime.mutableStateOf(null) }
    operator fun get(item: String): ItemState? = of(item).value
    operator fun set(item: String, state: ItemState) { of(item).value = state }
    /** those not among [items] forgotten (their readers see none) */
    fun retainAll(items: Set<String>) { for ((k, v) in each) if (k !in items) v.value = null }

    private val counts = HashMap<String, androidx.compose.runtime.MutableIntState>()
    /** how often a state of [item] came, the same one again too (a list asked for anew, a picture of the same size) */
    fun count(item: String): Int = counts.getOrPut(item) { androidx.compose.runtime.mutableIntStateOf(0) }.intValue
    /** a state openHAB sent */
    fun came(item: String, state: ItemState) {
        set(item, state)
        counts.getOrPut(item) { androidx.compose.runtime.mutableIntStateOf(0) }.let { it.intValue = it.intValue + 1 }
    }
}
