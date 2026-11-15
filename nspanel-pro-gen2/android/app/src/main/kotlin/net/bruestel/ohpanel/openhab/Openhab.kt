package net.bruestel.ohpanel.openhab

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.bruestel.ohpanel.net.MdnsAnnouncer
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * openHAB as the ESP32 firmware finds and checks it (its appoh: Scan, Discover, probe): its servers in the network by
 * mDNS, whether one answers over https and with which certificate, a test of the settings, and whether the one set
 * answers to them. Following its items: [OpenhabClient].
 */
class Openhab(private val mdns: MdnsAnnouncer) {
    companion object {
        private const val TAG = "OHpanel.Openhab"
        private const val SCAN_MS = 4000L
        private const val SCAN_KEEP_MS = 120_000L
    }

    // ---- the test (Test connection)

    @Serializable
    data class Probe(
        val ok: Boolean,
        @SerialName("http_status") val httpStatus: Int,
        val error: String? = null,
        val version: String = "",
        val locale: String = "",
        val timezone: String = "",
    )

    /**
     * As the ESP32's: its root document says whether it is openHAB (version, locale, time zone) -- a bad token is
     * refused there already --, then reading items says whether the token (or none) may: a type that does not exist
     * keeps the answer to "[]" whatever the size of the installation.
     */
    fun probe(cfg: OpenhabConfig.Cfg): Probe {
        if (!cfg.configured) return Probe(false, 0, "no openHAB URL configured")
        val root = OpenhabHttp.get(cfg, "/rest/")
        if (root.status == 0) return Probe(false, 0, root.error ?: "server not reachable")
        if (root.status == 401) return Probe(false, 401, "the token was rejected")
        if (root.status != 200) return Probe(false, root.status, "unexpected answer from the server (HTTP ${root.status})")
        val doc = OpenhabHttp.json(root.body)
        val runtime = runCatching { doc?.get("runtimeInfo") as? kotlinx.serialization.json.JsonObject }.getOrNull()
            ?: return Probe(false, 200, "the server answered, but it does not look like openHAB")
        val version = OpenhabHttp.str(runtime, "version")
        val locale = OpenhabHttp.str(doc, "locale")
        val timezone = OpenhabHttp.str(doc, "timezone")
        val items = OpenhabHttp.get(cfg, "/rest/items?type=OHpanelProbe&fields=name&metadata=")
        if (items.status == 401 || items.status == 403)
            return Probe(false, items.status, if (cfg.token.isEmpty()) "openHAB requires a token to read items"
                else "the token may not read items (it needs the user role)", version, locale, timezone)
        if (items.status != 200) return Probe(false, items.status, "reading items failed (HTTP ${items.status})", version, locale, timezone)
        Log.i(TAG, "openHAB $version at ${cfg.url}, locale $locale, time zone $timezone, ${if (cfg.token.isEmpty()) "anonymous" else "with token"}")
        return Probe(true, 200, null, version, locale, timezone)
    }

    // ---- https at an address, and its certificate

    @Serializable
    data class Discovery(
        val found: Boolean,
        val host: String? = null,
        val port: Int? = null,
        val version: String? = null,
        val public: Boolean? = null,
        val importable: Boolean? = null,
        @SerialName("self_signed") val selfSigned: Boolean? = null,
        @SerialName("name_ok") val nameOk: Boolean? = null,
        val names: List<String>? = null,
        val subject: String? = null,
        @SerialName("valid_to") val validTo: String? = null,
        val pem: String? = null,
        val fingerprint: String? = null,
    )

    /** openHAB's version at `url` (its root document): "" no answer from openHAB there, "?" one but no version. */
    private fun versionAt(url: String, tls: String = "insecure"): Pair<String, Boolean> {
        val r = OpenhabHttp.get(OpenhabConfig.Cfg(url = url, tls = tls, checkName = tls != "insecure"), "/rest/", 3000, 16 * 1024)
        if (r.status == 401) return "?" to true
        if (r.status != 200) return "" to false
        val doc = OpenhabHttp.json(r.body) ?: return "" to false
        val runtime = doc["runtimeInfo"] as? kotlinx.serialization.json.JsonObject ?: return "?" to true
        return OpenhabHttp.str(runtime, "version").ifEmpty { "?" } to true
    }

    /**
     * Whether openHAB answers over https at `host` (on `port` if given and not an http one, else 443 and 8443; with
     * `only` that port alone), and with which certificate: one of a public CA (nothing to import), or a chain ending
     * in a self-signed one (that certificate offered to trust, its fingerprint to compare).
     */
    fun discover(host: String, port: Int, only: Boolean = false): Discovery {
        if (host.isEmpty()) return Discovery(false)
        val ports = buildList {
            if (port > 0 && port != 80 && port != 8080) add(port)
            if (!only) listOf(443, 8443).forEach { if (it !in this) add(it) }
        }
        for (p in ports) {
            val url = "https://$host" + if (p == 443) "" else ":$p"
            val (version, _) = versionAt(url)
            if (version.isEmpty()) continue
            val (_, vouched) = versionAt(url, "bundle")
            if (vouched) return Discovery(true, host, p, version.takeIf { it != "?" } ?: "", public = true, importable = false,
                selfSigned = false, nameOk = true)
            val chain = OpenhabHttp.chainOf(host, p)
            if (chain.isEmpty()) return Discovery(true, host, p, version.takeIf { it != "?" } ?: "", public = false, importable = false)
            val leaf = chain.first()
            val top = chain.last()
            val names = namesOf(leaf)
            val importable = top.subjectX500Principal == top.issuerX500Principal
            return Discovery(
                found = true, host = host, port = p, version = version.takeIf { it != "?" } ?: "",
                public = false, importable = importable, selfSigned = importable && chain.size == 1,
                nameOk = names.any { covers(it, host) }, names = names, subject = top.subjectX500Principal.name,
                validTo = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(top.notAfter),
                pem = if (importable) OpenhabHttp.pem(top.encoded) else null,
                fingerprint = if (importable) OpenhabHttp.fingerprint(top.encoded) else null,
            )
        }
        return Discovery(false)
    }

    private fun namesOf(c: X509Certificate): List<String> {
        val alt = runCatching { c.subjectAlternativeNames?.mapNotNull { (it as List<*>).getOrNull(1) as? String } }.getOrNull().orEmpty()
        val cn = Regex("CN=([^,]+)").find(c.subjectX500Principal.name)?.groupValues?.get(1)
        return (alt + listOfNotNull(cn)).distinct()
    }

    /** A certificate's name covers `host`: equal, or a wildcard one level deep. */
    private fun covers(name: String, host: String): Boolean {
        val n = name.lowercase()
        val h = host.trim('[', ']').lowercase()
        if (n == h) return true
        if (n.startsWith("*.")) {
            val rest = h.substringAfter('.', "")
            return rest.isNotEmpty() && rest == n.removePrefix("*.")
        }
        return false
    }

    // ---- openHAB in the network (mDNS)

    @Serializable
    data class Found(
        val name: String,
        val hostname: String,
        val address: String,
        val http: Int,
        val https: Int,
        val tls: Discovery? = null,
        @SerialName("http_ok") val httpOk: Boolean = false,
        val version: String = "",
    )

    private val scanLock = Any()
    private var scanned: List<Found>? = null
    private var scannedAt = 0L

    /**
     * openHAB announces itself as _openhab-server._tcp (http) and _openhab-server-ssl._tcp (https); the answers of one
     * server (by its address) as one entry with both ports, each checked: over https with its certificate, over http
     * whether it answers. The last search is kept a while; `refresh` searches anew.
     */
    fun scan(refresh: Boolean): List<Found> = synchronized(scanLock) {
        val now = System.currentTimeMillis()
        scanned?.let { if (!refresh && now - scannedAt < SCAN_KEEP_MS) return it }
        val found = runBlocking(Dispatchers.IO) {
            val plain = async { mdns.browse("_openhab-server._tcp.local.", SCAN_MS) }
            val ssl = async { mdns.browse("_openhab-server-ssl._tcp.local.", SCAN_MS) }
            val byAddress = LinkedHashMap<String, Found>()
            for ((infos, https) in listOf(plain.await() to false, ssl.await() to true)) {
                for (info in infos) {
                    val v4 = info.inet4Addresses.firstOrNull()?.hostAddress
                    val address = v4 ?: info.inet6Addresses.firstOrNull()?.hostAddress?.let { "[${it.substringBefore('%')}]" } ?: continue
                    if (info.port <= 0) continue
                    val f = byAddress[address] ?: Found(info.name ?: "", info.server?.trimEnd('.') ?: "", address, 0, 0)
                    byAddress[address] = if (https) f.copy(https = info.port) else f.copy(http = info.port)
                }
            }
            byAddress.values.map { f ->
                async {
                    val tls = if (f.https > 0) discover(f.address, f.https, only = true) else null
                    val (v, ok) = if (f.http > 0) versionAt("http://${f.address}:${f.http}") else "" to false
                    val version = v.takeIf { it.isNotEmpty() && it != "?" } ?: tls?.version ?: ""
                    f.copy(tls = tls, httpOk = ok, version = version)
                }
            }.awaitAll()
        }
        Log.i(TAG, "mDNS: ${found.size} openHAB server(s)")
        scanned = found
        scannedAt = System.currentTimeMillis()
        found
    }
}
