package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.*
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

class FeedbackRepositoryTest {

    private lateinit var fakeApi: FakeFeedbackApiService
    private lateinit var fakeTokenManager: FakeRepoTokenManager
    private lateinit var fakePendingActionDao: FakeRepoPendingActionDao
    private lateinit var syncEngine: OfflineSyncEngine
    private lateinit var repository: FeedbackRepository
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

    class FakeFeedbackApiService : FeedbackApiService {
        var shouldThrowNetwork: Boolean = false
        var returnHttpCode: Int = 200
        var returnBody: FeedbackResponse? = null
        var returnErrorRaw: String = ""
        var lastRequest: FeedbackRequest? = null
        val capturedRequests = mutableListOf<FeedbackRequest>()
        val queuedResponses = ArrayDeque<() -> Response<FeedbackResponse>>()
        var returnFeedbackList: FeedbackListResponse? = null

        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> {
            lastRequest = request
            capturedRequests.add(request)
            if (queuedResponses.isNotEmpty()) {
                return queuedResponses.removeFirst().invoke()
            }
            if (shouldThrowNetwork) {
                throw IOException("Connection timed out")
            }
            if (returnHttpCode in 200..299) {
                return Response.success(returnBody ?: FeedbackResponse(
                    code = 0,
                    message = "ok",
                    data = FeedbackCreatedData(
                        id = "memos/fb123",
                        url = "https://memos.example.com/m/fb123",
                        status = "open",
                        createdAt = "2026-11-08T14:00:00Z"
                    )
                ))
            }
            return Response.error(
                returnHttpCode,
                returnErrorRaw.toResponseBody("application/json".toMediaTypeOrNull())
            )
        }

        override suspend fun getFeedbackList(
            limit: Int,
            cursor: String?,
            status: String?,
            type: String?,
            since: String?
        ): Response<FeedbackListResponse> {
            return Response.success(
                returnFeedbackList ?: FeedbackListResponse(
                    code = 0,
                    count = 1,
                    items = listOf(
                        FeedbackItem(
                            id = "memos/fb123",
                            createdAt = "2026-11-08T14:00:00Z",
                            updatedAt = "2026-11-08T14:00:00Z",
                            type = "bug",
                            severity = "high",
                            title = "测试反馈标题",
                            content = "测试反馈描述内容",
                            status = "open",
                            url = "https://memos.example.com/m/fb123"
                        )
                    )
                )
            )
        }
    }

    class FakeRepoTokenManager : TokenManager() {
        var testClientId = "test-client-uuid-999"
        override suspend fun getOrCreateClientId(): String = testClientId
        override fun getCachedFeedbackBaseUrl(): String = "https://example.com/"
    }

    class FakeRepoPendingActionDao : PendingActionDao {
        val actions = mutableListOf<PendingActionEntity>()
        private var idCounter = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(actions)
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = actions
        override fun getPendingCountFlow(): Flow<Int> = flowOf(actions.size)
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(emptyList())
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = emptyList()
        override fun getDeadLetterCountFlow(): Flow<Int> = flowOf(0)

        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId == 0L) idCounter++ else action.actionId
            actions.add(action.copy(actionId = id))
            return id
        }

        override suspend fun deleteActionById(actionId: Long) {
            actions.removeAll { it.actionId == actionId }
        }

        override suspend fun updateRetry(actionId: Long, error: String?) {}
        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {}
        override suspend fun updateLastError(actionId: Long, error: String?) {}
        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {}
        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {}
        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() { actions.clear() }

        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> =
            actions.filter { it.entityType == entityType }

        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = emptyList()
        override suspend fun getReferencedDeleteMemoIds(): List<String> =
            actions.filter { it.entityType == "MEMO" && it.actionType == "DELETE" && !it.isDeadLetter }.map { it.localEntityId }.distinct()
        override suspend fun remapTodoEntityId(oldId: String, newId: String) {}
        override suspend fun remapMemoEntityId(oldId: String, newId: String) {}
    }

    class FakeRepoTodoDao : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(emptyList())
        override suspend fun getAllTodos(): List<TodoEntity> = emptyList()
        override suspend fun getActiveTodos(): List<TodoEntity> = emptyList()
        override suspend fun countAllTodos(): Int = 0
        override suspend fun countActiveTodos(): Int = 0
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 0L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = null
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    class FakeRepoMemoDao : MemoDao {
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

    class FakeRepoVikunjaApi : VikunjaApiService {
        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> = emptyList()
        override suspend fun getTask(taskId: Long): VikunjaTaskDto = VikunjaTaskDto(id = taskId, title = "Task $taskId")
        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task
        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto = newTask.copy(id = 1L)
        override suspend fun deleteTask(taskId: Long) {}
    }

    class FakeRepoMemosApi : MemosApiService {
        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse(users = emptyList())
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse =
            SignInResponse(user = UserDto(name = "users/1", username = request.passwordCredentials.username))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest): CreatePersonalAccessTokenResponse =
            CreatePersonalAccessTokenResponse(token = "token_123")
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse =
            MemosResponse(memos = emptyList(), nextPageToken = null)
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto =
            MemoDto(name = "memos/new_memo", content = request.content)
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto =
            MemoAttachmentDto(filename = request.filename, type = request.type)
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto =
            MemoDto(name = name, content = request.content)
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    class FakeRepoAlarmScheduler : TodoAlarmScheduler()

    @Before
    fun setUp() {
        fakeApi = FakeFeedbackApiService()
        fakeTokenManager = FakeRepoTokenManager()
        fakePendingActionDao = FakeRepoPendingActionDao()

        syncEngine = OfflineSyncEngine(
            pendingActionDao = fakePendingActionDao,
            todoDao = FakeRepoTodoDao(),
            memoDao = FakeRepoMemoDao(),
            vikunjaApi = FakeRepoVikunjaApi(),
            memosApi = FakeRepoMemosApi(),
            tokenManager = fakeTokenManager,
            todoAlarmScheduler = FakeRepoAlarmScheduler(),
            feedbackApi = { fakeApi },
            json = json
        )

        repository = FeedbackRepository(
            apiService = fakeApi,
            tokenManager = fakeTokenManager,
            offlineSyncEngine = syncEngine,
            json = json
        )
    }

    @Test
    fun testSubmitFeedbackOnlineSuccess() = runTest {
        val req = FeedbackRequest(
            type = "bug",
            severity = "high",
            title = "正常提交标题",
            content = "正常提交内容描述测试"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.Success)
        val success = result as FeedbackSubmitResult.Success
        assertEquals("memos/fb123", success.id)
        assertEquals("https://memos.example.com/m/fb123", success.url)
        assertEquals(false, success.duplicate)
        assertEquals(0, fakePendingActionDao.actions.size)
    }

    @Test
    fun testSubmitFeedbackDuplicateReturnsSuccess() = runTest {
        fakeApi.returnBody = FeedbackResponse(
            code = 0,
            message = "ok",
            duplicate = true,
            data = FeedbackCreatedData(
                id = "memos/fb123",
                url = "https://memos.example.com/m/fb123",
                status = "open",
                createdAt = "2026-11-08T14:00:00Z"
            )
        )

        val req = FeedbackRequest(
            type = "bug",
            title = "重复提交标题",
            content = "重复提交内容描述测试"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.Success)
        val success = result as FeedbackSubmitResult.Success
        assertEquals(true, success.duplicate)
    }

    @Test
    fun testSubmitFeedbackBlockedOnSensitiveCredential() = runTest {
        fakeApi.returnHttpCode = 400
        fakeApi.returnErrorRaw = """{"code":40002,"message":"内容包含疑似敏感密钥或凭据，已被安全拦截，请移除后重试"}"""

        val req = FeedbackRequest(
            type = "bug",
            title = "敏感内容测试",
            content = "包含敏感 key"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.Blocked)
        val blocked = result as FeedbackSubmitResult.Blocked
        assertTrue(blocked.message.contains("敏感"))
    }

    @Test
    fun testSubmitFeedbackRateLimitedReturnsRateLimited() = runTest {
        fakeApi.returnHttpCode = 429
        fakeApi.returnErrorRaw = """{"code":42901,"message":"请求过于频繁"}"""

        val req = FeedbackRequest(
            type = "bug",
            title = "高频提交测试",
            content = "高频提交内容描述"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.RateLimited)
    }

    @Test
    fun testSubmitFeedbackOfflineEnqueuesAction() = runTest {
        fakeApi.shouldThrowNetwork = true

        val req = FeedbackRequest(
            type = "bug",
            title = "断网提交测试",
            content = "断网情况下提交应入队离线队列"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.QueuedOffline)
        assertEquals(1, fakePendingActionDao.actions.size)
        val action = fakePendingActionDao.actions.first()
        assertEquals("FEEDBACK", action.entityType)
        assertEquals("CREATE", action.actionType)
        assertTrue(action.payloadJson.contains("断网提交测试"))
    }

    @Test
    fun testGetFeedbackListSuccess() = runTest {
        val listResult = repository.getFeedbackList()
        assertTrue(listResult.isSuccess)
        val items = listResult.getOrThrow()
        assertEquals(1, items.size)
        assertEquals("测试反馈标题", items[0].title)
    }

    @Test
    fun testGetFeedbackListEmptyArrayDeserialization() = runTest {
        val jsonPayload = """{"code":0,"count":0,"items":[],"api_version":1}"""
        val parsed = json.decodeFromString<FeedbackListResponse>(jsonPayload)
        assertEquals(0, parsed.count)
        assertEquals(0, parsed.items.size)
    }

    @Test
    fun testGetFeedbackListBusinessErrorThrowsDescriptiveError() = runTest {
        fakeApi.returnFeedbackList = FeedbackListResponse(
            code = 50201,
            count = 0,
            nextCursor = "CAEQAQ==",
            items = emptyList()
        )
        val listResult = repository.getFeedbackList()
        assertTrue(listResult.isFailure)
        val ex = listResult.exceptionOrNull()
        assertTrue(ex?.message?.contains("code=50201") == true)
        assertTrue(ex?.message?.contains("CAEQAQ==") == false)
    }

    @Test
    fun testSubmitFeedbackOfflineFailurePreservesClientSyncKeyAcrossDirectAndQueue() = runTest {
        fakeApi.shouldThrowNetwork = true

        val req = FeedbackRequest(
            type = "bug",
            title = "幂等键一致性测试",
            content = "直提超时后入队离线队列应复用同一个 clientSyncKey"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.QueuedOffline)
        assertEquals(1, fakeApi.capturedRequests.size)
        val directSyncKey = fakeApi.capturedRequests.single().clientSyncKey
        assertTrue(!directSyncKey.isNullOrBlank())

        val queuedReq = json.decodeFromString<FeedbackRequest>(fakePendingActionDao.actions.single().payloadJson)
        assertEquals(directSyncKey, queuedReq.clientSyncKey)
    }

    @Test
    fun testSubmitFeedbackRateLimited429ReplaysWithSameClientSyncKeyAndSucceeds() = runTest {
        val rawResponse = okhttp3.Response.Builder()
            .request(okhttp3.Request.Builder().url("https://example.com/api/public/feedback").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(429)
            .message("Too Many Requests")
            .headers(okhttp3.Headers.headersOf("Retry-After", "1"))
            .build()
        val rateLimitResp = Response.error<FeedbackResponse>(
            """{"code":42901,"message":"请求过于频繁，请稍后重试"}""".toResponseBody("application/json".toMediaTypeOrNull()),
            rawResponse
        )
        val successResp = Response.success(
            FeedbackResponse(
                code = 0,
                message = "ok",
                duplicate = true,
                data = FeedbackCreatedData(
                    id = "memos/fb_replay_1",
                    url = "https://memos.example.com/m/fb_replay_1",
                    status = "open",
                    createdAt = "2026-11-13T12:00:00Z"
                )
            )
        )
        fakeApi.queuedResponses.addLast { rateLimitResp }
        fakeApi.queuedResponses.addLast { successResp }

        val req = FeedbackRequest(
            type = "feature",
            title = "429 重放测试",
            content = "42901 后按 Retry-After 自动重放应携带同一幂等键并成功"
        )

        val result = repository.submitFeedback(req)
        assertTrue(result is FeedbackSubmitResult.Success)
        val success = result as FeedbackSubmitResult.Success
        assertEquals("memos/fb_replay_1", success.id)
        assertTrue(success.duplicate)
        assertEquals(2, fakeApi.capturedRequests.size)
        val key1 = fakeApi.capturedRequests[0].clientSyncKey
        val key2 = fakeApi.capturedRequests[1].clientSyncKey
        assertTrue(key1 != null && key1 == key2)
        assertTrue(fakePendingActionDao.actions.isEmpty())
    }

    @Test
    fun testGetFeedbackPagePreservesNextCursorAndTotalCount() = runTest {
        fakeApi.returnFeedbackList = FeedbackListResponse(
            code = 0,
            count = 125,
            nextCursor = "page_cursor_2",
            items = listOf(
                FeedbackItem(
                    id = "memos/page1_item1",
                    createdAt = "2026-11-29T10:00:00Z",
                    updatedAt = "2026-11-29T10:00:00Z",
                    type = "bug",
                    severity = "medium",
                    title = "第一页反馈",
                    content = "详细内容",
                    status = "open",
                    url = "https://memos.example.com/m/page1_item1"
                )
            )
        )

        val pageResult = repository.getFeedbackPage(limit = 50, cursor = null)
        assertTrue(pageResult.isSuccess)
        val page = pageResult.getOrThrow()
        assertEquals(125, page.count)
        assertEquals("page_cursor_2", page.nextCursor)
        assertEquals(1, page.items.size)
        assertEquals("memos/page1_item1", page.items.single().id)
    }
}
