package net.bruestel.ohpanel.openhab

import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * openHAB's item list for the web interface's item fields, as the ESP32's (appoh search_items): fetched once
 * (name, label, type only), kept 5 minutes, searched here -- every word of the query in the name or the label, the
 * types asked for each the beginning of one ("Number" is Number:Temperature too).
 */
class ItemList(private val config: OpenhabConfig) {
    companion object {
        private const val TAG = "OHpanel.Openhab"
        private const val KEEP_MS = 5 * 60 * 1000L
        private const val MAX_BYTES = 4 * 1024 * 1024
        const val LIMIT = 50
        private val json = Json { ignoreUnknownKeys = true }
    }

    @Serializable
    data class Info(val name: String, val label: String, val type: String)

    data class Found(val matches: Int, val items: List<Info>)

    private var list: List<Info> = emptyList()
    private var fetchedAt = 0L
    private var fetchedUrl = ""

    /** The matches from `offset` on (at most LIMIT), and how many there are; an error when openHAB did not answer. */
    @Synchronized
    fun search(query: String, type: String, offset: Int, refresh: Boolean): Result<Found> {
        val cfg = config.cfg()
        val now = System.currentTimeMillis()
        if (list.isEmpty() || refresh || now - fetchedAt > KEEP_MS || fetchedUrl != cfg.url) {
            fetch(cfg).onFailure { return Result.failure(it) }
        }
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val types = type.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val hits = list.filter { i ->
            (types.isEmpty() || types.any { i.type.startsWith(it) }) &&
                words.all { w -> i.name.lowercase().contains(w) || i.label.lowercase().contains(w) }
        }
        return Result.success(Found(hits.size, hits.drop(offset.coerceAtLeast(0)).take(LIMIT)))
    }

    private fun fetch(cfg: OpenhabConfig.Cfg): Result<Unit> {
        if (!cfg.configured) return Result.failure(Exception("no openHAB URL configured"))
        // only what the fields show; metadata= leaves out the metadata openHAB would attach to each
        val r = OpenhabHttp.get(cfg, "/rest/items?recursive=false&metadata=&fields=name,label,type", 15_000, MAX_BYTES)
        if (r.status == 0) return Result.failure(Exception("openHAB not reachable (${r.error ?: "no answer"})"))
        if (r.status != 200) return Result.failure(Exception("openHAB answered HTTP ${r.status}"))
        val arr = runCatching { json.parseToJsonElement(r.body) as? JsonArray }.getOrNull()
            ?: return Result.failure(Exception("openHAB sent no item list"))
        fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        list = arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            str(o, "name").takeIf { it.isNotEmpty() }?.let { Info(it, str(o, "label").replace('\n', ' '), str(o, "type")) }
        }
        fetchedAt = System.currentTimeMillis()
        fetchedUrl = cfg.url
        Log.i(TAG, "item list: ${list.size} items")
        return Result.success(Unit)
    }
}
