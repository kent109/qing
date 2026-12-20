package com.gemform.qing.util.ai

import android.content.Context
import android.util.Log
import com.gemform.qing.R
import com.gemform.qing.database.MusicDatabase
import com.gemform.qing.model.AiModelEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 模型拉取/筛选/缓存仓库。
 * - 拉取：OkHttp 异步 Callback，Activity 销毁时取消
 * - 筛选：关键词黑名单排除多模态模型
 * - 缓存：写 Room；重新查询时仅当新结果非空且 id 集合与库中不一致才覆盖非自定义记录
 */
object AiModelRepository {

    private const val TAG = "AiModelRepository"

    /** 多模态模型关键词黑名单（小写匹配） */
    private val BLACKLIST = listOf(
        "vision", "dall-e", "tts", "whisper", "embedding", "image", "video", "audio"
    )

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    interface ModelCallback {
        fun onSuccess(models: List<AiModelEntity>)
        fun onFailure(message: String)
    }

    /** 该厂商的模型缓存流 */
    fun observeModels(context: Context, providerId: String): Flow<List<AiModelEntity>> {
        return MusicDatabase.getDatabase(context).aiModelDao().getByProvider(providerId)
    }

    /**
     * 拉取该厂商模型列表（OkHttp 异步）。
     * 成功回调返回筛选后的实体列表（尚未写库，由调用方决定写库时机）。
     */
    fun fetchModels(
        context: Context,
        provider: AiProvider,
        apiKey: String,
        callback: ModelCallback
    ): Call? {
        val url = provider.modelUrl()
        if (url.isNullOrBlank()) {
            callback.onFailure(context.getString(R.string.ai_error_no_model_endpoint))
            return null
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Qing/1.0")

        if (provider.openaiCompatible) {
            request.header("Authorization", "Bearer $apiKey")
        } else {
            for ((name, value) in provider.extraHeaders) {
                request.header(name, provider.resolveHeaderValue(value, apiKey))
            }
        }
        val built = request.build()

        val call = client.newCall(built)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                Log.e(TAG, "模型查询失败: ${e.message}")
                callback.onFailure(context.getString(R.string.ai_error_network, e.message))
            }

            override fun onResponse(call: Call, response: Response) {
                if (call.isCanceled()) return
                if (!response.isSuccessful) {
                    callback.onFailure(context.getString(R.string.ai_error_http, response.code))
                    return
                }
                val body = response.body?.string()
                if (body.isNullOrBlank()) {
                    callback.onFailure(context.getString(R.string.ai_error_empty_response))
                    return
                }
                try {
                    val models = parseModels(body, provider.providerId)
                    callback.onSuccess(models)
                } catch (e: Exception) {
                    Log.e(TAG, "解析模型列表失败: ${e.message}", e)
                    callback.onFailure(context.getString(R.string.ai_error_parse, e.message))
                }
            }
        })
        return call
    }

    /** 解析 OpenAI 兼容 models 响应，按黑名单筛选文本模型 */
    private fun parseModels(json: String, providerId: String): List<AiModelEntity> {
        val root = JSONObject(json)
        val data = root.optJSONArray("data") ?: JSONArray()
        val now = System.currentTimeMillis()
        val result = mutableListOf<AiModelEntity>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val modelId = item.optString("id").trim()
            if (modelId.isEmpty()) continue
            if (isMultimodal(modelId)) continue
            result.add(
                AiModelEntity(
                    providerId = providerId,
                    modelId = modelId,
                    displayName = modelId,
                    isCustom = false,
                    createdAt = now
                )
            )
        }
        return result
    }

    /** 关键词黑名单：命中任一即视为多模态模型 */
    private fun isMultimodal(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return BLACKLIST.any { lower.contains(it) }
    }

    /**
     * 重新查询覆盖逻辑：
     * 新结果非空且其 modelId 集合与库中该厂商集合不一致 → 删除旧的非自定义记录、写入新记录；
     * 空结果不处理（保留旧列表）。
     */
    suspend fun refreshCache(
        context: Context,
        providerId: String,
        newModels: List<AiModelEntity>
    ): Boolean = withContext(Dispatchers.IO) {
        if (newModels.isEmpty()) return@withContext false
        val dao = MusicDatabase.getDatabase(context).aiModelDao()
        val oldIds = dao.getModelIds(providerId).toSet()
        val newIds = newModels.map { it.modelId }.toSet()
        if (oldIds == newIds) return@withContext false
        dao.deleteNonCustomByProvider(providerId)
        dao.insertAll(newModels)
        true
    }

    /** 是否已有缓存（用于判断首次进入是否需要拉取） */
    suspend fun hasCache(context: Context, providerId: String): Boolean {
        return MusicDatabase.getDatabase(context).aiModelDao()
            .getModelIds(providerId).isNotEmpty()
    }

    /** 本地缓存中是否存在指定模型（切回提供商时校验已选模型是否仍有效） */
    suspend fun isModelCached(context: Context, providerId: String, modelId: String): Boolean =
        withContext(Dispatchers.IO) {
            MusicDatabase.getDatabase(context).aiModelDao().find(providerId, modelId) != null
        }

    /** 写入缓存（首次查询成功） */
    suspend fun saveCache(
        context: Context,
        providerId: String,
        models: List<AiModelEntity>
    ) = withContext(Dispatchers.IO) {
        if (models.isEmpty()) return@withContext
        MusicDatabase.getDatabase(context).aiModelDao().insertAll(models)
    }

    /** 按主键 id 删除模型（列表长按删除） */
    suspend fun deleteModel(context: Context, entity: AiModelEntity) {
        withContext(Dispatchers.IO) {
            MusicDatabase.getDatabase(context).aiModelDao().deleteById(entity.id)
        }
    }

    /** 手动添加自定义模型（trim 后非空） */
    suspend fun addCustomModel(
        context: Context,
        providerId: String,
        rawName: String
    ): AiModelEntity? = withContext(Dispatchers.IO) {
        val name = rawName.trim()
        if (name.isEmpty()) return@withContext null
        val dao = MusicDatabase.getDatabase(context).aiModelDao()
        val existing: AiModelEntity? = dao.find(providerId, name)
        if (existing != null) return@withContext existing
        val entity = AiModelEntity(
            providerId = providerId,
            modelId = name,
            displayName = name,
            isCustom = true,
            createdAt = System.currentTimeMillis()
        )
        dao.insertAll(listOf(entity))
        entity
    }
}
