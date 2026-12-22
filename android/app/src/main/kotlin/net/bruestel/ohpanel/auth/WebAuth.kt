package net.bruestel.ohpanel.auth

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The web interface's password protection, the ESP32 firmware's (app_config Config.cpp, Web.cpp
 * check_auth): HTTP basic auth with a user ("admin" unless set) and a password, stored as
 * PBKDF2-HMAC-SHA256 (20000 rounds, a 16-byte salt, 32 bytes) -- never the password itself.
 * Off unless switched on, and it cannot be on without a password: that would lock everyone out.
 *
 * A header that matched is remembered for 5 minutes, so not every request pays for the
 * derivation; after 5 wrong ones in a row the derivation is skipped for 10 seconds.
 */
class WebAuth(context: Context) {
    companion object {
        private const val TAG = "OHpanel.Auth"
        private const val ROUNDS = 20000
        private const val SALT_LEN = 16
        private const val HASH_LEN = 32
        private const val CACHE_MS = 5 * 60_000L
        private const val MAX_FAILURES = 5
        /** an Authorization header no longer than this is looked at */
        private const val MAX_HEADER = 256
        private const val BACKOFF_MS = 10_000L
        const val DEFAULT_USER = "admin"

    }

    @Serializable
    data class State(
        val enabled: Boolean,
        @SerialName("has_password") val hasPassword: Boolean,
        val user: String,
    )

    private val prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
    private val lock = Any()
    private var cachedHeader: ByteArray? = null
    private var cachedUntil = 0L
    private var failures = 0
    private var blockedUntil = 0L
    private var changes = 0      // of the credentials: one checked meanwhile is not kept as right

    val user: String get() = prefs.getString("user", null)?.takeIf { it.isNotEmpty() } ?: DEFAULT_USER
    val hasPassword: Boolean get() = !prefs.getString("salt", "").isNullOrEmpty() && !prefs.getString("hash", "").isNullOrEmpty()
    /** Never on without a password. */
    val enabled: Boolean get() = prefs.getBoolean("enabled", false) && hasPassword

    fun state() = State(enabled, hasPassword, user)

    /** The password's salt and hash (hex), as a backup carries them; null without a password. */
    fun secret(): Pair<String, String>? =
        if (hasPassword) prefs.getString("salt", "")!! to prefs.getString("hash", "")!! else null

    /** A password from a backup -- the ESP32's too: the same derivation --; false when salt or hash is none. */
    fun setHash(user: String, saltHex: String, hashHex: String): Boolean {
        if (unhex(saltHex)?.size != SALT_LEN || unhex(hashHex)?.size != HASH_LEN) return false
        val ok = prefs.edit().putString("user", user.trim().ifEmpty { DEFAULT_USER })
            .putString("salt", saltHex.lowercase()).putString("hash", hashHex.lowercase()).commit()
        forget()
        return ok
    }

    /** Protection on or off (on only with a password); false when it cannot be. */
    fun setEnabled(on: Boolean): Boolean {
        if (on && !hasPassword) return false
        return prefs.edit().putBoolean("enabled", on).commit().also { forget() }
    }

    /** The factory reset: no user, no password, no protection. */
    fun reset(): Boolean = prefs.edit().clear().commit().also { forget() }

    /** Whether a request may pass: protection off, or its Authorization header right. */
    fun allows(authorization: String?): Boolean {
        if (!enabled) return true
        if (authorization == null || authorization.length > MAX_HEADER) return false
        val now = SystemClock.elapsedRealtime()
        val digest = sha256(authorization)
        val asOf = synchronized(lock) {
            if (now < cachedUntil && cachedHeader?.contentEquals(digest) == true) return true
            if (failures >= MAX_FAILURES && now < blockedUntil) return false
            changes
        }
        if (!authorization.startsWith("Basic ")) return false
        val creds = runCatching {
            String(Base64.decode(authorization.substring(6), Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull() ?: return false
        val colon = creds.indexOf(':').takeIf { it >= 0 } ?: return false
        val right = verify(creds.substring(0, colon), creds.substring(colon + 1))   // slow: unlocked
        synchronized(lock) {
            if (!right) {
                if (++failures >= MAX_FAILURES) blockedUntil = now + BACKOFF_MS
                return false
            }
            if (asOf != changes) return false   // changed while it was checked: asked again
            cachedHeader = digest
            cachedUntil = now + CACHE_MS
            failures = 0
            return true
        }
    }

    /**
     * As the ESP32's POST /config/auth: a password (empty: cleared, protection off), the user (the
     * password kept), protection on or off -- on only with a password. Null when done, else why not.
     */
    fun update(user: String?, password: String?, enabled: Boolean?): String? {
        val edit = prefs.edit()
        // what the login could never take: the header is read up to its first colon, and no longer than MAX_HEADER
        val login = user?.trim()?.ifEmpty { null } ?: if (password != null) DEFAULT_USER else this.user
        if (':' in login) return "the user name cannot have a colon"
        if ((login + ":" + password.orEmpty()).toByteArray().size > (MAX_HEADER - 6) / 4 * 3) return "user name and password are too long"
        if (password != null) {
            if (password.isEmpty()) {
                Log.i(TAG, "password cleared, protection off")
                edit.putString("salt", "").putString("hash", "").putBoolean("enabled", false)
            } else {
                val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
                edit.putString("user", user?.trim()?.ifEmpty { null } ?: DEFAULT_USER)
                    .putString("salt", hex(salt)).putString("hash", hex(derive(password, salt)))
            }
        } else if (user != null) {
            edit.putString("user", user.trim().ifEmpty { DEFAULT_USER })   // renamed, the password kept
        }
        if (!edit.commit()) return "could not store"
        if (enabled != null) {
            if (enabled && !hasPassword) return "cannot enable protection without a password"
            prefs.edit().putBoolean("enabled", enabled).commit()
        }
        forget()   // the old credentials stop working now, not in five minutes
        return null
    }

    private fun forget() = synchronized(lock) {
        changes++
        cachedHeader = null
        failures = 0
        blockedUntil = 0
    }

    private fun verify(user: String, password: String): Boolean {
        if (!hasPassword || user != this.user) return false
        val salt = unhex(prefs.getString("salt", "")!!) ?: return false
        val want = unhex(prefs.getString("hash", "")!!) ?: return false
        return MessageDigest.isEqual(derive(password, salt), want)
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val gen = PKCS5S2ParametersGenerator(SHA256Digest())
        gen.init(password.toByteArray(Charsets.UTF_8), salt, ROUNDS)
        return (gen.generateDerivedParameters(HASH_LEN * 8) as KeyParameter).key
    }

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray? =
        if (s.length % 2 != 0 || s.isEmpty()) null else runCatching { ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
}
