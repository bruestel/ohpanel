package net.bruestel.ohpanel.openhab

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * openHAB's items as the ESP32 firmware follows them (its appoh Client): two connections, two tasks. The stream task
 * holds the long-lived /rest/events/states connection and does nothing but read it -- the snapshot after subscribing,
 * then each change; the worker sends everything else (the subscription, commands, state updates) on short requests of
 * its own, one after the other, over a kept connection. A command therefore never waits behind a busy stream, and the
 * stream never stops reading to wait for a request.
 *
 * Who needs which items says so with [want] (by an owner's name: each owner's set replaces its last); the
 * subscription is all of them. The states that came are kept ([states]) and handed to [listen]ers as they come.
 */
class OpenhabClient(private val config: OpenhabConfig, private val scope: CoroutineScope) {
    companion object {
        private const val TAG = "OHpanel.Openhab"
        private const val BACKOFF_MIN_MS = 1_000L
        private const val BACKOFF_MAX_MS = 30_000L
        private const val IDLE_CHECK_MS = 5 * 60_000L
        private const val SUBSCRIBE_RETRY_MS = 5_000L

        /** The one the service started (the panel's own screen asks it); null before. */
        @Volatile var instance: OpenhabClient? = null
            private set

        /** openHAB only takes these in an item name, and the name becomes part of a path: anything else is refused. */
        fun validName(name: String) = name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }
    }

    @Serializable
    data class Status(
        val url: String,
        /** the state stream is open (openHAB said "ready") */
        val connected: Boolean,
        @SerialName("last_error") val lastError: String? = null,
        val version: String? = null,
        /** items subscribed, and of them those whose state came */
        val subscribed: Int = 0,
        val received: Int = 0,
        val reconnects: Int = 0,
        /** over https: the TLS session of the requests */
        val tls: OpenhabTransport.Tls? = null,
        /** the HTTP version openHAB speaks with the panel: "HTTP/2" (over https, all on one connection) or "HTTP/1.1" */
        val http: String? = null,
    )

    private sealed class Job {
        data class Subscribe(val again: Boolean = false) : Job()
        data class Send(val item: String, val value: String, val update: Boolean, val secret: Boolean = false) : Job()
    }

    private val lock = Any()
    private val wanted = HashMap<String, Set<String>>()
    private var sent = emptyList<String>()      // what was last subscribed (sorted)
    private var taken = emptyList<String>()     // ... what of it openHAB took, on the stream takenOn
    private var takenOn: String? = null
    @Volatile private var connId: String? = null
    @Volatile private var subscribed = false
    @Volatile private var lastError: String? = null
    @Volatile private var version: String? = null
    @Volatile private var streamCall: Call? = null
    private val reconnects = AtomicInteger()
    private val generation = AtomicInteger()
    private val cache = ConcurrentHashMap<String, ItemState>()
    private val listeners = CopyOnWriteArrayList<(String, ItemState) -> Unit>()
    private val jobs = Channel<Job>(64)
    private val kick = Channel<Unit>(Channel.CONFLATED)

    fun states(): Map<String, ItemState> = HashMap(cache)
    fun state(item: String): ItemState? = cache[item]
    fun listen(l: (item: String, state: ItemState) -> Unit) { listeners += l }

    /** Told each time the stream is open anew (before the states of the subscription come again). */
    fun onConnected(l: () -> Unit) { connectedListeners += l }
    private val connectedListeners = CopyOnWriteArrayList<() -> Unit>()
    fun subscribedItems(): List<String> = synchronized(lock) { sent }

    fun status(): Status {
        val cfg = config.cfg()
        if (!cfg.configured) return Status("", false)
        val items = synchronized(lock) { sent }
        return Status(cfg.url, connId != null, lastError, version, items.size, items.count { cache.containsKey(it) },
            reconnects.get(), if (cfg.url.startsWith("https:")) Transports.of(cfg).tls() else null,
            Transports.of(cfg).http.ifEmpty { null })
    }

    /** The items `owner` needs now (empty: none); what is not a valid item name is left out. */
    fun want(owner: String, items: Collection<String>) {
        val valid = items.filter { validName(it) }.toSet()
        synchronized(lock) { if (valid.isEmpty()) wanted.remove(owner) else wanted[owner] = valid }
        jobs.trySend(Job.Subscribe())
    }

    /** A command to the devices behind `item` (POST /rest/items/<item>). */
    fun command(item: String, value: String): Boolean = validName(item) && jobs.trySend(Job.Send(item, value, false)).isSuccess

    /** A command whose value is not written to the log (a keypad's code, as the ESP32's secret_command). */
    fun secretCommand(item: String, value: String): Boolean = validName(item) && jobs.trySend(Job.Send(item, value, false, secret = true)).isSuccess

    /** A state update of `item` alone, no device told (PUT .../state): what a sensor reports. */
    fun update(item: String, value: String): Boolean = validName(item) && jobs.trySend(Job.Send(item, value, true)).isSuccess

    /** After the settings changed: the states of the openHAB before forgotten, the stream opened anew, now. */
    fun reconfigure() {
        cache.clear()
        lastError = null
        reconnect()
    }

    /** The stream dropped and opened anew, now. */
    private fun reconnect() {
        generation.incrementAndGet()
        streamCall?.cancel()
        kick.trySend(Unit)
    }

    fun start() {
        instance = this
        // not while OHpanel compiles itself after an update (its start screen shows it): the CPU left to that
        scope.launch(Dispatchers.IO) { net.bruestel.ohpanel.system.SelfCompile.awaitClear(); streamLoop() }
        scope.launch(Dispatchers.IO) { workerLoop() }
    }

    private fun fail(e: String) {
        if (lastError != e) Log.w(TAG, e)
        lastError = e
    }

    // ---- the stream

    private suspend fun streamLoop() {
        var backoff = BACKOFF_MIN_MS
        while (true) {
            val cfg = config.cfg()
            if (!cfg.configured) {
                lastError = null
                version = null
                kick.receive()
                continue
            }
            val gen = generation.get()
            if (runStream(cfg, gen)) backoff = BACKOFF_MIN_MS
            if (gen != generation.get()) {   // a reconfigure: a deliberate restart, not a failure to back off from
                backoff = BACKOFF_MIN_MS
                continue
            }
            reconnects.incrementAndGet()
            Log.i(TAG, "stream: reconnecting in ${backoff / 1000} s")
            withTimeoutOrNull(backoff) { kick.receive() }
            backoff = minOf(backoff * 2, BACKOFF_MAX_MS)
        }
    }

    /** One stream connection, read until it ends; whether states (or "ready") came on it. */
    private fun runStream(cfg: OpenhabConfig.Cfg, gen: Int): Boolean {
        // openHAB's root document first: its version, and a clear error where the address or the token is wrong
        val root = OpenhabHttp.get(cfg, "/rest/", 5000, 16 * 1024)
        when {
            root.status == 401 -> { fail("the token was rejected"); return false }
            root.status == 0 -> { fail(root.error ?: "not reachable"); return false }
            root.status != 200 -> { fail("unexpected answer from openHAB (HTTP ${root.status})"); return false }
        }
        version = OpenhabHttp.json(root.body)?.let { d ->
            (d["runtimeInfo"] as? JsonObject)?.let { OpenhabHttp.str(it, "version") }
        }?.ifEmpty { null }

        val t = Transports.of(cfg)
        val req = Request.Builder().url(cfg.url + "/rest/events/states")
            .header("Accept", "text/event-stream")
            .header("X-OpenHAB-Source", net.bruestel.ohpanel.openhab.OpenhabHttp.source)
            .apply { if (cfg.token.isNotEmpty()) header("Authorization", "Bearer ${cfg.token}") }
            .tag(OpenhabTransport.CallInfo::class.java, OpenhabTransport.CallInfo())
            .build()
        var got = false
        val call = t.stream.newCall(req)
        streamCall = call
        if (gen != generation.get()) return false
        try {
            call.execute().use { r ->
                if (r.code == 401 || r.code == 403) { fail("openHAB refused the stream (HTTP ${r.code}): check the token"); return false }
                if (r.code != 200) { fail("openHAB stream failed (HTTP ${r.code})"); return false }
                val parser = StateEvents(
                    onState = { item, s ->
                        got = true
                        cache[item] = s
                        listeners.forEach { l -> runCatching { l(item, s) }.onFailure { Log.w(TAG, "a listener of $item failed", it) } }
                    },
                    onEvent = { event, data ->
                        if (event == "ready") {
                            got = true
                            connId = data.trim()
                            subscribed = false
                            lastError = null
                            Log.i(TAG, "stream open (openHAB ${version ?: "?"}${if (cfg.url.startsWith("https:")) ", " + t.tls().protocol else ""})")
                            connectedListeners.forEach { l -> runCatching { l() }.onFailure { Log.w(TAG, "a connection listener failed", it) } }
                            jobs.trySend(Job.Subscribe())
                        }
                    },
                )
                val source = r.body!!.source()
                var bad = 0
                while (gen == generation.get()) {
                    val line = source.readUtf8Line() ?: run { fail("openHAB closed the stream"); null } ?: break
                    parser.line(line)
                    if (parser.badEvents != bad) {
                        bad = parser.badEvents
                        Log.w(TAG, "an unreadable state event on the stream")
                    }
                }
            }
        } catch (e: SocketTimeoutException) {
            fail("stream silent for ${OpenhabTransport.SILENCE_MS / 1000} s, reconnecting")
        } catch (e: IOException) {
            if (gen == generation.get()) fail("the stream broke off (${e.message ?: e.javaClass.simpleName})")
        } finally {
            streamCall = null
            connId = null
            subscribed = false
        }
        return got
    }

    // ---- the worker

    private suspend fun workerLoop() {
        while (true) {
            val job = withTimeoutOrNull(untilRenew()) { jobs.receive() }
            val cfg = config.cfg()
            if (job == null) { renewSession(cfg); continue }
            if (!cfg.configured) continue
            when (job) {
                is Job.Subscribe -> subscribe(cfg, job.again)
                is Job.Send -> send(cfg, job)
            }
        }
    }

    /** `again`: sent even when the set is the one subscribed (renewSession wants the request); otherwise the same
     *  set again changes nothing but costs a snapshot of every item. */
    private fun subscribe(cfg: OpenhabConfig.Cfg, again: Boolean) {
        val id = connId
        val items = synchronized(lock) {
            val all = wanted.values.flatten().toSortedSet().toList()
            if (!again && subscribed && id == takenOn && all == taken) return
            sent = all
            all
        }
        if (id == null) return   // no stream: its "ready" subscribes
        val body = JsonArray(items.map { JsonPrimitive(it) }).toString()
        // application/json: openHAB 5.1 answers text/plain with a 500
        val r = OpenhabHttp.send(cfg, "POST", "/rest/events/states/$id", "application/json", body)
        when (r.status) {
            200 -> {
                Log.i(TAG, "subscribed to ${items.size} items")
                synchronized(lock) {
                    if (connId == id) subscribed = true
                    if (lastError?.startsWith("subscribing failed") == true) lastError = null
                    taken = items
                    takenOn = id
                }
            }
            404 -> {   // the connection id is gone: openHAB restarted under us
                fail("openHAB no longer knows the stream, reconnecting")
                reconnect()
            }
            0 -> { fail("subscribing failed: ${r.error}"); subscribeLater(id) }
            else -> { fail("subscribing failed (HTTP ${r.status})"); subscribeLater(id) }
        }
    }

    /** Again in a moment, while the stream is the same: it stays open without a subscription, and brings no states
     *  (openHAB still starting answers 5xx, or not in time). */
    private fun subscribeLater(id: String) {
        scope.launch(Dispatchers.IO) {
            delay(SUBSCRIBE_RETRY_MS)
            if (connId == id) jobs.send(Job.Subscribe())
        }
    }

    private fun send(cfg: OpenhabConfig.Cfg, job: Job.Send) {
        val r = if (job.update) OpenhabHttp.send(cfg, "PUT", "/rest/items/${job.item}/state", "text/plain", job.value)
            else OpenhabHttp.send(cfg, "POST", "/rest/items/${job.item}", "text/plain", job.value)
        val what = if (job.update) "state" else "command"
        if (r.status == 200 || r.status == 202) {
            Log.i(TAG, "$what ${job.item} -> ${if (job.secret) "(not logged)" else job.value}")
            return
        }
        val why = when (r.status) {
            0 -> r.error ?: "not reachable"
            400 -> "openHAB rejected the value"
            401, 403 -> "the token may not (HTTP ${r.status})"
            404 -> "no such item"
            else -> "unexpected answer (HTTP ${r.status})"
        }
        fail("$what ${job.item} -> ${if (job.secret) "(not logged)" else job.value} failed: $why")
    }

    /** How long until the TLS session is due to be made anew (at most a few minutes: settings may change). */
    private fun untilRenew(): Long {
        val cfg = config.cfg()
        if (!cfg.url.startsWith("https:")) return IDLE_CHECK_MS
        val t = Transports.of(cfg)
        if (t.sessionMadeAt == 0L) return IDLE_CHECK_MS
        return (t.sessionMadeAt + t.renewAfterMs - System.currentTimeMillis()).coerceIn(1_000L, IDLE_CHECK_MS)
    }

    /**
     * The server forgets a session a while after its full handshake, however often it was resumed since: made anew
     * before, while nothing waits on it -- by subscribing again, which changes nothing -- so a command seldom pays for
     * the full handshake.
     */
    private fun renewSession(cfg: OpenhabConfig.Cfg) {
        if (!cfg.url.startsWith("https:") || connId == null) return
        val t = Transports.of(cfg)
        if (t.sessionMadeAt == 0L || System.currentTimeMillis() - t.sessionMadeAt < t.renewAfterMs) return
        Log.i(TAG, "renewing the TLS session (${(System.currentTimeMillis() - t.sessionMadeAt) / 1000} s old)")
        Transports.renew(cfg)
        subscribe(cfg, again = true)
    }
}
