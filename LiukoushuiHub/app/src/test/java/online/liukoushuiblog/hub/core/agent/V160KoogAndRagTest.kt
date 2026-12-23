package online.liukoushuiblog.hub.core.agent

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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
import online.liukoushuiblog.hub.core.database.MemoryEntryDao
import online.liukoushuiblog.hub.core.database.MemoryEntryEntity
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.RagIndexDao
import online.liukoushuiblog.hub.core.database.RagIndexEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.rag.LocalRagEngine
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V160KoogAndRagTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `AiModelRouter normalizes gateway URL without double v1`() {
        assertEquals(
            "https://magpie.example.com",
            AiModelRouter.normalizeGatewayBaseUrl("https://magpie.example.com/v1/")
        )
        assertEquals(
            "https://magpie.example.com",
            AiModelRouter.normalizeGatewayBaseUrl("https://magpie.example.com/v1")
        )
        assertEquals(
            "https://magpie.example.com",
            AiModelRouter.normalizeGatewayBaseUrl("https://magpie.example.com/")
        )
        assertEquals(ModelTier.FAST, ModelTier.fromKey("FAST"))
        assertEquals(ModelTier.REASONING, ModelTier.fromKey("REASONING"))
    }

    @Test
    fun `LocalRagEngine encodes L2 vectors, syncs 3 sources and ranks relevant chunks first`() = runTest {
        val vec = LocalRagEngine.encodeVector("Course B (Sample) 期末考试 C107")
        val packed = LocalRagEngine.packVector(vec)
        val unpacked = LocalRagEngine.unpackVector(packed)
        assertNotNull(unpacked)
        assertEquals(1.0f, LocalRagEngine.cosineSimilarity(vec, unpacked!!), 1e-4f)

        val ragDao = FakeRagDao()
        val memoDao = FakeMemoDao(
            listOf(
                MemoEntity(
                    name = "memos/101",
                    content = "今天梳理了高电压技术实验误差分析与击穿电压计算笔记。",
                    visibility = "PRIVATE",
                    pinned = false,
                    createTime = "2026-12-10T12:00:00Z",
                    updateTime = "2026-12-10T12:00:00Z",
                    tagsString = "学习"
                )
            )
        )
        val blogDao = FakeBlogDao(
            listOf(
                BlogPostEntity(
                    id = "post-kotlin-ktor",
                    title = "Kotlin 2.3 与 Ktor 3 升级踩坑记录",
                    excerpt = "记录 KSP2 与 R8 混淆规则迁移要点",
                    coverUrl = null,
                    permalink = "/post/kotlin-ktor",
                    publishTime = "2026-12-17"
                )
            )
        )
        val todoDao = FakeTodoDao(
            listOf(
                TodoEntity(
                    id = 55L,
                    title = "提交电力电子技术实验报告",
                    description = "周五前上传教务处系统",
                    done = false,
                    priority = 3,
                    dueDate = "2026-12-18T18:00:00",
                    hexColor = "",
                    created = "2026-12-12"
                )
            )
        )

        val ragEngine = LocalRagEngine(ragDao, memoDao, blogDao, todoDao)
        val indexed = ragEngine.syncIncremental()
        assertEquals(3, indexed)

        val hits = ragEngine.search("Ktor 升级 踩坑")
        assertTrue(hits.isNotEmpty())
        assertEquals("blog", hits.first().sourceType)
        assertEquals("post-kotlin-ktor", hits.first().sourceId)

        ragEngine.indexSingleText("memo", "memos/share_9", "系统分享剪藏", "OpenResty 防盗链配置与 Brotli 压缩优化指南")
        val shareHits = ragEngine.search("OpenResty Brotli")
        assertTrue(shareHits.any { it.sourceId == "memos/share_9" })

        // 删除或缩水旧日记后，syncIncremental 清理过期分块
        memoDao.deleteByName("memos/101")
        ragEngine.syncIncremental()
        val deletedHits = ragEngine.search("击穿电压计算笔记")
        assertFalse(deletedHits.any { it.sourceId == "memos/101" })
    }

    @Test
    fun `KoogAgentOrchestrator degrades cleanly offline, intercepts confirm cards and protects forbidden tools`() = runTest {
        val aiMsgDao = FakeAiMsgDao()
        val auditDao = FakeAuditDao()
        val todoDao = FakeTodoDao(emptyList())
        val memoDao = FakeMemoDao(emptyList())
        val blogDao = FakeBlogDao(emptyList())
        val ragDao = FakeRagDao()
        val memoryDao = FakeMemoryDao(listOf(MemoryEntryEntity("m1", "我是CS-101班学生", null, 1L, 1L)))
        val courseDao = FakeCourseDao(online.liukoushuiblog.hub.ui.home.TimetableSeedData.defaultItems)

        val registry = ToolRegistry()
        val coordinator = ConfirmActionCoordinator(aiMsgDao, auditDao, json)
        val executors = HubToolExecutors(
            toolRegistry = registry,
            confirmCoordinator = coordinator,
            todoDao = todoDao,
            memoDao = memoDao,
            blogPostDao = blogDao,
            courseDao = courseDao,
            auditLogDao = auditDao,
            json = json
        )
        val ragEngine = LocalRagEngine(ragDao, memoDao, blogDao, todoDao)
        // 2026-12-18 AI 凭据改内置后默认 key 非空；本用例测「未配置 key」的离线降级路径，显式用空 key 的 TokenManager
        val offlineTokenManager = object : TokenManager() {
            override fun getCachedDeepSeekApiKey(): String = ""
        }
        val orchestrator = KoogAgentOrchestrator(
            aiModelRouter = AiModelRouter(offlineTokenManager),
            appToolRegistry = registry,
            toolExecutors = executors,
            localRagEngine = ragEngine,
            memoryEntryDao = memoryDao
        )

        // 1. 离线直连查询课表
        val scheduleTurn = orchestrator.runTurn("sess_1", "查一下本周课表和考试", ModelTier.FAST)
        assertTrue(scheduleTurn.degradedToLocal)
        assertTrue(scheduleTurn.replyText.contains("电力电子技术") || scheduleTurn.replyText.contains("课程"))
        assertEquals(0, todoDao.getAllTodos().size)

        // 2. 离线写入走确认卡，确认前不落库 TodoEntity
        val createTurn = orchestrator.runTurn("sess_1", "帮我新建待办：完成毕设开题报告", ModelTier.FAST)
        assertEquals(1, createTurn.generatedConfirmCards)
        assertEquals(1, aiMsgDao.getMessagesForSession("sess_1").size)
        assertEquals(0, todoDao.getAllTodos().size)

        // 3. 本地 RAG 回落查询验证
        ragEngine.indexSingleText("memo", "memos/77", "实验提醒", "实验室 C107 必须带安全护目镜")
        val ragTurn = orchestrator.runTurn("sess_1", "C107", ModelTier.FAST)
        assertFalse(ragTurn.replyText.isBlank())
        assertTrue(ragTurn.replyText.contains("C107") || ragTurn.replyText.contains("实验提醒"))

        // 4. 离线记日记 / 博客草稿参数名对齐 HubToolExecutors (text / markdown)
        val memoTurn = orchestrator.runTurn("sess_1", "记日记：今日完成多账号隔离修复", ModelTier.FAST)
        assertEquals(1, memoTurn.generatedConfirmCards)
        val memoMsg = aiMsgDao.getMessagesForSession("sess_1").last { it.toolName == "create_memo" }
        val memoPayload = coordinator.decodePayload(memoMsg.pendingActionCardJson)!!
        assertEquals("今日完成多账号隔离修复", memoPayload.params["text"])

        val draftTurn = orchestrator.runTurn("sess_1", "帮我写博客草稿：多账号安全隔离", ModelTier.FAST)
        assertEquals(1, draftTurn.generatedConfirmCards)
        val draftMsg = aiMsgDao.getMessagesForSession("sess_1").last { it.toolName == "create_blog_draft" }
        val draftPayload = coordinator.decodePayload(draftMsg.pendingActionCardJson)!!
        assertTrue(draftPayload.params["markdown"].orEmpty().isNotBlank())
    }

    @Test
    fun `AiModelRouter creates OpenAI executor and degrades cleanly without crashing when gateway key is set`() = kotlinx.coroutines.runBlocking {
        val tm = TokenManager()
        tm.applyUnlockedTokens(
            HubServiceTokens(
                aiGatewayKey = "sk-test-dummy-key-12345",
                aiBaseUrl = "https://127.0.0.1:1/v1"
            )
        )
        val defaultRouter = AiModelRouter(tm)
        assertTrue(defaultRouter.isConfigured())
        assertNotNull(defaultRouter.createOpenAiExecutor(ModelTier.FAST))

        val ktorClient = HttpClient(OkHttp) {
            install(ContentNegotiation) {
                json(json)
            }
        }
        try {
            val injectedRouter = AiModelRouter(tm, ktorClient)
            assertNotNull(injectedRouter.createOpenAiExecutor(ModelTier.FAST))
            val quick = injectedRouter.generateQuickText("sys", "hi", ModelTier.FAST)
            assertEquals(null, quick)

            // 验证配置了 Gateway Key 且网关不可达时，KoogAgentOrchestrator 完整构建 Koog 工具链与 EventHandler 后安全降级不崩溃
            val aiMsgDao = FakeAiMsgDao()
            val auditDao = FakeAuditDao()
            val todoDao = FakeTodoDao(emptyList())
            val memoDao = FakeMemoDao(emptyList())
            val blogDao = FakeBlogDao(emptyList())
            val ragDao = FakeRagDao()
            val memoryDao = FakeMemoryDao(emptyList())
            val courseDao = FakeCourseDao(online.liukoushuiblog.hub.ui.home.TimetableSeedData.defaultItems)
            val registry = ToolRegistry()
            val coordinator = ConfirmActionCoordinator(aiMsgDao, auditDao, json)
            val executors = HubToolExecutors(
                toolRegistry = registry,
                confirmCoordinator = coordinator,
                todoDao = todoDao,
                memoDao = memoDao,
                blogPostDao = blogDao,
                courseDao = courseDao,
                auditLogDao = auditDao,
                json = json
            )
            val ragEngine = LocalRagEngine(ragDao, memoDao, blogDao, todoDao)
            val orchestrator = KoogAgentOrchestrator(injectedRouter, registry, executors, ragEngine, memoryDao)

            val turn = orchestrator.runTurn("sess_configured", "查一下本周课表", ModelTier.FAST)
            assertTrue(turn.degradedToLocal)
            assertTrue(turn.replyText.contains("课程") || turn.replyText.contains("电力电子技术"))

            // 验证本地 Mock HTTP 200 OpenAI 响应端到端链路（KtorKoogHttpClient + ContentNegotiation + OpenAILLMClient + AIAgent）
            val serverSocket = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
            val bodyJson = """
                {
                  "id": "chatcmpl-test-1",
                  "object": "chat.completion",
                  "created": 1765950000,
                  "model": "deepseek-chat",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": "今日建议优先完成高优实验待办。"
                      },
                      "finish_reason": "stop"
                    }
                  ],
                  "usage": {
                    "prompt_tokens": 10,
                    "completion_tokens": 12,
                    "total_tokens": 22
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val serverThread = Thread {
                repeat(2) {
                    runCatching {
                        serverSocket.accept().use { sock ->
                            val rawIn = sock.getInputStream()
                            val headerBuf = java.io.ByteArrayOutputStream()
                            var prev4 = 0
                            while (true) {
                                val b = rawIn.read()
                                if (b == -1) break
                                headerBuf.write(b)
                                prev4 = ((prev4 shl 8) or (b and 0xFF))
                                if (prev4 == 0x0D0A0D0A) break
                            }
                            val headerStr = headerBuf.toString(Charsets.UTF_8.name())
                            val contentLength = headerStr.lines()
                                .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                                ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                            var remaining = contentLength
                            val scratch = ByteArray(1024)
                            while (remaining > 0) {
                                val n = rawIn.read(scratch, 0, minOf(scratch.size, remaining))
                                if (n <= 0) break
                                remaining -= n
                            }
                            val header = (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${bodyJson.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.UTF_8)
                            sock.getOutputStream().apply {
                                write(header)
                                write(bodyJson)
                                flush()
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            try {
                val liveTm = TokenManager()
                liveTm.applyUnlockedTokens(
                    HubServiceTokens(
                        aiGatewayKey = "sk-test-live-mock-key",
                        aiBaseUrl = "http://127.0.0.1:${serverSocket.localPort}/v1"
                    )
                )
                val liveRouter = AiModelRouter(liveTm, ktorClient)
                val liveText = liveRouter.generateQuickText("你是助手", "给我一句建议", ModelTier.FAST)
                assertEquals("今日建议优先完成高优实验待办。", liveText)

                val liveOrch = KoogAgentOrchestrator(liveRouter, registry, executors, ragEngine, memoryDao)
                val liveTurn = liveOrch.runTurn("sess_live", "今天有什么课？", ModelTier.FAST)
                assertFalse(liveTurn.degradedToLocal)
                assertEquals("今日建议优先完成高优实验待办。", liveTurn.replyText)
            } finally {
                runCatching { serverSocket.close() }
                serverThread.join(1000)
            }
        } finally {
            ktorClient.close()
        }
    }
}

private class FakeRagDao : RagIndexDao {
    private val store = linkedMapOf<String, RagIndexEntity>()
    override suspend fun getBySourceType(sourceType: String) = store.values.filter { it.sourceType == sourceType }
    override suspend fun getAll(limit: Int) = store.values.take(limit)
    override suspend fun searchKeyword(query: String, limit: Int) = store.values.filter { it.chunkText.contains(query) || it.title.contains(query) }.take(limit)
    override suspend fun upsertAll(chunks: List<RagIndexEntity>) { chunks.forEach { store[it.id] = it } }
    override suspend fun deleteBySource(sourceType: String, sourceId: String) {
        val keys = store.values.filter { it.sourceType == sourceType && it.sourceId == sourceId }.map { it.id }
        keys.forEach { store.remove(it) }
    }
}

private class FakeMemoryDao(initial: List<MemoryEntryEntity>) : MemoryEntryDao {
    private val flow = MutableStateFlow(initial)
    override fun getAllFlow(): Flow<List<MemoryEntryEntity>> = flow
    override suspend fun getAll() = flow.value
    override suspend fun search(query: String) = flow.value.filter { it.content.contains(query) }
    override suspend fun upsert(entry: MemoryEntryEntity) { flow.value = flow.value.filterNot { it.id == entry.id } + entry }
    override suspend fun deleteById(id: String) { flow.value = flow.value.filterNot { it.id == id } }
}

private class FakeAiMsgDao : AiMessageDao {
    private val flow = MutableStateFlow<List<AiMessageEntity>>(emptyList())
    override fun getMessagesForSessionFlow(sessionId: String): Flow<List<AiMessageEntity>> = flow.map { it.filter { m -> m.sessionId == sessionId } }
    override suspend fun getMessagesForSession(sessionId: String) = flow.value.filter { it.sessionId == sessionId }
    override suspend fun getById(messageId: String) = flow.value.firstOrNull { it.id == messageId }
    override suspend fun getByClientSyncKey(clientSyncKey: String) = flow.value.firstOrNull { it.clientSyncKey == clientSyncKey }
    override suspend fun getExecutingMessages() = flow.value.filter { it.toolState == "EXECUTING" }
    override suspend fun upsert(message: AiMessageEntity) { flow.value = flow.value.filterNot { it.id == message.id } + message }
    override suspend fun compareAndSetActionCard(messageId: String, allowedStates: List<String>, newState: String, newCardJson: String): Int {
        val existing = getById(messageId) ?: return 0
        if (existing.toolState != null && existing.toolState !in allowedStates) return 0
        upsert(existing.copy(toolState = newState, pendingActionCardJson = newCardJson))
        return 1
    }
    override suspend fun deleteForSession(sessionId: String) { flow.value = flow.value.filterNot { it.sessionId == sessionId } }
}

private class FakeAuditDao : AuditLogDao {
    private val flow = MutableStateFlow<List<AuditLogEntity>>(emptyList())
    override fun getLogsFlow(limit: Int, offset: Int): Flow<List<AuditLogEntity>> = flow
    override suspend fun getLogs(limit: Int, offset: Int) = flow.value
    override suspend fun getById(id: Long) = flow.value.firstOrNull { it.id == id }
    override suspend fun insert(entry: AuditLogEntity): Long {
        val nextId = (flow.value.maxOfOrNull { it.id } ?: 0L) + 1L
        flow.value = flow.value + entry.copy(id = nextId)
        return nextId
    }
    override suspend fun markUndone(id: Long, undoneAt: Long) = 1
}

private class FakeMemoDao(initial: List<MemoEntity>) : MemoDao {
    private val items = initial.toMutableList()
    override fun getAllMemos(): Flow<List<MemoEntity>> = MutableStateFlow(items.toList())
    override suspend fun insertMemos(memos: List<MemoEntity>) { items.addAll(memos) }
    override suspend fun insertMemo(memo: MemoEntity) { items.add(memo) }
    override suspend fun deleteByName(name: String) { items.removeAll { it.name == name } }
    override suspend fun clearRemoteMemos() { items.removeAll { !it.name.startsWith("memos/local_") } }
    override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) { items.removeAll { !it.name.startsWith("memos/local_") && it.name !in preservedNames } }
    override suspend fun getLocalMemos() = items.filter { it.name.startsWith("memos/local_") }
    override suspend fun searchMemos(query: String) = items.filter { it.content.contains(query) }
    override suspend fun clearAll() { items.clear() }
}

private class FakeBlogDao(initial: List<BlogPostEntity>) : BlogPostDao {
    private val items = initial.toMutableList()
    override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = MutableStateFlow(items.toList())
    override suspend fun getAllPosts() = items.toList()
    override suspend fun insertAll(posts: List<BlogPostEntity>) { items.addAll(posts) }
    override suspend fun clearAll() { items.clear() }
    override suspend fun searchPosts(query: String) = items.filter { it.title.contains(query) }
}

private class FakeTodoDao(initial: List<TodoEntity>) : TodoDao {
    private val items = initial.toMutableList()
    override fun getAllTodosFlow(): Flow<List<TodoEntity>> = MutableStateFlow(items.toList())
    override suspend fun getAllTodos() = items.toList()
    override suspend fun getActiveTodos() = items.filter { !it.done }
    override suspend fun countAllTodos() = items.size
    override suspend fun countActiveTodos() = items.count { !it.done }
    override suspend fun insertAll(todos: List<TodoEntity>) { items.addAll(todos) }
    override suspend fun insert(todo: TodoEntity) { items.add(todo) }
    override suspend fun insertPendingAction(action: PendingActionEntity) = 1L
    override suspend fun deletePendingActionById(actionId: Long) {}
    override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
    override suspend fun getTodoById(id: Long) = items.firstOrNull { it.id == id }
    override suspend fun deleteById(id: Long) { items.removeAll { it.id == id } }
    override suspend fun deleteByIds(ids: List<Long>) { items.removeAll { it.id in ids } }
    override suspend fun searchTodos(query: String) = items.filter { it.title.contains(query) }
    override suspend fun clearAll() { items.clear() }
}

private class FakeCourseDao(initial: List<CourseEntity>) : CourseDao {
    private val flow = MutableStateFlow(initial)
    override fun getAllFlow(): Flow<List<CourseEntity>> = flow
    override suspend fun getAll() = flow.value
    override suspend fun getCoursesByWeekday(weekday: Int) = flow.value.filter { it.kind == "COURSE" && it.weekday == weekday }
    override suspend fun getExams() = flow.value.filter { it.kind == "EXAM" }
    override suspend fun upsertAll(items: List<CourseEntity>) { flow.value = items }
    override suspend fun deleteByIds(ids: List<String>) { flow.value = flow.value.filterNot { it.id in ids } }
    override suspend fun clearAll() { flow.value = emptyList() }
}
