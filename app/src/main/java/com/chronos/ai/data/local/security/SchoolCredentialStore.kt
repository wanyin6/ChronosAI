package com.chronos.ai.data.local.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SchoolCredentials(
    val studentId: String,
    val password: String
)

/**
 * 教务账号密码纯本地硬件加密存储（基于 Android Keystore AES-256-GCM）：
 * - 密钥由系统 Keystore 保管，不以明文落盘；
 * - 仅保存在本机私有目录，绝不上传到任何 AI 模型或第三方服务器；
 * - 仅用于后台/手动同步课表时直连学校教务系统自动续期 Cookie。
 */
class SchoolCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _maskedStudentIdFlow = MutableStateFlow(computeMaskedStudentId())
    val maskedStudentIdFlow: StateFlow<String?> = _maskedStudentIdFlow.asStateFlow()

    companion object {
        private const val PREFS_NAME = "chronos_school_cred_enc"
        private const val KEY_ALIAS = "chronos_school_cred_aes_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FIELD_STUDENT_ID_ENC = "sid_enc"
        private const val FIELD_PASSWORD_ENC = "pwd_enc"
    }

    fun saveCredentials(studentId: String, password: String) {
        val cleanId = studentId.trim()
        val cleanPwd = password
        if (cleanId.isBlank() || cleanPwd.isBlank()) return
        val encId = encrypt(cleanId)
        val encPwd = encrypt(cleanPwd)
        prefs.edit()
            .putString(FIELD_STUDENT_ID_ENC, encId)
            .putString(FIELD_PASSWORD_ENC, encPwd)
            .apply()
        _maskedStudentIdFlow.value = computeMaskedStudentId()
    }

    fun loadCredentials(): SchoolCredentials? {
        val encId = prefs.getString(FIELD_STUDENT_ID_ENC, null) ?: return null
        val encPwd = prefs.getString(FIELD_PASSWORD_ENC, null) ?: return null
        val id = runCatching { decrypt(encId) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val pwd = runCatching { decrypt(encPwd) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return SchoolCredentials(studentId = id, password = pwd)
    }

    fun hasSavedCredentials(): Boolean = loadCredentials() != null

    fun getSavedStudentId(): String? = loadCredentials()?.studentId

    fun getMaskedStudentId(): String? = computeMaskedStudentId()

    private fun computeMaskedStudentId(): String? {
        val id = loadCredentials()?.studentId ?: return null
        return when {
            id.length <= 4 -> "****"
            id.length <= 6 -> "${id.take(2)}***${id.takeLast(1)}"
            else -> "${id.take(3)}****${id.takeLast(2)}"
        }
    }

    fun clearCredentials() {
        prefs.edit().clear().apply()
        _maskedStudentIdFlow.value = null
    }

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
