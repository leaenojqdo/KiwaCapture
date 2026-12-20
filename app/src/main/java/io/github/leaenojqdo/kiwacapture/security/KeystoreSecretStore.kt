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
    val stripchatPdKey: String = ""
)

interface SecretStore {
    fun loadSecrets(): EngineSecrets
    fun saveSecrets(secrets: EngineSecrets)
    fun clearSecrets()
    fun hasCookies(): Boolean
    fun hasStripchatPdKey(): Boolean
}

/**
 * Encrypts user-supplied cookies and Stripchat keys using AES-256-GCM backed by
 * Android Keystore. Plaintext values never touch SharedPreferences, logs, or snapshots.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSecrets(): EngineSecrets {
        return EngineSecrets(
            cookies = decrypt(KEY_COOKIES).orEmpty(),
            stripchatPdKey = decrypt(KEY_PD_KEY).orEmpty()
        )
    }

    override fun saveSecrets(secrets: EngineSecrets) {
        val editor = prefs.edit()
        if (secrets.cookies.isBlank()) {
            editor.remove(KEY_COOKIES)
        } else {
            editor.putString(KEY_COOKIES, encrypt(secrets.cookies.trim()))
        }
        if (secrets.stripchatPdKey.isBlank()) {
            editor.remove(KEY_PD_KEY)
        } else {
            editor.putString(KEY_PD_KEY, encrypt(secrets.stripchatPdKey.trim()))
        }
        editor.apply()
    }

    override fun clearSecrets() {
        prefs.edit().clear().apply()
    }

    override fun hasCookies(): Boolean = prefs.contains(KEY_COOKIES)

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
        private const val PREFS_NAME = "kiwacapture_encrypted_secrets"
        private const val KEY_COOKIES = "enc_cookies"
        private const val KEY_PD_KEY = "enc_stripchat_pd_key"
    }
}
