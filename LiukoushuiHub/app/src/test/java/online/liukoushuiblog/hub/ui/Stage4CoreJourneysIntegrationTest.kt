package online.liukoushuiblog.hub.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.notification.TodoAlertActivity
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.CreateAttachmentRequest
import online.liukoushuiblog.hub.data.model.CreateMemoRequest
import online.liukoushuiblog.hub.data.model.CreatePersonalAccessTokenRequest
import online.liukoushuiblog.hub.data.model.CreatePersonalAccessTokenResponse
import online.liukoushuiblog.hub.data.model.CreateUserRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoice
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoiceMessage
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.model.FeedbackListResponse
import online.liukoushuiblog.hub.data.model.FeedbackRequest
import online.liukoushuiblog.hub.data.model.FeedbackResponse
import online.liukoushuiblog.hub.data.model.ListUsersResponse
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.model.MemosResponse
import online.liukoushuiblog.hub.data.model.SearchResultType
import online.liukoushuiblog.hub.data.model.SignInRequest
import online.liukoushuiblog.hub.data.model.SignInResponse
import online.liukoushuiblog.hub.data.model.TodoParseStatus
import online.liukoushuiblog.hub.data.model.UpdateMemoRequest
import online.liukoushuiblog.hub.data.model.UserDto
import online.liukoushuiblog.hub.data.model.VikunjaTaskDto
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.MemosRepository
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.UnifiedSearchRepository
import online.liukoushuiblog.hub.data.repository.WeatherProvider
import online.liukoushuiblog.hub.ui.search.computeHighlightRanges
import online.liukoushuiblog.hub.ui.todo.TodoUiState
import online.liukoushuiblog.hub.ui.todo.TodoViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.File
import java.io.IOException

/**
 * 阶段四核心用户旅程端到端集成测试（JVM StateFlow + Repository + SyncEngine + Security + Search）：
 * 1. 待办 0ms 顶部速记栏乐观上屏 + 本地规则直hit与慢网 AI 回填防用户编辑覆盖；
 * 2. 断网状态下待办新建/编辑与带图日记创建，恢复联网后经 OfflineSyncEngine 收敛与本地文件清理；
 * 3. PrivacyLockManager 隐私锁（OFF / MEMOS_ONLY / FULL_APP）后台超时重锁、FLAG_SECURE 与紧急闹钟放行；
 * 4. 全局搜索多词 AND 检出、computeHighlightRanges 高亮区间合并与跨模块跳转字段保持。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Stage4CoreJourneysIntegrationTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `journey 1 quick-add renders optimistically at 0ms and skips AI overwrite after user manual edit`() = runTest {
        val pendingDao = InMemPendingActionDao()
        val todoDao = InMemTodoDao(pendingActionDao = pendingDao)
        val vikunjaApi = ToggleableVikunjaApi()
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = InMemMemoDao(),
            vikunjaApi = vikunjaApi,
            memosApi = ToggleableMemosApi(),
            tokenManager = FixedTestTokenManager(),
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { DummyFeedbackApi() },
            json = json
        )
        val todoRepo = TodoRepository(vikunjaApi, todoDao, syncEngine, TodoAlarmScheduler())
        val gate = CompletableDeferred<Unit>()
        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest): DeepSeekChatResponse {
                    gate.await()
                    return DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    content = """{"items":[{"t":"AI迟到覆盖标题","desc":"","d":null,"p":1,"g":[],"s":[],"u":false,"ra":0,"rm":0}]}"""
                                )
                            )
                        )
                    )
                }
            },
            tokenManager = FixedTestTokenManager(),
            json = json
        )

        val viewModel = TodoViewModel(todoRepo, FakeWeatherProvider(), aiRepo)
        val rawInput = "明天找指导老师沟通一下中期答辩方案"
        viewModel.submitQuickNaturalLanguageTask(rawInput, splitComplex = false)

        // 0ms 乐观上屏断言
        val immediate = viewModel.uiState.value as TodoUiState.Success
        val optimisticCard = immediate.todos.single()
        assertEquals(rawInput, optimisticCard.title)
        assertEquals(TodoParseStatus.PARSING, optimisticCard.parseStatus)

        // 在 AI 流返回前，用户手动修改标题
        val manualTitle = "周三十点找导师确认中期答辩PPT"
        viewModel.updateTask(
            task = optimisticCard,
            title = manualTitle,
            description = "已手动修正",
            priority = 3
        )

        // 放行迟到的 AI 回填流
        gate.complete(Unit)
        advanceUntilIdle()

        val finalState = viewModel.uiState.value as TodoUiState.Success
        assertEquals(1, finalState.todos.size)
        assertEquals(manualTitle, finalState.todos.single().title)
        assertEquals(TodoParseStatus.NONE, finalState.todos.single().parseStatus)
    }

    @Test
    fun `journey 2 offline todo edit and photo memo converge cleanly once network reconnects`() = runTest {
        val pendingDao = InMemPendingActionDao()
        val todoDao = InMemTodoDao(pendingActionDao = pendingDao)
        val memoDao = InMemMemoDao()
        val vikunjaApi = ToggleableVikunjaApi(offline = true)
        val memosApi = ToggleableMemosApi(offline = true)
        val tokenManager = FixedTestTokenManager(vikunjaToken = "vk_test", memosToken = "mm_test")

        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = memoDao,
            vikunjaApi = vikunjaApi,
            memosApi = memosApi,
            tokenManager = tokenManager,
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { DummyFeedbackApi() },
            json = json
        )
        val todoRepo = TodoRepository(vikunjaApi, todoDao, syncEngine, TodoAlarmScheduler())
        val memosRepo = MemosRepository(memosApi, memoDao, tokenManager, syncEngine)

        val tempPhoto = File.createTempFile("stage4_offline_photo_", ".jpg")
        tempPhoto.writeBytes(byteArrayOf(7, 8, 9, 10))
        try {
            // 1. 断网状态下新建待办 -> 再次编辑同一条本地待办
            val createdTodo = todoRepo.createTask(
                title = "断网草稿待办",
                description = "初版说明",
                priority = 1
            ).getOrThrow()
            assertTrue("断网新建应分配本地负 ID", createdTodo.id < 0L)

            val updatedTodo = todoRepo.updateTask(
                task = createdTodo,
                title = "断网修订后的待办",
                description = "修订后说明",
                priority = 3
            ).getOrThrow()
            assertEquals("断网修订后的待办", updatedTodo.title)

            // 2. 断网状态下创建带 file:// 本地附件的日记
            val localMemo = memosRepo.createMemo(
                content = "断网拍图记灵感 #设计",
                visibility = "PRIVATE",
                attachments = listOf(
                    MemoAttachmentDto(
                        name = "local_img_1",
                        filename = tempPhoto.name,
                        type = "image/jpeg",
                        externalLink = "file://${tempPhoto.absolutePath}"
                    )
                )
            ).getOrThrow()
            assertTrue(localMemo.name.startsWith("memos/local_"))
            assertTrue("断网待办与带图日记均应在队列等待", pendingDao.getAllPendingActions().size >= 2)

            // 3. 恢复联网 -> 触发队列收敛
            vikunjaApi.offline = false
            memosApi.offline = false
            val syncResult = syncEngine.processPendingQueue()

            assertEquals(0, syncResult.failedCount)
            assertEquals(0, syncResult.deadLetterCount)
            assertEquals(0, syncResult.prerequisiteWaitCount)
            assertTrue("收敛后待同步队列应清空", pendingDao.getAllPendingActions().isEmpty())

            // 待办已晋升为远端正数 ID，且保留了离线二次编辑的最终标题与优先级
            val syncedTodos = todoDao.getAllTodos()
            assertEquals(1, syncedTodos.size)
            assertTrue(syncedTodos.single().id > 0L)
            assertEquals("断网修订后的待办", syncedTodos.single().title)
            assertEquals(3, syncedTodos.single().priority)

            // 带图日记已完成附件上传 + 云端晋升 + 本地临时图片清理
            assertEquals(1, memosApi.uploadCalls)
            assertEquals(1, memosApi.createCalls)
            assertTrue(memoDao.getLocalMemos().isEmpty())
            assertTrue(memoDao.memos.keys.any { it.startsWith("memos/remote_") })
            assertFalse("远端上传成功后应清理临时图片文件", tempPhoto.exists())
        } finally {
            tempPhoto.delete()
        }
    }

    @Test
    fun `journey 3 privacy lock modes background relock delay FLAG_SECURE and urgent alert bypass`() = runTest {
        val lockManager = PrivacyLockManager()
        val secureFlow = lockManager.secureScreenEnabledFlow

        // OFF 模式不触发任何解锁拦截
        lockManager.setLockMode(PrivacyLockMode.OFF)
        lockManager.syncInitialLockState()
        assertFalse(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.OFF, isUnlocked = false))
        assertFalse(PrivacyLockManager.shouldRequireMemosUnlock(PrivacyLockMode.OFF, isMemosUnlocked = false))
        assertFalse(secureFlow.valueOrFirstForTest())

        // 开启防窥屏与 10 秒后台重锁宽限
        lockManager.setSecureScreenEnabled(true)
        lockManager.setRelockDelaySeconds(10)
        lockManager.setLockMode(PrivacyLockMode.MEMOS_ONLY)
        assertTrue(lockManager.isMemosUnlocked.value)
        assertFalse(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.MEMOS_ONLY, isUnlocked = false))

        // 切后台 4 秒内切回不应重锁；超过 10 秒应自动重锁
        lockManager.markMovedToBackground(nowElapsedMs = 1_000L)
        lockManager.evaluateForegroundRelock(nowElapsedMs = 5_000L)
        assertTrue("4s < 10s 宽限期，应保持解锁", lockManager.isMemosUnlocked.value)

        lockManager.markMovedToBackground(nowElapsedMs = 10_000L)
        lockManager.evaluateForegroundRelock(nowElapsedMs = 21_000L)
        assertFalse("11s >= 10s 宽限期，应重锁", lockManager.isMemosUnlocked.value)
        assertTrue(PrivacyLockManager.shouldRequireMemosUnlock(PrivacyLockMode.MEMOS_ONLY, lockManager.isMemosUnlocked.value))

        // FULL_APP 模式下全应用锁定，但强提醒活动 TodoAlertActivity 基于 TodoDao 校验独立放行，不受隐私锁阻塞
        lockManager.setLockMode(PrivacyLockMode.FULL_APP)
        lockManager.lockNow()
        assertTrue(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.FULL_APP, lockManager.isAppUnlocked.value))

        val todoDao = InMemTodoDao(
            listOf(
                TodoEntity(
                    id = 88L,
                    title = "紧急缴费提醒",
                    description = "",
                    done = false,
                    priority = 3,
                    dueDate = "2026-12-13T18:00:00Z",
                    hexColor = "",
                    created = null
                )
            )
        )
        assertTrue(TodoAlertActivity.isTodoStillActiveForAlert(todoDao, 88L))
    }

    @Test
    fun `journey 4 unified search enforces multi-word AND merges highlight ranges and preserves cross-module navigation URL`() = runTest {
        val searchRepo = UnifiedSearchRepository(
            memoDao = InMemMemoDao(
                listOf(
                    MemoEntity("memos/a", "配置 DeepSeek RAG 语义检索流水线", "PRIVATE", false, "2026-12-12T10:00:00Z", null, "AI"),
                    MemoEntity("memos/b", "仅包含 DeepSeek 单词但无第二个词", "PRIVATE", false, "2026-12-11T10:00:00Z", null, "AI")
                )
            ),
            todoDao = InMemTodoDao(
                listOf(
                    TodoEntity(12L, "优化 DeepSeek rag 提示词", "控制 token 在 150 以内", false, 3, "2026-12-14", "", null)
                )
            ),
            blogPostDao = InMemBlogPostDao(
                listOf(
                    BlogPostEntity(
                        id = "post_9",
                        title = "DeepSeek RAG 工程实战总结",
                        excerpt = "结合本地词法打分与严格引用约束",
                        permalink = "/archives/deepseek-rag",
                        coverUrl = null,
                        publishTime = "2026-12-13T08:00:00Z"
                    )
                )
            ),
            tokenManager = FixedTestTokenManager()
        )

        val results = searchRepo.searchAll("deepseek rag")
        assertEquals(listOf("memos/a"), results.memos.map { it.id })
        assertEquals(listOf("12"), results.todos.map { it.id })
        assertEquals(listOf("post_9"), results.posts.map { it.id })
        assertEquals(SearchResultType.BLOG, results.posts.single().type)
        assertEquals(
            "${AppConfig.DEFAULT_BLOG_BASE_URL.removeSuffix("/")}/archives/deepseek-rag",
            results.posts.single().actionUrl
        )

        // 验证多词与重叠区间合并高亮计算
        val ranges = computeHighlightRanges("DeepSeekRag & deepseek rag", listOf("DeepSeek", "SeekRag", "rag"))
        assertEquals(listOf(0..10, 14..21, 23..25), ranges)
    }

    private fun Flow<Boolean>.valueOrFirstForTest(): Boolean =
        (this as? kotlinx.coroutines.flow.StateFlow<Boolean>)?.value ?: false

    private class FakeWeatherProvider : WeatherProvider {
        override fun getFormattedTodayDate(): String = "2026-12-13 · 周日"
        override suspend fun fetchCurrentWeather(forceRefresh: Boolean): String = "晴 12°C"
    }

    private class FixedTestTokenManager(
        private val vikunjaToken: String = "vk_test",
        private val memosToken: String = "mm_test"
    ) : TokenManager() {
        override fun getCachedAiBaseUrl(): String = AppConfig.DEFAULT_AI_BASE_URL
        override fun getCachedDeepSeekApiKey(): String = "sk-test-ai-key"
        override fun getCachedDeepSeekModel(): String = AppConfig.DEFAULT_AI_MODEL
        override fun getCachedBlogBaseUrl(): String = AppConfig.DEFAULT_BLOG_BASE_URL
        override suspend fun getVikunjaToken(): String = vikunjaToken
        override fun getCachedVikunjaToken(): String = vikunjaToken
        override suspend fun getMemosToken(): String = memosToken
        override fun getCachedMemosToken(): String = memosToken
        override fun getCachedVanBlogToken(): String = "vb_test"
        override fun getCachedMemosUserId(): String = "users/1"
        override fun getCachedMemosUsername(): String = "liukoushui"
    }

    private class InMemTodoDao(
        initial: List<TodoEntity> = emptyList(),
        private val pendingActionDao: PendingActionDao? = null
    ) : TodoDao {
        private val flow = MutableStateFlow(initial)
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flow
        override suspend fun getAllTodos(): List<TodoEntity> = flow.value
        override suspend fun getActiveTodos(): List<TodoEntity> = flow.value.filter { !it.done }.take(10)
        override suspend fun countAllTodos(): Int = flow.value.size
        override suspend fun countActiveTodos(): Int = flow.value.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) {
            val map = flow.value.associateBy { it.id }.toMutableMap()
            todos.forEach { map[it.id] = it }
            flow.value = map.values.toList()
        }
        override suspend fun insert(todo: TodoEntity) {
            val map = flow.value.associateBy { it.id }.toMutableMap()
            map[todo.id] = todo
            flow.value = map.values.toList()
        }
        override suspend fun insertPendingAction(action: PendingActionEntity): Long =
            pendingActionDao?.insertAction(action) ?: 1L
        override suspend fun deletePendingActionById(actionId: Long) {
            pendingActionDao?.deleteActionById(actionId)
        }
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {
            pendingActionDao?.remapTodoEntityId(oldId, newId)
        }
        override suspend fun getTodoById(id: Long): TodoEntity? = flow.value.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) { flow.value = flow.value.filterNot { it.id == id } }
        override suspend fun deleteByIds(ids: List<Long>) { val idSet = ids.toSet(); flow.value = flow.value.filterNot { it.id in idSet } }
        override suspend fun searchTodos(query: String): List<TodoEntity> =
            flow.value.filter { it.title.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true) }
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class InMemMemoDao(initial: List<MemoEntity> = emptyList()) : MemoDao {
        val memos = linkedMapOf<String, MemoEntity>().apply {
            initial.forEach { put(it.name, it) }
        }
        private val flow = MutableStateFlow(memos.values.toList())
        private fun notifyChanged() { flow.value = memos.values.toList() }

        override fun getAllMemos(): Flow<List<MemoEntity>> = flow
        override suspend fun insertMemos(memos: List<MemoEntity>) {
            memos.forEach { this.memos[it.name] = it }
            notifyChanged()
        }
        override suspend fun insertMemo(memo: MemoEntity) {
            this.memos[memo.name] = memo
            notifyChanged()
        }
        override suspend fun deleteByName(name: String) {
            this.memos.remove(name)
            notifyChanged()
        }
        override suspend fun clearRemoteMemos() {
            this.memos.entries.removeAll { !it.key.startsWith("memos/local_") }
            notifyChanged()
        }
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {
            this.memos.entries.removeAll { !it.key.startsWith("memos/local_") && it.key !in preservedNames }
            notifyChanged()
        }
        override suspend fun getLocalMemos(): List<MemoEntity> =
            memos.values.filter { it.name.startsWith("memos/local_") }
        override suspend fun searchMemos(query: String): List<MemoEntity> =
            memos.values.filter { it.content.contains(query, ignoreCase = true) }
        override suspend fun clearAll() {
            memos.clear()
            notifyChanged()
        }
    }

    private class InMemBlogPostDao(private val initial: List<BlogPostEntity> = emptyList()) : BlogPostDao {
        private val flow = MutableStateFlow(initial)
        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = flow
        override suspend fun getAllPosts(): List<BlogPostEntity> = flow.value
        override suspend fun insertAll(posts: List<BlogPostEntity>) { flow.value = posts }
        override suspend fun searchPosts(query: String): List<BlogPostEntity> =
            flow.value.filter { it.title.contains(query, ignoreCase = true) || it.excerpt.contains(query, ignoreCase = true) }
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class InMemPendingActionDao : PendingActionDao {
        private val actionsFlow = MutableStateFlow<List<PendingActionEntity>>(emptyList())
        private var nextId = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> =
            actionsFlow.map { list -> list.filter { !it.isDeadLetter } }
        override suspend fun getAllPendingActions(): List<PendingActionEntity> =
            actionsFlow.value.filter { !it.isDeadLetter }.sortedBy { it.createdAt }
        override fun getPendingCountFlow(): Flow<Int> =
            actionsFlow.map { list -> list.count { !it.isDeadLetter } }
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> =
            actionsFlow.map { list -> list.filter { it.isDeadLetter } }
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> =
            actionsFlow.value.filter { it.isDeadLetter }
        override fun getDeadLetterCountFlow(): Flow<Int> =
            actionsFlow.map { list -> list.count { it.isDeadLetter } }

        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId == 0L) nextId++ else action.actionId
            val updated = actionsFlow.value.filterNot { it.actionId == id } + action.copy(actionId = id)
            actionsFlow.value = updated
            return id
        }

        override suspend fun deleteActionById(actionId: Long) {
            actionsFlow.value = actionsFlow.value.filterNot { it.actionId == actionId }
        }

        override suspend fun updateRetry(actionId: Long, error: String?) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.actionId == actionId) it.copy(retryCount = it.retryCount + 1, lastError = error) else it
            }
        }

        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.actionId == actionId) it.copy(transientRetryCount = transientRetryCount, lastError = error) else it
            }
        }

        override suspend fun updateLastError(actionId: Long, error: String?) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.actionId == actionId) it.copy(lastError = error) else it
            }
        }

        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.actionId == actionId) it.copy(payloadJson = payloadJson) else it
            }
        }

        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.actionId == actionId) it.copy(isDeadLetter = true, lastError = error, deadLetterReason = reason) else it
            }
        }

        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() {}
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> =
            actionsFlow.value.filter { it.entityType == entityType && !it.isDeadLetter }
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = emptyList()
        override suspend fun getReferencedDeleteMemoIds(): List<String> = emptyList()

        override suspend fun remapTodoEntityId(oldId: String, newId: String) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.entityType == "TODO" && it.localEntityId == oldId) it.copy(localEntityId = newId) else it
            }
        }

        override suspend fun remapMemoEntityId(oldId: String, newId: String) {
            actionsFlow.value = actionsFlow.value.map {
                if (it.entityType == "MEMO" && it.localEntityId == oldId) it.copy(localEntityId = newId) else it
            }
        }
    }

    private class ToggleableVikunjaApi(var offline: Boolean = false) : VikunjaApiService {
        private var nextId = 500L
        private val tasks = linkedMapOf<Long, VikunjaTaskDto>()

        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> {
            if (offline) throw IOException("Vikunja offline")
            return if (page == 1) tasks.values.toList() else emptyList()
        }

        override suspend fun getTask(taskId: Long): VikunjaTaskDto {
            if (offline) throw IOException("Vikunja offline")
            return tasks[taskId] ?: throw HttpException(Response.error<Any>(404, "".toResponseBody("text/plain".toMediaTypeOrNull())))
        }

        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            if (offline) throw IOException("Vikunja offline")
            val created = newTask.copy(id = nextId++)
            tasks[created.id] = created
            return created
        }

        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
            if (offline) throw IOException("Vikunja offline")
            val updated = task.copy(id = taskId)
            tasks[taskId] = updated
            return updated
        }

        override suspend fun deleteTask(taskId: Long) {
            if (offline) throw IOException("Vikunja offline")
            tasks.remove(taskId)
        }
    }

    private class ToggleableMemosApi(var offline: Boolean = false) : MemosApiService {
        var uploadCalls = 0
        var createCalls = 0
        private var nextId = 300

        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse()
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse = SignInResponse(user = UserDto(name = "users/1", username = "tester"))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest) = CreatePersonalAccessTokenResponse()
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse = MemosResponse()
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto {
            if (offline) throw IOException("Memos attachment offline")
            uploadCalls++
            return MemoAttachmentDto(
                name = "attachments/${request.filename}",
                filename = request.filename,
                type = request.type
            )
        }
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto {
            if (offline) throw IOException("Memos create offline")
            createCalls++
            val id = nextId++
            return MemoDto(
                name = "memos/remote_$id",
                content = request.content,
                visibility = request.visibility,
                attachments = request.attachments
            )
        }
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto =
            MemoDto(name = name, content = request.content)
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    private class DummyFeedbackApi : FeedbackApiService {
        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> =
            Response.success(FeedbackResponse(code = 0, message = "ok"))
        override suspend fun getFeedbackList(limit: Int, cursor: String?, status: String?, type: String?, since: String?): Response<FeedbackListResponse> =
            Response.success(FeedbackListResponse(code = 0, count = 0))
    }
}
