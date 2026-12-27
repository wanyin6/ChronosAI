package com.chronos.ai.data.local.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore AES-256-GCM storage for locally configured secrets.
 *
 * The Keystore alias is intentionally kept from earlier releases so API Keys
 * and school session Cookies saved by v1.4.1 remain readable after upgrade.
 * School account passwords are no longer stored; the old preference file is
 * removed once during startup by [purgeLegacyAccountCredentials].
 */
class LocalSecretStore(context: Context) {

    private val legacyAccountPrefs = context.applicationContext.getSharedPreferences(
        LEGACY_ACCOUNT_PREFS,
        Context.MODE_PRIVATE
    )

    companion object {
        private const val LEGACY_ACCOUNT_PREFS = "chronos_school_cred_enc"
        // Do not rename: existing encrypted API Key/Cookie values depend on it.
        private const val KEY_ALIAS = "chronos_school_cred_aes_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    /**
     * Removes saved student IDs and passwords left by versions that offered
     * automatic school-account renewal. Safe to call on every launch.
     */
    fun purgeLegacyAccountCredentials(): Boolean {
        if (legacyAccountPrefs.all.isEmpty()) return false
        return legacyAccountPrefs.edit().clear().commit()
    }

    fun encryptSecret(value: String): String? = runCatching { encrypt(value) }.getOrNull()

    fun decryptSecret(value: String): String? = runCatching { decrypt(value) }.getOrNull()

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        return "$ivB64:$dataB64"
    }

    private fun decrypt(encoded: String): String {
        val parts = encoded.split(":", limit = 2)
        require(parts.size == 2) { "无效的加密凭据格式" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, StandardCharsets.UTF_8)
    }
}
