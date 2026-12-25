package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.core.util.WebClipContent
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.model.AiBlogDraft
import online.liukoushuiblog.hub.data.model.AiParsedTodoItem
import online.liukoushuiblog.hub.data.model.AiQuickTodoBatchResult
import online.liukoushuiblog.hub.data.model.AiTodoExtractionResult
import online.liukoushuiblog.hub.data.model.CompactTodoItem
import online.liukoushuiblog.hub.data.model.DeepSeekChatMessage
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekResponseFormat
import online.liukoushuiblog.hub.data.model.HaloDraftFormatter
import online.liukoushuiblog.hub.data.model.OpenAiSseChunk
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * 自然语言Vikunja解析耗时可观测指标
 */
data class TodoParseMetrics(
    val path: String,
    val localParseMs: Long,
    val llmFirstTokenMs: Long? = null,
    val llmTotalMs: Long? = null,
    val itemCount: Int = 0
)

/**
 * 流式Vikunja解析事件（支持本地规则命中、NDJSON 流式逐条吐出与超时降级）
 */
sealed interface TodoParseStreamEvent {
    data class ItemReady(
        val item: AiParsedTodoItem,
        val source: String
    ) : TodoParseStreamEvent

    data class Completed(
        val metrics: TodoParseMetrics
    ) : TodoParseStreamEvent

    data class Failed(
        val error: Throwable,
        val metrics: TodoParseMetrics
    ) : TodoParseStreamEvent
}

data class SemanticSearchCandidate(
    val key: String,
    val typeLabel: String,
    val title: String,
    val snippet: String,
    val dateStr: String
)

data class SemanticSearchAnswer(
    val answer: String,
    val matchedKeys: List<String>
)

@Singleton
class DeepSeekAiRepository private constructor(
    private val apiService: DeepSeekApiService,
    private val tokenManager: TokenManager,
    private val json: Json,
    private val fastHttpClient: OkHttpClient?,
    @Suppress("UNUSED_PARAMETER") unusedMarker: Int
) {
    @Inject
    constructor(
        apiService: DeepSeekApiService,
        tokenManager: TokenManager,
        json: Json,
        @Named("DeepSeekFastOkHttpClient") fastHttpClient: OkHttpClient
    ) : this(apiService, tokenManager, json, fastHttpClient, 0)

    constructor(
        apiService: DeepSeekApiService,
        tokenManager: TokenManager,
        json: Json
    ) : this(apiService, tokenManager, json, null, 0)

    /**
     * 调用 DeepSeek 官方 API / Magpie AI 网关，智能分析便签内容并提取为 Vikunja任务
     */
    suspend fun analyzeMemoToTodo(content: String): Result<AiTodoExtractionResult> {
        val now = LocalDate.now()
        val dayOfWeek = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.CHINESE)
        val dateContext = "$now ($dayOfWeek)"

        val systemPrompt = """
            你是一个专门为 LiukoushuiHub 个人数字空间服务的高级任务分析助手。
            你的职责是将用户的便签/备忘随手记分析提炼为高质量的行动待办任务 (待办 Todo)。
            当前参考基准日期为：$dateContext。

            请严格以 JSON 格式输出，不要包含任何额外的非 JSON 说明文本：
            {
              "title": "精炼且具体的行动任务标题（动宾短语为主，5~25字，如'提交电工材料第四次作业'、'购买周日返程高铁票'）",
              "description": "便签中提取出的关键细节、行动要点、补充说明（去除冗余客套寒暄，条理清晰）",
              "priority": 优先级数字 (0: 普通, 1: 低优, 2: 中优, 3: 紧急/高优),
              "dueDate": "截止日期，格式为 YYYY-MM-DD。若便签无明确或相对时间提示，则必须输出 null"
            }

            【分析规则】：
            1. 任务标题必须直接、具有行动力，严禁出现'待办:'、'任务:'等冗余前缀。
            2. 相对日期推导：结合基准日期 $dateContext，精确推导'今天'、'明天'、'后天'、'周三'、'下周五'、'月底'等。如推导得出具体日期，填入 dueDate；若没有涉及任何时间，填 null。
            3. 优先级判定：
               - 3 (紧急/高优)：含有'紧急'、'尽快'、'马上'、'截止日'、'今天必须'、重大考试缴费。
               - 2 (中优)：有明确近期截止期限、工作学业任务、约定会议。
               - 1 (低优)：休闲娱乐、'有空看看'、阅读清单、长期想法。
               - 0 (普通)：日常一般事务。
        """.trimIndent()

        val userPrompt = """
            请分析以下便签内容，提取待办任务：
            \"\"\"
            ${content.trim()}
            \"\"\"
        """.trimIndent()

        return executeChatCompletion(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseFormat = DeepSeekResponseFormat("json_object"),
            temperature = 0.1
        ).mapCatching { raw ->
            json.decodeFromString<AiTodoExtractionResult>(extractJsonPayload(raw))
        }
    }

    /**
     * AI 自然语言快建Vikunja / 复杂目标拆解（混合分流：本地规则前置拦截 + 低延迟极简 Schema + 关闭 Thinking）
     */
    suspend fun parseNaturalLanguageTasks(
        input: String,
        splitComplex: Boolean = false,
        now: LocalDateTime = LocalDateTime.now(),
        timeoutMs: Long = FAST_TODO_TIMEOUT_MS
    ): Result<List<AiParsedTodoItem>> {
        val trimmedInput = input.trim()
        if (trimmedInput.isBlank()) {
            return Result.failure(IllegalArgumentException("请输入需要识别或拆解的内容"))
        }

        // 1. 本地规则前置拦截（耗时通常 < 5ms，直接跳过 LLM 网络开销）
        when (val local = LocalTodoParser.parse(trimmedInput, splitComplex = splitComplex, now = now)) {
            is LocalTodoParseOutcome.Hit -> {
                logTiming("path=LOCAL_RULE local_parse_ms=${local.elapsedMs} llm_parse_ms=0 items=${local.items.size}")
                return Result.success(local.items)
            }
            is LocalTodoParseOutcome.Miss -> {
                logTiming("path=LOCAL_MISS reason=${local.reason} local_parse_ms=${local.elapsedMs}")
            }
        }

        val (systemPrompt, userPrompt) = buildFastTodoPrompts(trimmedInput, splitComplex, now, ndjsonMode = false)
        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val configuredModel = tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        val fastModel = resolveFastTodoModel(configuredModel, baseUrl)
        val llmStartNs = System.nanoTime()

        return try {
            withTimeout(timeoutMs) {
                executeChatCompletion(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    responseFormat = DeepSeekResponseFormat("json_object"),
                    temperature = 0.1,
                    modelOverride = fastModel,
                    reasoningEffort = if (shouldDisableReasoning(fastModel, baseUrl)) "none" else null,
                    maxTokens = FAST_TODO_MAX_TOKENS
                )
            }.mapCatching { raw ->
                val llmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
                val parsed = parseQuickTodoBatchPayload(raw, json)
                if (parsed.isEmpty()) {
                    throw IllegalStateException("AI 未能解析出有效的待办事项，请尝试补充更具体的描述")
                }
                logTiming("path=LLM_JSON model=$fastModel llm_parse_ms=$llmMs items=${parsed.size}")
                parsed
            }
        } catch (timeout: TimeoutCancellationException) {
            val llmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
            logTiming("path=LLM_JSON_TIMEOUT model=$fastModel llm_parse_ms=$llmMs")
            Result.failure(IllegalStateException("AI 解析超时（>${timeoutMs}ms）", timeout))
        }
    }

    /**
     * 混合流式自然语言Vikunja解析（支持本地 < 5ms 秒返 + 网关 SSE/NDJSON 逐条吐出 + 5000ms 硬超时熔断）
     */
    fun parseNaturalLanguageTasksStream(
        input: String,
        splitComplex: Boolean = false,
        now: LocalDateTime = LocalDateTime.now(),
        timeoutMs: Long = FAST_TODO_TIMEOUT_MS
    ): Flow<TodoParseStreamEvent> = flow {
        val trimmedInput = input.trim()
        if (trimmedInput.isBlank()) {
            val metrics = TodoParseMetrics(path = "INVALID", localParseMs = 0L)
            emit(TodoParseStreamEvent.Failed(IllegalArgumentException("请输入需要识别或拆解的内容"), metrics))
            return@flow
        }

        val localOutcome = LocalTodoParser.parse(trimmedInput, splitComplex = splitComplex, now = now)
        if (localOutcome is LocalTodoParseOutcome.Hit) {
            localOutcome.items.forEach { item ->
                emit(TodoParseStreamEvent.ItemReady(item = item, source = "LOCAL_RULE"))
            }
            val metrics = TodoParseMetrics(
                path = "LOCAL_RULE",
                localParseMs = localOutcome.elapsedMs,
                itemCount = localOutcome.items.size
            )
            logTiming("path=LOCAL_RULE local_parse_ms=${localOutcome.elapsedMs} llm_parse_ms=0 items=${localOutcome.items.size}")
            emit(TodoParseStreamEvent.Completed(metrics))
            return@flow
        }

        val localMissMs = (localOutcome as LocalTodoParseOutcome.Miss).elapsedMs
        val localReason = localOutcome.reason
        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val apiKey = tokenManager.getCachedDeepSeekApiKey().trim()
        val isServerManagedProxy = AppConfig.isServerManagedEndpoint(baseUrl)
        if (apiKey.isBlank() && !isServerManagedProxy) {
            emit(
                TodoParseStreamEvent.Failed(
                    IllegalStateException("请先前往「设置」配置您的 AI 访问密钥开启智能分析"),
                    TodoParseMetrics(path = "UNCONFIGURED", localParseMs = localMissMs)
                )
            )
            return@flow
        }

        val configuredModel = tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        val fastModel = resolveFastTodoModel(configuredModel, baseUrl)
        val reasoningEffort = if (shouldDisableReasoning(fastModel, baseUrl)) "none" else null
        val llmStartNs = System.nanoTime()
        var firstTokenMs: Long? = null
        var emittedCount = 0

        try {
            if (fastHttpClient != null) {
                val (streamSystemPrompt, streamUserPrompt) = buildFastTodoPrompts(
                    trimmedInput,
                    splitComplex,
                    now,
                    ndjsonMode = true
                )
                streamCompactTodoItemsFlow(
                    client = fastHttpClient,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    model = fastModel,
                    reasoningEffort = reasoningEffort,
                    systemPrompt = streamSystemPrompt,
                    userPrompt = streamUserPrompt,
                    timeoutMs = timeoutMs,
                    now = now,
                    onFirstToken = {
                        if (firstTokenMs == null) {
                            firstTokenMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
                        }
                    }
                ).collect { item ->
                    emittedCount++
                    emit(TodoParseStreamEvent.ItemReady(item = item, source = "LLM_STREAM"))
                }
                if (emittedCount > 0) {
                    val totalLlmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
                    val metrics = TodoParseMetrics(
                        path = "LLM_STREAM",
                        localParseMs = localMissMs,
                        llmFirstTokenMs = firstTokenMs,
                        llmTotalMs = totalLlmMs,
                        itemCount = emittedCount
                    )
                    logTiming(
                        "path=LLM_STREAM reason=$localReason model=$fastModel local_parse_ms=$localMissMs first_token_ms=$firstTokenMs llm_parse_ms=$totalLlmMs items=$emittedCount"
                    )
                    emit(TodoParseStreamEvent.Completed(metrics))
                    return@flow
                }
            }

            // Fallback 到 JSON completion（例如测试环境注入 fake Retrofit service 或流式返回为空）
            val (jsonSystemPrompt, jsonUserPrompt) = buildFastTodoPrompts(
                trimmedInput,
                splitComplex,
                now,
                ndjsonMode = false
            )
            val rawResult = withTimeout(timeoutMs) {
                executeChatCompletion(
                    systemPrompt = jsonSystemPrompt,
                    userPrompt = jsonUserPrompt,
                    responseFormat = DeepSeekResponseFormat("json_object"),
                    temperature = 0.1,
                    modelOverride = fastModel,
                    reasoningEffort = reasoningEffort,
                    maxTokens = FAST_TODO_MAX_TOKENS
                )
            }
            val raw = rawResult.getOrThrow()
            val parsed = parseQuickTodoBatchPayload(raw, json)
            if (parsed.isEmpty()) {
                throw IllegalStateException("AI 未能解析出有效的待办事项")
            }
            parsed.forEach { item ->
                emittedCount++
                emit(TodoParseStreamEvent.ItemReady(item = item, source = "LLM_JSON"))
            }
            val totalLlmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
            val metrics = TodoParseMetrics(
                path = "LLM_JSON",
                localParseMs = localMissMs,
                llmTotalMs = totalLlmMs,
                itemCount = emittedCount
            )
            logTiming("path=LLM_JSON reason=$localReason model=$fastModel local_parse_ms=$localMissMs llm_parse_ms=$totalLlmMs items=$emittedCount")
            emit(TodoParseStreamEvent.Completed(metrics))
        } catch (timeout: TimeoutCancellationException) {
            val totalLlmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
            logTiming("path=FALLBACK_TIMEOUT model=$fastModel local_parse_ms=$localMissMs llm_parse_ms=$totalLlmMs items=$emittedCount")
            if (emittedCount > 0) {
                emit(
                    TodoParseStreamEvent.Completed(
                        TodoParseMetrics("LLM_STREAM_PARTIAL_TIMEOUT", localMissMs, firstTokenMs, totalLlmMs, emittedCount)
                    )
                )
            } else {
                emit(
                    TodoParseStreamEvent.Failed(
                        IllegalStateException("AI 解析超时（>${timeoutMs}ms）", timeout),
                        TodoParseMetrics("FALLBACK_TIMEOUT", localMissMs, firstTokenMs, totalLlmMs, 0)
                    )
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (error: Throwable) {
            val totalLlmMs = ((System.nanoTime() - llmStartNs) / 1_000_000L).coerceAtLeast(0L)
            logTiming("path=FALLBACK_ERROR model=$fastModel local_parse_ms=$localMissMs llm_parse_ms=$totalLlmMs err=${error.message}")
            if (emittedCount > 0) {
                emit(
                    TodoParseStreamEvent.Completed(
                        TodoParseMetrics("LLM_STREAM_PARTIAL_ERROR", localMissMs, firstTokenMs, totalLlmMs, emittedCount)
                    )
                )
            } else {
                emit(
                    TodoParseStreamEvent.Failed(
                        error,
                        TodoParseMetrics("FALLBACK_ERROR", localMissMs, firstTokenMs, totalLlmMs, 0)
                    )
                )
            }
        }
    }

    private fun streamCompactTodoItemsFlow(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        reasoningEffort: String?,
        systemPrompt: String,
        userPrompt: String,
        timeoutMs: Long,
        now: LocalDateTime,
        onFirstToken: () -> Unit
    ): Flow<AiParsedTodoItem> = flow {
        val cleanBase = baseUrl.trimEnd('/')
        val endpoint = "$cleanBase/chat/completions"
        val requestPayload = DeepSeekChatRequest(
            model = model,
            messages = listOf(
                DeepSeekChatMessage(role = "system", content = systemPrompt),
                DeepSeekChatMessage(role = "user", content = userPrompt)
            ),
            responseFormat = null,
            temperature = 0.1,
            reasoningEffort = reasoningEffort,
            stream = true,
            maxTokens = FAST_TODO_MAX_TOKENS
        )
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(json.encodeToString(requestPayload).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "text/event-stream")
        if (apiKey.isNotBlank()) {
            val authHeader = if (apiKey.startsWith("Bearer ")) apiKey else "Bearer $apiKey"
            reqBuilder.header("Authorization", authHeader)
        }

        val call = client.newCall(reqBuilder.build())
        val watcher = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            withTimeout(timeoutMs) {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}: ${response.message}")
                    }
                    val source = response.body?.source() ?: return@use
                    val contentBuffer = StringBuilder()
                    val nonSseBuffer = StringBuilder()
                    var isSse = false

                    while (!source.exhausted()) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        if (trimmed.startsWith("data:")) {
                            isSse = true
                            val dataPayload = trimmed.removePrefix("data:").trim()
                            if (dataPayload == "[DONE]") break
                            val chunk = runCatching {
                                json.decodeFromString<OpenAiSseChunk>(dataPayload)
                            }.getOrNull() ?: continue
                            val delta = chunk.choices.firstOrNull()?.delta?.content.orEmpty()
                            if (delta.isNotEmpty()) {
                                onFirstToken()
                                contentBuffer.append(delta)
                                val readyObjects = drainCompleteJsonObjects(contentBuffer)
                                for (objJson in readyObjects) {
                                    val parsedList = decodeStreamingFragment(objJson, json, now)
                                    for (item in parsedList) {
                                        emit(item)
                                    }
                                }
                            }
                        } else if (!isSse) {
                            nonSseBuffer.append(trimmed)
                        }
                    }

                    val remaining = if (isSse) contentBuffer.toString() else nonSseBuffer.toString()
                    if (remaining.isNotBlank()) {
                        val tailItems = parseQuickTodoBatchPayload(remaining, json, now)
                        for (item in tailItems) {
                            emit(item)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } finally {
            watcher?.dispose()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * AI 周期复盘（周报 / 月报）：聚合周期内日记与Vikunja完成/未完成情况输出结构化 Markdown 复盘
     */
    suspend fun generatePeriodicReview(
        periodLabel: String,
        memos: List<String>,
        completedTodos: List<String>,
        pendingTodos: List<String>
    ): Result<String> {
        if (memos.isEmpty() && completedTodos.isEmpty() && pendingTodos.isEmpty()) {
            return Result.failure(IllegalStateException("${periodLabel}暂无日记与待办记录，无法生成复盘"))
        }

        val todayStr = LocalDate.now().toString()
        val systemPrompt = """
            你是站长 LiuKoushui 的私人效率与成长复盘助手。今天是 $todayStr。
            请基于提供的${periodLabel}日记随手记、已完成待办和待办未完成清单，生成一篇真实、接地气、有洞察力的中文 Markdown 复盘报告。
            严禁编造未提供的事实；若某类记录为空，客观简述即可。

            请严格使用 Markdown 格式，推荐结构：
            ## 📊 ${periodLabel}总览
            ## ✨ 核心进展与关键事件
            ## 🏷️ 状态观察与高频主题
            ## ⏰ 待推进与下阶段建议
        """.trimIndent()

        val userPrompt = buildReviewContextPrompt(
            periodLabel = periodLabel,
            memos = memos,
            completedTodos = completedTodos,
            pendingTodos = pendingTodos
        )

        return executeChatCompletion(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseFormat = null,
            temperature = 0.35
        ).mapCatching { raw ->
            stripMarkdownCodeFence(raw).ifBlank {
                throw IllegalStateException("AI 生成的复盘内容为空")
            }
        }
    }

    /**
     * 轻量私有知识检索 (端侧候选 RAG)：针对自然语言提问从本地便签/Vikunja/VanBlog片段中归纳溯源答案，并严格返回命中条目 ID。
     */
    suspend fun answerSemanticSearch(
        query: String,
        candidates: List<SemanticSearchCandidate>
    ): Result<SemanticSearchAnswer> {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) {
            return Result.failure(IllegalArgumentException("请输入需要检索的问题"))
        }
        if (candidates.isEmpty()) {
            return Result.success(SemanticSearchAnswer("本地知识库暂无可用记录。", emptyList()))
        }

        val now = LocalDate.now()
        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val configuredModel = tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        val fastModel = resolveFastTodoModel(configuredModel, baseUrl)
        val reasoningEffort = if (shouldDisableReasoning(fastModel, baseUrl)) "none" else null

        val contextBlock = applyCharacterBudget(
            items = candidates.map { c ->
                "[${c.key}] (${c.typeLabel} · ${c.dateStr.ifBlank { "未知时间" }}) ${c.title}: ${c.snippet.replace("\n", " ").take(180)}"
            },
            maxChars = 4800
        )

        val systemPrompt = """
            你是用户的私有知识库语义检索助手（今天日期: $now）。
            请严格基于下方提供的本地记录片段回答用户提问，不要编造不存在的记录。
            严格输出 JSON 对象，不要多余说明：
            {
              "answer": "用 1~3 句简洁中文直接给出结论（如无相关记录请明确说明未找到）",
              "matchedIds": ["仅填入确实相关条目的方括号内 key，例如 memo:memos/1"]
            }
        """.trimIndent()

        val userPrompt = """
            提问：$cleanQuery

            本地候选记录：
            $contextBlock
        """.trimIndent()

        val validKeys = candidates.map { it.key }.toSet()
        return runCatchingCancellable {
            withTimeout(12_000L) {
                executeChatCompletion(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    responseFormat = DeepSeekResponseFormat("json_object"),
                    temperature = 0.1,
                    modelOverride = fastModel,
                    reasoningEffort = reasoningEffort,
                    maxTokens = 450
                ).getOrThrow()
            }
        }.mapCatching { raw ->
            parseSemanticSearchAnswer(raw, validKeys)
        }
    }

    /**
     * AI 将多条碎片日记润色整理为完整的 Halo VanBlog文章草稿
     */
    suspend fun draftBlogFromMemos(memos: List<String>): Result<AiBlogDraft> {
        val cleanMemos = memos.map { it.trim() }.filter { it.isNotBlank() }
        if (cleanMemos.isEmpty()) {
            return Result.failure(IllegalArgumentException("请至少选择 1 条包含文字内容的日记"))
        }

        val bundledMemos = applyCharacterBudget(
            items = cleanMemos.mapIndexed { idx, text -> "### 片段 ${idx + 1}\n$text" },
            maxChars = 7000
        )

        val systemPrompt = """
            你是一个善于将日常碎片思考与笔记整理成可读性强、有结构的博客文章的编辑助手。
            请阅读用户选中的多条随手日记碎片，润色整理为一篇连贯的中文 Markdown 博客草稿。
            保留用户原本的核心观点、细节和真实语气，补充清晰的章节小标题与过渡句，不要杜撰未发生的事件。

            请严格只输出以下 JSON 对象：
            {
              "title": "有吸引力的文章标题（10~35字）",
              "slug": "小写英文和连字符组成的 URL slug，例如 weekly-notes-reflection",
              "excerpt": "60~150字文章导读摘要",
              "markdownContent": "完整 Markdown 正文（使用 ## / ### 分节，可含列表与引用块，不要重复输出大标题）"
            }
        """.trimIndent()

        val userPrompt = """
            请将以下 ${cleanMemos.size} 条随手日记碎片整理为博客草稿：

            $bundledMemos
        """.trimIndent()

        return executeChatCompletion(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            responseFormat = DeepSeekResponseFormat("json_object"),
            temperature = 0.35
        ).mapCatching { raw ->
            parseBlogDraftPayload(raw, json)
        }
    }

    /**
     * AI 网页剪藏摘要：基于网页标题、正文片段或分享文本提炼 3 点核心摘要与建议 #标签，
     * 返回适合直接保存为 日记的紧凑 Markdown。
     */
    suspend fun summarizeWebClipForMemo(
        url: String,
        clipContent: WebClipContent?,
        originalShareText: String
    ): Result<String> {
        val pageTitle = clipContent?.title?.takeIf { it.isNotBlank() } ?: "网页剪藏"
        val bodyText = clipContent?.bodySnippet?.takeIf { it.isNotBlank() } ?: originalShareText.trim()
        if (bodyText.isBlank()) {
            return Result.success("📌 **$pageTitle**\n\n🔗 $url\n#剪藏")
        }

        val systemPrompt = """
            你是一位个人知识管理助手。请根据分享的网页标题与正文片段，输出简洁、可读性强的中文 Markdown 便签摘要：
            1. 首行格式：📌 **提炼后的清晰标题**
            2. 空一行后列出 3 条核心要点（每条使用 `- ` 开头，每条不超过 45 字）
            3. 末尾保留原链接：`🔗 <url>`，并在最后一行附上 1~2 个精准标签（如 `#剪藏 #阅读`）。
            严禁输出多余开场白或代码块包裹。
        """.trimIndent()

        val userPrompt = """
            链接：$url
            网页标题：$pageTitle
            原始分享文本：${originalShareText.take(400)}
            正文内容片段：
            $bodyText
        """.trimIndent()

        return runCatchingCancellable {
            withTimeout(12_000L) {
                executeChatCompletion(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    responseFormat = null,
                    temperature = 0.2,
                    maxTokens = 450
                ).getOrThrow().trim()
            }
        }
    }

    /**
     * 基于多模态 Vision ChatCompletion 从日程海报、聊天截图或账单截图中提取 Vikunja。
     * 若网关当前路由模型不支持 image_url，而 textHint 非空时自动降级到纯文本解析。
     */
    suspend fun analyzeImageToTodo(
        textHint: String,
        base64Image: String,
        mimeType: String = "image/jpeg"
    ): Result<AiTodoExtractionResult> {
        val now = LocalDate.now()
        val dayOfWeek = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.CHINESE)
        val dateContext = "$now ($dayOfWeek)"

        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val apiKey = tokenManager.getCachedDeepSeekApiKey().trim()
        val isServerManagedProxy = AppConfig.isServerManagedEndpoint(baseUrl)
        if (apiKey.isBlank() && !isServerManagedProxy) {
            return Result.failure(IllegalStateException("请先前往「设置」配置 AI 密钥"))
        }

        val systemPrompt = """
            你是 LiukoushuiHub 视觉任务提取助手。请识别截图或海报中的关键待办事项、日期时间与注意事项。
            当前参考基准日期为：$dateContext。
            严格输出 JSON 对象，不含多余解释：
            {
              "title": "行动任务标题（动宾短语，5~25字）",
              "description": "截图中的关键信息与细节摘要",
              "priority": 0~3 (0普通 1低 2中 3紧急高优),
              "dueDate": "YYYY-MM-DD 或 null"
            }
        """.trimIndent()

        val promptText = buildString {
            append("请提取这张图片中的待办任务。")
            if (textHint.isNotBlank()) {
                append("\n附带文本提示：").append(textHint.trim())
            }
        }

        val model = tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        val payloadJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.1)
            put("max_tokens", 450)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", promptText)
                        })
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject {
                                put("url", "data:$mimeType;base64,$base64Image")
                            })
                        })
                    })
                })
            })
        }.toString()

        val client = fastHttpClient ?: OkHttpClient()
        val endpoint = baseUrl.trimEnd('/') + "/chat/completions"

        val multimodalResult = postMultimodalChatCompletion(
            client = client,
            endpoint = endpoint,
            apiKey = apiKey,
            payloadJson = payloadJson,
            timeoutMs = 18_000L
        ).mapCatching { content ->
            json.decodeFromString<AiTodoExtractionResult>(extractJsonPayload(content))
        }

        if (multimodalResult.isFailure && textHint.isNotBlank()) {
            return analyzeMemoToTodo(textHint)
        }
        return multimodalResult
    }

    /**
     * AI 助手多模态图文对话：发送压缩图片（data URL）与用户指令至网关 Vision/多模态模型。
     */
    suspend fun chatWithImage(
        userPrompt: String,
        base64Image: String,
        mimeType: String = "image/jpeg",
        historyContext: String = "",
        timeoutMs: Long = 30_000L
    ): Result<String> = chatWithImages(
        userPrompt = userPrompt,
        images = listOf(base64Image to mimeType),
        historyContext = historyContext,
        timeoutMs = timeoutMs
    )

    /** 2026-12-18：AI 助手一次可发送多张图片（同一 user content 多个 image_url part）。 */
    suspend fun chatWithImages(
        userPrompt: String,
        images: List<Pair<String, String>>,
        historyContext: String = "",
        timeoutMs: Long = 30_000L
    ): Result<String> {
        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val apiKey = tokenManager.getCachedDeepSeekApiKey().trim()
        val isServerManagedProxy = AppConfig.isServerManagedEndpoint(baseUrl)
        if (apiKey.isBlank() && !isServerManagedProxy) {
            return Result.failure(IllegalStateException("请先前往「设置」配置 AI 密钥"))
        }

        val now = LocalDate.now()
        val dayOfWeek = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.CHINESE)
        val systemPrompt = buildString {
            append("你是 LiuKoushuiHub AI 中枢多模态助手。当前参考基准日期为：$now ($dayOfWeek)。\n")
            append("请仔细识别用户上传的图片信息，并直接、准确地回答问题或提炼可执行清单（使用清晰 Markdown 排版）。")
            if (historyContext.isNotBlank()) {
                append("\n\n近期对话上下文：\n").append(historyContext.take(1200))
            }
        }
        val cleanPrompt = userPrompt.trim().ifBlank { "请识别并总结这些图片的关键内容。" }
        val model = tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        val payloadJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.3)
            put("max_tokens", 1400)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", cleanPrompt)
                        })
                        images.forEach { (base64Image, mimeType) ->
                            add(buildJsonObject {
                                put("type", "image_url")
                                put("image_url", buildJsonObject {
                                    put("url", "data:$mimeType;base64,$base64Image")
                                })
                            })
                        }
                    })
                })
            })
        }.toString()

        val client = fastHttpClient ?: OkHttpClient()
        val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
        return postMultimodalChatCompletion(
            client = client,
            endpoint = endpoint,
            apiKey = apiKey,
            payloadJson = payloadJson,
            timeoutMs = timeoutMs
        )
    }

    private suspend fun postMultimodalChatCompletion(
        client: OkHttpClient,
        endpoint: String,
        apiKey: String,
        payloadJson: String,
        timeoutMs: Long
    ): Result<String> = runCatchingCancellable {
        withTimeout(timeoutMs) {
            withContext(Dispatchers.IO) {
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (apiKey.isNotBlank()) {
                    val authHeader = if (apiKey.startsWith("Bearer ")) apiKey else "Bearer $apiKey"
                    reqBuilder.addHeader("Authorization", authHeader)
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}: ${bodyStr.take(140)}")
                    }
                    val root = json.parseToJsonElement(bodyStr).jsonObject
                    val msgObj = root["choices"]
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("message")
                        ?.jsonObject
                    val contentEl = msgObj?.get("content")
                    val content = when {
                        contentEl == null -> null
                        contentEl is kotlinx.serialization.json.JsonArray -> contentEl.mapNotNull { part ->
                            part.jsonObject["text"]?.jsonPrimitive?.contentOrNull
                        }.joinToString("").ifBlank { null }
                        else -> contentEl.jsonPrimitive.contentOrNull
                    } ?: throw IllegalStateException("AI 视觉识别返回为空")
                    content
                }
            }
        }
    }

    private suspend fun executeChatCompletion(
        systemPrompt: String,
        userPrompt: String,
        responseFormat: DeepSeekResponseFormat?,
        temperature: Double,
        modelOverride: String? = null,
        reasoningEffort: String? = null,
        maxTokens: Int? = null
    ): Result<String> {
        val baseUrl = tokenManager.getCachedAiBaseUrl().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }
        val apiKey = tokenManager.getCachedDeepSeekApiKey().trim()
        val isServerManagedProxy = AppConfig.isServerManagedEndpoint(baseUrl)
        if (apiKey.isBlank() && !isServerManagedProxy) {
            return Result.failure(IllegalStateException("请先前往「设置」配置您的 AI 访问密钥开启智能分析"))
        }

        return runCatchingCancellable {
            val model = modelOverride?.ifBlank { null }
                ?: tokenManager.getCachedDeepSeekModel().ifBlank { AppConfig.DEFAULT_AI_MODEL }
            val request = DeepSeekChatRequest(
                model = model,
                messages = listOf(
                    DeepSeekChatMessage(role = "system", content = systemPrompt),
                    DeepSeekChatMessage(role = "user", content = userPrompt)
                ),
                responseFormat = responseFormat,
                temperature = temperature,
                reasoningEffort = reasoningEffort,
                maxTokens = maxTokens
            )
            val authHeader = if (apiKey.isNotBlank()) {
                if (apiKey.startsWith("Bearer ")) apiKey else "Bearer $apiKey"
            } else {
                null
            }
            val response = apiService.createChatCompletion(authHeader, request)
            response.choices.firstOrNull()?.message?.content
                ?: throw IllegalStateException("AI 服务返回内容为空")
        }
    }

    companion object {
        private val DEFAULT_JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        internal const val FAST_TODO_MODEL = "auto/deepseek-v4.1-flash"
        internal const val FAST_TODO_TIMEOUT_MS = 5000L
        internal const val FAST_TODO_MAX_TOKENS = 512

        internal fun resolveFastTodoModel(configuredModel: String, baseUrl: String): String {
            val clean = configuredModel.trim()
            if (AppConfig.isServerManagedEndpoint(baseUrl) &&
                (clean.isBlank() || clean == AppConfig.DEFAULT_AI_MODEL)
            ) {
                return FAST_TODO_MODEL
            }
            return clean.ifBlank { AppConfig.DEFAULT_AI_MODEL }
        }

        internal fun shouldDisableReasoning(model: String, baseUrl: String): Boolean {
            return model.contains("deepseek", ignoreCase = true) ||
                AppConfig.isServerManagedEndpoint(baseUrl)
        }

        internal fun buildFastTodoPrompts(
            trimmedInput: String,
            splitComplex: Boolean,
            now: LocalDateTime = LocalDateTime.now(),
            ndjsonMode: Boolean
        ): Pair<String, String> {
            val dayEn = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            val nowStr = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            val modeRule = if (splitComplex) {
                "Split complex goal into 2-6 actionable subtasks in Chinese."
            } else {
                "Extract 1 or more distinct todos in Chinese."
            }
            val formatRule = if (ndjsonMode) {
                "Output NDJSON ONLY (1 compact JSON object per line, no wrapper array, no markdown):"
            } else {
                "Output JSON ONLY:"
            }
            val schemaExample = if (ndjsonMode) {
                """{"t":"short title","desc":"","d":"YYYY-MM-DD HH:mm or YYYY-MM-DD or null","p":0,"g":[],"s":[],"u":false,"ra":0,"rm":0}"""
            } else {
                """{"items":[{"t":"short title","desc":"","d":"YYYY-MM-DD HH:mm or YYYY-MM-DD or null","p":0,"g":[],"s":[],"u":false,"ra":0,"rm":0}]}"""
            }
            val systemPrompt = "$modeRule $formatRule $schemaExample p:0=none,1=low,2=med,3=high; u=true only for urgent alarm; g=tags; s=subtasks; ra/rm repeat(daily:86400/0,weekly:604800/0,monthly:0/1)."
            val userPrompt = "[Now: $nowStr $dayEn]\n$trimmedInput"
            return systemPrompt to userPrompt
        }

        internal fun drainCompleteJsonObjects(buffer: StringBuilder): List<String> {
            val results = mutableListOf<String>()
            var depth = 0
            var inString = false
            var escaped = false
            var objectStart = -1
            var lastConsumedEnd = -1

            for (i in 0 until buffer.length) {
                val c = buffer[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) objectStart = i
                        depth++
                    }
                    '}' -> {
                        if (depth > 0) {
                            depth--
                            if (depth == 0 && objectStart != -1) {
                                results.add(buffer.substring(objectStart, i + 1))
                                objectStart = -1
                                lastConsumedEnd = i
                            }
                        }
                    }
                }
            }
            if (lastConsumedEnd >= 0) {
                buffer.delete(0, lastConsumedEnd + 1)
            }
            return results
        }

        internal fun decodeStreamingFragment(
            fragment: String,
            jsonParser: Json = DEFAULT_JSON,
            now: LocalDateTime = LocalDateTime.now(),
            allowBatchFallback: Boolean = true
        ): List<AiParsedTodoItem> {
            val trimmed = fragment.trim()
            if (trimmed.isBlank()) return emptyList()
            if (allowBatchFallback && (trimmed.contains("\"items\"") || trimmed.contains("\"tasks\""))) {
                return parseQuickTodoBatchPayload(trimmed, jsonParser, now)
            }
            val compact = runCatching {
                jsonParser.decodeFromString<CompactTodoItem>(trimmed)
            }.getOrNull()
            if (compact != null && compact.t.isNotBlank()) {
                return listOfNotNull(normalizeParsedItem(compact.toParsedTodoItem(), now))
            }
            val legacy = runCatching {
                jsonParser.decodeFromString<AiParsedTodoItem>(trimmed)
            }.getOrNull()
            return if (legacy != null && legacy.title.isNotBlank()) {
                listOfNotNull(normalizeParsedItem(legacy, now))
            } else {
                emptyList()
            }
        }

        private fun normalizeParsedItem(
            item: AiParsedTodoItem,
            now: LocalDateTime = LocalDateTime.now()
        ): AiParsedTodoItem? {
            val cleanTitle = item.title.trim()
            if (cleanTitle.isBlank()) return null
            val rawDue = item.dueDate?.trim()?.takeIf {
                it.isNotBlank() && !it.equals("null", ignoreCase = true)
            }
            val validDue = rawDue?.let { candidate ->
                when (DateTimeUtils.parseDeadlineInput(candidate)) {
                    is DateTimeUtils.DeadlineParseResult.Valid -> candidate
                    else -> {
                        if (Regex("""^\d{4}-\d{1,2}-\d{1,2}""").containsMatchIn(candidate)) {
                            null
                        } else {
                            LocalTodoParser.extractDueDateOnly(candidate, now)
                        }
                    }
                }
            }
            return item.copy(
                title = cleanTitle,
                description = item.description.trim(),
                priority = item.priority.coerceIn(0, 3),
                dueDate = validDue,
                repeatAfter = item.repeatAfter.coerceAtLeast(0L),
                repeatMode = item.repeatMode.coerceIn(0, 2)
            )
        }

        private fun logTiming(msg: String) {
            runCatching { android.util.Log.i("TodoAiTiming", msg) }
        }

        fun extractJsonPayload(rawText: String): String {
            val trimmed = rawText.trim()
            val startIndex = trimmed.indexOf('{')
            val endIndex = trimmed.lastIndexOf('}')
            if (startIndex != -1 && endIndex != -1 && endIndex > startIndex) {
                return trimmed.substring(startIndex, endIndex + 1)
            }
            return stripMarkdownCodeFence(trimmed)
        }

        internal fun stripMarkdownCodeFence(rawText: String): String {
            val trimmed = rawText.trim()
            if (trimmed.startsWith("```") && trimmed.endsWith("```") && trimmed.length >= 6) {
                val firstLineEnd = trimmed.indexOf('\n')
                if (firstLineEnd != -1) {
                    return trimmed.substring(firstLineEnd + 1, trimmed.length - 3).trim()
                }
            }
            return trimmed
                .removePrefix("```markdown")
                .removePrefix("```md")
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }

        internal fun parseQuickTodoBatchPayload(
            rawText: String,
            jsonParser: Json = DEFAULT_JSON,
            now: LocalDateTime = LocalDateTime.now()
        ): List<AiParsedTodoItem> {
            val cleaned = extractJsonPayload(rawText)
            val batch = runCatching {
                jsonParser.decodeFromString<AiQuickTodoBatchResult>(cleaned)
            }.getOrNull()

            if (batch != null) {
                val combined = when {
                    batch.items.isNotEmpty() -> batch.items.map { it.toParsedTodoItem() }
                    else -> batch.tasks
                }
                if (combined.isNotEmpty()) {
                    return combined.mapNotNull { normalizeParsedItem(it, now) }
                }
            }

            // 兼容 NDJSON 多行独立对象文本兜底解析（禁用批次递归避免 StackOverflowError）
            val ndjsonBuffer = StringBuilder(stripMarkdownCodeFence(rawText))
            val objs = drainCompleteJsonObjects(ndjsonBuffer)
            return objs.flatMap { obj -> decodeStreamingFragment(obj, jsonParser, now, allowBatchFallback = false) }
        }

        internal fun applyCharacterBudget(
            items: List<String>,
            maxChars: Int
        ): String {
            if (items.isEmpty() || maxChars <= 0) return ""
            val sb = StringBuilder()
            var included = 0
            for (raw in items) {
                val clean = raw.trim()
                if (clean.isBlank()) continue
                val candidate = if (sb.isEmpty()) clean else "\n\n$clean"
                if (sb.length + candidate.length > maxChars) {
                    if (sb.isEmpty()) {
                        sb.append(truncateSafelyByCodeUnits(clean, maxChars))
                        included++
                    }
                    break
                }
                sb.append(candidate)
                included++
            }
            val omitted = items.count { it.isNotBlank() } - included
            if (omitted > 0) {
                sb.append("\n\n（受长度预算限制，另有 $omitted 条较早记录未展开）")
            }
            return sb.toString()
        }

        internal fun truncateSafelyByCodeUnits(text: String, maxCodeUnits: Int): String {
            if (maxCodeUnits <= 0 || text.isEmpty()) return ""
            if (text.length <= maxCodeUnits) return text
            var end = maxCodeUnits
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
                end--
            }
            return text.substring(0, end)
        }

        internal fun buildReviewContextPrompt(
            periodLabel: String,
            memos: List<String>,
            completedTodos: List<String>,
            pendingTodos: List<String>,
            maxMemoChars: Int = 6000,
            maxTodoChars: Int = 2000
        ): String {
            val memoBlock = applyCharacterBudget(
                memos.mapIndexed { idx, s -> "${idx + 1}. $s" },
                maxMemoChars
            ).ifBlank { "（无）" }
            val doneBlock = applyCharacterBudget(
                completedTodos.map { "- [x] $it" },
                maxTodoChars / 2
            ).ifBlank { "（无）" }
            val pendingBlock = applyCharacterBudget(
                pendingTodos.map { "- [ ] $it" },
                maxTodoChars / 2
            ).ifBlank { "（无）" }

            return """
                周期范围：$periodLabel

                【随手日记共 ${memos.size} 条】：
                $memoBlock

                【已完成待办共 ${completedTodos.size} 项】：
                $doneBlock

                【待处理待办共 ${pendingTodos.size} 项】：
                $pendingBlock
            """.trimIndent()
        }

        internal fun parseBlogDraftPayload(
            rawText: String,
            jsonParser: Json = DEFAULT_JSON
        ): AiBlogDraft {
            val cleaned = extractJsonPayload(rawText)
            val draft = jsonParser.decodeFromString<AiBlogDraft>(cleaned)
            val cleanTitle = draft.title.trim().ifBlank { "随手记整理随笔" }
            val cleanContent = draft.markdownContent.trim()
            if (cleanContent.isBlank()) {
                throw IllegalStateException("AI 未生成有效博客正文，请重试")
            }
            return AiBlogDraft(
                title = cleanTitle,
                slug = HaloDraftFormatter.sanitizeSlug(draft.slug, "notes"),
                excerpt = draft.excerpt.trim(),
                markdownContent = cleanContent
            )
        }

        internal fun parseSemanticSearchAnswer(
            rawText: String,
            validKeys: Set<String>,
            jsonParser: Json = DEFAULT_JSON
        ): SemanticSearchAnswer {
            val cleaned = extractJsonPayload(rawText)
            val root = jsonParser.parseToJsonElement(cleaned).jsonObject
            val answer = root["answer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { "未能在本地记录中归纳出明确结论" }
            val matchedKeys = root["matchedIds"]?.jsonArray
                ?.mapNotNull { elem -> elem.jsonPrimitive.contentOrNull?.trim() }
                ?.filter { it in validKeys }
                ?.distinct()
                .orEmpty()
            return SemanticSearchAnswer(answer = answer, matchedKeys = matchedKeys)
        }
    }
}
