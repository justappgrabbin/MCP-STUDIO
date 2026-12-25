package com.example.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AES-256-GCM secret vault using AndroidKeyStore.
 * Stores user-provided PATs, deployment tokens, MCP auth headers, and external AI keys
 * strictly on-device encrypted at rest—never in Firestore or source code.
 */
class CredentialVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateKey(): SecretKey {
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

    fun putSecret(uid: String, keyName: String, rawValue: String) {
        if (uid.isBlank() || keyName.isBlank()) return
        val trimmed = rawValue.trim()
        val storageKey = "${uid}_$keyName"
        if (trimmed.isEmpty()) {
            prefs.edit().remove(storageKey).apply()
            return
        }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(trimmed.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + cipherBytes.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            prefs.edit().putString(storageKey, encoded).commit()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encrypt secret for key=$keyName", e)
        }
    }

    fun getSecret(uid: String, keyName: String): String {
        if (uid.isBlank() || keyName.isBlank()) return ""
        val storageKey = "${uid}_$keyName"
        val encoded = prefs.getString(storageKey, null) ?: return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return ""
            val ivLen = combined[0].toInt() and 0xFF
            if (combined.size <= 1 + ivLen) return ""
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt secret for key=$keyName", e)
            ""
        }
    }

    fun hasSecret(uid: String, keyName: String): Boolean = getSecret(uid, keyName).isNotBlank()

    fun maskedPreview(uid: String, keyName: String): String {
        val secret = getSecret(uid, keyName)
        if (secret.isBlank()) return "Not configured"
        return if (secret.length <= 6) "••••••" else "••••••${secret.takeLast(4)}"
    }

    fun clearSecret(uid: String, keyName: String) {
        prefs.edit().remove("${uid}_$keyName").apply()
    }

    fun getOrCreateStudioServerToken(uid: String, rotate: Boolean = false): String {
        val existing = if (rotate) "" else getSecret(uid, KEY_STUDIO_MCP_SERVER_TOKEN)
        if (existing.isNotBlank()) return existing
        val bytes = ByteArray(24)
        java.security.SecureRandom().nextBytes(bytes)
        val generated = "mcps_" + Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        putSecret(uid, KEY_STUDIO_MCP_SERVER_TOKEN, generated)
        return generated
    }

    companion object {
        private const val TAG = "CredentialVault"
        private const val PREFS_NAME = "mcp_studio_encrypted_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mcp_studio_vault_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        const val KEY_GITHUB_PAT = "github_pat"
        const val KEY_VERCEL_TOKEN = "vercel_token"
        const val KEY_NETLIFY_TOKEN = "netlify_token"
        const val KEY_OPENAI_KEY = "openai_api_key"
        const val KEY_ANTHROPIC_KEY = "anthropic_api_key"
        const val KEY_CUSTOM_AI_KEY = "custom_ai_api_key"
        const val KEY_STUDIO_MCP_SERVER_TOKEN = "studio_mcp_server_token"
        const val KEY_LINUX_CONTAINER_URL = "linux_container_url"
        const val KEY_LINUX_CONTAINER_TOKEN = "linux_container_token"
        const val KEY_GOOGLE_DRIVE_TOKEN = "google_drive_access_token"
        const val KEY_GOOGLE_DRIVE_EMAIL = "google_drive_account_email"

        fun mcpTokenKey(serverId: String): String = "mcp_token_$serverId"
        fun contributorKey(contributorId: String): String = "contrib_key_$contributorId"
    }
}
