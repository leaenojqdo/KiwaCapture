package io.github.leaenojqdo.kiwacapture.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EngineSecrets(
    val cookies: String = "",
    val stripchatPdKey: String = "",
    val stripchatCookies: String = ""
) {
    /** Explicit alias emphasizing that [cookies] is scoped strictly to Chaturbate. */
    val chaturbateCookies: String get() = cookies
}

interface SecretStore {
    fun loadSecrets(): EngineSecrets
    fun saveSecrets(secrets: EngineSecrets)
    fun clearSecrets()
    fun hasCookies(): Boolean
    fun hasChaturbateCookies(): Boolean = hasCookies()
    fun hasStripchatCookies(): Boolean = false
    fun hasStripchatPdKey(): Boolean
}

/**
 * Encrypts per-service cookies and Stripchat keys using AES-256-GCM backed by
 * Android Keystore. Plaintext values never touch SharedPreferences, logs, or snapshots.
 *
 * Legacy `enc_cookies` is transparently read as the Chaturbate profile without
 * deleting the legacy key during migration, and is never inherited by Stripchat.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSecrets(): EngineSecrets {
        val cbCookies = decrypt(KEY_CB_COOKIES) ?: decrypt(KEY_COOKIES).orEmpty()
        val scCookies = decrypt(KEY_SC_COOKIES).orEmpty()
        val pdKey = decrypt(KEY_PD_KEY).orEmpty()
        return EngineSecrets(
            cookies = cbCookies,
            stripchatPdKey = pdKey,
            stripchatCookies = scCookies
        )
    }

    override fun saveSecrets(secrets: EngineSecrets) {
        val editor = prefs.edit()
        val cb = secrets.cookies.trim()
        if (cb.isBlank()) {
            editor.remove(KEY_CB_COOKIES)
            editor.remove(KEY_COOKIES)
        } else {
            editor.putString(KEY_CB_COOKIES, encrypt(cb))
        }

        val sc = secrets.stripchatCookies.trim()
        if (sc.isBlank()) {
            editor.remove(KEY_SC_COOKIES)
        } else {
            editor.putString(KEY_SC_COOKIES, encrypt(sc))
        }

        val pd = secrets.stripchatPdKey.trim()
        if (pd.isBlank()) {
            editor.remove(KEY_PD_KEY)
        } else {
            editor.putString(KEY_PD_KEY, encrypt(pd))
        }
        editor.apply()
    }

    /** Updates only non-blank fields while keeping existing encrypted credentials intact. */
    fun updatePartial(
        chaturbateCookies: String? = null,
        stripchatCookies: String? = null,
        stripchatPdKey: String? = null
    ) {
        val current = loadSecrets()
        saveSecrets(
            EngineSecrets(
                cookies = chaturbateCookies?.takeIf { it.isNotBlank() } ?: current.cookies,
                stripchatCookies = stripchatCookies?.takeIf { it.isNotBlank() } ?: current.stripchatCookies,
                stripchatPdKey = stripchatPdKey?.takeIf { it.isNotBlank() } ?: current.stripchatPdKey
            )
        )
    }

    override fun clearSecrets() {
        prefs.edit().clear().apply()
    }

    override fun hasCookies(): Boolean = hasChaturbateCookies()

    override fun hasChaturbateCookies(): Boolean =
        prefs.contains(KEY_CB_COOKIES) || prefs.contains(KEY_COOKIES)

    override fun hasStripchatCookies(): Boolean = prefs.contains(KEY_SC_COOKIES)

    override fun hasStripchatPdKey(): Boolean = prefs.contains(KEY_PD_KEY)

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val encodedIv = Base64.encodeToString(iv, Base64.NO_WRAP)
        val encodedData = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$encodedIv:$encodedData"
    }

    private fun decrypt(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        val parts = raw.split(":", limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "kiwacapture_engine_secrets_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        internal const val PREFS_NAME = "kiwacapture_encrypted_secrets"
        internal const val KEY_COOKIES = "enc_cookies"
        internal const val KEY_CB_COOKIES = "enc_chaturbate_cookies"
        internal const val KEY_SC_COOKIES = "enc_stripchat_cookies"
        internal const val KEY_PD_KEY = "enc_stripchat_pd_key"
    }
}
