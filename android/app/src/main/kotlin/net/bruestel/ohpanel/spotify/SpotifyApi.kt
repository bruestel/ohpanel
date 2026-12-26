package net.bruestel.ohpanel.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Spotify's Web API for an account: asks the network (never on the main thread); throws [SpotifyAccounts.LoginNeeded]
 * where only a new login helps, IOException, in words for the page, where trying later may, [No] where Spotify says no.
 * One for all that asks: Spotify's "too many requests" counts for the app.
 */
class SpotifyApi(
    private val token: (account: String, not: String?) -> String,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    class No(val status: Int, message: String) : IOException("Spotify: $message")

    companion object {
        private const val API = "https://api.spotify.com/v1"
        /** a cover at least this wide is wanted, the smallest of those */
        private const val COVER = 300
        private val json = Json { ignoreUnknownKeys = true }
        private val JSON = "application/json".toMediaType()

        internal fun obj(o: JsonObject?, k: String) = o?.get(k) as? JsonObject
        internal fun objects(o: JsonObject?, k: String) = (o?.get(k) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        internal fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
        internal fun int(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.intOrNull
        internal fun yes(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull == "true"
        internal fun names(o: JsonObject?, k: String) = objects(o, k).map { str(it, "name") }.filter { it.isNotEmpty() }.joinToString(", ")
        /** The address of an entry's cover in "images", or empty. */
        internal fun cover(o: JsonObject?): String {
            val all = objects(o, "images").filter { str(it, "url").startsWith("https://") }
            val width = { i: JsonObject -> int(i, "width") ?: 0 }
            // the widths of an own playlist's picture are often not told: then the first, the largest
            return str(all.filter { width(it) >= COVER }.minByOrNull(width) ?: all.firstOrNull(), "url")
        }
    }

    /** until when Spotify wants to be left alone (429) */
    @Volatile private var quietUntil = 0L

    fun get(account: String, path: String, vararg query: Pair<String, String>): JsonObject = call(account, "GET", path, null, *query)

    /** An answer without content: an empty object. */
    fun call(account: String, method: String, path: String, body: JsonObject?, vararg query: Pair<String, String>): JsonObject {
        val url = "$API/$path".toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        var bearer = token(account, null)
        repeat(2) { round ->
            if (now() < quietUntil) throw IOException("Spotify: too many requests, try again later")
            val sent = if (method == "GET") null else body?.toString().orEmpty().toRequestBody(JSON)
            http.newCall(Request.Builder().url(url).header("Authorization", "Bearer $bearer").method(method, sent).build()).execute().use { a ->
                val answer = runCatching { json.parseToJsonElement(a.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                when {
                    a.code == 200 && method == "GET" && answer != null -> return answer
                    a.code == 204 || a.isSuccessful && method != "GET" -> return answer ?: JsonObject(emptyMap())
                    a.code == 401 && round == 0 -> Unit   // run out early: once more with a new one
                    a.code == 429 -> {
                        quietUntil = now() + (a.header("Retry-After")?.toLongOrNull() ?: 30L).coerceIn(1, 24 * 3600) * 1000
                        throw IOException("Spotify: too many requests, try again later")
                    }
                    else -> throw No(a.code, str(obj(answer, "error"), "message").ifEmpty { "HTTP ${a.code}" })
                }
            }
            bearer = token(account, bearer)
        }
        throw No(401, "HTTP 401")
    }
}
