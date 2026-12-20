package com.gemform.qing.util.ai

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.gemform.qing.util.datastore.aiDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * AI 已选提供商/模型的 DataStore 持久化。
 * 模型按提供商分别记忆：切换提供商不清除；切回时由调用方按本地模型缓存校验后恢复。
 */
object AiSelectionStore {

    private val SELECTED_PROVIDER_ID = stringPreferencesKey("selected_provider_id")
    /** 旧版单一模型 key，仅用于向按提供商存储迁移，迁移后删除 */
    private val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
    private val AI_ENABLED = booleanPreferencesKey("ai_enabled")

    /** 每个提供商独立的已选模型 key */
    private fun modelKey(providerId: String) = stringPreferencesKey("selected_model_id_$providerId")

    /** 保存某提供商的已选模型；同时记录当前提供商 */
    suspend fun save(context: Context, providerId: String, modelId: String) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs[SELECTED_PROVIDER_ID] = providerId
                    prefs[modelKey(providerId)] = modelId
                    prefs.remove(SELECTED_MODEL_ID)
                }
            } catch (e: Exception) {
                // DataStore 写入失败不阻断 UI，仅记录
                android.util.Log.e("AiSelectionStore", "保存 AI 选择失败", e)
            }
        }
    }

    /** 仅更新当前提供商，不清除任何提供商的已选模型 */
    suspend fun saveProvider(context: Context, providerId: String) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    // 迁移旧版单一模型：归属到原提供商后再删除旧 key，避免切回时丢失
                    val legacy = prefs[SELECTED_MODEL_ID]
                    if (!legacy.isNullOrBlank()) {
                        val oldProviderId = prefs[SELECTED_PROVIDER_ID]
                        if (!oldProviderId.isNullOrBlank() && prefs[modelKey(oldProviderId)] == null) {
                            prefs[modelKey(oldProviderId)] = legacy
                        }
                        prefs.remove(SELECTED_MODEL_ID)
                    }
                    prefs[SELECTED_PROVIDER_ID] = providerId
                }
            } catch (e: Exception) {
                android.util.Log.e("AiSelectionStore", "保存 AI 提供商失败", e)
            }
        }
    }

    /** 清空指定提供商的已选模型（如删除当前选中模型后同步持久化） */
    suspend fun clearModelId(context: Context, providerId: String) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs.remove(modelKey(providerId))
                    if (prefs[SELECTED_PROVIDER_ID] == providerId) prefs.remove(SELECTED_MODEL_ID)
                }
            } catch (e: Exception) {
                // DataStore 写入失败不阻断 UI，仅记录
                android.util.Log.e("AiSelectionStore", "清空 AI 已选模型失败", e)
            }
        }
    }

    suspend fun getProviderId(context: Context): String {
        return withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.data.first()[SELECTED_PROVIDER_ID]
                    ?: AiProviderRegistry.defaultProvider().providerId
            } catch (e: Exception) {
                AiProviderRegistry.defaultProvider().providerId
            }
        }
    }

    /** 读取指定提供商的已选模型；旧版单一模型数据首次读取时迁移到对应提供商 */
    suspend fun getModelId(context: Context, providerId: String): String? {
        return withContext(Dispatchers.IO) {
            try {
                val store = context.applicationContext.aiDataStore
                val prefs = store.data.first()
                val perProvider = prefs[modelKey(providerId)]
                if (perProvider != null) return@withContext perProvider
                val legacy = prefs[SELECTED_MODEL_ID]
                if (!legacy.isNullOrBlank() && prefs[SELECTED_PROVIDER_ID] == providerId) {
                    store.edit { p ->
                        p[modelKey(providerId)] = legacy
                        p.remove(SELECTED_MODEL_ID)
                    }
                    legacy
                } else {
                    null
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** 读取当前提供商的已选模型（供歌词生成等使用） */
    suspend fun getModelId(context: Context): String? = getModelId(context, getProviderId(context))

    /** AI 能力启用状态；从未设置过时默认开启 */
    suspend fun isAiEnabled(context: Context): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.data.first()[AI_ENABLED] ?: true
            } catch (e: Exception) {
                true
            }
        }
    }

    /** 持久化 AI 能力启用状态；写入失败不阻断 UI */
    suspend fun saveAiEnabled(context: Context, enabled: Boolean) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs[AI_ENABLED] = enabled
                }
            } catch (e: Exception) {
                android.util.Log.e("AiSelectionStore", "保存 AI 启用状态失败", e)
            }
        }
    }
}
