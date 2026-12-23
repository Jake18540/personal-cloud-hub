package online.liukoushuiblog.hub.core.agent

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import online.liukoushuiblog.hub.core.database.AuditLogDao
import online.liukoushuiblog.hub.core.database.AuditLogEntity
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.datastore.AppThemeMode
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.data.repository.BlogRepository
import online.liukoushuiblog.hub.data.repository.MemosRepository
import online.liukoushuiblog.hub.data.repository.OpsRepository
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.ui.home.TimetableSeedData
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ToolDispatchOutcome {
    data class ImmediateResult(val result: AgentToolCallResult) : ToolDispatchOutcome
    data class NeedsConfirmation(val messageId: String, val payload: PendingActionCardPayload) : ToolDispatchOutcome
}

/**
 * 领域工具安全执行器：
 * - READ_SILENT 工具直接执行并记录「静默」审计日志；
 * - WRITE_OPTIMISTIC 工具即时写入本地与离线队列并记录「乐观」审计日志；
 * - WRITE_CONFIRM_CARD 工具拦截为 Pending 确认卡落库，绝不在未确认前写业务库；
 * - FORBIDDEN 工具物理拒止执行并抛 SecurityException。
 */
@Singleton
class HubToolExecutors @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val confirmCoordinator: ConfirmActionCoordinator,
    private val todoDao: TodoDao,
    private val memoDao: MemoDao,
    private val blogPostDao: BlogPostDao,
    private val courseDao: CourseDao,
    private val auditLogDao: AuditLogDao,
    private val todoRepository: TodoRepository? = null,
    private val memosRepository: MemosRepository? = null,
    private val blogRepository: BlogRepository? = null,
    private val opsRepository: OpsRepository? = null,
    private val uiPreferenceStore: UiPreferenceStore? = null,
    private val privacyLockManager: PrivacyLockManager? = null,
    private val tokenManager: TokenManager? = null,
    @ApplicationContext private val appContext: Context? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    private data class BoardLoginRequirement(val label: String, val route: String)

    /** E20：工具执行前先查对应板块登录状态（token 为空 == 未在该板块登录）。 */
    private fun boardRequirementForTool(toolName: String): BoardLoginRequirement? = when (toolName) {
        "query_todos", "create_or_update_todos", "complete_todo", "start_focus_session" ->
            BoardLoginRequirement("待办", "hub://todo")
        "search_memos", "create_memo", "save_clip" ->
            BoardLoginRequirement("日记", "hub://memos")
        "search_blog_posts", "create_blog_draft", "list_comments", "moderate_comment" ->
            BoardLoginRequirement("博客", "hub://blog")
        else -> null
    }

    private fun isBoardLoggedIn(req: BoardLoginRequirement): Boolean = when (req.label) {
        "待办" -> tokenManager?.getCachedVikunjaToken()?.isNotBlank() == true
        "日记" -> tokenManager?.getCachedMemosToken()?.isNotBlank() == true
        "博客" -> tokenManager?.getCachedVanBlogToken()?.isNotBlank() == true
        else -> true
    }

    suspend fun dispatchToolCall(
        sessionId: String,
        toolName: String,
        params: Map<String, String>
    ): ToolDispatchOutcome {
        if (ToolRegistry.isForbiddenToolName(toolName)) {
            throw SecurityException("高危工具物理禁止调用: $toolName")
        }
        val def = toolRegistry.getDefinition(toolName)
            ?: return ToolDispatchOutcome.ImmediateResult(
                AgentToolCallResult(success = false, summary = "未注册的工具: $toolName")
            )
        if (!toolRegistry.isToolEnabled(toolName)) {
            return ToolDispatchOutcome.ImmediateResult(
                AgentToolCallResult(success = false, summary = "工具「${def.title}」已在设置中关闭")
            )
        }
        val boardReq = boardRequirementForTool(toolName)
        if (boardReq != null && tokenManager != null && !isBoardLoggedIn(boardReq)) {
            return ToolDispatchOutcome.ImmediateResult(
                AgentToolCallResult(
                    success = false,
                    summary = "「${boardReq.label}」板块尚未登录，请先到「${boardReq.label}」页面完成板块内登录",
                    navigateRoute = boardReq.route
                )
            )
        }

        return when (def.riskLevel) {
            ToolRiskLevel.FORBIDDEN -> throw SecurityException("高危工具物理禁止调用: $toolName")
            ToolRiskLevel.READ_SILENT -> {
                val res = executeReadOrOptimistic(toolName, params)
                auditLogDao.insert(
                    AuditLogEntity(
                        toolName = toolName,
                        paramsSummary = paramsSummary(params),
                        riskLevel = def.riskLevel.name,
                        confirmMethod = "静默",
                        entityType = res.entityType,
                        entityId = res.entityId,
                        createdAt = System.currentTimeMillis()
                    )
                )
                ToolDispatchOutcome.ImmediateResult(res)
            }
            ToolRiskLevel.WRITE_OPTIMISTIC -> {
                val res = executeReadOrOptimistic(toolName, params)
                auditLogDao.insert(
                    AuditLogEntity(
                        toolName = toolName,
                        paramsSummary = paramsSummary(params),
                        riskLevel = def.riskLevel.name,
                        confirmMethod = "乐观",
                        entityType = res.entityType,
                        entityId = res.entityId,
                        undoPayloadJson = res.undoPayloadJson,
                        reversible = if (!res.undoPayloadJson.isNullOrBlank()) 1 else 0,
                        createdAt = System.currentTimeMillis()
                    )
                )
                ToolDispatchOutcome.ImmediateResult(res)
            }
            ToolRiskLevel.WRITE_CONFIRM_CARD -> {
                val cardMsg = confirmCoordinator.createPendingCardMessage(
                    sessionId = sessionId,
                    toolName = toolName,
                    title = buildConfirmTitle(def, params),
                    summary = buildConfirmSummary(toolName, params),
                    params = params,
                    editableKeys = resolveEditableKeys(toolName),
                    riskLevel = def.riskLevel
                )
                val payload = confirmCoordinator.decodePayload(cardMsg.pendingActionCardJson)!!
                ToolDispatchOutcome.NeedsConfirmation(cardMsg.id, payload)
            }
        }
    }

    suspend fun confirmCardAndExecute(
        messageId: String,
        editedParams: Map<String, String>? = null
    ): ConfirmExecutionOutcome = confirmCoordinator.confirmAndExecute(
        messageId = messageId,
        editedParams = editedParams
    ) { toolName, finalParams, _ ->
        executeConfirmedWriteTool(toolName, finalParams)
    }

    suspend fun cancelCard(messageId: String): Boolean = confirmCoordinator.cancelAction(messageId)

    suspend fun markCardVerified(messageId: String): Boolean = confirmCoordinator.markVerifiedCompleted(messageId)

    private suspend fun executeReadOrOptimistic(
        toolName: String,
        params: Map<String, String>
    ): AgentToolCallResult = when (toolName) {
        "query_todos" -> queryTodos(params)
        "search_memos" -> searchMemos(params)
        "search_blog_posts" -> searchBlogPosts(params)
        "list_comments" -> listComments(params)
        "get_ops_health" -> getOpsHealth()
        "query_schedule" -> querySchedule(params)
        "get_entity_detail" -> getEntityDetail(params)
        "navigate" -> navigateRoute(params)
        "complete_todo" -> completeTodo(params)
        "start_focus_session" -> startFocusSession(params)
        "save_clip" -> saveClip(params)
        else -> AgentToolCallResult(success = false, summary = "未知执行路径: $toolName")
    }

    internal suspend fun executeConfirmedWriteTool(
        toolName: String,
        params: Map<String, String>
    ): AgentToolCallResult {
        if (ToolRegistry.isForbiddenToolName(toolName)) {
            throw SecurityException("高危工具物理禁止执行: $toolName")
        }
        return when (toolName) {
            "create_or_update_todos" -> createOrUpdateTodo(params)
            "create_memo" -> createMemo(params)
            "create_blog_draft" -> createBlogDraft(params)
            "moderate_comment" -> moderateComment(params)
            "update_setting" -> updateSetting(params)
            else -> AgentToolCallResult(success = false, summary = "不支持确认执行的工具: $toolName")
        }
    }

    private suspend fun queryTodos(params: Map<String, String>): AgentToolCallResult {
        val filter = params["filter"].orEmpty().ifBlank { "全部" }
        val keyword = params["keyword"].orEmpty().trim()
        val all = todoDao.getAllTodos()
        val todayStr = LocalDate.now().toString()
        val weekEndStr = LocalDate.now().plusDays(7).toString()

        val filtered = all.filter { todo ->
            val matchFilter = when (filter) {
                "今天" -> !todo.done && (todo.dueDate?.take(10) == todayStr)
                "本周" -> !todo.done && (todo.dueDate?.take(10)?.let { it in todayStr..weekEndStr } == true)
                "已完成" -> todo.done
                else -> !todo.done
            }
            val matchKeyword = keyword.isBlank() ||
                todo.title.contains(keyword, ignoreCase = true) ||
                todo.description.contains(keyword, ignoreCase = true)
            matchFilter && matchKeyword
        }.take(20)

        val payload = buildJsonArray {
            filtered.forEach { t ->
                add(buildJsonObject {
                    put("id", t.id)
                    put("title", t.title)
                    put("done", t.done)
                    put("priority", t.priority)
                    put("due", t.dueDate.orEmpty())
                })
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "找到 ${filtered.size} 条待办（筛选：$filter）",
            dataJson = json.encodeToString(payload),
            entityType = "todo"
        )
    }

    private suspend fun searchMemos(params: Map<String, String>): AgentToolCallResult {
        val keyword = params["keyword"].orEmpty().trim()
        val tag = params["tag"].orEmpty().trim().removePrefix("#")
        val limit = (params["limit"]?.toIntOrNull() ?: 10).coerceIn(1, 25)
        val rawList = if (keyword.isNotBlank()) memoDao.searchMemos(keyword) else memoDao.getAllMemos().first()
        val matched = rawList.filter { memo ->
            tag.isBlank() || memo.tagsString.contains(tag, ignoreCase = true) || memo.content.contains("#$tag", ignoreCase = true)
        }.take(limit)

        val arr = buildJsonArray {
            matched.forEach { m ->
                add(buildJsonObject {
                    put("id", m.name)
                    put("snippet", m.content.take(120))
                    put("tags", m.tagsString)
                })
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "找到 ${matched.size} 条随手日记",
            dataJson = json.encodeToString(arr),
            entityType = "memo"
        )
    }

    private suspend fun searchBlogPosts(params: Map<String, String>): AgentToolCallResult {
        val keyword = params["keyword"].orEmpty().trim()
        val cached = if (keyword.isNotBlank()) blogPostDao.searchPosts(keyword) else blogPostDao.getAllPosts()
        val arr = buildJsonArray {
            cached.take(15).forEach { p ->
                add(buildJsonObject {
                    put("id", p.id)
                    put("title", p.title)
                    put("excerpt", p.excerpt.take(100))
                    put("permalink", p.permalink.orEmpty())
                })
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "找到 ${cached.size} 篇博客文章",
            dataJson = json.encodeToString(arr),
            entityType = "blog"
        )
    }

    private suspend fun listComments(params: Map<String, String>): AgentToolCallResult {
        val status = params["status"]?.let { if (it == "待审") "waiting" else if (it == "all") null else it } ?: "waiting"
        val repo = blogRepository ?: return AgentToolCallResult(false, "博客仓库未初始化")
        val res = repo.getComments(status = status).getOrElse {
            return AgentToolCallResult(false, "拉取评论失败: ${it.localizedMessage ?: "请检查博客凭据"}")
        }
        val arr = buildJsonArray {
            res.items.take(15).forEach { c ->
                add(buildJsonObject {
                    put("id", c.id)
                    put("nick", c.nick)
                    put("comment", c.rawComment.ifBlank { c.comment }.take(100))
                    put("status", c.status)
                })
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "当前待审评论 ${res.waitingCount} 条，本次返回 ${res.items.size} 条",
            dataJson = json.encodeToString(arr),
            entityType = "comment"
        )
    }

    private suspend fun getOpsHealth(): AgentToolCallResult {
        val repo = opsRepository ?: return AgentToolCallResult(false, "运维仓库未初始化")
        val health = repo.getHealthDashboardData().getOrElse {
            return AgentToolCallResult(false, "获取云中枢状态失败: ${it.localizedMessage ?: "网络异常"}")
        }
        val upCount = health.services.count { it.status == "UP" }
        val backupReady = health.backups?.readyCount ?: 0
        val backupTotal = health.backups?.totalCount ?: 0
        return AgentToolCallResult(
            success = true,
            summary = "节点 ${health.vps?.hostname ?: "vps"} 服务在线 $upCount/${health.services.size}，数据库备份 $backupReady/$backupTotal",
            entityType = "ops",
            navigateRoute = "hub://settings/ops"
        )
    }

    private suspend fun querySchedule(params: Map<String, String>): AgentToolCallResult {
        val weekday = params["weekday"]?.toIntOrNull()
        val includeExams = params["includeExams"]?.toBooleanStrictOrNull() ?: true
        val currentWeek = TimetableSeedData.currentSemesterWeek()
        val rawCourses = if (weekday != null && weekday in 1..7) {
            courseDao.getCoursesByWeekday(weekday)
        } else {
            courseDao.getAll().filter { it.kind == "COURSE" }
        }
        val courses = rawCourses.filter { TimetableSeedData.isCourseActiveInWeek(it, currentWeek) }
        val exams = if (includeExams) courseDao.getExams() else emptyList()
        val obj = buildJsonObject {
            put("currentWeek", currentWeek)
            put("courses", buildJsonArray {
                courses.forEach { c ->
                    add(buildJsonObject {
                        put("name", c.name)
                        put("teacher", c.teacher)
                        put("room", c.room)
                        put("weekday", c.weekday)
                        put("time", "${c.startTime}-${c.endTime}")
                        put("weeks", TimetableSeedData.formatWeekLabel(c))
                    })
                }
            })
            put("exams", buildJsonArray {
                exams.forEach { e ->
                    add(buildJsonObject {
                        put("name", e.name)
                        put("date", e.examDate.orEmpty())
                        put("time", e.startTime)
                    })
                }
            })
        }
        return AgentToolCallResult(
            success = true,
            summary = "第${currentWeek}周查询到 ${courses.size} 节课程与 ${exams.size} 场考试安排",
            dataJson = json.encodeToString(obj),
            entityType = "schedule",
            navigateRoute = "hub://timetable"
        )
    }

    private suspend fun getEntityDetail(params: Map<String, String>): AgentToolCallResult {
        val type = params["type"].orEmpty().lowercase()
        val id = params["id"].orEmpty().trim()
        return when (type) {
            "todo" -> {
                val todo = id.toLongOrNull()?.let { todoDao.getTodoById(it) }
                    ?: return AgentToolCallResult(false, "未找到待办 #$id")
                AgentToolCallResult(
                    success = true,
                    summary = "${todo.title} (${if (todo.done) "已完成" else "待办中"}, 截止:${todo.dueDate ?: "无"})",
                    entityType = "todo",
                    entityId = todo.id.toString(),
                    navigateRoute = "hub://todos/${todo.id}"
                )
            }
            "memo" -> {
                val memo = memoDao.getAllMemos().first().firstOrNull { it.name == id || it.name.endsWith("/$id") }
                    ?: return AgentToolCallResult(false, "未找到日记 $id")
                AgentToolCallResult(
                    success = true,
                    summary = memo.content.take(200),
                    entityType = "memo",
                    entityId = memo.name,
                    navigateRoute = "hub://diary/${memo.name}"
                )
            }
            "blog" -> {
                val repo = blogRepository
                val post = if (repo != null) repo.getArticleDetail(id).getOrNull() else blogPostDao.getAllPosts().firstOrNull { it.id == id }
                    ?.let { online.liukoushuiblog.hub.data.model.BlogPost(it.id, it.title, it.excerpt, it.coverUrl, it.permalink, it.publishTime) }
                if (post == null) return AgentToolCallResult(false, "未找到文章 $id")
                AgentToolCallResult(
                    success = true,
                    summary = "《${post.title}》\n${post.content.ifBlank { post.excerpt }.take(240)}",
                    entityType = "blog",
                    entityId = post.id,
                    navigateRoute = "hub://blog/${post.id}"
                )
            }
            else -> AgentToolCallResult(false, "未知实体类型: $type")
        }
    }

    private fun navigateRoute(params: Map<String, String>): AgentToolCallResult {
        val route = params["route"].orEmpty().trim()
        if (!route.startsWith("hub://")) {
            return AgentToolCallResult(false, "仅允许 hub:// 内部深链导航")
        }
        return AgentToolCallResult(
            success = true,
            summary = "已生成导航目标: $route",
            entityType = "navigation",
            navigateRoute = route
        )
    }

    private suspend fun completeTodo(params: Map<String, String>): AgentToolCallResult {
        val id = params["id"]?.toLongOrNull() ?: return AgentToolCallResult(false, "缺少有效的待办 ID")
        val entity = todoDao.getTodoById(id) ?: return AgentToolCallResult(false, "未找到待办 #$id")
        val domain = online.liukoushuiblog.hub.data.model.TodoItem(
            id = entity.id,
            title = entity.title,
            description = entity.description,
            done = entity.done,
            priority = entity.priority,
            dueDate = entity.dueDate,
            hexColor = entity.hexColor,
            created = entity.created,
            isUrgent = entity.isUrgent,
            repeatAfter = entity.repeatAfter,
            repeatMode = entity.repeatMode
        )
        val repo = todoRepository ?: return AgentToolCallResult(false, "待办仓库不可用")
        if (!domain.done) {
            repo.toggleTaskDone(domain).getOrElse {
                return AgentToolCallResult(false, "完成待办失败: ${it.localizedMessage ?: "同步异常"}")
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "已完成待办「${domain.title}」",
            entityType = "todo",
            entityId = id.toString(),
            undoPayloadJson = """{"type":"complete_todo","id":$id,"prevDone":${domain.done}}""",
            navigateRoute = "hub://todos/$id"
        )
    }

    private fun startFocusSession(params: Map<String, String>): AgentToolCallResult {
        val minutes = (params["minutes"]?.toIntOrNull() ?: 25).coerceIn(1, 180)
        val label = params["label"].orEmpty().ifBlank { "深度专注" }
        FocusTimerCoordinator.start(
            context = appContext,
            todoId = -1L,
            todoTitle = label,
            durationMinutes = minutes
        )
        return AgentToolCallResult(
            success = true,
            summary = "已开启 ${minutes} 分钟番茄专注：$label",
            entityType = "focus",
            navigateRoute = "hub://focus"
        )
    }

    private suspend fun saveClip(params: Map<String, String>): AgentToolCallResult {
        val text = params["text"].orEmpty().trim()
        val url = params["url"].orEmpty().trim()
        if (text.isBlank() && url.isBlank()) {
            return AgentToolCallResult(false, "剪藏内容不能为空")
        }
        val finalContent = buildString {
            append("#剪藏\n")
            if (text.isNotBlank()) append(text)
            if (url.isNotBlank()) {
                if (text.isNotBlank()) append("\n\n")
                append("来源：$url")
            }
        }
        val repo = memosRepository ?: return AgentToolCallResult(false, "日记仓库不可用")
        val created = repo.createMemo(content = finalContent, visibility = "PRIVATE").getOrElse {
            return AgentToolCallResult(false, "保存剪藏失败: ${it.localizedMessage ?: "网络异常"}")
        }
        return AgentToolCallResult(
            success = true,
            summary = "已剪藏保存至私密日记",
            entityType = "memo",
            entityId = created.name,
            navigateRoute = "hub://diary/${created.name}"
        )
    }

    private suspend fun createOrUpdateTodo(params: Map<String, String>): AgentToolCallResult {
        val repo = todoRepository ?: return AgentToolCallResult(false, "待办仓库不可用")
        val title = params["title"].orEmpty().trim()
        if (title.isBlank()) return AgentToolCallResult(false, "待办标题不能为空")
        val due = params["due"]?.trim()?.takeIf { it.isNotBlank() }
        val priority = (params["priority"]?.toIntOrNull() ?: 2).coerceIn(0, 3)
        val desc = params["description"].orEmpty().trim()
        val existingId = params["id"]?.toLongOrNull()

        return if (existingId != null) {
            val existing = repo.getLocalTodoById(existingId) ?: return AgentToolCallResult(false, "未找到待修改的待办 #$existingId")
            val updated = repo.updateTask(
                task = existing,
                title = title,
                description = desc.ifBlank { existing.description },
                priority = priority,
                dueDate = due ?: existing.dueDate,
                isUrgent = existing.isUrgent
            ).getOrElse { return AgentToolCallResult(false, "修改待办失败: ${it.localizedMessage}") }
            AgentToolCallResult(
                success = true,
                summary = "已更新待办「${updated.title}」",
                entityType = "todo",
                entityId = updated.id.toString(),
                navigateRoute = "hub://todos/${updated.id}"
            )
        } else {
            val created = repo.createTask(
                title = title,
                description = desc,
                priority = priority,
                dueDate = due,
                isUrgent = priority >= 3
            ).getOrElse { return AgentToolCallResult(false, "创建待办失败: ${it.localizedMessage}") }
            AgentToolCallResult(
                success = true,
                summary = "已创建待办「${created.title}」",
                entityType = "todo",
                entityId = created.id.toString(),
                navigateRoute = "hub://todos/${created.id}"
            )
        }
    }

    private suspend fun createMemo(params: Map<String, String>): AgentToolCallResult {
        val repo = memosRepository ?: return AgentToolCallResult(false, "日记仓库不可用")
        val text = (params["text"] ?: params["content"]).orEmpty().trim()
        if (text.isBlank()) return AgentToolCallResult(false, "日记正文不能为空")
        val tagsLine = params["tags"].orEmpty()
            .split(",", "，", " ")
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ") { "#$it" }
        val content = if (tagsLine.isNotBlank()) "$tagsLine\n$text" else text
        val created = repo.createMemo(content = content, visibility = "PRIVATE").getOrElse {
            return AgentToolCallResult(false, "创建日记失败: ${it.localizedMessage ?: "同步异常"}")
        }
        return AgentToolCallResult(
            success = true,
            summary = "已记录私密日记（已入同步队列）",
            entityType = "memo",
            entityId = created.name,
            navigateRoute = "hub://diary/${created.name}"
        )
    }

    private suspend fun createBlogDraft(params: Map<String, String>): AgentToolCallResult {
        val repo = blogRepository ?: return AgentToolCallResult(false, "博客仓库不可用")
        val title = params["title"].orEmpty().trim()
        val markdown = (params["markdown"] ?: params["contentMarkdown"]).orEmpty().trim()
        if (title.isBlank() || markdown.isBlank()) {
            return AgentToolCallResult(false, "草稿标题和 Markdown 正文不能为空")
        }
        val category = params["category"].orEmpty().ifBlank { "技术踩坑" }
        val tags = params["tags"].orEmpty()
            .split(",", "，")
            .map { it.trim() }
            .filter { it.isNotBlank() }

        // 红线约束：永远只推送至 VanBlog草稿箱，绝不自动公开发布
        val draft = repo.createPostDraft(
            title = title,
            markdownContent = markdown,
            category = category,
            tags = tags
        ).getOrElse {
            return AgentToolCallResult(false, "保存博客草稿失败: ${it.localizedMessage ?: "请检查博客凭据"}")
        }
        return AgentToolCallResult(
            success = true,
            summary = "已保存未发布草稿《${draft.title}》至 博客草稿箱",
            entityType = "blog_draft",
            entityId = draft.id,
            navigateRoute = "hub://blog"
        )
    }

    private suspend fun moderateComment(params: Map<String, String>): AgentToolCallResult {
        val repo = blogRepository ?: return AgentToolCallResult(false, "博客仓库不可用")
        val id = params["id"]?.toIntOrNull() ?: return AgentToolCallResult(false, "评论 ID 无效")
        val action = when (params["action"].orEmpty().trim().lowercase()) {
            "approved", "通过", "approve" -> "approved"
            "spam", "驳回", "拦截", "reject" -> "spam"
            else -> return AgentToolCallResult(false, "审核动作仅支持 approved 或 spam")
        }
        repo.updateCommentStatus(id, action).getOrElse {
            return AgentToolCallResult(false, "审核评论失败: ${it.localizedMessage ?: "网络异常"}")
        }
        return AgentToolCallResult(
            success = true,
            summary = "评论 #$id 已标记为 ${if (action == "approved") "通过" else "拦截"}",
            entityType = "comment",
            entityId = id.toString(),
            navigateRoute = "hub://blog"
        )
    }

    private suspend fun updateSetting(params: Map<String, String>): AgentToolCallResult {
        val key = params["key"].orEmpty().trim()
        val value = params["value"].orEmpty().trim()
        if (key !in ToolRegistry.SAFE_SETTING_WHITELIST) {
            return AgentToolCallResult(false, "安全拦截：禁止修改非白名单或敏感配置项 ($key)")
        }
        when (key) {
            "theme_mode" -> {
                val mode = AppThemeMode.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                    ?: return AgentToolCallResult(false, "无效主题模式: $value")
                uiPreferenceStore?.setThemeMode(mode)
            }
            "dynamic_color" -> {
                val enabled = value.toBooleanStrictOrNull() ?: return AgentToolCallResult(false, "布尔值无效: $value")
                uiPreferenceStore?.setDynamicColor(enabled)
            }
            "relock_delay_seconds" -> {
                val sec = value.toIntOrNull()?.coerceIn(0, 600) ?: return AgentToolCallResult(false, "秒数无效: $value")
                privacyLockManager?.setRelockDelaySeconds(sec)
            }
            "secure_screen" -> {
                val enabled = value.toBooleanStrictOrNull() ?: return AgentToolCallResult(false, "布尔值无效: $value")
                privacyLockManager?.setSecureScreenEnabled(enabled)
            }
        }
        return AgentToolCallResult(
            success = true,
            summary = "已更新设置 $key = $value",
            entityType = "setting",
            entityId = key,
            navigateRoute = "hub://settings"
        )
    }

    private fun buildConfirmTitle(def: AgentToolDefinition, params: Map<String, String>): String = when (def.name) {
        "create_or_update_todos" -> if (params["id"].isNullOrBlank()) "确认新建待办" else "确认修改待办"
        "create_memo" -> "确认记录私密日记"
        "create_blog_draft" -> "确认保存 博客草稿"
        "moderate_comment" -> "确认审核博客评论"
        "update_setting" -> "确认修改应用设置"
        else -> "确认执行：${def.title}"
    }

    private fun buildConfirmSummary(toolName: String, params: Map<String, String>): String = when (toolName) {
        "create_or_update_todos" -> "将写入待办「${params["title"].orEmpty()}」${params["due"]?.takeIf { it.isNotBlank() }?.let { "（截止：$it）" }.orEmpty()}"
        "create_memo" -> "将保存日记：${params["text"].orEmpty().take(50)}"
        "create_blog_draft" -> "将推送未发布草稿《${params["title"].orEmpty()}》至博客（不直接公开发布）"
        "moderate_comment" -> "评论 #${params["id"].orEmpty()} -> ${params["action"].orEmpty()}"
        "update_setting" -> "${params["key"].orEmpty()} -> ${params["value"].orEmpty()}"
        else -> paramsSummary(params)
    }

    private fun resolveEditableKeys(toolName: String): List<String> = when (toolName) {
        "create_or_update_todos" -> listOf("title", "due", "priority", "description")
        "create_memo" -> listOf("text", "tags")
        "create_blog_draft" -> listOf("title", "category", "tags")
        "moderate_comment" -> listOf("action")
        else -> emptyList()
    }

    private fun paramsSummary(params: Map<String, String>): String =
        params.entries.joinToString("; ") { (k, v) -> "$k=${v.take(40)}" }.take(240)
}
