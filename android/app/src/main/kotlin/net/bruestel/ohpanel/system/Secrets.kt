package net.bruestel.ohpanel.system

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec

/**
 * A secret kept in the app's preferences, encrypted with a key of the name [alias] that never leaves Android's
 * keystore (openHAB's token, the Spotify logins).
 */
class Secrets(private val alias: String, private val tag: String) {
    private fun key(alias: String, mode: String, padding: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(mode)
                .setEncryptionPaddings(padding)
                .build())
        }.generateKey()
    }

    private fun gcmKey() = key(alias, KeyProperties.BLOCK_MODE_GCM, KeyProperties.ENCRYPTION_PADDING_NONE)
    private fun cbcKey() = key("$alias-cbc", KeyProperties.BLOCK_MODE_CBC, KeyProperties.ENCRYPTION_PADDING_PKCS7)

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    /**
     * Stored as "iv:data" (AES-GCM), "cbc:iv:data" (AES-CBC) or "plain:data"; each way tried back before it is
     * kept, the secret as it is where none reads back (in the app's own storage: only root reads it there -- which
     * every app on the panel can be). On the first generation (Android 8.1, Rockchip) always so: its keystore's keys
     * do not outlast a restart (the key's file still there, what it decrypts no longer right), a secret encrypted
     * with them would be lost at the next one.
     */
    fun encrypt(plain: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "plain:" + b64(plain.toByteArray())
        val ways = listOf<Pair<String, () -> String>>(
            "AES-GCM" to {
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, gcmKey()) }
                b64(c.iv) + ":" + b64(c.doFinal(plain.toByteArray()))
            },
            "AES-CBC" to {
                val c = Cipher.getInstance("AES/CBC/PKCS7Padding").apply { init(Cipher.ENCRYPT_MODE, cbcKey()) }
                "cbc:" + b64(c.iv) + ":" + b64(c.doFinal(plain.toByteArray()))
            },
        )
        for ((name, way) in ways) {
            val stored = runCatching(way).onFailure { Log.w(tag, "$name: the token cannot be encrypted", it) }.getOrNull()
                ?: continue
            if (decrypt(stored, quiet = true) == plain) return stored
            Log.w(tag, "$name: the keystore cannot read the token back")
        }
        Log.w(tag, "the keystore encrypts nothing it can read back: the token kept unencrypted in the app's storage")
        return "plain:" + b64(plain.toByteArray())
    }

    fun decrypt(stored: String, quiet: Boolean = false): String? = runCatching {
        when {
            stored.startsWith("plain:") -> String(unb64(stored.removePrefix("plain:")))
            stored.startsWith("cbc:") -> {
                val (iv, data) = stored.removePrefix("cbc:").split(':', limit = 2)
                val c = Cipher.getInstance("AES/CBC/PKCS7Padding")
                c.init(Cipher.DECRYPT_MODE, cbcKey(), IvParameterSpec(unb64(iv)))
                String(c.doFinal(unb64(data)))
            }
            else -> {
                val (iv, data) = stored.split(':', limit = 2)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, gcmKey(), GCMParameterSpec(128, unb64(iv)))
                String(c.doFinal(unb64(data)))
            }
        }
    }.onFailure { if (!quiet) Log.w(tag, "the stored token cannot be read", it) }.getOrNull()
}
