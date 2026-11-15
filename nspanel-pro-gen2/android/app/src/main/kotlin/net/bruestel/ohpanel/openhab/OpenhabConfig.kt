package net.bruestel.ohpanel.openhab

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where openHAB is and how the panel gets in, as the ESP32 firmware keeps it (its openHAB page, GET/POST
 * /api/v1/config/openhab): the address (http:// or https://), an API token (none: openHAB's implicit user role), and
 * for https the certificate check -- the public CAs ("bundle", Android's), a CA of one's own or a self-signed
 * certificate ("custom", its PEM kept here), or none ("insecure") -- and whether the certificate must name the host.
 *
 * The token is kept encrypted with a key in Android's keystore (AES-GCM; the key never leaves it) and never sent back:
 * the page learns only whether one is stored.
 */
class OpenhabConfig(context: Context) {
    companion object {
        private const val TAG = "OHpanel.Openhab"
        private const val KEY_ALIAS = "ohpanel-openhab-token"
        const val MAX_CA = 16 * 1024
        val TLS = setOf("bundle", "custom", "insecure")
    }

    data class Cfg(
        val url: String = "",
        val token: String = "",
        val tls: String = "bundle",
        val ca: String = "",
        val checkName: Boolean = true,
    ) {
        val configured: Boolean get() = url.isNotEmpty()
    }

    private val prefs = context.getSharedPreferences("openhab", Context.MODE_PRIVATE)

    fun cfg(): Cfg = Cfg(
        url = prefs.getString("url", "")!!,
        token = prefs.getString("token", null)?.let { decrypt(it) } ?: "",
        tls = prefs.getString("tls", "bundle")!!,
        ca = prefs.getString("ca", "")!!,
        checkName = prefs.getBoolean("check_name", true),
    )

    /** For the page: everything but the token, which only says whether there is one. */
    fun view(): JsonObject {
        val c = cfg()
        return buildJsonObject {
            put("url", c.url)
            put("has_token", c.token.isNotEmpty())
            put("tls", c.tls)
            put("ca", c.ca)
            put("check_name", c.checkName)
            if (c.ca.isNotEmpty()) put("ca_info", caInfo(c.ca).getOrElse { it.message ?: "" })
        }
    }

    /**
     * The settings of a body on top of `base` (absent: kept; "token": "" clears it); the error when they do not do.
     */
    fun from(body: JsonObject, base: Cfg = cfg()): Result<Cfg> {
        fun str(k: String) = (body[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        var c = base
        str("url")?.let { c = c.copy(url = it) }
        str("token")?.let { c = c.copy(token = it.trim()) }
        str("ca")?.let { c = c.copy(ca = it) }
        (body["check_name"] as? JsonPrimitive)?.booleanOrNull?.let { c = c.copy(checkName = it) }
        str("tls")?.let {
            if (it !in TLS) return Result.failure(IllegalArgumentException("tls must be bundle, custom or insecure"))
            c = c.copy(tls = it)
        }
        val ca = c.ca.trim().let { if (it.isEmpty()) "" else "$it\n" }
        c = c.copy(ca = ca)
        if (ca.length > MAX_CA) return Result.failure(IllegalArgumentException("the CA must be at most ${MAX_CA / 1024} KB"))
        if (ca.isNotEmpty()) caInfo(ca).onFailure { return Result.failure(it) }
        if (c.tls == "custom" && ca.isEmpty()) return Result.failure(IllegalArgumentException("checking against your own CA needs the CA"))
        if (c.url.isNotEmpty()) {
            val u = normalizeUrl(c.url) ?: return Result.failure(IllegalArgumentException("the URL must start with http:// or https://"))
            c = c.copy(url = u)
        }
        return Result.success(c)
    }

    /** The factory reset: no openHAB. */
    fun reset(): Boolean = prefs.edit().clear().commit()

    fun save(c: Cfg) {
        prefs.edit()
            .putString("url", c.url)
            .putString("token", if (c.token.isEmpty()) null else encrypt(c.token))
            .putString("tls", c.tls)
            .putString("ca", c.ca)
            .putBoolean("check_name", c.checkName)
            .commit()
        Log.i(TAG, "saved: ${c.url.ifEmpty { "none" }}, ${if (c.token.isEmpty()) "no token" else "a token"}, tls ${c.tls}")
    }

    // ---- the token, encrypted with a key that never leaves Android's keystore

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val (iv, data) = stored.split(':', limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
    }.onFailure { Log.w(TAG, "the stored token cannot be read", it) }.getOrNull()
}

/** scheme://host[:port][/path] without a trailing slash; null without http:// or https:// */
fun normalizeUrl(url: String): String? {
    val u = url.trim().trimEnd('/', ' ')
    return if (u.startsWith("http://") || u.startsWith("https://")) u else null
}

/** The certificates of a PEM text, each X.509. */
fun parsePem(pem: String): List<X509Certificate> =
    CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(pem.toByteArray()))
        .filterIsInstance<X509Certificate>()

/** What a CA in PEM is: its first one's subject and until when (with how many more), or why it is none. */
fun caInfo(pem: String): Result<String> = runCatching {
    val certs = parsePem(pem)
    require(certs.isNotEmpty())
    val first = certs[0]
    val until = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(first.notAfter)
    "${first.subjectX500Principal.name}, valid until $until" + if (certs.size > 1) " (+${certs.size - 1} more)" else ""
}.recoverCatching { throw IllegalArgumentException("the CA is not a PEM certificate (-----BEGIN CERTIFICATE----- ...)") }
