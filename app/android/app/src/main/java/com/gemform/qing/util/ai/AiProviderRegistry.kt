package com.gemform.qing.util.ai

import com.gemform.qing.R

/** 请求头值中的 API KEY 占位符 */
private const val KEY_PLACEHOLDER = "<KEY>"

/** chatPath 中的模型占位符 */
private const val MODEL_PLACEHOLDER = "{model}"

/**
 * AI 提供商配置表（13 个，端点集中维护，新增/变更厂商只改这里）。
 *
 * @param providerId 提供商标识，作为 API KEY 存储 key 与模型缓存的 providerId
 * @param displayName 显示名
 * @param baseUrl 接口根地址（不含尾部斜杠）
 * @param modelPath 模型查询路径，null 表示该厂商无模型查询端点
 * @param openaiCompatible 是否 OpenAI 兼容协议（chat/completions + Bearer）
 * @param extraHeaders 附加请求头；值以 `<KEY>` 占位的会被替换为真实 API KEY
 *                  （如 Google 的 `x-goog-api-key: <KEY>`），其余为字面量
 * @param chatPath 测试连通的对话端点路径（相对 baseUrl）；`{model}` 占位替换为真实 modelId
 * @param logoRes 该厂商在提供商列表/模型页使用的本地 logo drawable 资源 id；
 *                0 表示无 logo，UI 侧隐藏 logo 位（不显示空白占位）
 */
data class AiProvider(
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val modelPath: String?,
    val openaiCompatible: Boolean,
    val extraHeaders: Map<String, String> = emptyMap(),
    val chatPath: String,
    val logoRes: Int = 0
) {
    /** 模型查询完整 URL；无查询端点时返回 null */
    fun modelUrl(): String? = modelPath?.let { baseUrl + it }

    /** 测试连通完整 URL；`{model}` 占位替换为真实 modelId */
    fun chatUrl(modelId: String): String = baseUrl + chatPath.replace(MODEL_PLACEHOLDER, modelId)

    /** 请求头值中的 `<KEY>` 占位替换为真实 API KEY；无占位时原样返回 */
    fun resolveHeaderValue(value: String, apiKey: String): String =
        if (value.contains(KEY_PLACEHOLDER)) value.replace(KEY_PLACEHOLDER, apiKey) else value
}

/**
 * 提供商注册表：顺序即 BottomSheet 展示顺序，第一项为默认提供商。
 */
object AiProviderRegistry {

    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_GOOGLE = "google"
    const val PROVIDER_ANTHROPIC = "anthropic"
    const val PROVIDER_MOONSHOT = "moonshot"
    const val PROVIDER_ZHIPU = "zhipu"
    const val PROVIDER_MINIMAX = "minimax"
    const val PROVIDER_ALIBABA = "alibaba"
    const val PROVIDER_DEEPSEEK = "deepseek"
    const val PROVIDER_BYTEDANCE = "bytedance"
    const val PROVIDER_TENCENT = "tencent"
    const val PROVIDER_BAIDU = "baidu"
    const val PROVIDER_XIAOMI = "xiaomi"
    const val PROVIDER_OPENROUTER = "openrouter"

    private const val OPENAI_CHAT_PATH = "/chat/completions"
    private const val GOOGLE_CHAT_PATH = "/models/{model}:generateContent"

    val providers: List<AiProvider> = listOf(
        AiProvider(
            providerId = PROVIDER_OPENAI,
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_openai
        ),
        AiProvider(
            providerId = PROVIDER_ANTHROPIC,
            displayName = "Anthropic",
            baseUrl = "https://api.anthropic.com",
            modelPath = "/v1/models",
            openaiCompatible = false,
            extraHeaders = mapOf(
                "x-api-key" to KEY_PLACEHOLDER,
                "anthropic-version" to "2023-06-01"
            ),
            chatPath = "/v1/messages",
            logoRes = R.drawable.ic_ai_logo_anthropic
        ),
        AiProvider(
            providerId = PROVIDER_GOOGLE,
            displayName = "Google",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            modelPath = "/models",
            openaiCompatible = false,
            extraHeaders = mapOf("x-goog-api-key" to KEY_PLACEHOLDER),
            chatPath = GOOGLE_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_google
        ),
        AiProvider(
            providerId = PROVIDER_MINIMAX,
            displayName = "MiniMax (稀宇科技)",
            baseUrl = "https://api.minimaxi.com/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_minimax
        ),
        AiProvider(
            providerId = PROVIDER_MOONSHOT,
            displayName = "Moonshot (月之暗面)",
            baseUrl = "https://api.moonshot.cn/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_moonshot
        ),
        AiProvider(
            providerId = PROVIDER_ALIBABA,
            displayName = "Alibaba (阿里巴巴)",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_alibaba
        ),
        AiProvider(
            providerId = PROVIDER_ZHIPU,
            displayName = "Zhipu (智谱华章)",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_zhipu
        ),
        AiProvider(
            providerId = PROVIDER_DEEPSEEK,
            displayName = "DeepSeek (深度求索)",
            baseUrl = "https://api.deepseek.com",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_deepseek
        ),
        AiProvider(
            providerId = PROVIDER_BYTEDANCE,
            displayName = "ByteDance (字节)",
            baseUrl = "https://ark.cn-beijing.volces.com",
            modelPath = null,
            openaiCompatible = true,
            chatPath = "/api/v3/chat/completions",
            logoRes = R.drawable.ic_ai_logo_bytedance
        ),
        AiProvider(
            providerId = PROVIDER_TENCENT,
            displayName = "Tencent (腾讯)",
            baseUrl = "https://tokenhub.tencentmaas.com/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_tencent
        ),
        AiProvider(
            providerId = PROVIDER_XIAOMI,
            displayName = "Xiaomi (小米)",
            baseUrl = "https://api.xiaomimimo.com/v1",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_xiaomi
        ),
        AiProvider(
            providerId = PROVIDER_BAIDU,
            displayName = "Baidu (百度)",
            baseUrl = "https://qianfan.baidubce.com/v2",
            modelPath = "/models",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_baidu
        ),
        AiProvider(
            providerId = PROVIDER_OPENROUTER,
            displayName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            modelPath = "/models/user",
            openaiCompatible = true,
            chatPath = OPENAI_CHAT_PATH,
            logoRes = R.drawable.ic_ai_logo_openrouter
        )
    )

    /** 默认提供商：列表第一项（OpenAI） */
    fun defaultProvider(): AiProvider = providers.first()

    fun byId(providerId: String): AiProvider? =
        providers.firstOrNull { it.providerId == providerId }
}
