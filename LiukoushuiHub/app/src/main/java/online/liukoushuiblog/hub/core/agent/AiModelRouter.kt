package online.liukoushuiblog.hub.core.agent

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.tools.ToolRegistry as KoogToolRegistry
import ai.koog.http.client.ktor.KtorKoogHttpClient
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.llm.LLMProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import online.liukoushuiblog.hub.core.datastore.TokenManager
import javax.inject.Inject
import javax.inject.Singleton

enum class ModelTier(val key: String, val label: String, val timeoutMs: Long) {
    FAST("FAST", "极速响应", 15_000L),
    REASONING("REASONING", "深度思考", 60_000L);

    companion object {
        fun fromKey(raw: String?): ModelTier =
            if (raw.equals("REASONING", ignoreCase = true)) REASONING else FAST
    }
}

/**
 * 统一 AI 模型网关路由器（对接 VPS ai-gateway）：
 * - FAST (15s 超时) 用于首页每日建议、意图识别与快响应对话；
 * - REASONING (60s 超时) 用于复杂日程拆解、长期复盘与多工具链式推理。
 */
@Singleton
class AiModelRouter private constructor(
    private val tokenManager: TokenManager,
    private val ktorHttpClientProvider: () -> HttpClient
) {
    @Inject
    constructor(
        tokenManager: TokenManager,
        ktorHttpClient: HttpClient
    ) : this(tokenManager, { ktorHttpClient })

    constructor(tokenManager: TokenManager) : this(tokenManager, { HttpClient(OkHttp) })

    fun isConfigured(): Boolean = tokenManager.getCachedDeepSeekApiKey().isNotBlank()

    fun resolveLLModel(tier: ModelTier): LLModel {
        val configured = tokenManager.getCachedDeepSeekModel().trim().ifBlank { "deepseek-chat" }
        val modelId = when (tier) {
            ModelTier.FAST -> configured
            ModelTier.REASONING -> if (configured.contains("reason", ignoreCase = true)) configured else configured
        }
        return LLModel(
            provider = LLMProvider.OpenAI,
            id = modelId,
            capabilities = listOf(
                LLMCapability.Completion,
                LLMCapability.Tools,
                LLMCapability.Temperature,
                LLMCapability.OpenAIEndpoint.Completions
            )
        )
    }

    fun createOpenAiExecutor(tier: ModelTier): MultiLLMPromptExecutor? {
        val apiKey = tokenManager.getCachedDeepSeekApiKey().trim()
        if (apiKey.isBlank()) return null

        return try {
            val rootBaseUrl = normalizeGatewayBaseUrl(tokenManager.getCachedAiBaseUrl())
            val settings = OpenAIClientSettings(
                baseUrl = rootBaseUrl,
                timeoutConfig = ConnectionTimeoutConfig(
                    requestTimeoutMillis = tier.timeoutMs,
                    connectTimeoutMillis = 8_000L,
                    socketTimeoutMillis = tier.timeoutMs
                )
            )
            val baseClient = ktorHttpClientProvider()
            val client = OpenAILLMClient(
                apiKey = apiKey,
                settings = settings,
                httpClientFactory = KtorKoogHttpClient.Factory(baseClient = baseClient)
            )
            MultiLLMPromptExecutor(client)
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun generateQuickText(
        systemPrompt: String,
        userPrompt: String,
        tier: ModelTier = ModelTier.FAST
    ): String? = withContext(Dispatchers.IO) {
        val executor = createOpenAiExecutor(tier) ?: return@withContext null
        val model = resolveLLModel(tier)
        withTimeoutOrNull(tier.timeoutMs) {
            try {
                val agent = AIAgent(
                    promptExecutor = executor,
                    llmModel = model,
                    toolRegistry = KoogToolRegistry { },
                    systemPrompt = systemPrompt,
                    maxIterations = 6
                )
                agent.run(userPrompt).trim().takeIf { it.isNotBlank() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }
    }

    companion object {
        /**
         * OpenAIClientSettings 默认使用 "v1/chat/completions" 路径，因此规范化移除末尾斜杠与 "/v1" 以防双拼 "/v1/v1"。
         */
        fun normalizeGatewayBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            return if (trimmed.endsWith("/v1", ignoreCase = true)) {
                trimmed.dropLast(3).trimEnd('/')
            } else {
                trimmed.ifBlank { "https://magpie.example.com" }
            }
        }
    }
}
