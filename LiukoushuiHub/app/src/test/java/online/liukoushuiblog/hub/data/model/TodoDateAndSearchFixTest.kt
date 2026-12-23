package online.liukoushuiblog.hub.data.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.database.*
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.MemoToTaskDraft
import online.liukoushuiblog.hub.data.repository.MemoToTaskUseCase
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.UnifiedSearchRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

class TodoDateAndSearchFixTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

    @Test
    fun `normalizeIsoToUtc converts mixed offsets to canonical UTC Z and handles sentinels`() {
        assertEquals("2026-11-13T10:00:00Z", DateTimeUtils.normalizeIsoToUtc("2026-11-13T18:00:00+08:00"))
        assertEquals("2026-11-13T17:00:00Z", DateTimeUtils.normalizeIsoToUtc("2026-11-13T12:00:00-05:00"))
        assertEquals("2026-11-13T09:30:00Z", DateTimeUtils.normalizeIsoToUtc("2026-11-13T09:30:00Z"))
        assertNull(DateTimeUtils.normalizeIsoToUtc("0001-01-01T00:00:00Z"))
        assertNull(DateTimeUtils.normalizeIsoToUtc("   "))
    }

    @Test
    fun `VikunjaTaskDto and PublicTodoItem normalize dueDate and sortedForDisplay orders by instant`() {
        val dtoEarlierUtcFromPlus8 = VikunjaTaskDto(
            id = 1L,
            title = "Earlier +08:00",
            dueDate = "2026-11-13T18:00:00+08:00" // 10:00:00Z
        ).toDomain()
        val dtoLaterUtc = VikunjaTaskDto(
            id = 2L,
            title = "Later Z",
            dueDate = "2026-11-13T12:00:00Z"
        ).toDomain()
        val publicMiddlePlus8 = PublicTodoItem(
            id = "3",
            title = "Middle +08:00",
            dueDate = "2026-11-13T19:00:00+08:00" // 11:00:00Z
        ).toDomain()

        assertEquals("2026-11-13T10:00:00Z", dtoEarlierUtcFromPlus8.dueDate)
        assertEquals("2026-11-13T11:00:00Z", publicMiddlePlus8.dueDate)
        assertEquals("2026-11-13T12:00:00Z", dtoLaterUtc.dueDate)

        // 验证即使存在非规范偏移字符串，sortedForDisplay 仍按真实时间先后排列
        val unnormalizedEarly = TodoItem(id = 10L, title = "rawEarly", dueDate = "2026-11-13T18:00:00+08:00")
        val unnormalizedLate = TodoItem(id = 11L, title = "rawLate", dueDate = "2026-11-13T12:00:00Z")
        val sorted = listOf(unnormalizedLate, unnormalizedEarly).sortedForDisplay()
        assertEquals(listOf(10L, 11L), sorted.map { it.id })
    }

    @Test
    fun `escapeSqlLike escapes backslash percent and underscore`() {
        assertEquals("50\\%\\_done\\\\path", UnifiedSearchRepository.escapeSqlLike("50%_done\\path"))
        assertEquals("normal query", UnifiedSearchRepository.escapeSqlLike("normal query"))
    }

    @Test
    fun `TodoRepository offline createTask serializes special whitespace and quotes into valid JSON payload`() = runTest {
        val pendingDao = SimplePendingActionDao()
        val todoDao = SimpleTodoDao(pendingDao)
        val vikunjaApi = OfflineVikunjaApiService()
        val memosApi = DummyMemosApiService()
        val tokenManager = DummyTokenManager()
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = DummyMemoDao(),
            vikunjaApi = vikunjaApi,
            memosApi = memosApi,
            tokenManager = tokenManager,
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { DummyFeedbackApiService() },
            json = json
        )
        val repo = TodoRepository(
            vikunjaApi = vikunjaApi,
            todoDao = todoDao,
            syncEngine = syncEngine,
            alarmScheduler = TodoAlarmScheduler()
        )

        val specialTitle = "含\"引号\"与\\反斜杠\t制表符"
        val specialDesc = "第一行\r\n第二行\t缩进\\路径"
        val res = repo.createTask(
            title = specialTitle,
            description = specialDesc,
            priority = 2,
            dueDate = "2026-11-14T08:00:00Z",
            isUrgent = true
        )
        assertTrue(res.isSuccess)
        val action = pendingDao.actions.single()
        val parsed = JSONObject(action.payloadJson)
        assertEquals(specialTitle, parsed.getString("title"))
        assertEquals(specialDesc, parsed.getString("description"))
        assertTrue(parsed.getString("clientSyncKey").isNotBlank())
        assertEquals(2, parsed.getInt("priority"))
        assertEquals("2026-11-14T08:00:00Z", parsed.getString("dueDate"))
        assertTrue(parsed.getBoolean("isUrgent"))
    }

    @Test
    fun `MemoToTaskUseCase merges memo tags appends missing tags and rejects invalid dueDate`() = runTest {
        val pendingDao = SimplePendingActionDao()
        val todoDao = SimpleTodoDao(pendingDao)
        val vikunjaApi = RecordingSuccessVikunjaApiService()
        val memosApi = DummyMemosApiService()
        val tokenManager = DummyTokenManager()
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = DummyMemoDao(),
            vikunjaApi = vikunjaApi,
            memosApi = memosApi,
            tokenManager = tokenManager,
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { DummyFeedbackApiService() },
            json = json
        )
        val todoRepo = TodoRepository(
            vikunjaApi = vikunjaApi,
            todoDao = todoDao,
            syncEngine = syncEngine,
            alarmScheduler = TodoAlarmScheduler()
        )
        val aiRepo = DeepSeekAiRepository(
            apiService = DummyDeepSeekApiService(),
            tokenManager = tokenManager,
            json = json
        )
        val useCase = MemoToTaskUseCase(todoRepo, aiRepo)

        val memo = MemoDto(
            name = "memos/42",
            content = "整理电路实验数据 #电路 #实验",
            tags = listOf("重要", "电路")
        )
        val draft = useCase.parseDraft(memo)
        assertEquals(listOf("重要", "电路", "实验"), draft.tags)

        val badDueResult = useCase.execute(
            draft.copy(dueDate = "not-a-valid-date")
        )
        assertTrue(badDueResult.isFailure)
        assertTrue(badDueResult.exceptionOrNull() is IllegalArgumentException)

        val goodResult = useCase.execute(
            MemoToTaskDraft(
                title = "整理电路实验数据",
                description = "正文内容 #电路",
                priority = 1,
                dueDate = "2026-11-20",
                tags = listOf("重要", "电路"),
                originMemoId = "42"
            )
        )
        assertTrue(goodResult.isSuccess)
        val sentTask = vikunjaApi.lastCreatedTask!!
        assertTrue(sentTask.description.orEmpty().contains("#重要"))
        assertEquals("2026-11-20", DateTimeUtils.formatTodoDueDate(sentTask.dueDate, showTimeIfPresent = false))
    }

    @Test
    fun `unifiedSearchRepository escapes SQL LIKE wildcards for BlogPostDao as well`() = runTest {
        var capturedPostQuery: String? = null
        val recordingPostDao = object : BlogPostDao {
            override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = flowOf(emptyList())
            override suspend fun getAllPosts(): List<BlogPostEntity> = emptyList()
            override suspend fun insertAll(posts: List<BlogPostEntity>) {}
            override suspend fun searchPosts(query: String): List<BlogPostEntity> {
                capturedPostQuery = query
                return emptyList()
            }
            override suspend fun clearAll() {}
        }
        val searchRepo = UnifiedSearchRepository(
            memoDao = DummyMemoDao(),
            todoDao = SimpleTodoDao(SimplePendingActionDao()),
            blogPostDao = recordingPostDao,
            tokenManager = DummyTokenManager()
        )
        searchRepo.searchAll("100%_test\\path")
        assertEquals("100\\%\\_test\\\\path", capturedPostQuery)
    }

    @Test
    fun `negative local todo ID skips doomed network call on toggle update and delete`() = runTest {
        val pendingDao = SimplePendingActionDao()
        val todoDao = SimpleTodoDao(pendingDao)
        var networkCalls = 0
        val countingApi = object : VikunjaApiService {
            override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?): List<VikunjaTaskDto> = emptyList()
            override suspend fun getTask(taskId: Long): VikunjaTaskDto { networkCalls++; return VikunjaTaskDto(id = taskId, title = "t") }
            override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto { networkCalls++; return task }
            override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto { networkCalls++; return newTask }
            override suspend fun deleteTask(taskId: Long) { networkCalls++ }
        }
        val tokenManager = DummyTokenManager()
        val engine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = DummyMemoDao(),
            vikunjaApi = countingApi,
            memosApi = DummyMemosApiService(),
            tokenManager = tokenManager,
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { DummyFeedbackApiService() },
            json = json
        )
        val repo = TodoRepository(
            vikunjaApi = countingApi,
            todoDao = todoDao,
            syncEngine = engine,
            alarmScheduler = TodoAlarmScheduler()
        )
        val localTask = TodoItem(id = -12345L, title = "本地未同步任务", description = "", priority = 1, dueDate = null, done = false)
        todoDao.insert(localTask.toEntity())

        assertTrue(repo.toggleTaskDone(localTask).isSuccess)
        assertTrue(repo.updateTask(localTask, "改名", "", 2, null).isSuccess)
        assertTrue(repo.deleteTask(localTask).isSuccess)
        assertEquals(0, networkCalls)
        assertEquals(listOf("TOGGLE_DONE", "UPDATE_DETAIL", "DELETE"), pendingDao.getAllPendingActions().map { it.actionType })
    }

    private class SimplePendingActionDao : PendingActionDao {
        val actions = mutableListOf<PendingActionEntity>()
        private var nextId = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(actions.filter { !it.isDeadLetter })
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = actions.filter { !it.isDeadLetter }
        override fun getPendingCountFlow(): Flow<Int> = flowOf(actions.count { !it.isDeadLetter })
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(actions.filter { it.isDeadLetter })
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = actions.filter { it.isDeadLetter }
        override fun getDeadLetterCountFlow(): Flow<Int> = flowOf(actions.count { it.isDeadLetter })
        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId == 0L) nextId++ else action.actionId
            val item = action.copy(actionId = id)
            actions.removeAll { it.actionId == id }
            actions.add(item)
            return id
        }
        override suspend fun deleteActionById(actionId: Long) { actions.removeAll { it.actionId == actionId } }
        override suspend fun updateRetry(actionId: Long, error: String?) {}
        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {}
        override suspend fun updateLastError(actionId: Long, error: String?) {}
        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {}
        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {}
        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() {}
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> = emptyList()
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = emptyList()
        override suspend fun getReferencedDeleteMemoIds(): List<String> = emptyList()
        override suspend fun remapTodoEntityId(oldId: String, newId: String) {}
        override suspend fun remapMemoEntityId(oldId: String, newId: String) {}
    }

    private class SimpleTodoDao(private val pendingDao: PendingActionDao) : TodoDao {
        val todos = mutableMapOf<Long, TodoEntity>()
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(todos.values.toList())
        override suspend fun getAllTodos(): List<TodoEntity> = todos.values.toList()
        override suspend fun getActiveTodos(): List<TodoEntity> = todos.values.filter { !it.done }
        override suspend fun countAllTodos(): Int = todos.size
        override suspend fun countActiveTodos(): Int = todos.values.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) { todos.forEach { this.todos[it.id] = it } }
        override suspend fun insert(todo: TodoEntity) { todos[todo.id] = todo }
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = pendingDao.insertAction(action)
        override suspend fun deletePendingActionById(actionId: Long) = pendingDao.deleteActionById(actionId)
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) = pendingDao.remapTodoEntityId(oldId, newId)
        override suspend fun getTodoById(id: Long): TodoEntity? = todos[id]
        override suspend fun deleteById(id: Long) { todos.remove(id) }
        override suspend fun deleteByIds(ids: List<Long>) { ids.forEach { todos.remove(it) } }
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() { todos.clear() }
    }

    private class OfflineVikunjaApiService : VikunjaApiService {
        override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?): List<VikunjaTaskDto> = emptyList()
        override suspend fun getTask(taskId: Long): VikunjaTaskDto = VikunjaTaskDto(id = taskId, title = "t")
        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task
        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            throw IOException("offline")
        }
        override suspend fun deleteTask(taskId: Long) {}
    }

    private class RecordingSuccessVikunjaApiService : VikunjaApiService {
        var lastCreatedTask: VikunjaTaskDto? = null
        override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?): List<VikunjaTaskDto> = emptyList()
        override suspend fun getTask(taskId: Long): VikunjaTaskDto = VikunjaTaskDto(id = taskId, title = "t")
        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task
        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            lastCreatedTask = newTask
            return newTask.copy(id = 77L)
        }
        override suspend fun deleteTask(taskId: Long) {}
    }

    private class DummyMemoDao : MemoDao {
        override fun getAllMemos(): Flow<List<MemoEntity>> = flowOf(emptyList())
        override suspend fun insertMemos(memos: List<MemoEntity>) {}
        override suspend fun insertMemo(memo: MemoEntity) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearRemoteMemos() {}
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {}
        override suspend fun getLocalMemos(): List<MemoEntity> = emptyList()
        override suspend fun searchMemos(query: String): List<MemoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class DummyMemosApiService : MemosApiService {
        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse()
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = "u")
        override suspend fun signIn(request: SignInRequest): SignInResponse = SignInResponse()
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest): CreatePersonalAccessTokenResponse = CreatePersonalAccessTokenResponse()
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse = MemosResponse()
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto = MemoDto(name = "memos/1", content = request.content)
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto = MemoAttachmentDto(filename = request.filename, type = request.type)
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto = MemoDto(name = name, content = request.content)
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    private class DummyFeedbackApiService : FeedbackApiService {
        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> =
            Response.success(FeedbackResponse(code = 0, message = "ok"))
        override suspend fun getFeedbackList(limit: Int, cursor: String?, status: String?, type: String?, since: String?): Response<FeedbackListResponse> =
            Response.success(FeedbackListResponse(code = 0, count = 0))
    }

    private class DummyDeepSeekApiService : DeepSeekApiService {
        override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest): DeepSeekChatResponse =
            DeepSeekChatResponse()
    }

    private class DummyTokenManager : TokenManager() {
        override fun getCachedVikunjaToken(): String = "vk_token"
        override suspend fun getVikunjaToken(): String = "vk_token"
        override fun getCachedMemosToken(): String = "mm_token"
        override fun getCachedVanBlogToken(): String = "vb_token"
    }
}
