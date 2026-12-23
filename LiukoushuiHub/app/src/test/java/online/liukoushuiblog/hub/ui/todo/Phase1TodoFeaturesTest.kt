package online.liukoushuiblog.hub.ui.todo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.WeatherProvider
import online.liukoushuiblog.hub.ui.todo.components.buildMonthCalendarGrid
import online.liukoushuiblog.hub.ui.todo.components.buildWeekCalendarDays
import online.liukoushuiblog.hub.ui.todo.components.groupTodosByLocalDate
import online.liukoushuiblog.hub.ui.todo.components.resolveDayIndicators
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
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class Phase1TodoFeaturesTest {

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
    fun `TodoRecurrenceUtils formats labels and advances daily weekly monthly cycles cleanly`() {
        assertEquals("", TodoRecurrenceUtils.formatLabel(0L, 0))
        assertEquals("每天", TodoRecurrenceUtils.formatLabel(86_400L, 0))
        assertEquals("每周", TodoRecurrenceUtils.formatLabel(604_800L, 0))
        assertEquals("每月", TodoRecurrenceUtils.formatLabel(0L, 1))
        assertEquals("每 3 天", TodoRecurrenceUtils.formatLabel(3 * 86_400L, 0))
        assertEquals("每 2 周", TodoRecurrenceUtils.formatLabel(2 * 604_800L, 0))

        assertTrue(TodoRecurrenceUtils.isRecurring(0L, 1))
        assertFalse(TodoRecurrenceUtils.isRecurring(0L, 0))

        val nextWeek = TodoRecurrenceUtils.advanceDueDateUtc(
            currentDueDate = "2026-12-12T10:00:00Z",
            repeatAfter = 604_800L,
            repeatMode = 0,
            zoneId = ZoneId.of("UTC")
        )
        assertEquals("2026-12-19T10:00:00Z", nextWeek)

        val monthEndClamped = TodoRecurrenceUtils.advanceDueDateUtc(
            currentDueDate = "2026-01-31T08:00:00Z",
            repeatAfter = 0L,
            repeatMode = 1,
            zoneId = ZoneId.of("UTC")
        )
        assertEquals("2026-02-28T08:00:00Z", monthEndClamped)

        val fromCompletion = TodoRecurrenceUtils.advanceDueDateUtc(
            currentDueDate = "2026-12-01T00:00:00Z",
            repeatAfter = 86_400L,
            repeatMode = 2,
            nowInstant = Instant.parse("2026-12-12T06:00:00Z"),
            zoneId = ZoneId.of("UTC")
        )
        assertEquals("2026-12-13T06:00:00Z", fromCompletion)
    }

    @Test
    fun `online recurring toggle reschedules next reminder when Vikunja keeps done false and advances dueDate`() = runTest {
        val pendingDao = InMemoryPendingDao()
        val todoDao = InMemoryTodoDao()
        val alarmRecorder = RecordingAlarmScheduler()
        val api = RecurringVikunjaApi()
        val repo = buildRepo(api, todoDao, pendingDao, alarmRecorder, hasToken = true)

        val recurring = TodoItem(
            id = 50L,
            title = "每周服务器巡检",
            done = false,
            dueDate = "2026-12-12T10:00:00Z",
            isUrgent = true,
            repeatAfter = 604_800L,
            repeatMode = 0
        )
        todoDao.insert(recurring.toEntity())
        api.tasks.add(recurring.toVikunjaDto())

        val result = repo.toggleTaskDone(recurring).getOrThrow()
        assertFalse("周期待办完成后应恢复为下一期未完成态", result.done)
        assertEquals("2026-12-19T10:00:00Z", result.dueDate)
        assertTrue(result.isUrgent)
        assertEquals("2026-12-19T10:00:00Z", todoDao.getTodoById(50L)?.dueDate)
        assertEquals(listOf("2026-12-19T10:00:00Z"), alarmRecorder.scheduled.mapNotNull { it.dueDate })
    }

    @Test
    fun `local-only recurring toggle advances dueDate and reschedules alarm without remote API`() = runTest {
        val pendingDao = InMemoryPendingDao()
        val todoDao = InMemoryTodoDao()
        val alarmRecorder = RecordingAlarmScheduler()
        val api = RecurringVikunjaApi()
        val repo = buildRepo(api, todoDao, pendingDao, alarmRecorder, hasToken = false)

        val localMonthly = TodoItem(
            id = -10L,
            title = "交房租",
            done = false,
            dueDate = "2026-12-12T01:00:00Z",
            repeatAfter = 0L,
            repeatMode = 1
        )
        todoDao.insert(localMonthly.toEntity())

        val result = repo.toggleTaskDone(localMonthly).getOrThrow()
        assertFalse(result.done)
        assertNotNull(result.dueDate)
        assertTrue(result.dueDate!!.startsWith("2027-01-"))
        assertEquals(listOf(result.dueDate), alarmRecorder.scheduled.mapNotNull { it.dueDate })
    }

    @Test
    fun `OfflineSyncEngine preserves repeatAfter and repeatMode across CREATE UPDATE and TOGGLE_DONE`() = runTest {
        val pendingDao = InMemoryPendingDao()
        val todoDao = InMemoryTodoDao()
        val alarmRecorder = RecordingAlarmScheduler()
        val api = RecurringVikunjaApi()
        val engine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = StubMemoDao(),
            vikunjaApi = api,
            memosApi = StubMemosApiService(),
            tokenManager = FixedTokenManager("tk-valid"),
            todoAlarmScheduler = alarmRecorder,
            feedbackApi = { StubFeedbackApiService() },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )

        val payload = """{"title":"交水电费","description":"","priority":3,"dueDate":"2026-12-15T10:00:00Z","isUrgent":true,"repeatAfter":0,"repeatMode":1}"""
        pendingDao.insertAction(
            PendingActionEntity(
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = "-99",
                payloadJson = payload
            )
        )

        val outcome = engine.processPendingQueue()
        assertEquals(1, outcome.successCount)
        assertEquals(0, pendingDao.getAllPendingActions().size)
        val createdOnServer = api.tasks.firstOrNull { it.title == "交水电费" }
        assertNotNull(createdOnServer)
        assertEquals(1, createdOnServer!!.repeatMode)
        assertEquals(0L, createdOnServer.repeatAfter)

        // 离线完成周期任务后重放：服务端返回下一期任务，Engine 必须撤销旧通知并重排下一期闹钟
        pendingDao.insertAction(
            PendingActionEntity(
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = createdOnServer.id.toString(),
                payloadJson = """{"done":true}"""
            )
        )
        alarmRecorder.scheduled.clear()
        alarmRecorder.dismissedIds.clear()

        engine.processPendingQueue()
        assertTrue(createdOnServer.id in alarmRecorder.dismissedIds)
        assertEquals(1, alarmRecorder.scheduled.size)
        assertFalse(alarmRecorder.scheduled.first().done)
    }

    @Test
    fun `parseQuickTodoBatchPayload sanitizes markdown fences priority bounds and invalid dates`() {
        val raw = """
            ```json
            {
              "tasks": [
                {
                  "title": "  交电费  ",
                  "description": "记得带卡",
                  "priority": 99,
                  "dueDate": "2026-12-13 09:30",
                  "isUrgent": true,
                  "repeatAfter": 0,
                  "repeatMode": 1
                },
                {
                  "title": "   ",
                  "priority": 1
                },
                {
                  "title": "整理资料",
                  "priority": -2,
                  "dueDate": "invalid-date-format",
                  "repeatAfter": 604800,
                  "repeatMode": 0
                }
              ]
            }
            ```
        """.trimIndent()

        val parsed = DeepSeekAiRepository.parseQuickTodoBatchPayload(raw)
        assertEquals(2, parsed.size)
        assertEquals("交电费", parsed[0].title)
        assertEquals(3, parsed[0].priority)
        assertEquals("2026-12-13 09:30", parsed[0].dueDate)
        assertTrue(parsed[0].isUrgent)
        assertEquals(1, parsed[0].repeatMode)

        assertEquals("整理资料", parsed[1].title)
        assertEquals(0, parsed[1].priority)
        assertNull("非法日期字符串必须安全回退为 null", parsed[1].dueDate)
        assertEquals(604_800L, parsed[1].repeatAfter)
    }

    @Test
    fun `TodoViewModel analyzeNaturalLanguage and commitAiDrafts batch create tasks and reset state`() = runTest {
        val pendingDao = InMemoryPendingDao()
        val todoDao = InMemoryTodoDao()
        val alarmRecorder = RecordingAlarmScheduler()
        val api = RecurringVikunjaApi()
        val repo = buildRepo(api, todoDao, pendingDao, alarmRecorder, hasToken = true)

        val aiResponseJson = """
            {
              "tasks": [
                {"title": "收集课程资料", "description": "第一步", "priority": 2, "dueDate": "2026-12-14", "isUrgent": false, "repeatAfter": 0, "repeatMode": 0},
                {"title": "撰写答辩PPT", "description": "第二步", "priority": 3, "dueDate": "2026-12-16 20:00", "isUrgent": true, "repeatAfter": 0, "repeatMode": 0}
              ]
            }
        """.trimIndent()
        val aiRepo = DeepSeekAiRepository(
            apiService = FakeDeepSeekApiService(aiResponseJson),
            tokenManager = FixedTokenManager("tk-valid"),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )
        val viewModel = TodoViewModel(repo, FakeWeatherProvider(), aiRepo)

        viewModel.analyzeNaturalLanguage("准备期末答辩", splitComplex = true)
        val afterAnalyze = viewModel.aiQuickAddState.value
        assertFalse(afterAnalyze.isAnalyzing)
        assertNull(afterAnalyze.errorMessage)
        assertEquals(2, afterAnalyze.drafts.size)

        var created = 0
        var failed = -1
        viewModel.commitAiDrafts { c, f -> created = c; failed = f }
        assertEquals(2, created)
        assertEquals(0, failed)
        assertTrue(viewModel.aiQuickAddState.value.drafts.isEmpty())
        assertEquals(2, api.tasks.size)
        assertEquals(2, todoDao.getAllTodos().size)
    }

    @Test
    fun `TodoCalendarView helpers build aligned month week grids and group local dates accurately`() {
        val dec2026 = buildMonthCalendarGrid(YearMonth.of(2026, 12))
        assertEquals(0, dec2026.size % 7)
        // 2026-12-01 是星期二，因此第 0 格（周一）应为 null，第 1 格为 1 号
        assertNull(dec2026[0])
        assertEquals(LocalDate.of(2026, 12, 1), dec2026[1])
        assertEquals(31, dec2026.filterNotNull().size)

        val week = buildWeekCalendarDays(LocalDate.of(2026, 12, 12))
        assertEquals(7, week.size)
        assertEquals(LocalDate.of(2026, 12, 7), week.first())
        assertEquals(LocalDate.of(2026, 12, 13), week.last())

        val zone = ZoneId.of("Asia/Shanghai")
        val todos = listOf(
            // UTC 2026-12-11T18:00:00Z = 北京时间 2026-12-12 02:00
            TodoItem(id = 1L, title = "跨零点任务", dueDate = "2026-12-11T18:00:00Z", isUrgent = true),
            TodoItem(id = 2L, title = "已完成任务", dueDate = "2026-12-12T10:00:00Z", done = true),
            TodoItem(id = 3L, title = "无截止时间", dueDate = null)
        )
        val grouped = groupTodosByLocalDate(todos, zoneId = zone)
        assertEquals(listOf(1L, 2L), grouped[LocalDate.of(2026, 12, 12)]?.map { it.id })

        val indicators = resolveDayIndicators(
            dayTodos = grouped[LocalDate.of(2026, 12, 12)].orEmpty(),
            today = LocalDate.of(2026, 12, 12),
            zoneId = zone
        )
        assertEquals(1, indicators.activeCount)
        assertEquals(1, indicators.completedCount)
        assertTrue(indicators.hasUrgent)
    }

    private fun buildRepo(
        vikunjaApi: VikunjaApiService,
        todoDao: TodoDao,
        pendingDao: PendingActionDao,
        alarmRecorder: TodoAlarmScheduler,
        hasToken: Boolean
    ): TodoRepository {
        val tokenManager = FixedTokenManager(if (hasToken) "tk-valid" else "")
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = StubMemoDao(),
            vikunjaApi = vikunjaApi,
            memosApi = StubMemosApiService(),
            tokenManager = tokenManager,
            todoAlarmScheduler = alarmRecorder,
            feedbackApi = { StubFeedbackApiService() },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
        return TodoRepository(vikunjaApi, todoDao, syncEngine, alarmRecorder)
    }

    private class RecordingAlarmScheduler : TodoAlarmScheduler() {
        val scheduled = mutableListOf<TodoItem>()
        val canceledIds = mutableListOf<Long>()
        val dismissedIds = mutableListOf<Long>()
        override fun scheduleReminder(todo: TodoItem) {
            scheduled.add(todo)
        }
        override fun cancelAllForTodo(todoId: Long) {
            canceledIds.add(todoId)
        }
        override fun cancelReminder(todoId: Long) {
            canceledIds.add(todoId)
        }
        override fun dismissNotificationAndRinging(todoId: Long) {
            dismissedIds.add(todoId)
        }
        override fun rescheduleAll(todos: List<TodoItem>) {}
    }

    private class RecurringVikunjaApi : VikunjaApiService {
        val tasks = mutableListOf<VikunjaTaskDto>()
        private var nextId = 100L

        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> {
            val filtered = if (!s.isNullOrBlank()) tasks.filter { it.description.contains(s) } else tasks
            return if (page == 1) filtered.toList() else emptyList()
        }

        override suspend fun getTask(taskId: Long): VikunjaTaskDto =
            tasks.firstOrNull { it.id == taskId }
                ?: throw HttpException(Response.error<Any>(404, "".toResponseBody("text/plain".toMediaTypeOrNull())))

        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            val created = newTask.copy(id = nextId++)
            tasks.add(created)
            return created
        }

        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
            val updated = if (task.done && TodoRecurrenceUtils.isRecurring(task.repeatAfter, task.repeatMode)) {
                task.copy(
                    id = taskId,
                    done = false,
                    dueDate = TodoRecurrenceUtils.advanceDueDateUtc(
                        currentDueDate = task.dueDate,
                        repeatAfter = task.repeatAfter,
                        repeatMode = task.repeatMode,
                        zoneId = ZoneId.of("UTC")
                    )
                )
            } else {
                task.copy(id = taskId)
            }
            val idx = tasks.indexOfFirst { it.id == taskId }
            if (idx >= 0) tasks[idx] = updated else tasks.add(updated)
            return updated
        }

        override suspend fun deleteTask(taskId: Long) {
            tasks.removeAll { it.id == taskId }
        }
    }

    private class FakeDeepSeekApiService(private val contentJson: String) : DeepSeekApiService {
        override suspend fun createChatCompletion(
            authorization: String?,
            request: DeepSeekChatRequest
        ): DeepSeekChatResponse = DeepSeekChatResponse(
            choices = listOf(DeepSeekChatChoice(message = DeepSeekChatChoiceMessage(role = "assistant", content = contentJson)))
        )
    }

    private class FixedTokenManager(private val vikunjaToken: String) : TokenManager() {
        override fun getCachedVikunjaToken(): String = vikunjaToken
        override suspend fun getVikunjaToken(): String = vikunjaToken
        override fun getCachedAiBaseUrl(): String = "https://magpie.example.com/v1/"
        override fun getCachedDeepSeekApiKey(): String = "sk-test-key"
        override fun getCachedDeepSeekModel(): String = "group/never-stuck"
    }

    private class FakeWeatherProvider : WeatherProvider {
        override fun getFormattedTodayDate(): String = "2026年12月12日 星期六"
        override suspend fun fetchCurrentWeather(forceRefresh: Boolean): String = "☀️ 晴"
    }

    private class InMemoryTodoDao : TodoDao {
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
        override suspend fun deleteById(id: Long) { flow.value = flow.value.filterNot { it.id == id } }
        override suspend fun deleteByIds(ids: List<Long>) { val idSet = ids.toSet(); flow.value = flow.value.filterNot { it.id in idSet } }
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class InMemoryPendingDao : PendingActionDao {
        private val list = MutableStateFlow<List<PendingActionEntity>>(emptyList())
        private var seq = 1L
        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = list
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = list.value
        override fun getPendingCountFlow(): Flow<Int> = list.map { it.size }
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = list.map { emptyList() }
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = emptyList()
        override fun getDeadLetterCountFlow(): Flow<Int> = list.map { 0 }
        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = seq++
            list.value = list.value + action.copy(actionId = id)
            return id
        }
        override suspend fun deleteActionById(actionId: Long) {
            list.value = list.value.filterNot { it.actionId == actionId }
        }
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
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> = list.value.filter { it.entityType == entityType }
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = list.value.filter { it.entityType == "TODO" }.map { it.localEntityId }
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
