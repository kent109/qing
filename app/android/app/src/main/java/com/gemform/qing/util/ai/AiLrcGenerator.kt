package com.gemform.qing.util.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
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
 * AI 歌词生成器。
 *
 * 职责：配置可用性校验 → prompt 构造 → 按提供商协议发请求 → 解析响应 → 提取 LRC 元标签。
 * prompt 固定英文模板（格式约束遵从度稳定，三家协议通用），歌词语言由 AI 依歌名/歌手名自行决定。
 * 专辑名与时长用 LRC 标准元标签（[al:]、[length:]）承载，解析后从正文剥离。
 */
object AiLrcGenerator {

    private const val TAG = "AiLrcGenerator"

    /** 单次生成的最大输出 token 数，覆盖完整 LRC（正文 + 元标签） */
    private const val MAX_OUTPUT_TOKENS = 4096

    /** 读取超时（毫秒），即 90s */
    private const val READ_TIMEOUT_MILLIS = 90000L

    /** 匹配 [al:专辑名] 元标签 */
    private val ALBUM_TAG_REGEX = Regex("""^\[al:(.+?)]$""")

    /** 匹配 [length:mm:ss] 元标签 */
    private val LENGTH_TAG_REGEX = Regex("""^\[length:(\d{1,3}):(\d{1,2})]$""")

    /** 匹配 LRC 时间戳 [mm:ss.xx] / [mm:ss.xxx] */
    private val TIMESTAMP_REGEX = Regex("""\[\d{1,2}:\d{2}[.:]\d{2,3}]""")

    /** markdown 代码围栏行（模型偶尔会带上，需剥离） */
    private val FENCE_REGEX = Regex("""^`{3,}.*$""")

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15L, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * AI 歌词生成 prompt 模板（单条 user message）。
     * 占位符 {artist} / {title} 在构造时替换为 trim 后的输入。
     */
    private val PROMPT_TEMPLATE = """
        You are a professional lyricist. Write original, complete lyrics for a song titled "{title}" by artist "{artist}".

        Relevance requirements (highest priority):
        - The lyrics MUST be about this exact title and artist. Repeat the exact song title in the hook or chorus so it is unmistakably the subject.
        - Build verses around imagery, mood and a story that fit the title and the artist style.
        - If you do not know a real song with this title, still compose an original song whose theme is clearly derived from the title and whose tone suits the artist. NEVER fall back to generic filler lyrics unrelated to the title.

        Strict rules:
        1. Output plain LRC text only. No markdown code fences, no explanations, no extra commentary.
        2. Write the lyrics in the language that matches the song title and artist name. Never translate the song into another language.
        3. Optionally begin with LRC metadata tags, each on its own line, before any lyric line:
           [al:<album name>] — include only when you are confident about the actual album name; omit otherwise.
           [length:<mm:ss>] — the estimated total song duration.
        4. After the metadata tags, output one lyric line per line, each prefixed with a millisecond timestamp tag [mm:ss.xxx], starting from [00:00.000] and advancing realistically across the estimated duration.
    """.trimIndent()

    /** AI 能力可用性状态 */
    enum class Availability {
        /** 配置齐全，可发起生成 */
        READY,

        /** AI 能力开关未开启 */
        AI_DISABLED,

        /** 未选择提供商或未选择模型 */
        PROVIDER_OR_MODEL_MISSING,

        /** 目标提供商未保存 API KEY */
        API_KEY_MISSING
    }

    /**
     * 生成结果。
     * @param lrcContent 已剥离 [al:] / [length:] 元标签行的歌词正文
     * @param albumName 专辑名；模型未返回时为 null
     * @param durationSeconds 时长（秒）；模型未返回时为 null
     */
    data class AiLrcResult(
        val lrcContent: String,
        val albumName: String?,
        val durationSeconds: Double?
    )

    /**
     * 配置前置校验：AI 开关 → 提供商/模型 → API KEY。
     * 供宿主在点击入口时先行拦截，未 READY 时不应发起生成请求。
     */
    suspend fun checkAvailability(context: Context): Availability {
        if (!AiSelectionStore.isAiEnabled(context)) return Availability.AI_DISABLED
        val providerId = AiSelectionStore.getProviderId(context)
        val modelId = AiSelectionStore.getModelId(context)
        if (providerId.isBlank() || modelId.isNullOrBlank()) {
            return Availability.PROVIDER_OR_MODEL_MISSING
        }
        if (AiApiKeyStore.read(context, providerId).isNullOrBlank()) {
            return Availability.API_KEY_MISSING
        }
        return Availability.READY
    }

    /**
     * 发起 AI 歌词生成。
     * 内部保留兜底校验：配置不全时直接回调失败文案且不发起网络请求。
     *
     * @param onSuccess 生成成功回调（统一在主线程执行）
     * @param onFailure 生成失败回调（统一在主线程执行，文案可直接 toast）
     * @return 进行中的 Call，供宿主在页面销毁/弹窗关闭时取消；配置不全时返回 null
     */
    suspend fun generate(
        context: Context,
        artist: String,
        title: String,
        onSuccess: (AiLrcResult) -> Unit,
        onFailure: (String) -> Unit
    ): Call? {
        val availability = checkAvailability(context)
        if (availability != Availability.READY) {
            val failureResId = when (availability) {
                Availability.AI_DISABLED -> R.string.ai_lrc_disabled
                Availability.PROVIDER_OR_MODEL_MISSING -> R.string.ai_lrc_no_model
                Availability.API_KEY_MISSING -> R.string.ai_lrc_no_api_key
                Availability.READY -> R.string.ai_lrc_failed
            }
            onFailure(context.getString(failureResId))
            return null
        }
        val providerId = AiSelectionStore.getProviderId(context)
        val modelId = AiSelectionStore.getModelId(context).orEmpty()
        val apiKey = AiApiKeyStore.read(context, providerId).orEmpty()
        val provider = AiProviderRegistry.byId(providerId) ?: AiProviderRegistry.defaultProvider()
        val request = buildRequest(provider, apiKey, modelId, buildPrompt(artist, title))
        val call = client.newCall(request)
        enqueue(call, context, provider, onSuccess, onFailure)
        return call
    }

    /** 发起异步请求；失败与成功都切回主线程回调宿主 */
    private fun enqueue(
        call: Call,
        context: Context,
        provider: AiProvider,
        onSuccess: (AiLrcResult) -> Unit,
        onFailure: (String) -> Unit
    ) {
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled()) return
                Log.e(TAG, "AI 歌词生成失败: ${e.message}")
                postToMain(call) {
                    onFailure(context.getString(R.string.ai_error_network, e.message))
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (call.isCanceled()) return
                handleResponse(call, response, context, provider, onSuccess, onFailure)
            }
        })
    }

    /** 解析响应正文并回调结果 */
    private fun handleResponse(
        call: Call,
        response: Response,
        context: Context,
        provider: AiProvider,
        onSuccess: (AiLrcResult) -> Unit,
        onFailure: (String) -> Unit
    ) {
        response.use {
            if (!it.isSuccessful) {
                postToMain(call) {
                    onFailure(context.getString(R.string.ai_error_http, it.code))
                }
                return
            }
            val bodyText = it.body.string()
            if (bodyText.isBlank()) {
                postToMain(call) {
                    onFailure(context.getString(R.string.ai_error_empty_response))
                }
                return
            }
            val content = try {
                extractContent(provider, bodyText)
            } catch (e: Exception) {
                postToMain(call) {
                    onFailure(context.getString(R.string.ai_error_parse, e.message ?: ""))
                }
                return
            }
            val parsed = parseLrc(content)
            if (parsed == null) {
                postToMain(call) {
                    onFailure(context.getString(R.string.ai_lrc_empty_result))
                }
                return
            }
            postToMain(call) { onSuccess(parsed) }
        }
    }

    /** 构造请求：URL、鉴权头与请求体按提供商协议分派 */
    private fun buildRequest(
        provider: AiProvider,
        apiKey: String,
        modelId: String,
        prompt: String
    ): Request {
        val body = buildRequestBody(provider, modelId, prompt)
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

    /** 构造请求体：OpenAI 兼容与 Anthropic 用 max_tokens，Google 用 generationConfig.maxOutputTokens */
    private fun buildRequestBody(provider: AiProvider, modelId: String, prompt: String): String {
        val userMessage = JSONObject().put("role", "user").put("content", prompt)
        return when {
            provider.openaiCompatible -> JSONObject()
                .put("model", modelId)
                .put("messages", JSONArray().put(userMessage))
                .put("max_tokens", MAX_OUTPUT_TOKENS)
                .toString()
            provider.providerId == AiProviderRegistry.PROVIDER_GOOGLE -> JSONObject()
                .put(
                    "contents",
                    JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
                )
                .put("generationConfig", JSONObject().put("maxOutputTokens", MAX_OUTPUT_TOKENS))
                .toString()
            else -> JSONObject()
                .put("model", modelId)
                .put("messages", JSONArray().put(userMessage))
                .put("max_tokens", MAX_OUTPUT_TOKENS)
                .toString()
        }
    }

    /** 按协议提取响应正文：OpenAI 兼容 / Google / Anthropic */
    private fun extractContent(provider: AiProvider, body: String): String {
        val root = JSONObject(body)
        if (provider.openaiCompatible) {
            val choices = root.getJSONArray("choices")
            return choices.getJSONObject(0).getJSONObject("message").optString("content")
        }
        return when (provider.providerId) {
            AiProviderRegistry.PROVIDER_GOOGLE -> {
                val parts = root.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                buildString {
                    for (i in 0 until parts.length()) {
                        append(parts.getJSONObject(i).optString("text"))
                    }
                }
            }
            AiProviderRegistry.PROVIDER_ANTHROPIC -> {
                val blocks = root.getJSONArray("content")
                buildString {
                    for (i in 0 until blocks.length()) {
                        val block = blocks.getJSONObject(i)
                        if (block.optString("type") == "text") append(block.optString("text"))
                    }
                }
            }
            else -> ""
        }
    }

    /**
     * 解析 LRC 正文：剥离 [al:] / [length:] 元标签行，提取元数据。
     * 剥离后正文为空或不含任何时间戳行时返回 null（无效结果）。
     */
    private fun parseLrc(raw: String): AiLrcResult? {
        var albumName: String? = null
        var durationSeconds: Double? = null
        val bodyLines = mutableListOf<String>()
        val cleanedLines = raw.lines().filterNot { FENCE_REGEX.matches(it.trim()) }
        for (rawLine in cleanedLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val albumMatch = ALBUM_TAG_REGEX.matchEntire(line)
            if (albumMatch != null) {
                albumName = albumMatch.groupValues[1].trim().ifEmpty { null }
                continue
            }
            val lengthMatch = LENGTH_TAG_REGEX.matchEntire(line)
            if (lengthMatch != null) {
                val minutes = lengthMatch.groupValues[1].toDoubleOrNull()
                val seconds = lengthMatch.groupValues[2].toDoubleOrNull()
                if (minutes != null && seconds != null) {
                    durationSeconds = minutes * 60 + seconds
                }
                continue
            }
            bodyLines.add(rawLine)
        }
        val body = bodyLines.joinToString("\n").trim()
        if (body.isEmpty()) return null
        val hasTimestamp = bodyLines.any { TIMESTAMP_REGEX.containsMatchIn(it) }
        if (!hasTimestamp) return null
        return AiLrcResult(body, albumName, durationSeconds)
    }

    /** 用歌名/歌手名填充 prompt 模板 */
    private fun buildPrompt(artist: String, title: String): String =
        PROMPT_TEMPLATE
            .replace("{artist}", artist.trim())
            .replace("{title}", title.trim())

    /** 切回主线程回调；请求已被取消时不再回调宿主 */
    private fun postToMain(call: Call, action: () -> Unit) {
        mainHandler.post {
            if (!call.isCanceled()) action()
        }
    }
}
