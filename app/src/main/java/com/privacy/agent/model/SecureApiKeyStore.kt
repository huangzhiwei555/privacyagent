package com.privacy.agent.model

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureApiKeyStore(context: Context) {
    companion object {
        private const val PREFS_NAME = "privacy_agent_api_keys"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "privacy_agent_api_key_store"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SUFFIX = "_iv"
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(profileId: String, apiKey: String) {
        val key = storageKey(profileId)
        if (apiKey.isBlank()) {
            delete(profileId)
            return
        }

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(key, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(key + IV_SUFFIX, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun load(profileId: String): String {
        val key = storageKey(profileId)
        val encrypted = prefs.getString(key, null) ?: return ""
        val iv = prefs.getString(key + IV_SUFFIX, null) ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val spec = GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
            val plain = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP))
            String(plain, Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun delete(profileId: String) {
        val key = storageKey(profileId)
        prefs.edit()
            .remove(key)
            .remove(key + IV_SUFFIX)
            .apply()
    }

    private fun storageKey(profileId: String): String {
        return profileId.replace(Regex("""[^A-Za-z0-9_.-]"""), "_")
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
