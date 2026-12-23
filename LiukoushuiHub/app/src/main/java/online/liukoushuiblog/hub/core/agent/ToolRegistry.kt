package online.liukoushuiblog.hub.core.agent

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import online.liukoushuiblog.hub.core.security.HubAccountScope
import javax.inject.Inject
import javax.inject.Singleton

enum class ToolRiskLevel(val label: String) {
    READ_SILENT("只读静默"),
    WRITE_OPTIMISTIC("乐观写入"),
    WRITE_CONFIRM_CARD("写入需确认"),
    FORBIDDEN("禁止注册")
}

@Serializable
data class AgentToolParamSpec(
    val name: String,
    val type: String = "string",
    val description: String,
    val required: Boolean = false,
    val enumValues: List<String> = emptyList()
)

@Serializable
data class AgentToolDefinition(
    val name: String,
    val title: String,
    val description: String,
    val category: String,
    val riskLevel: ToolRiskLevel,
    val params: List<AgentToolParamSpec> = emptyList(),
    val reversible: Boolean = false,
    val defaultEnabled: Boolean = true
) {
    fun toOpenAiFunctionObject(): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", name)
            put("description", description)
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    params.forEach { p ->
                        put(p.name, buildJsonObject {
                            put("type", p.type)
                            put("description", p.description)
                            if (p.enumValues.isNotEmpty()) {
                                put("enum", buildJsonArray { p.enumValues.forEach { add(JsonPrimitive(it)) } })
                            }
                        })
                    }
                })
                put("required", buildJsonArray {
                    params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) }
                })
            })
        })
    }
}

data class AgentToolCallResult(
    val success: Boolean,
    val summary: String,
    val dataJson: String = "{}",
    val entityType: String? = null,
    val entityId: String? = null,
    val undoPayloadJson: String? = null,
    val navigateRoute: String? = null
)

/**
 * 统一 Agent 工具注册表：
 * - 单一数据源生成 OpenAI Function Calling Tool Schema；
 * - 物理拦截 Vaultwarden/VPS 写操作、VanBlog直接发布、凭据读取及破坏性删除工具。
 */
@Singleton
open class ToolRegistry private constructor(
    private val appContext: Context?,
    @Suppress("UNUSED_PARAMETER") marker: Int
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.applicationContext ?: context, 1)

    constructor() : this(null, 0)

    companion object {
        private const val TOOL_PREFS = "hub_tool_registry"
        val FORBIDDEN_TOOL_NAMES: Set<String> = setOf(
            "vaultwarden_read",
            "vaultwarden_write",
            "vps_exec",
            "vps_write",
            "publish_blog_post",
            "read_credentials",
            "export_tokens",
            "delete_todo",
            "delete_memo",
            "delete_blog_post"
        )

        private val FORBIDDEN_NAME_KEYWORDS = listOf(
            "vaultwarden",
            "vps_",
            "publish_blog",
            "credential",
            "secret",
            "delete_todo",
            "delete_memo",
            "delete_blog",
            "shell"
        )

        val SAFE_SETTING_WHITELIST: Set<String> = setOf(
            "theme_mode",
            "dynamic_color",
            "relock_delay_seconds",
            "secure_screen"
        )

        fun isForbiddenToolName(name: String): Boolean {
            val normalized = name.trim().lowercase()
            return normalized in FORBIDDEN_TOOL_NAMES ||
                FORBIDDEN_NAME_KEYWORDS.any { normalized.contains(it) }
        }
    }

    private val definitions = linkedMapOf<String, AgentToolDefinition>()
    private val _enabledMap = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val enabledMap: StateFlow<Map<String, Boolean>> = _enabledMap.asStateFlow()

    init {
        registerDefaultTools()
    }

    fun register(definition: AgentToolDefinition) {
        if (definition.riskLevel == ToolRiskLevel.FORBIDDEN || isForbiddenToolName(definition.name)) {
            throw SecurityException("禁止注册高危或越权工具: ${definition.name}")
        }
        definitions[definition.name] = definition
        if (!_enabledMap.value.containsKey(definition.name)) {
            val persisted = readPersistedEnabled(definition.name)
            _enabledMap.value = _enabledMap.value + (definition.name to (persisted ?: definition.defaultEnabled))
        }
    }

    fun setToolEnabled(toolName: String, enabled: Boolean) {
        val def = definitions[toolName] ?: return
        if (def.riskLevel == ToolRiskLevel.FORBIDDEN) return
        _enabledMap.value = _enabledMap.value + (toolName to enabled)
        writePersistedEnabled(toolName, enabled)
    }

    private fun prefKey(toolName: String): String =
        "enabled_${HubAccountScope.normalizeAccountId(HubAccountScope.currentAccount())}_$toolName"

    private fun readPersistedEnabled(toolName: String): Boolean? {
        val ctx = appContext ?: return null
        val prefs = ctx.getSharedPreferences(TOOL_PREFS, Context.MODE_PRIVATE)
        val key = prefKey(toolName)
        return if (prefs.contains(key)) prefs.getBoolean(key, true) else null
    }

    private fun writePersistedEnabled(toolName: String, enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(TOOL_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(prefKey(toolName), enabled)
            .apply()
    }

    fun isToolEnabled(toolName: String): Boolean {
        if (isForbiddenToolName(toolName)) return false
        val def = definitions[toolName] ?: return false
        return _enabledMap.value[toolName] ?: def.defaultEnabled
    }

    fun getDefinition(toolName: String): AgentToolDefinition? {
        if (isForbiddenToolName(toolName)) return null
        return definitions[toolName]
    }

    fun getAllRegisteredTools(): List<AgentToolDefinition> =
        definitions.values.filter { it.riskLevel != ToolRiskLevel.FORBIDDEN }

    fun getExposedToolsForLlm(): List<AgentToolDefinition> =
        definitions.values.filter { it.riskLevel != ToolRiskLevel.FORBIDDEN && isToolEnabled(it.name) }

    fun buildOpenAiToolsSchema(): JsonArray = buildJsonArray {
        getExposedToolsForLlm().forEach { add(it.toOpenAiFunctionObject()) }
    }

    private fun registerDefaultTools() {
        register(
            AgentToolDefinition(
                name = "query_todos",
                title = "查询待办",
                description = "查询本地待办任务，支持按全部、今天、本周、已完成筛选及关键词过滤",
                category = "待办",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("filter", "string", "筛选范围", false, listOf("全部", "今天", "本周", "已完成")),
                    AgentToolParamSpec("keyword", "string", "关键词筛选", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "create_or_update_todos",
                title = "新建或修改待办",
                description = "创建新待办或更新现有待办标题、截止时间与优先级（需用户点击确认卡生效）",
                category = "待办",
                riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD,
                reversible = true,
                params = listOf(
                    AgentToolParamSpec("title", "string", "待办标题", true),
                    AgentToolParamSpec("due", "string", "截止时间 ISO 或 YYYY-MM-DD HH:mm", false),
                    AgentToolParamSpec("priority", "integer", "优先级 0-3", false),
                    AgentToolParamSpec("description", "string", "备注描述", false),
                    AgentToolParamSpec("id", "integer", "待修改任务 ID（新建留空）", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "complete_todo",
                title = "完成待办",
                description = "将指定 ID 的待办标记为已完成并同步云端队列",
                category = "待办",
                riskLevel = ToolRiskLevel.WRITE_OPTIMISTIC,
                reversible = true,
                params = listOf(AgentToolParamSpec("id", "integer", "待办 ID", true))
            )
        )
        register(
            AgentToolDefinition(
                name = "search_memos",
                title = "搜索日记",
                description = "按关键词和标签检索本地随手日记",
                category = "日记",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("keyword", "string", "检索关键词", true),
                    AgentToolParamSpec("tag", "string", "可选标签", false),
                    AgentToolParamSpec("limit", "integer", "最大返回条数", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "create_memo",
                title = "记录日记",
                description = "创建一条随手日记并加入云端同步队列（需确认卡）",
                category = "日记",
                riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD,
                reversible = true,
                params = listOf(
                    AgentToolParamSpec("text", "string", "日记正文", true),
                    AgentToolParamSpec("tags", "string", "逗号分隔标签", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "search_blog_posts",
                title = "搜索博客文章",
                description = "检索博客已发布文章与本地缓存列表",
                category = "博客",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("keyword", "string", "搜索关键词", true),
                    AgentToolParamSpec("status", "string", "筛选状态", false, listOf("published", "draft", "all"))
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "create_blog_draft",
                title = "保存博客草稿",
                description = "将整理后的 Markdown 保存至 博客草稿箱（严禁自动公开发布，且需确认卡）",
                category = "博客",
                riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD,
                reversible = false,
                params = listOf(
                    AgentToolParamSpec("title", "string", "文章标题", true),
                    AgentToolParamSpec("markdown", "string", "Markdown 正文", true),
                    AgentToolParamSpec("category", "string", "文章分类", false),
                    AgentToolParamSpec("tags", "string", "逗号分隔标签", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "list_comments",
                title = "查看博客评论",
                description = "查看博客待审核或全部访客评论列表",
                category = "博客",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("status", "string", "审核状态", false, listOf("waiting", "approved", "all"))
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "moderate_comment",
                title = "审核博客评论",
                description = "将指定 ID 评论标记为通过或拦截（需确认卡）",
                category = "博客",
                riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD,
                reversible = true,
                params = listOf(
                    AgentToolParamSpec("id", "integer", "评论 ID", true),
                    AgentToolParamSpec("action", "string", "审核动作", true, listOf("approved", "spam"))
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "start_focus_session",
                title = "开启番茄专注",
                description = "启动计时专注会话，可选绑定当前待办或标签",
                category = "专注",
                riskLevel = ToolRiskLevel.WRITE_OPTIMISTIC,
                params = listOf(
                    AgentToolParamSpec("minutes", "integer", "专注分钟数", true),
                    AgentToolParamSpec("label", "string", "专注主题标签", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "save_clip",
                title = "剪藏到日记",
                description = "将链接或摘录文本剪藏保存为随手日记",
                category = "剪藏",
                riskLevel = ToolRiskLevel.WRITE_OPTIMISTIC,
                reversible = true,
                params = listOf(
                    AgentToolParamSpec("text", "string", "文本内容", true),
                    AgentToolParamSpec("url", "string", "可选来源 URL", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "get_ops_health",
                title = "读取云中枢状态",
                description = "只读获取 VPS 硬件负载、容器探活、8/8 备份与 SSL 证书到期摘要",
                category = "运维",
                riskLevel = ToolRiskLevel.READ_SILENT
            )
        )
        register(
            AgentToolDefinition(
                name = "query_schedule",
                title = "查询课表与考试",
                description = "只读查询本学期课程表及期末考试安排",
                category = "课表",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("weekday", "integer", "星期几 (1-7)，留空查全部", false),
                    AgentToolParamSpec("includeExams", "boolean", "是否包含考试日程", false)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "get_entity_detail",
                title = "读取实体详情",
                description = "按类型与 ID 读取待办、日记或博客文章全文",
                category = "通用",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("type", "string", "实体类型", true, listOf("todo", "memo", "blog")),
                    AgentToolParamSpec("id", "string", "实体 ID", true)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "navigate",
                title = "应用内导航",
                description = "生成并跳转指定 hub:// 深链页面",
                category = "导航",
                riskLevel = ToolRiskLevel.READ_SILENT,
                params = listOf(
                    AgentToolParamSpec("route", "string", "目标 hub:// 路由", true)
                )
            )
        )
        register(
            AgentToolDefinition(
                name = "update_setting",
                title = "调整外观与非敏感设置",
                description = "修改允许白名单内的非敏感应用设置（需确认卡）",
                category = "设置",
                riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD,
                reversible = true,
                params = listOf(
                    AgentToolParamSpec("key", "string", "配置键", true, SAFE_SETTING_WHITELIST.toList()),
                    AgentToolParamSpec("value", "string", "配置值", true)
                )
            )
        )
    }
}
