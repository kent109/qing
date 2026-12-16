package com.gemform.qing.util.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 基于 EncryptedSharedPreferences 的 API KEY 存取。
 * 按 providerId 存/读/删除；禁止日志打印 KEY 明文。
 */
object AiApiKeyStore {

    private const val PREFS_FILE = "ai_api_keys"

    @Volatile
    private var prefs: SharedPreferences? = null

    private fun getPrefs(context: Context): SharedPreferences {
        return prefs ?: synchronized(this) {
            prefs ?: createPrefs(context.applicationContext).also { prefs = it }
        }
    }

    private fun createPrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun save(context: Context, providerId: String, apiKey: String) {
        getPrefs(context).edit().putString(providerId, apiKey).apply()
    }

    fun read(context: Context, providerId: String): String? {
        return getPrefs(context).getString(providerId, null)
    }

    fun delete(context: Context, providerId: String) {
        getPrefs(context).edit().remove(providerId).apply()
    }
}
