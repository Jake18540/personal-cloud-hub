package online.liukoushuiblog.hub.core.agent

import ai.koog.agents.core.agent.AIAgent
import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.agents.core.tools.ToolRegistry as KoogToolRegistry
import ai.koog.agents.features.eventHandler.feature.EventHandler
import ai.koog.serialization.JSONElement
import ai.koog.serialization.JSONObject
import ai.koog.serialization.JSONPrimitive
import ai.koog.serialization.JSONSerializer
import ai.koog.serialization.typeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import online.liukoushuiblog.hub.core.database.MemoryEntryDao
import online.liukoushuiblog.hub.core.rag.LocalRagEngine
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class AgentStepTrace(
    val toolName: String,
    val title: String,
    val state: String, // PENDING, RUNNING, DONE, CONFIRM_CARD, FAILED
    val summary: String,
    val entityType: String? = null,
    val dataJson: String = "",
    val navigateRoute: String? = null
)

data class AgentTurnResult(
    val replyText: String,
    val traces: List<AgentStepTrace> = emptyList(),
    val generatedConfirmCards: Int = 0,
    val degradedToLocal: Boolean = false
)

/**
 * 基于 JetBrains Koog 1.4.0 的端侧多轮 Agent 编排器：
 * - 单一数据源动态将本地 ToolRegistry（仅含已开启且非 FORBIDDEN 工具）桥接为 Koog Tool；
 * - 注入长期记忆 (memory_entries) 与混合 RAG 检索片段 (rag_index)；
 * - 内置三维熔断：最多 6 步循环、单工具 10 秒超时、累计字符 Token 预算拦截；
 * - 无 API Key、断网或网关超时时自动无感降级到本地直连工具与友好提示。
 */
@Singleton
class KoogAgentOrchestrator @Inject constructor(
    private val aiModelRouter: AiModelRouter,
    private val appToolRegistry: ToolRegistry,
    private val toolExecutors: HubToolExecutors,
    private val localRagEngine: LocalRagEngine,
    private val memoryEntryDao: MemoryEntryDao
) {

    companion object {
        const val MAX_AGENT_STEPS = 6
        const val PER_TOOL_TIMEOUT_MS = 10_000L
        const val MAX_TURN_CHARS = 24_000
    }

    suspend fun runTurn(
        sessionId: String,
        userInput: String,
        tier: ModelTier,
        historyContext: String = "",
        onTraceUpdate: (List<AgentStepTrace>) -> Unit = {}
    ): AgentTurnResult {
        val cleanInput = userInput.trim()
        if (cleanInput.isBlank()) {
            return AgentTurnResult(replyText = "请输入你想处理的事项或问题。")
        }

        val executor = aiModelRouter.createOpenAiExecutor(tier)
        if (executor == null) {
            return runLocalFallback(sessionId, cleanInput, onTraceUpdate, reason = "未配置 ai-gateway Key，已自动使用本地直连引擎处理。")
        }

        val traces = mutableListOf<AgentStepTrace>()
        val confirmCardsCount = AtomicInteger(0)
        val stepCounter = AtomicInteger(0)
        val budgetCounter = AtomicInteger(cleanInput.length)

        val ragHits = runCatching { localRagEngine.search(cleanInput, limit = 4) }.getOrDefault(emptyList())
        val memories = runCatching { memoryEntryDao.getAll().take(5) }.getOrDefault(emptyList())
        val systemPrompt = buildSystemPrompt(memories.map { it.content }, ragHits.map { "[${it.sourceType}] ${it.title}: ${it.snippet}" }, historyContext, tier)

        val koogTools = buildKoogToolList(
            sessionId = sessionId,
            stepCounter = stepCounter,
            budgetCounter = budgetCounter,
            confirmCardsCount = confirmCardsCount,
            traces = traces,
            onTraceUpdate = onTraceUpdate
        )

        val koogRegistry = KoogToolRegistry {
            koogTools.forEach { tool(it) }
        }

        return try {
            val reply = withContext(Dispatchers.IO) {
                withTimeoutOrNull(tier.timeoutMs + 10_000L) {
                    val agent = AIAgent(
                        promptExecutor = executor,
                        llmModel = aiModelRouter.resolveLLModel(tier),
                        toolRegistry = koogRegistry,
                        systemPrompt = systemPrompt,
                        maxIterations = MAX_AGENT_STEPS * 3 + 4,
                        installFeatures = {
                            install(EventHandler) {
                                onToolCallStarting { ctx ->
                                    val title = appToolRegistry.getDefinition(ctx.toolName)?.title ?: ctx.toolName
                                    synchronized(traces) {
                                        traces.add(AgentStepTrace(ctx.toolName, title, "RUNNING", "正在调用..."))
                                        onTraceUpdate(traces.toList())
                                    }
                                }
                                onToolCallFailed { ctx ->
                                    synchronized(traces) {
                                        val idx = traces.indexOfLast { it.toolName == ctx.toolName && it.state == "RUNNING" }
                                        if (idx >= 0) {
                                            traces[idx] = traces[idx].copy(
                                                state = "FAILED",
                                                summary = ctx.error?.message ?: ctx.message.ifBlank { "工具失败" }
                                            )
                                        }
                                        onTraceUpdate(traces.toList())
                                    }
                                }
                            }
                        }
                    )
                    agent.run(cleanInput).trim()
                }
            }

            if (reply == null) {
                if (confirmCardsCount.get() > 0) {
                    return AgentTurnResult(
                        replyText = "已生成 ${confirmCardsCount.get()} 张参数确认卡（请在上方点击确认执行）；后续汇总请求超时。",
                        traces = traces.toList(),
                        generatedConfirmCards = confirmCardsCount.get(),
                        degradedToLocal = true
                    )
                }
                return runLocalFallback(
                    sessionId = sessionId,
                    input = cleanInput,
                    onTraceUpdate = onTraceUpdate,
                    reason = "网关响应超时，已降级至本地工具响应："
                )
            }

            AgentTurnResult(
                replyText = reply.ifBlank {
                    if (confirmCardsCount.get() > 0) "已为你生成操作确认卡，请在上方确认参数后执行。" else "已完成处理。"
                },
                traces = traces.toList(),
                generatedConfirmCards = confirmCardsCount.get(),
                degradedToLocal = false
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (confirmCardsCount.get() > 0) {
                return AgentTurnResult(
                    replyText = "已生成 ${confirmCardsCount.get()} 张参数确认卡（请在上方点击确认执行）；后续汇总请求超时或中断。",
                    traces = traces.toList(),
                    generatedConfirmCards = confirmCardsCount.get(),
                    degradedToLocal = true
                )
            }
            runLocalFallback(
                sessionId = sessionId,
                input = cleanInput,
                onTraceUpdate = onTraceUpdate,
                reason = "网关响应异常（${t.message?.take(40) ?: t.javaClass.simpleName}），已降级至本地工具响应："
            )
        }
    }

    private fun buildKoogToolList(
        sessionId: String,
        stepCounter: AtomicInteger,
        budgetCounter: AtomicInteger,
        confirmCardsCount: AtomicInteger,
        traces: MutableList<AgentStepTrace>,
        onTraceUpdate: (List<AgentStepTrace>) -> Unit
    ): List<Tool<JSONObject, String>> {
        return appToolRegistry.getAllRegisteredTools()
            .filter { appToolRegistry.isToolEnabled(it.name) && it.riskLevel != ToolRiskLevel.FORBIDDEN }
            .map { def ->
                DynamicHubKoogTool(
                    def = def,
                    onExecute = { params ->
                        if (stepCounter.incrementAndGet() > MAX_AGENT_STEPS) {
                            return@DynamicHubKoogTool "CIRCUIT_BREAKER: 本轮工具调用已达步数上限($MAX_AGENT_STEPS)，请直接基于现有结果总结回答用户。"
                        }
                        if (budgetCounter.get() > MAX_TURN_CHARS) {
                            return@DynamicHubKoogTool "CIRCUIT_BREAKER: 本轮累计上下文超出 Token 预算，请基于已获得数据结束推理。"
                        }

                        val resultText = withTimeoutOrNull(PER_TOOL_TIMEOUT_MS) {
                            when (val outcome = toolExecutors.dispatchToolCall(sessionId, def.name, params)) {
                                is ToolDispatchOutcome.ImmediateResult -> {
                                    updateTraceState(
                                        traces, def, if (outcome.result.success) "DONE" else "FAILED", outcome.result.summary, onTraceUpdate,
                                        entityType = outcome.result.entityType,
                                        dataJson = outcome.result.dataJson,
                                        navigateRoute = outcome.result.navigateRoute
                                    )
                                    val payload = "${outcome.result.summary}\n${outcome.result.dataJson}".take(3200)
                                    budgetCounter.addAndGet(payload.length)
                                    payload
                                }
                                is ToolDispatchOutcome.NeedsConfirmation -> {
                                    confirmCardsCount.incrementAndGet()
                                    updateTraceState(traces, def, "CONFIRM_CARD", "等待确认：${outcome.payload.title}", onTraceUpdate)
                                    "CONFIRM_CARD_CREATED: 已为「${outcome.payload.title}」生成确认卡（待用户手动点击确认执行）。请告知用户核对参数并点击确认，切勿重复创建。"
                                }
                            }
                        } ?: run {
                            updateTraceState(traces, def, "FAILED", "单工具执行超时(10s)", onTraceUpdate)
                            "TOOL_TIMEOUT: 工具 ${def.name} 超时，请换用其他查询或说明情况。"
                        }
                        resultText
                    }
                )
            }
    }

    private fun updateTraceState(
        traces: MutableList<AgentStepTrace>,
        def: AgentToolDefinition,
        state: String,
        summary: String,
        onTraceUpdate: (List<AgentStepTrace>) -> Unit,
        entityType: String? = null,
        dataJson: String = "",
        navigateRoute: String? = null
    ) {
        synchronized(traces) {
            val idx = traces.indexOfLast { it.toolName == def.name && it.state == "RUNNING" }
            val updated = AgentStepTrace(def.name, def.title, state, summary, entityType, dataJson, navigateRoute)
            if (idx >= 0) {
                traces[idx] = updated
            } else {
                traces.add(updated)
            }
            onTraceUpdate(traces.toList())
        }
    }

    internal suspend fun runLocalFallback(
        sessionId: String,
        input: String,
        onTraceUpdate: (List<AgentStepTrace>) -> Unit,
        reason: String
    ): AgentTurnResult {
        val lower = input.lowercase()
        val toolCall: Pair<String, Map<String, String>>? = when {
            lower.contains("课表") || lower.contains("上课") || lower.contains("考试") ->
                "query_schedule" to mapOf("includeExams" to "true")
            lower.contains("运维") || lower.contains("vps") || lower.contains("状态") || lower.contains("备份") ->
                "get_ops_health" to emptyMap()
            lower.contains("待办") && (lower.contains("查") || lower.contains("梳理") || lower.contains("今天") || lower.contains("安排")) ->
                "query_todos" to mapOf("filter" to if (lower.contains("今天")) "今天" else "全部")
            lower.contains("建") && lower.contains("待办") -> {
                val title = input.replace("帮我", "").replace("新建待办", "").replace("创建待办", "").replace("建待办", "").trim(':', '：', ' ')
                    .ifBlank { "完成重要事项" }
                "create_or_update_todos" to mapOf("title" to title, "priority" to "2")
            }
            lower.startsWith("记日记") || lower.startsWith("写日记") -> {
                val content = input.removePrefix("记日记").removePrefix("写日记").trim(':', '：', ' ')
                    .ifBlank { "记录一条今日随笔" }
                "create_memo" to mapOf("text" to content)
            }
            lower.contains("草稿") && lower.contains("博客") -> {
                val topic = input.replace("帮我写博客草稿", "").replace("生成博客草稿", "").trim(':', '：', ' ')
                    .ifBlank { "学习总结草稿" }
                "create_blog_draft" to mapOf(
                    "title" to topic,
                    "category" to "随笔",
                    "markdown" to "# $topic\n\n<!-- more -->\n\n待补充正文内容。"
                )
            }
            else -> null
        }

        if (toolCall != null) {
            val def = appToolRegistry.getDefinition(toolCall.first)
            val outcome = toolExecutors.dispatchToolCall(sessionId, toolCall.first, toolCall.second)
            val trace = when (outcome) {
                is ToolDispatchOutcome.ImmediateResult ->
                    AgentStepTrace(
                        toolCall.first, def?.title ?: toolCall.first, "DONE", outcome.result.summary,
                        entityType = outcome.result.entityType,
                        dataJson = outcome.result.dataJson,
                        navigateRoute = outcome.result.navigateRoute
                    )
                is ToolDispatchOutcome.NeedsConfirmation ->
                    AgentStepTrace(toolCall.first, def?.title ?: toolCall.first, "CONFIRM_CARD", "待确认：${outcome.payload.title}")
            }
            onTraceUpdate(listOf(trace))
            val text = when (outcome) {
                is ToolDispatchOutcome.ImmediateResult -> "$reason\n${outcome.result.summary}"
                is ToolDispatchOutcome.NeedsConfirmation -> "$reason\n已生成「${outcome.payload.title}」确认卡，请在上方核对后确认。"
            }
            return AgentTurnResult(
                replyText = text,
                traces = listOf(trace),
                generatedConfirmCards = if (outcome is ToolDispatchOutcome.NeedsConfirmation) 1 else 0,
                degradedToLocal = true
            )
        }

        val hits = runCatching { localRagEngine.search(input, limit = 3) }.getOrDefault(emptyList())
        val ragSummary = if (hits.isNotEmpty()) {
            "\n\n本地知识库命中参考：\n" + hits.joinToString("\n") { "• [${it.sourceType}] ${it.title}：${it.snippet.take(80)}" }
        } else {
            "\n可尝试指令：「查询本周课表」「梳理今天待办」「查看云中枢状态」「新建待办：……」"
        }
        return AgentTurnResult(replyText = reason + ragSummary, degradedToLocal = true)
    }

    private fun buildSystemPrompt(
        memories: List<String>,
        ragSnippets: List<String>,
        historyContext: String,
        tier: ModelTier = ModelTier.FAST
    ): String = buildString {
        val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE)"))
        appendLine("你是 LiuKoushuiHub 个人知识与效率中枢助手，当前时间：$now。")
        appendLine("严格准则：")
        appendLine("1. 只能引用工具返回值、长期记忆或下方本地知识库检索命中的真实内容，绝不编造不存在的课程周次、待办、日记或文章。")
        appendLine("2. 写入待办/日记/博客草稿/评论审核会生成 ConfirmCard 等待用户点击确认，请简短告知用户核对卡片，不要声称已直接完成发布。")
        appendLine("3. 严禁尝试访问密码库、VPS 执行权限或直发博客。")
        appendLine("4. 手机端回复排版：不使用宽表格，优先使用分行列表；标题层级不超过两级（# / ##）；代码块须标注语言。")
        if (tier == ModelTier.FAST) {
            appendLine("5. 当前为极速模式：回答简短直给（约 120 字以内），只给结论与关键条目。")
        } else {
            appendLine("5. 当前为深度模式：可分点展开分析，但仍需精简，不堆砌客套。")
        }
        if (memories.isNotEmpty()) {
            appendLine("\n[用户长期记忆]")
            memories.forEach { appendLine("- $it") }
        }
        if (ragSnippets.isNotEmpty()) {
            appendLine("\n[本地混合 RAG 召回参考]")
            ragSnippets.forEach { appendLine("- $it") }
        }
        if (historyContext.isNotBlank()) {
            appendLine("\n[最近对话上下文]")
            appendLine(historyContext)
        }
    }
}

private class DynamicHubKoogTool(
    private val def: AgentToolDefinition,
    private val onExecute: suspend (Map<String, String>) -> String
) : Tool<JSONObject, String>(
    argsType = typeToken<JSONObject>(),
    resultType = typeToken<String>(),
    descriptor = ToolDescriptor(
        name = def.name,
        description = "${def.title}：${def.description}",
        requiredParameters = def.params.filter { it.required }.map { it.toKoogParam() },
        optionalParameters = def.params.filterNot { it.required }.map { it.toKoogParam() }
    )
) {
    override fun decodeArgs(rawArgs: JSONObject, serializer: JSONSerializer): JSONObject = rawArgs

    override fun encodeResult(result: String, serializer: JSONSerializer): JSONElement = JSONPrimitive.of(result)

    override fun encodeResultToString(result: String, serializer: JSONSerializer): String = result

    override suspend fun execute(args: JSONObject): String {
        val stringMap = buildMap<String, String> {
            args.entries.forEach { (k, elem) ->
                val v = when (elem) {
                    is JSONPrimitive -> elem.contentOrNull ?: elem.content
                    else -> elem.toString()
                }
                put(k, v)
            }
        }
        return onExecute(stringMap)
    }
}

private fun AgentToolParamSpec.toKoogParam(): ToolParameterDescriptor {
    val paramType: ToolParameterType = when {
        enumValues.isNotEmpty() -> ToolParameterType.Enum(enumValues.toTypedArray())
        type.equals("integer", ignoreCase = true) -> ToolParameterType.Integer
        type.equals("boolean", ignoreCase = true) -> ToolParameterType.Boolean
        else -> ToolParameterType.String
    }
    return ToolParameterDescriptor(
        name = name,
        description = description,
        type = paramType
    )
}
