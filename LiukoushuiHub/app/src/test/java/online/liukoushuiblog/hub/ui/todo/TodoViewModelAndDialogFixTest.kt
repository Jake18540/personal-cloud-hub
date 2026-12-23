package online.liukoushuiblog.hub.ui.todo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.security.HubAccountsClient
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.WeatherProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class TodoViewModelAndDialogFixTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `empty local cache with fetch failure preserves Error state and recovers on retry (W1)`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = true)
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val viewModel = TodoViewModel(repo, FakeWeatherProvider())

        assertTrue(
            "空缓存且首次同步失败时应停留在 Error 态展示重试按钮，不能被空列表覆盖为 Success",
            viewModel.uiState.value is TodoUiState.Error
        )

        api.shouldFailGetAll = false
        api.tasks.add(VikunjaTaskDto(id = 101L, title = "恢复后的待办", done = false))
        viewModel.loadTodosFast()

        val afterRetry = viewModel.uiState.value
        assertTrue(afterRetry is TodoUiState.Success)
        assertEquals(listOf(101L), (afterRetry as TodoUiState.Success).todos.map { it.id })

        // 进入 Success 后删除最后一条待办，允许发射空列表切换到空态
        todoDao.deleteById(101L)
        val afterClear = viewModel.uiState.value
        assertTrue(afterClear is TodoUiState.Success)
        assertTrue((afterClear as TodoUiState.Success).todos.isEmpty())
    }

    @Test
    fun `TodoDialogSubmitGate prevents double submit until failure reset (W2)`() {
        val gate = TodoDialogSubmitGate()

        assertFalse("空白标题不允许提交", gate.tryBegin("   "))
        assertFalse(gate.submitting)

        assertTrue("首次有效提交应放行并锁定提交中态", gate.tryBegin("复习高电压"))
        assertTrue(gate.submitting)
        assertFalse("提交未结束前连点第二次必须被拦截", gate.tryBegin("复习高电压"))

        gate.finish()
        assertFalse("失败回调复位后应恢复可提交状态", gate.submitting)
        assertTrue("复位后允许再次提交", gate.tryBegin("复习高电压"))
    }

    @Test
    fun `toggleTaskDone twice with same stale snapshot flips consistently and resolveDetailTodo tracks uiState (W3)`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false)
        val repo = buildTodoRepository(api, todoDao, pendingDao)

        val initialSnapshot = TodoItem(id = 77L, title = "电机学实验", done = false)
        todoDao.insert(initialSnapshot.toEntity())
        api.tasks.add(VikunjaTaskDto(id = 77L, title = "电机学实验", done = false))

        // 首次基于初始快照切换 -> DB 与远端变为 done=true
        val first = repo.toggleTaskDone(initialSnapshot).getOrThrow()
        assertTrue(first.done)
        assertEquals(true, todoDao.getTodoById(77L)?.done)
        assertEquals(true, api.tasks.first { it.id == 77L }.done)

        // 第二次仍传入同一过期快照（done=false）-> 必须按权威库最新状态翻回 done=false
        val second = repo.toggleTaskDone(initialSnapshot).getOrThrow()
        assertFalse(second.done)
        assertEquals(false, todoDao.getTodoById(77L)?.done)
        assertEquals(false, api.tasks.first { it.id == 77L }.done)

        // UI 派生详情对象随列表流保持同一 done 状态
        val derived = resolveDetailTodo(
            detailTodoId = 77L,
            uiState = TodoUiState.Success(listOf(initialSnapshot.copy(done = true)))
        )
        assertNotNull(derived)
        assertTrue(derived!!.done)
        assertNull(resolveDetailTodo(detailTodoId = 77L, uiState = TodoUiState.Loading))
    }

    @Test
    fun `updateTask with invalid dueDate fails closed and preserves existing reminder in Room (W3)`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false)
        val repo = buildTodoRepository(api, todoDao, pendingDao)

        val original = TodoItem(
            id = 88L,
            title = "高电压报告",
            dueDate = "2026-11-04T10:30:00Z"
        )
        todoDao.insert(original.toEntity())

        val result = repo.updateTask(
            task = original,
            title = "高电压报告（修订）",
            dueDate = "2026-11-04 25:99"
        )

        assertTrue("非法截止时间必须返回失败而不是静默清空", result.isFailure)
        assertEquals("2026-11-04T10:30:00Z", todoDao.getTodoById(88L)?.dueDate)
        assertEquals("高电压报告", todoDao.getTodoById(88L)?.title)
    }

    @Test
    fun `computeUpcomingSundayDateStr advances to next Sunday after 20_00 on Sunday (11-22 N3)`() {
        val sundayMorning = java.time.LocalDateTime.of(2026, 11, 22, 10, 0)
        assertEquals("2026-11-22", computeUpcomingSundayDateStr(sundayMorning))

        val sundayNight = java.time.LocalDateTime.of(2026, 11, 22, 20, 30)
        assertEquals("2026-11-29", computeUpcomingSundayDateStr(sundayNight))
    }

    @Test
    fun `findActiveTodoForAlert locates promoted task by title and dueDate when negative tempId disappeared (11-23 N3)`() = runTest {
        val todoDao = MutableFlowTodoDao()
        val promoted = TodoItem(
            id = 512L,
            title = "变压器试验",
            dueDate = "2026-11-25T10:00:00Z",
            done = false
        )
        todoDao.insert(promoted.toEntity())

        val matched = online.liukoushuiblog.hub.core.notification.TodoAlertActivity.findActiveTodoForAlert(
            todoDao = todoDao,
            targetId = -12L,
            expectedTitle = "变压器试验",
            expectedDueDate = "2026-11-25T10:00:00Z"
        )
        assertNotNull(matched)
        assertEquals(512L, matched!!.id)
    }

    @Test
    fun `enterSelectionMode and toggleSelection auto-exit when last item unchecked`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false).apply {
            tasks.add(VikunjaTaskDto(id = 11L, title = "电力系统作业", done = false))
            tasks.add(VikunjaTaskDto(id = 12L, title = "实验预习", done = false))
        }
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val viewModel = TodoViewModel(repo, FakeWeatherProvider())

        assertTrue(viewModel.selectedTodoIds.value.isEmpty())

        viewModel.enterSelectionMode(11L)
        assertEquals(setOf(11L), viewModel.selectedTodoIds.value)

        viewModel.toggleSelection(12L)
        assertEquals(setOf(11L, 12L), viewModel.selectedTodoIds.value)

        viewModel.toggleSelection(11L)
        assertEquals(setOf(12L), viewModel.selectedTodoIds.value)

        viewModel.toggleSelection(12L)
        assertTrue("取消最后一个选中项后应自动退出多选", viewModel.selectedTodoIds.value.isEmpty())
    }

    @Test
    fun `selectAll and clearSelection toggle visible targets cleanly`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false).apply {
            tasks.add(VikunjaTaskDto(id = 21L, title = "待办 A", done = false))
            tasks.add(VikunjaTaskDto(id = 22L, title = "待办 B", done = false))
            tasks.add(VikunjaTaskDto(id = 23L, title = "已完成 C", done = true))
        }
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val viewModel = TodoViewModel(repo, FakeWeatherProvider())

        viewModel.enterSelectionMode(21L)
        viewModel.selectAll(listOf(21L, 22L))
        assertEquals(setOf(21L, 22L), viewModel.selectedTodoIds.value)

        viewModel.clearSelection()
        assertTrue(viewModel.selectedTodoIds.value.isEmpty())
    }

    @Test
    fun `deleteSelectedWithUndo hides items at 0ms and restores cleanly on undo without calling deleteTask`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false).apply {
            tasks.add(VikunjaTaskDto(id = 31L, title = "高电压实验", done = false))
            tasks.add(VikunjaTaskDto(id = 32L, title = "电力电子作业", done = false))
            tasks.add(VikunjaTaskDto(id = 33L, title = "保留项", done = false))
        }
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val viewModel = TodoViewModel(repo, FakeWeatherProvider())

        viewModel.enterSelectionMode(31L)
        viewModel.toggleSelection(32L)

        val count = viewModel.deleteSelectedWithUndo()
        assertEquals(2, count)
        assertTrue("触发批量删除后应立即退出多选", viewModel.selectedTodoIds.value.isEmpty())

        val optimisticState = viewModel.uiState.value as TodoUiState.Success
        assertEquals(listOf(33L), optimisticState.todos.map { it.id })
        assertTrue("撤销窗口期内不得提前调用 deleteTask", api.deletedIds.isEmpty())

        viewModel.undoPendingBatchDelete()

        val restoredState = viewModel.uiState.value as TodoUiState.Success
        assertEquals(setOf(31L, 32L, 33L), restoredState.todos.map { it.id }.toSet())
        assertTrue("撤销后始终不应调用 deleteTask", api.deletedIds.isEmpty())

        // 即便超过默认撤销等待窗口，已撤销的任务也不得再被补删
        testDispatcher.scheduler.advanceTimeBy(6500L)
        testDispatcher.scheduler.runCurrent()
        assertTrue(api.deletedIds.isEmpty())
    }

    @Test
    fun `commitPendingBatchDelete commits deletions idempotently once and supports timeout auto-commit`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false).apply {
            tasks.add(VikunjaTaskDto(id = 41L, title = "批量删除1", done = false))
            tasks.add(VikunjaTaskDto(id = 42L, title = "批量删除2", done = false))
            tasks.add(VikunjaTaskDto(id = 43L, title = "超时自动提交3", done = false))
        }
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val viewModel = TodoViewModel(repo, FakeWeatherProvider())

        viewModel.enterSelectionMode(41L)
        viewModel.toggleSelection(42L)
        assertEquals(2, viewModel.deleteSelectedWithUndo())

        viewModel.commitPendingBatchDelete()
        assertEquals(setOf(41L, 42L), api.deletedIds.toSet())
        assertEquals(2, api.deletedIds.size)

        // 幂等校验：重复 commit 不得重复删除
        viewModel.commitPendingBatchDelete()
        assertEquals(2, api.deletedIds.size)

        // 验证 5000ms 单一超时兜底会自动提交未撤销的批量删除
        viewModel.enterSelectionMode(43L)
        assertEquals(1, viewModel.deleteSelectedWithUndo())
        assertEquals(2, api.deletedIds.size)

        testDispatcher.scheduler.advanceTimeBy(5100L)
        testDispatcher.scheduler.runCurrent()
        assertEquals(setOf(41L, 42L, 43L), api.deletedIds.toSet())
        assertEquals(listOf<Long>(), (viewModel.uiState.value as TodoUiState.Success).todos.map { it.id })
    }

    @Test
    fun `batch delete commit avoids ui flicker and ViewModel onCleared commits pending deletions via appScope (#12)`() = runTest {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false).apply {
            tasks.add(VikunjaTaskDto(id = 51L, title = "防回闪1", done = false))
            tasks.add(VikunjaTaskDto(id = 52L, title = "防回闪2", done = false))
            tasks.add(VikunjaTaskDto(id = 53L, title = "保留3", done = false))
        }
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + testDispatcher)
        val store = androidx.lifecycle.ViewModelStore()
        val viewModel = TodoViewModel(repo, FakeWeatherProvider(), appScope = appScope)
        store.put("vm", viewModel)

        val emittedCounts = mutableListOf<Int>()
        val collectJob = launch {
            viewModel.uiState.collect { st ->
                if (st is TodoUiState.Success) {
                    emittedCounts += st.todos.size
                }
            }
        }

        viewModel.enterSelectionMode(51L)
        viewModel.toggleSelection(52L)
        assertEquals(2, viewModel.deleteSelectedWithUndo())

        // 确认挂起期间页面/ViewModel 被销毁 (onCleared)，仍会通过 appScope 将批量删除落库
        store.clear()
        testDispatcher.scheduler.runCurrent()

        assertEquals(setOf(51L, 52L), api.deletedIds.toSet())
        assertEquals(listOf(53L), todoDao.getAllTodos().map { it.id })
        // uiState 绝不允许在提交瞬间重新闪回 3 条
        assertFalse("提交删除后 uiState 不应短暂回闪", emittedCounts.dropWhile { it == 3 }.any { it == 3 })
        collectJob.cancel()
    }

    @Test
    fun `todo login saves narrowed token and flips login gate`() = runBlocking {
        val pendingDao = StubPendingActionDao()
        val todoDao = MutableFlowTodoDao()
        val api = ToggleableFailureVikunjaApi(shouldFailGetAll = false)
        val repo = buildTodoRepository(api, todoDao, pendingDao)
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"ok":true,"token":"tk_narrow_123","created":true,"groups":["tasks"]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()
        val client = HubAccountsClient(okHttp, Json { ignoreUnknownKeys = true })
        val tm = TokenManager()
        val vm = TodoViewModel(repo, FakeWeatherProvider(), tokenManager = tm, hubAccountsClient = client)
        assertFalse(vm.todoLoginState.value.loggedIn)

        vm.loginTodo("friend1", "pw-test", "private")
        withTimeout(3000) { vm.todoLoginState.first { it.loggedIn && !it.busy } }
        assertEquals("tk_narrow_123", tm.getCachedVikunjaToken())
        assertTrue(vm.todoLoginState.value.createdAccount)
    }

    private fun buildTodoRepository(
        vikunjaApi: VikunjaApiService,
        todoDao: TodoDao,
        pendingDao: PendingActionDao
    ): TodoRepository {
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = StubMemoDao(),
            vikunjaApi = vikunjaApi,
            memosApi = StubMemosApiService(),
            tokenManager = StubTokenManager(),
            todoAlarmScheduler = NoopAlarmScheduler(),
            feedbackApi = { StubFeedbackApiService() },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
        return TodoRepository(
            vikunjaApi = vikunjaApi,
            todoDao = todoDao,
            syncEngine = syncEngine,
            alarmScheduler = NoopAlarmScheduler()
        )
    }

    private class FakeWeatherProvider : WeatherProvider {
        override fun getFormattedTodayDate(): String = "2026年11月20日 星期五"
        override suspend fun fetchCurrentWeather(forceRefresh: Boolean): String = "☀️ 晴"
    }

    private class NoopAlarmScheduler : TodoAlarmScheduler() {
        override fun scheduleReminder(todo: TodoItem) {}
        override fun cancelAllForTodo(todoId: Long) {}
        override fun rescheduleAll(todos: List<TodoItem>) {}
    }

    private class StubTokenManager : TokenManager() {
        override fun getCachedVikunjaToken(): String = "vikunja-token"
        override suspend fun getVikunjaToken(): String = "vikunja-token"
    }

    private class ToggleableFailureVikunjaApi(var shouldFailGetAll: Boolean) : VikunjaApiService {
        val tasks = mutableListOf<VikunjaTaskDto>()
        val deletedIds = mutableListOf<Long>()

        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> {
            if (shouldFailGetAll) throw IOException("Simulated Vikunja offline")
            return if (page == 1) tasks.toList() else emptyList()
        }

        override suspend fun getTask(taskId: Long): VikunjaTaskDto =
            tasks.firstOrNull { it.id == taskId }
                ?: throw HttpException(Response.error<Any>(404, "".toResponseBody("text/plain".toMediaTypeOrNull())))

        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto = newTask.copy(id = 1L)

        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
            val idx = tasks.indexOfFirst { it.id == taskId }
            val updated = task.copy(id = taskId)
            if (idx >= 0) tasks[idx] = updated else tasks.add(updated)
            return updated
        }

        override suspend fun deleteTask(taskId: Long) {
            deletedIds.add(taskId)
            tasks.removeAll { it.id == taskId }
        }
    }

    private class MutableFlowTodoDao : TodoDao {
        private val flow = MutableStateFlow<List<TodoEntity>>(emptyList())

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
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 1L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = flow.value.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) {
            flow.value = flow.value.filterNot { it.id == id }
        }
        override suspend fun deleteByIds(ids: List<Long>) {
            val idSet = ids.toSet()
            flow.value = flow.value.filterNot { it.id in idSet }
        }
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() {
            flow.value = emptyList()
        }
    }

    private class StubPendingActionDao : PendingActionDao {
        private val actions = MutableStateFlow<List<PendingActionEntity>>(emptyList())
        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = actions
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = actions.value
        override fun getPendingCountFlow(): Flow<Int> = actions.map { it.size }
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = actions.map { emptyList() }
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = emptyList()
        override fun getDeadLetterCountFlow(): Flow<Int> = actions.map { 0 }
        override suspend fun insertAction(action: PendingActionEntity): Long = 1L
        override suspend fun deleteActionById(actionId: Long) {}
        override suspend fun updateRetry(actionId: Long, error: String?) {}
        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {}
        override suspend fun updateLastError(actionId: Long, error: String?) {}
        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {}
        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {}
        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() {}
        override suspend fun remapTodoEntityId(oldId: String, newId: String) {}
        override suspend fun remapMemoEntityId(oldId: String, newId: String) {}
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> = emptyList()
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = emptyList()
        override suspend fun getReferencedDeleteMemoIds(): List<String> = emptyList()
    }

    private class StubMemoDao : MemoDao {
        private val memos = MutableStateFlow<List<MemoEntity>>(emptyList())
        override fun getAllMemos(): Flow<List<MemoEntity>> = memos
        override suspend fun insertMemos(memos: List<MemoEntity>) {}
        override suspend fun insertMemo(memo: MemoEntity) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearRemoteMemos() {}
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {}
        override suspend fun getLocalMemos(): List<MemoEntity> = emptyList()
        override suspend fun searchMemos(query: String): List<MemoEntity> = emptyList()
        override suspend fun clearAll() {}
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
}
