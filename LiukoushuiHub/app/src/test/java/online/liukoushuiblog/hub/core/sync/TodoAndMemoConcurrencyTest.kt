package online.liukoushuiblog.hub.core.sync

import androidx.work.ListenableWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.*
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import online.liukoushuiblog.hub.data.repository.MemosRepository
import online.liukoushuiblog.hub.data.repository.TodoRepository
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.util.concurrent.ConcurrentHashMap

class TodoAndMemoConcurrencyTest {

    @Test
    fun `fetchAllTasksFromVikunja preserves concurrently promoted todo and its alarm (W9 Issue 107)`() = runTest {
        val pendingDao = InMemoryPendingActionDao()
        val todoDao = InMemoryTodoDao(pendingDao)
        val memoDao = InMemoryMemoDao()
        val tokenManager = StubTokenManager()
        val alarmScheduler = RecordingAlarmScheduler()
        val enumStarted = CompletableDeferred<Unit>()
        val allowEnumContinue = CompletableDeferred<Unit>()

        val vikunjaApi = object : VikunjaApiService {
            private var nextId = 500L
            val createdTasks = mutableListOf<VikunjaTaskDto>()
            val snapshotTasks = mutableListOf(
                VikunjaTaskDto(id = 1L, title = "Existing 1", done = false),
                VikunjaTaskDto(id = 2L, title = "Existing 2", done = false)
            )

            override suspend fun getAllTasks(
                page: Int,
                perPage: Int,
                sortBy: List<String>,
                orderBy: List<String>,
                s: String?
            ): List<VikunjaTaskDto> {
                if (page == 1 && s.isNullOrBlank()) {
                    enumStarted.complete(Unit)
                    allowEnumContinue.await()
                    return snapshotTasks.toList()
                }
                return emptyList()
            }

            override suspend fun getTask(taskId: Long): VikunjaTaskDto =
                createdTasks.firstOrNull { it.id == taskId }
                    ?: snapshotTasks.firstOrNull { it.id == taskId }
                    ?: throw HttpException(Response.error<Any>(404, "".toResponseBody("text/plain".toMediaTypeOrNull())))

            override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
                val created = newTask.copy(id = ++nextId)
                createdTasks.add(created)
                return created
            }

            override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task.copy(id = taskId)
            override suspend fun deleteTask(taskId: Long) {}
        }

        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = memoDao,
            vikunjaApi = vikunjaApi,
            memosApi = StubMemosApiService(),
            tokenManager = tokenManager,
            todoAlarmScheduler = alarmScheduler,
            feedbackApi = { StubFeedbackApiService() },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
        val repo = TodoRepository(
            vikunjaApi = vikunjaApi,
            todoDao = todoDao,
            syncEngine = syncEngine,
            alarmScheduler = alarmScheduler
        )

        val refreshJob = async { repo.fetchAllTasksFromVikunja() }
        enumStarted.await()

        val createResult = repo.createTask(
            title = "Concurrent Created Task",
            dueDate = "2099-12-31T10:00:00Z",
            isUrgent = true
        )
        assertTrue(createResult.isSuccess)
        val promotedId = createResult.getOrThrow().id
        assertTrue("Expected positive promoted ID", promotedId > 0L)

        allowEnumContinue.complete(Unit)
        val refreshResult = refreshJob.await()
        assertTrue(refreshResult.isSuccess)

        val storedPromoted = todoDao.getTodoById(promotedId)
        assertNotNull("Concurrently promoted todo must NOT be deleted by stale snapshot", storedPromoted)
        assertFalse("Promoted todo alarm must NOT be cancelled", alarmScheduler.cancelledIds.contains(promotedId))
    }

    @Test
    fun `refreshMemos preserves memo created online while enumeration was in progress (Issue 75)`() = runTest {
        val pendingDao = InMemoryPendingActionDao()
        val todoDao = InMemoryTodoDao(pendingDao)
        val memoDao = InMemoryMemoDao()
        val tokenManager = StubTokenManager()
        val enumStarted = CompletableDeferred<Unit>()
        val allowEnumContinue = CompletableDeferred<Unit>()

        val memosApi = object : MemosApiService {
            override suspend fun getUsers(): ListUsersResponse =
                ListUsersResponse(users = listOf(UserDto(name = "users/1", username = "tester", role = "USER")))
            override suspend fun createUser(request: CreateUserRequest): UserDto =
                UserDto(name = "users/1", username = request.username)
            override suspend fun signIn(request: SignInRequest): SignInResponse =
                SignInResponse(user = UserDto(name = "users/1", username = request.passwordCredentials.username))
            override suspend fun createPersonalAccessToken(
                user: String,
                request: CreatePersonalAccessTokenRequest
            ): CreatePersonalAccessTokenResponse = CreatePersonalAccessTokenResponse(token = "pat_123")
            override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse {
                if (pageToken == null && filter == null) {
                    enumStarted.complete(Unit)
                    allowEnumContinue.await()
                    return MemosResponse(
                        memos = listOf(MemoDto(name = "memos/old_1", content = "Old memo")),
                        nextPageToken = null
                    )
                }
                return MemosResponse(memos = emptyList(), nextPageToken = null)
            }
            override suspend fun createMemo(request: CreateMemoRequest): MemoDto =
                MemoDto(name = "memos/new_online_99", content = request.content, visibility = request.visibility)
            override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto =
                MemoAttachmentDto(name = "attachments/${request.filename}", filename = request.filename)
            override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto =
                MemoDto(name = name, content = request.content)
            override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
        }

        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = memoDao,
            vikunjaApi = StubVikunjaApiService(),
            memosApi = memosApi,
            tokenManager = tokenManager,
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { StubFeedbackApiService() },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
        val repo = MemosRepository(
            apiService = memosApi,
            memoDao = memoDao,
            tokenManager = tokenManager,
            syncEngine = syncEngine
        )

        val refreshJob = async { repo.refreshMemos() }
        enumStarted.await()

        val created = repo.createMemo(content = "Created during refresh")
        assertTrue(created.isSuccess)
        assertEquals("memos/new_online_99", created.getOrThrow().name)

        allowEnumContinue.complete(Unit)
        val refreshRes = refreshJob.await()
        assertTrue(refreshRes.isSuccess)

        assertTrue(
            "Online created memo during refresh must remain in local MemoDao",
            memoDao.memos.containsKey("memos/new_online_99")
        )
    }

    @Test
    fun `OfflineSyncWorker executeWithRerunLoop drains newly requested pass instead of dropping under KEEP (N2 Issue 110)`() = runTest {
        var passCount = 0
        val workerResult = OfflineSyncWorker.executeWithRerunLoop {
            passCount++
            if (passCount == 1) {
                OfflineSyncWorker.markRerunIfRunning()
            }
            SyncResult(scannedCount = 1, successCount = 1, hasRetryableErrors = false)
        }

        assertEquals(ListenableWorker.Result.success(), workerResult)
        assertEquals("Expected immediate second pass when markRerunIfRunning fired mid-pass", 2, passCount)
    }

    @Test
    fun `OfflineSyncWorker returns retry when pass 5 sees pending rerun and releases running lock (2026-12-13 W3)`() = runTest {
        var passCount = 0
        val firstRun = OfflineSyncWorker.executeWithRerunLoop {
            passCount++
            OfflineSyncWorker.markRerunIfRunning()
            SyncResult(scannedCount = 1, successCount = 1, hasRetryableErrors = false)
        }

        assertEquals(5, passCount)
        assertEquals(ListenableWorker.Result.retry(), firstRun)

        // 重试拉起下一轮时必须能正常拿到执行锁，不能被上一轮 retry 卡死
        var followUpExecuted = false
        val secondRun = OfflineSyncWorker.executeWithRerunLoop {
            followUpExecuted = true
            SyncResult(scannedCount = 1, successCount = 1, hasRetryableErrors = false)
        }
        assertTrue(followUpExecuted)
        assertEquals(ListenableWorker.Result.success(), secondRun)
    }

    private class RecordingAlarmScheduler : TodoAlarmScheduler() {
        val scheduledTodos = mutableListOf<TodoItem>()
        val cancelledIds = mutableListOf<Long>()
        override fun scheduleReminder(todo: TodoItem) { scheduledTodos.add(todo) }
        override fun cancelAllForTodo(todoId: Long) { cancelledIds.add(todoId) }
        override fun rescheduleAll(todos: List<TodoItem>) {}
    }

    private class StubTokenManager : TokenManager() {
        override fun getCachedVikunjaToken(): String = "vikunja-token"
        override suspend fun getVikunjaToken(): String = "vikunja-token"
        override fun getCachedMemosToken(): String = "memos-token"
        override suspend fun getMemosToken(): String = "memos-token"
        override fun getCachedMemosUserId(): String = "users/1"
        override fun getCachedMemosUsername(): String = "tester"
        override fun getCachedMemosUserRole(): String = "USER"
    }

    private class StubVikunjaApiService : VikunjaApiService {
        override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?): List<VikunjaTaskDto> = emptyList()
        override suspend fun getTask(taskId: Long): VikunjaTaskDto = VikunjaTaskDto(id = taskId, title = "", done = false)
        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto = newTask.copy(id = 1L)
        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task
        override suspend fun deleteTask(taskId: Long) {}
    }

    private class StubMemosApiService : MemosApiService {
        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse()
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse = SignInResponse(user = UserDto(name = "users/1", username = "tester"))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest): CreatePersonalAccessTokenResponse = CreatePersonalAccessTokenResponse()
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse = MemosResponse()
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto = MemoDto(name = "memos/1", content = request.content)
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto = MemoAttachmentDto()
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto = MemoDto(name = name, content = request.content)
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    private class StubFeedbackApiService : FeedbackApiService {
        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> =
            Response.success(FeedbackResponse(code = 0, message = "ok"))
        override suspend fun getFeedbackList(limit: Int, cursor: String?, status: String?, type: String?, since: String?): Response<FeedbackListResponse> =
            Response.success(FeedbackListResponse(code = 0, count = 0))
    }

    private class InMemoryPendingActionDao : PendingActionDao {
        private val list = mutableListOf<PendingActionEntity>()
        private var seq = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(list.filter { !it.isDeadLetter })
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = list.filter { !it.isDeadLetter }.sortedBy { it.actionId }
        override fun getPendingCountFlow(): Flow<Int> = flowOf(list.count { !it.isDeadLetter })
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(list.filter { it.isDeadLetter })
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = list.filter { it.isDeadLetter }
        override fun getDeadLetterCountFlow(): Flow<Int> = flowOf(list.count { it.isDeadLetter })
        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId > 0) action.actionId else seq++
            list.add(action.copy(actionId = id))
            return id
        }
        override suspend fun deleteActionById(actionId: Long) { list.removeAll { it.actionId == actionId } }
        override suspend fun updateRetry(actionId: Long, error: String?) {}
        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {}
        override suspend fun updateLastError(actionId: Long, error: String?) {}
        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {}
        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {}
        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() { list.removeAll { it.isDeadLetter } }
        override suspend fun remapTodoEntityId(oldId: String, newId: String) {}
        override suspend fun remapMemoEntityId(oldId: String, newId: String) {}
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> =
            list.filter { it.entityType == entityType && !it.isDeadLetter }
        override suspend fun getDeadLetterTodoIds(): List<String> = list.filter { it.entityType == "TODO" && it.isDeadLetter }.map { it.localEntityId }
        override suspend fun getAllReferencedTodoIds(): List<String> = list.filter { it.entityType == "TODO" }.map { it.localEntityId }.distinct()
        override suspend fun getReferencedDeleteMemoIds(): List<String> =
            list.filter { it.entityType == "MEMO" && it.actionType == "DELETE" && !it.isDeadLetter }.map { it.localEntityId }.distinct()
    }

    private class InMemoryTodoDao(private val pendingDao: InMemoryPendingActionDao) : TodoDao {
        val todos = ConcurrentHashMap<Long, TodoEntity>()
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(todos.values.toList())
        override suspend fun getAllTodos(): List<TodoEntity> = todos.values.toList()
        override suspend fun getActiveTodos(): List<TodoEntity> = todos.values.filter { !it.done }.take(10)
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

    private class InMemoryMemoDao : MemoDao {
        val memos = ConcurrentHashMap<String, MemoEntity>()
        override fun getAllMemos(): Flow<List<MemoEntity>> = flowOf(memos.values.toList())
        override suspend fun insertMemos(memos: List<MemoEntity>) { memos.forEach { this.memos[it.name] = it } }
        override suspend fun insertMemo(memo: MemoEntity) { memos[memo.name] = memo }
        override suspend fun deleteByName(name: String) { memos.remove(name) }
        override suspend fun clearRemoteMemos() { memos.entries.removeAll { !it.key.startsWith("memos/local_") } }
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {
            memos.entries.removeAll { !it.key.startsWith("memos/local_") && it.key !in preservedNames }
        }
        override suspend fun getLocalMemos(): List<MemoEntity> = memos.values.filter { it.name.startsWith("memos/local_") }
        override suspend fun searchMemos(query: String): List<MemoEntity> = emptyList()
        override suspend fun clearAll() { memos.clear() }
    }
}
