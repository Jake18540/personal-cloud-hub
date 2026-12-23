package online.liukoushuiblog.hub.core.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import online.liukoushuiblog.hub.core.database.AiMessageDao
import online.liukoushuiblog.hub.core.database.AiMessageEntity
import online.liukoushuiblog.hub.core.database.AuditLogDao
import online.liukoushuiblog.hub.core.database.AuditLogEntity
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.CourseEntity
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ToolRegistryAndConfirmCardTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `ToolRegistry blocks FORBIDDEN tools and excludes them from OpenAI schema`() {
        val registry = ToolRegistry()
        val schemaStr = registry.buildOpenAiToolsSchema().toString()
        assertFalse(schemaStr.contains("vaultwarden", ignoreCase = true))
        assertFalse(schemaStr.contains("vps_", ignoreCase = true))
        assertFalse(schemaStr.contains("publish_blog", ignoreCase = true))
        assertFalse(schemaStr.contains("delete_todo", ignoreCase = true))
        assertTrue(registry.buildOpenAiToolsSchema().jsonArray.size >= 15)

        var rejected = false
        try {
            registry.register(
                AgentToolDefinition(
                    name = "vaultwarden_write",
                    title = "非法工具",
                    description = "禁止",
                    category = "禁止",
                    riskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD
                )
            )
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue("物理禁止注册 Vaultwarden 工具必须抛 SecurityException", rejected)

        registry.setToolEnabled("query_todos", false)
        assertFalse(registry.isToolEnabled("query_todos"))
        assertFalse(registry.getExposedToolsForLlm().any { it.name == "query_todos" })
    }

    @Test
    fun `CAS atomic transition prevents double-execution of ConfirmCard`() = runTest {
        val messageDao = FakeAiMessageDao()
        val auditDao = FakeAuditLogDao()
        val coordinator = ConfirmActionCoordinator(messageDao, auditDao, json)

        val msg = coordinator.createPendingCardMessage(
            sessionId = "s1",
            toolName = "create_memo",
            title = "确认记录日记",
            summary = "写入日记",
            params = mapOf("text" to "测试正文"),
            editableKeys = listOf("text")
        )
        assertEquals(ConfirmCardStatus.PENDING.name, msg.toolState)

        val gate = CompletableDeferred<Unit>()
        val executionCounter = AtomicInteger(0)

        val first = async {
            coordinator.confirmAndExecute(msg.id, mapOf("text" to "修改后正文")) { _, finalParams, syncKey ->
                assertEquals(msg.clientSyncKey, syncKey)
                assertEquals("修改后正文", finalParams["text"])
                executionCounter.incrementAndGet()
                gate.await()
                AgentToolCallResult(true, "已保存", entityType = "memo", entityId = "memos/1", navigateRoute = "hub://diary/memos/1")
            }
        }

        // Wait briefly until first coroutine flips DB state to EXECUTING
        kotlinx.coroutines.yield()
        val secondOutcome = coordinator.confirmAndExecute(msg.id) { _, _, _ ->
            executionCounter.incrementAndGet()
            AgentToolCallResult(true, "不应执行")
        }
        assertTrue("并发重复点击必须被 CAS 拦截返回 AlreadyProcessed", secondOutcome is ConfirmExecutionOutcome.AlreadyProcessed)

        gate.complete(Unit)
        val firstOutcome = first.await()
        assertTrue(firstOutcome is ConfirmExecutionOutcome.Executed)
        assertEquals(1, executionCounter.get())
        assertEquals(1, auditDao.entries.size)
        assertEquals("卡片", auditDao.entries.first().confirmMethod)
    }

    @Test
    fun `cold start recovery converts stuck EXECUTING card to NEEDS_VERIFICATION`() = runTest {
        val messageDao = FakeAiMessageDao()
        val auditDao = FakeAuditLogDao()
        val coordinator = ConfirmActionCoordinator(messageDao, auditDao, json)

        val stuckPayload = PendingActionCardPayload(
            clientSyncKey = "sync-stuck-1",
            toolName = "create_blog_draft",
            title = "确认保存草稿",
            summary = "草稿正文",
            params = mapOf("title" to "T", "markdown" to "Body"),
            status = ConfirmCardStatus.EXECUTING
        )
        messageDao.upsert(
            AiMessageEntity(
                id = "msg-stuck",
                sessionId = "s1",
                role = "tool",
                content = "草稿正文",
                toolName = "create_blog_draft",
                toolState = ConfirmCardStatus.EXECUTING.name,
                pendingActionCardJson = coordinator.encodePayload(stuckPayload),
                clientSyncKey = "sync-stuck-1",
                createdAt = 1000L
            )
        )

        val recoveredCount = coordinator.recoverStuckExecutingCardsOnBoot()
        assertEquals(1, recoveredCount)
        val updated = messageDao.getById("msg-stuck")!!
        assertEquals(ConfirmCardStatus.NEEDS_VERIFICATION.name, updated.toolState)
        assertEquals(ConfirmCardStatus.NEEDS_VERIFICATION, coordinator.decodePayload(updated.pendingActionCardJson)?.status)

        assertTrue(coordinator.markVerifiedCompleted("msg-stuck"))
        assertEquals(ConfirmCardStatus.EXECUTED.name, messageDao.getById("msg-stuck")?.toolState)
    }

    @Test
    fun `dispatchToolCall intercepts write confirm tools executes read tools silently and rejects settings outside whitelist`() = runTest {
        val registry = ToolRegistry()
        val messageDao = FakeAiMessageDao()
        val auditDao = FakeAuditLogDao()
        val coordinator = ConfirmActionCoordinator(messageDao, auditDao, json)
        val todoDao = FakeTodoDao(
            listOf(
                TodoEntity(10L, "提交电分作业", "18周周五", false, 3, "2026-12-18", "#FF0000", null, true)
            )
        )
        val courseDao = FakeCourseDao(
            listOf(
                CourseEntity("c1", "Course B (Sample)", "陈海文", "12-A216", 1, "10:25", "12:00"),
                CourseEntity("e1", "自动控制原理", "未知", "待定", 4, "14:00", "16:00", kind = "EXAM", examDate = "2027-01-14")
            )
        )
        val executors = HubToolExecutors(
            toolRegistry = registry,
            confirmCoordinator = coordinator,
            todoDao = todoDao,
            memoDao = FakeMemoDao(),
            blogPostDao = FakeBlogPostDao(),
            courseDao = courseDao,
            auditLogDao = auditDao,
            json = json
        )

        val readRes = executors.dispatchToolCall("s1", "query_todos", mapOf("filter" to "全部", "keyword" to "电分"))
        assertTrue(readRes is ToolDispatchOutcome.ImmediateResult)
        assertTrue((readRes as ToolDispatchOutcome.ImmediateResult).result.summary.contains("1"))

        val schedRes = executors.dispatchToolCall("s1", "query_schedule", mapOf("weekday" to "1"))
        assertTrue((schedRes as ToolDispatchOutcome.ImmediateResult).result.summary.contains("1 节课程与 1 场考试"))

        val confirmRes = executors.dispatchToolCall(
            "s1",
            "create_blog_draft",
            mapOf("title" to "整理笔记", "markdown" to "## 小节\n内容")
        )
        assertTrue("写工具必须拦截为确认卡", confirmRes is ToolDispatchOutcome.NeedsConfirmation)
        assertNotNull(messageDao.getById((confirmRes as ToolDispatchOutcome.NeedsConfirmation).messageId))

        // Try executing non-whitelist setting
        val badSetting = executors.executeConfirmedWriteTool("update_setting", mapOf("key" to "vikunja_token", "value" to "abc"))
        assertFalse(badSetting.success)
        assertTrue(badSetting.summary.contains("安全拦截"))

        // Try forbidden tool dispatch
        var forbiddenBlocked = false
        try {
            executors.dispatchToolCall("s1", "vps_exec", mapOf("cmd" to "ls"))
        } catch (_: SecurityException) {
            forbiddenBlocked = true
        }
        assertTrue(forbiddenBlocked)
    }

    private class FakeAiMessageDao : AiMessageDao {
        private val items = linkedMapOf<String, AiMessageEntity>()
        private val flow = MutableStateFlow<List<AiMessageEntity>>(emptyList())

        override fun getMessagesForSessionFlow(sessionId: String): Flow<List<AiMessageEntity>> =
            flow.map { list -> list.filter { it.sessionId == sessionId } }

        override suspend fun getMessagesForSession(sessionId: String): List<AiMessageEntity> =
            items.values.filter { it.sessionId == sessionId }

        override suspend fun getById(messageId: String): AiMessageEntity? = items[messageId]

        override suspend fun getByClientSyncKey(clientSyncKey: String): AiMessageEntity? =
            items.values.firstOrNull { it.clientSyncKey == clientSyncKey }

        override suspend fun getExecutingMessages(): List<AiMessageEntity> =
            items.values.filter { it.toolState == "EXECUTING" }

        override suspend fun upsert(message: AiMessageEntity) {
            items[message.id] = message
            flow.value = items.values.toList()
        }

        override suspend fun compareAndSetActionCard(
            messageId: String,
            allowedStates: List<String>,
            newState: String,
            newCardJson: String
        ): Int {
            val cur = items[messageId] ?: return 0
            val stateOk = cur.toolState == null || cur.toolState in allowedStates
            if (!stateOk) return 0
            items[messageId] = cur.copy(toolState = newState, pendingActionCardJson = newCardJson)
            flow.value = items.values.toList()
            return 1
        }

        override suspend fun deleteForSession(sessionId: String) {
            items.entries.removeIf { it.value.sessionId == sessionId }
            flow.value = items.values.toList()
        }
    }

    private class FakeAuditLogDao : AuditLogDao {
        val entries = mutableListOf<AuditLogEntity>()
        private val flow = MutableStateFlow<List<AuditLogEntity>>(emptyList())
        private var nextId = 1L

        override fun getLogsFlow(limit: Int, offset: Int): Flow<List<AuditLogEntity>> = flow
        override suspend fun getLogs(limit: Int, offset: Int): List<AuditLogEntity> = entries.drop(offset).take(limit)
        override suspend fun getById(id: Long): AuditLogEntity? = entries.firstOrNull { it.id == id }
        override suspend fun insert(entry: AuditLogEntity): Long {
            val saved = entry.copy(id = nextId++)
            entries.add(saved)
            flow.value = entries.toList()
            return saved.id
        }
        override suspend fun markUndone(id: Long, undoneAt: Long): Int = 0
    }

    private class FakeTodoDao(private val list: List<TodoEntity>) : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = MutableStateFlow(list)
        override suspend fun getAllTodos(): List<TodoEntity> = list
        override suspend fun getActiveTodos(): List<TodoEntity> = list.filter { !it.done }
        override suspend fun countAllTodos(): Int = list.size
        override suspend fun countActiveTodos(): Int = list.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 1L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = list.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> = list.filter { it.title.contains(query) }
        override suspend fun clearAll() {}
    }

    private class FakeMemoDao : MemoDao {
        override fun getAllMemos(): Flow<List<MemoEntity>> = MutableStateFlow(emptyList())
        override suspend fun insertMemos(memos: List<MemoEntity>) {}
        override suspend fun insertMemo(memo: MemoEntity) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearRemoteMemos() {}
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {}
        override suspend fun getLocalMemos(): List<MemoEntity> = emptyList()
        override suspend fun searchMemos(query: String): List<MemoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class FakeBlogPostDao : BlogPostDao {
        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAllPosts(): List<BlogPostEntity> = emptyList()
        override suspend fun insertAll(posts: List<BlogPostEntity>) {}
        override suspend fun searchPosts(query: String): List<BlogPostEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class FakeCourseDao(private val list: List<CourseEntity>) : CourseDao {
        override fun getAllFlow(): Flow<List<CourseEntity>> = MutableStateFlow(list)
        override suspend fun getAll(): List<CourseEntity> = list
        override suspend fun getCoursesByWeekday(weekday: Int): List<CourseEntity> =
            list.filter { it.kind == "COURSE" && it.weekday == weekday }
        override suspend fun getExams(): List<CourseEntity> = list.filter { it.kind == "EXAM" }
        override suspend fun upsertAll(items: List<CourseEntity>) {}
        override suspend fun deleteByIds(ids: List<String>) {}
        override suspend fun clearAll() {}
    }
}
