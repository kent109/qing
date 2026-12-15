package com.gemform.qing.util.ai

import android.content.Context
import android.util.Log
import com.gemform.qing.R
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * AI 连通性测试客户端。
 * 统一发送 messages=[{role:user, content:"hi"}]、max_tokens=5 的轻量请求。
 * 非 OpenAI 兼容厂商（google/anthropic）走各自格式转换与额外请求头。
 */
object AiChatClient {

    private const val TAG = "AiChatClient"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    interface TestCallback {
        fun onSuccess()
        fun onFailure(message: String)
    }

    /**
     * 发送连通性测试请求。
     * @return 进行中的 Call，供 Activity 销毁时取消；参数不完整时返回 null 并直接回调失败
     */
    fun test(
        context: Context,
        provider: AiProvider,
        apiKey: String,
        modelId: String,
        callback: TestCallback
    ): Call? {
        if (apiKey.isBlank() || modelId.isBlank()) {
            callback.onFailure(context.getString(R.string.ai_error_save_key_first))
            return null
        }
        val request = buildRequest(provider, apiKey, modelId)
        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                Log.e(TAG, "连通性测试失败: ${e.message}")
                callback.onFailure(context.getString(R.string.ai_error_network, e.message))
            }

            override fun onResponse(call: Call, response: Response) {
                if (call.isCanceled()) return
                response.use {
                    if (!it.isSuccessful) {
                        callback.onFailure(context.getString(R.string.ai_error_http, it.code))
                        return
                    }
                    callback.onSuccess()
                }
            }
        })
        return call
    }

    private fun buildRequest(provider: AiProvider, apiKey: String, modelId: String): Request {
        val body = buildRequestBody(provider, modelId)
        val builder = Request.Builder()
            .url(provider.chatUrl(modelId))
            .post(body.toRequestBody(jsonMediaType))
            .header("User-Agent", "Qing/1.0")

        if (provider.openaiCompatible) {
            builder.header("Authorization", "Bearer $apiKey")
        } else {
            for ((name, value) in provider.extraHeaders) {
                builder.header(name, provider.resolveHeaderValue(value, apiKey))
            }
        }
        return builder.build()
    }

    /** 构造请求体：OpenAI 兼容用 chat/completions 格式；google/anthropic 走各自格式 */
    private fun buildRequestBody(provider: AiProvider, modelId: String): String {
        return if (provider.openaiCompatible) {
            buildOpenAiBody(modelId)
        } else {
            when (provider.providerId) {
                AiProviderRegistry.PROVIDER_GOOGLE -> buildGoogleBody(modelId)
                AiProviderRegistry.PROVIDER_ANTHROPIC -> buildAnthropicBody(modelId)
                else -> buildOpenAiBody(modelId)
            }
        }
    }

    private fun buildOpenAiBody(modelId: String): String {
        val messages = JSONArray().put(
            JSONObject().put("role", "user").put("content", "hi")
        )
        return JSONObject()
            .put("model", modelId)
            .put("messages", messages)
            .put("max_tokens", 5)
            .toString()
    }

    private fun buildGoogleBody(modelId: String): String {
        val contents = JSONArray().put(
            JSONObject().put(
                "parts", JSONArray().put(JSONObject().put("text", "hi"))
            )
        )
        return JSONObject()
            .put("contents", contents)
            .put(
                "generationConfig", JSONObject().put("maxOutputTokens", 5)
            )
            .toString()
    }

    private fun buildAnthropicBody(modelId: String): String {
        val messages = JSONArray().put(
            JSONObject().put("role", "user").put("content", "hi")
        )
        return JSONObject()
            .put("model", modelId)
            .put("messages", messages)
            .put("max_tokens", 5)
            .toString()
    }
}
