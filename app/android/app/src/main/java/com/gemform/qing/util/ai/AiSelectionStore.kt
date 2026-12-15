package com.gemform.qing.util.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.gemform.qing.util.datastore.aiDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * AI 已选提供商/模型的 DataStore 持久化。
 */
object AiSelectionStore {

    private val SELECTED_PROVIDER_ID = stringPreferencesKey("selected_provider_id")
    private val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")

    suspend fun save(context: Context, providerId: String, modelId: String) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs[SELECTED_PROVIDER_ID] = providerId
                    prefs[SELECTED_MODEL_ID] = modelId
                }
            } catch (e: Exception) {
                // DataStore 写入失败不阻断 UI，仅记录
                android.util.Log.e("AiSelectionStore", "保存 AI 选择失败", e)
            }
        }
    }

    /** 仅切换提供商：更新 providerId 并清空已选 modelId（模型属于不同厂商） */
    suspend fun saveProvider(context: Context, providerId: String) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs[SELECTED_PROVIDER_ID] = providerId
                    prefs.remove(SELECTED_MODEL_ID)
                }
            } catch (e: Exception) {
                android.util.Log.e("AiSelectionStore", "保存 AI 提供商失败", e)
            }
        }
    }

    /** 清空已选 modelId（如删除当前选中模型后同步持久化） */
    suspend fun clearModelId(context: Context) {
        withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.edit { prefs ->
                    prefs.remove(SELECTED_MODEL_ID)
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

    suspend fun getModelId(context: Context): String? {
        return withContext(Dispatchers.IO) {
            try {
                context.applicationContext.aiDataStore.data.first()[SELECTED_MODEL_ID]
            } catch (e: Exception) {
                null
            }
        }
    }
}
