package online.liukoushuiblog.hub.ui.todo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.LocalTodoParseOutcome
import online.liukoushuiblog.hub.data.repository.LocalTodoParser
import online.liukoushuiblog.hub.data.repository.TodoParseStreamEvent
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.WeatherProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class NaturalLanguageTodoOptimizationTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val baseNow = LocalDateTime.of(2026, 12, 12, 14, 30) // 2026-12-12 Saturday

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `LocalTodoParser intercepts simple structured natural language without LLM calls`() = runTest {
        val hit = LocalTodoParser.parse("明天下午3点提交周报 #工作 !高", now = baseNow)
        assertTrue(hit is LocalTodoParseOutcome.Hit)
        val item = (hit as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("提交周报", item.title)
        assertEquals("2026-12-13 15:00", item.dueDate)
        assertEquals(3, item.priority)
        assertEquals(listOf("工作"), item.tags)
        assertEquals("#工作", item.description)

        val weekly = LocalTodoParser.parse("每周五下午5点整理周报", now = baseNow) as LocalTodoParseOutcome.Hit
        assertEquals("整理周报", weekly.items.single().title)
        assertEquals("2026-12-18 17:00", weekly.items.single().dueDate)
        assertEquals(604_800L, weekly.items.single().repeatAfter)

        val monthly = LocalTodoParser.parse("每月15号强提醒交房贷 !紧急 #生活", now = baseNow) as LocalTodoParseOutcome.Hit
        assertEquals("交房贷", monthly.items.single().title)
        assertEquals("2026-12-15", monthly.items.single().dueDate)
        assertTrue(monthly.items.single().isUrgent)
        assertEquals(3, monthly.items.single().priority)
        assertEquals(1, monthly.items.single().repeatMode)

        val morning = LocalTodoParser.parse("今早9点体检 #健康", now = baseNow) as LocalTodoParseOutcome.Hit
        assertEquals("体检", morning.items.single().title)
        assertEquals("2026-12-12 09:00", morning.items.single().dueDate)
        assertEquals(listOf("健康"), morning.items.single().tags)

        // 验证接入 DeepSeekAiRepository 时命中本地拦截器 0 次网络请求
        val llmCalls = AtomicInteger(0)
        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    llmCalls.incrementAndGet()
                    error("Should not hit LLM on simple input")
                }
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )
        val result = aiRepo.parseNaturalLanguageTasks("明天下午3点提交周报 #工作 !高", now = baseNow)
        assertTrue(result.isSuccess)
        assertEquals(0, llmCalls.get())
        assertEquals("提交周报", result.getOrThrow().single().title)
    }

    @Test
    fun `LocalTodoParser forwards plain natural language colloquial phrasing complex or long inputs to LLM`() {
        val multi = LocalTodoParser.parse("下周三找个空档协调一下期末答辩，顺便买两张高铁票", now = baseNow)
        assertTrue(multi is LocalTodoParseOutcome.Miss)

        val splitForced = LocalTodoParser.parse("明天交周报", splitComplex = true, now = baseNow)
        assertTrue(splitForced is LocalTodoParseOutcome.Miss)

        val longText = LocalTodoParser.parse("这是一个超过二十个字符的比较详细的待办事项说明文本需要语义提取 #工作", now = baseNow)
        assertTrue(longText is LocalTodoParseOutcome.Miss)

        // 纯自然短句（无任何结构化信号）绝不原封不动本地拦死
        assertTrue(LocalTodoParser.parse("买牛奶", now = baseNow) is LocalTodoParseOutcome.Miss)
        assertTrue(LocalTodoParser.parse("联系张老师确认时间", now = baseNow) is LocalTodoParseOutcome.Miss)
        assertTrue(LocalTodoParser.parse("周末去医院复查", now = baseNow) is LocalTodoParseOutcome.Miss)

        // 即使带有日期词，但包含自然口语叙述的句子依然交由 AI 提炼
        assertTrue(LocalTodoParser.parse("明天记得把作业交给老师", now = baseNow) is LocalTodoParseOutcome.Miss)
        assertTrue(LocalTodoParser.parse("今晚顺路去超市买点水果", now = baseNow) is LocalTodoParseOutcome.Miss)
    }

    @Test
    fun `slow Vikunja createTask promote does not overwrite faster AI parsed fields`() = runTest {
        val pendingDao = MemPendingDao()
        val todoDao = MemTodoDao()
        val delayedApi = object : VikunjaApiService {
            private var nextId = 200L
            private val tasks = mutableListOf<VikunjaTaskDto>()
            override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?) =
                if (page == 1) tasks.toList() else emptyList()
            override suspend fun getTask(taskId: Long) = tasks.first { it.id == taskId }
            override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
                delay(500L) // 模拟 Vikunja 远端建单慢于 AI 解析
                val created = newTask.copy(id = nextId++)
                tasks.add(created)
                return created
            }
            override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
                val updated = task.copy(id = taskId)
                val idx = tasks.indexOfFirst { it.id == taskId }
                if (idx >= 0) tasks[idx] = updated else tasks.add(updated)
                return updated
            }
            override suspend fun deleteTask(taskId: Long) { tasks.removeAll { it.id == taskId } }
        }
        val repo = buildTodoRepository(delayedApi, todoDao, pendingDao, hasToken = true)
        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest) =
                    DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    content = """{"items":[{"t":"超市买水果","desc":"#生活","d":"2026-12-12 20:00","p":2,"g":["生活"],"s":[],"u":false,"ra":0,"rm":0}]}"""
                                )
                            )
                        )
                    )
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val viewModel = TodoViewModel(repo, FakeWeather(), aiRepo)
        viewModel.submitQuickNaturalLanguageTask("今晚顺路去超市买水果")
        advanceUntilIdle()

        val todos = (viewModel.uiState.value as TodoUiState.Success).todos
        assertEquals(1, todos.size)
        assertEquals("超市买水果", todos[0].title)
        assertEquals(2, todos[0].priority)
        assertTrue(todos[0].id > 0L)
        assertEquals("超市买水果", delayedApi.getTask(todos[0].id).title)
    }

    @Test
    fun `DeepSeekAiRepository disables thinking uses compact schema and streams SSE NDJSON items`() = runTest {
        var capturedRequest: DeepSeekChatRequest? = null
        val aiRepoJson = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    capturedRequest = request
                    val payload = """
                        {"items":[{"t":"协调期末答辩","desc":"","d":"2026-12-16 09:00","p":3,"g":["学业"],"s":["确认教室","联系导师"],"u":true,"ra":0,"rm":0}]}
                    """.trimIndent()
                    return DeepSeekChatResponse(
                        choices = listOf(DeepSeekChatChoice(message = DeepSeekChatChoiceMessage(content = payload)))
                    )
                }
            },
            tokenManager = FixedAiTokenManager(model = AppConfig.DEFAULT_AI_MODEL),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val compactRes = aiRepoJson.parseNaturalLanguageTasks("下周三找个空档协调一下期末答辩，顺便强提醒", now = baseNow)
        assertTrue(compactRes.isSuccess)
        assertEquals("auto/deepseek-v4.1-flash", capturedRequest?.model)
        assertEquals("none", capturedRequest?.reasoningEffort)
        assertEquals(0.1, capturedRequest?.temperature ?: -1.0, 0.001)
        assertTrue(capturedRequest?.messages?.last()?.content?.contains("[Now: 2026-12-12 14:30") == true)

        val item = compactRes.getOrThrow().single()
        assertEquals("协调期末答辩", item.title)
        assertEquals("2026-12-16 09:00", item.dueDate)
        assertEquals(3, item.priority)
        assertTrue(item.isUrgent)
        assertTrue(item.description.contains("- [ ] 确认教室"))
        assertTrue(item.description.contains("#学业"))

        // 验证 SSE NDJSON 流式分块逐条解析
        val sseBody = buildString {
            append("""data: {"choices":[{"delta":{"content":"{\"t\":\"整理纪要\",\"d\":\"2026-12-14\","}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"content":"\"p\":2,\"g\":[\"工作\"],\"s\":[],\"u\":false,\"ra\":0,\"rm\":0}\n"}}]}""" + "\n\n")
            append("""data: {"choices":[{"delta":{"content":"{\"t\":\"预订高铁票\",\"d\":\"2026-12-15 18:00\",\"p\":3,\"g\":[],\"s\":[],\"u\":true,\"ra\":0,\"rm\":0}"}}]}""" + "\n\n")
            append("data: [DONE]\n\n")
        }
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            })
            .build()

        val aiRepoStream = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest) =
                    error("Should use OkHttp SSE")
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true },
            fastHttpClient = mockClient
        )

        val events = aiRepoStream.parseNaturalLanguageTasksStream("整理纪要顺便预订高铁票", now = baseNow).toList()
        val items = events.filterIsInstance<TodoParseStreamEvent.ItemReady>().map { it.item }
        assertEquals(2, items.size)
        assertEquals("整理纪要", items[0].title)
        assertEquals("预订高铁票", items[1].title)
        assertTrue(items[1].isUrgent)
        val completed = events.filterIsInstance<TodoParseStreamEvent.Completed>().single()
        assertEquals("LLM_STREAM", completed.metrics.path)
    }

    @Test
    fun `rapid-fire 3 tasks update by tracked ID without cross-wiring and pin parsing items at top`() = runTest {
        val pendingDao = MemPendingDao()
        val todoDao = MemTodoDao()
        val api = TrackingVikunjaApi()
        val repo = buildTodoRepository(api, todoDao, pendingDao, hasToken = true)

        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val gate3 = CompletableDeferred<Unit>()

        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    val userText = request.messages.last().content
                    return when {
                        userText.contains("协调方案一") -> {
                            gate1.await()
                            DeepSeekChatResponse(
                                choices = listOf(
                                    DeepSeekChatChoice(
                                        message = DeepSeekChatChoiceMessage(
                                            content = """{"items":[{"t":"方案一定稿","desc":"","d":"2026-12-15 10:00","p":3,"g":[],"s":[],"u":true,"ra":0,"rm":0}]}"""
                                        )
                                    )
                                )
                            )
                        }
                        userText.contains("协调方案二") -> {
                            gate2.await()
                            DeepSeekChatResponse(
                                choices = listOf(
                                    DeepSeekChatChoice(
                                        message = DeepSeekChatChoiceMessage(
                                            content = """{"items":[{"t":"方案二评审","desc":"","d":"2026-12-16 14:00","p":2,"g":[],"s":[],"u":false,"ra":0,"rm":0}]}"""
                                        )
                                    )
                                )
                            )
                        }
                        else -> {
                            gate3.await()
                            DeepSeekChatResponse(
                                choices = listOf(
                                    DeepSeekChatChoice(
                                        message = DeepSeekChatChoiceMessage(
                                            content = """{"items":[{"t":"方案三归档","desc":"","d":null,"p":1,"g":["归档"],"s":[],"u":false,"ra":0,"rm":0}]}"""
                                        )
                                    )
                                )
                            )
                        }
                    }
                }
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val viewModel = TodoViewModel(repo, FakeWeather(), aiRepo)

        // 连续快速连发 3 条
        viewModel.submitQuickNaturalLanguageTask("下周协调方案一")
        viewModel.submitQuickNaturalLanguageTask("下周协调方案二")
        viewModel.submitQuickNaturalLanguageTask("下周协调方案三")

        val stateWhileParsing = viewModel.uiState.value as TodoUiState.Success
        assertEquals(3, stateWhileParsing.todos.size)
        assertTrue(stateWhileParsing.todos.all { it.parseStatus == TodoParseStatus.PARSING })
        assertEquals("下周协调方案三", stateWhileParsing.todos[0].title)
        assertEquals("下周协调方案二", stateWhileParsing.todos[1].title)
        assertEquals("下周协调方案一", stateWhileParsing.todos[2].title)

        // 故意乱序完成：方案二 -> 方案三 -> 方案一
        gate2.complete(Unit)
        gate3.complete(Unit)
        gate1.complete(Unit)

        val stateAfterSync = viewModel.uiState.value as TodoUiState.Success
        val byTitle = stateAfterSync.todos.associateBy { it.title }
        assertEquals(3, byTitle.size)
        assertEquals(3, byTitle.getValue("方案一定稿").priority)
        assertTrue(byTitle.getValue("方案一定稿").isUrgent)
        assertEquals(2, byTitle.getValue("方案二评审").priority)
        assertEquals(1, byTitle.getValue("方案三归档").priority)
        assertTrue(byTitle.getValue("方案三归档").description.contains("#归档"))
        assertTrue(stateAfterSync.todos.all { it.parseStatus == TodoParseStatus.SYNCED })
    }

    @Test
    fun `timeout over 5s and HTTP 500 preserve raw user task cleanly as FALLBACK`() = runTest {
        val pendingDao = MemPendingDao()
        val todoDao = MemTodoDao()
        val api = TrackingVikunjaApi()
        val repo = buildTodoRepository(api, todoDao, pendingDao, hasToken = true)

        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    val userText = request.messages.last().content
                    if (userText.contains("协调服务器迁移方案")) {
                        delay(6000L) // 超过 5000ms 超时门槛
                    } else {
                        throw IllegalStateException("HTTP 500 Internal Server Error")
                    }
                    return DeepSeekChatResponse()
                }
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val viewModel = TodoViewModel(repo, FakeWeather(), aiRepo)

        viewModel.submitQuickNaturalLanguageTask("下周协调服务器迁移方案")
        viewModel.submitQuickNaturalLanguageTask("联系运维团队仔细排查一下线上接口报错的具体原因并反馈")

        // t=0ms：超时任务已处于 PARSING 置顶，HTTP 500 任务立即降级为 FALLBACK 并保留原文
        val initial = (viewModel.uiState.value as TodoUiState.Success).todos
        assertEquals(2, initial.size)
        assertTrue(initial.any { it.title == "下周协调服务器迁移方案" && it.parseStatus == TodoParseStatus.PARSING })
        assertTrue(initial.any { it.title == "联系运维团队仔细排查一下线上接口报错的具体原因并反馈" && it.parseStatus == TodoParseStatus.FALLBACK })

        // 推进虚拟时钟到 5100ms：6s 慢请求被 5000ms 超时熔断并转为 FALLBACK
        advanceTimeBy(5100L)
        val afterFallback = (viewModel.uiState.value as TodoUiState.Success).todos
        assertEquals(2, afterFallback.size)
        val timeoutTask = afterFallback.first { it.title == "下周协调服务器迁移方案" }
        assertEquals(TodoParseStatus.FALLBACK, timeoutTask.parseStatus)

        advanceUntilIdle()
        // 原始文本完全持久化在本地数据库中不丢失
        assertEquals(2, todoDao.getAllTodos().size)
    }

    @Test
    fun `CompactTodoItem adapter merges subtasks and tags into standard AiParsedTodoItem`() {
        val compact = CompactTodoItem(
            t = "迭代发布上线",
            desc = "先过回归",
            d = "2026-12-18 18:00",
            p = 3,
            g = listOf("发布", "#Android", "发布"),
            s = listOf("跑单测", "打签名包"),
            u = true,
            ra = 604_800L,
            rm = 0
        )
        val mapped = compact.toParsedTodoItem()
        assertEquals("迭代发布上线", mapped.title)
        assertTrue(mapped.description.contains("先过回归"))
        assertTrue(mapped.description.contains("- [ ] 跑单测"))
        assertTrue(mapped.description.contains("- [ ] 打签名包"))
        assertTrue(mapped.description.contains("#发布"))
        assertTrue(mapped.description.contains("#Android"))
        assertEquals(3, mapped.priority)
        assertTrue(mapped.isUrgent)
    }

    @Test
    fun `hands-free submit with splitComplex creates optimistic card immediately and streams split tasks`() = runTest {
        val todoDao = MemTodoDao()
        val pendingDao = MemPendingDao()
        val api = TrackingVikunjaApi()
        val repo = buildTodoRepository(api, todoDao, pendingDao, hasToken = false)
        val gate = CompletableDeferred<Unit>()
        var capturedPrompt = ""

        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    capturedPrompt = request.messages.joinToString("\n") { it.content }
                    gate.await()
                    return DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    content = """{"items":[{"t":"准备期末答辩PPT","desc":"","d":null,"p":2,"g":["学习"],"s":[],"u":false,"ra":0,"rm":0},{"t":"准备期末答辩讲稿","desc":"","d":null,"p":2,"g":["学习"],"s":[],"u":false,"ra":0,"rm":0}]}"""
                                )
                            )
                        )
                    )
                }
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val viewModel = TodoViewModel(repo, FakeWeather(), aiRepo)

        viewModel.submitQuickNaturalLanguageTask("准备期末答辩", splitComplex = true)

        val immediate = viewModel.uiState.value as TodoUiState.Success
        assertEquals(1, immediate.todos.size)
        assertEquals("准备期末答辩", immediate.todos.first().title)
        assertEquals(TodoParseStatus.PARSING, immediate.todos.first().parseStatus)

        gate.complete(Unit)

        val afterStream = viewModel.uiState.value as TodoUiState.Success
        assertEquals(2, afterStream.todos.size)
        assertTrue(afterStream.todos.any { it.title == "准备期末答辩PPT" })
        assertTrue(afterStream.todos.any { it.title == "准备期末答辩讲稿" })
        assertTrue(afterStream.todos.all { it.parseStatus == TodoParseStatus.SYNCED })
        assertTrue(capturedPrompt.contains("拆") || capturedPrompt.contains("多条") || capturedPrompt.contains("准备期末答辩"))

        advanceUntilIdle()
        val afterClear = viewModel.uiState.value as TodoUiState.Success
        assertTrue(afterClear.todos.all { it.parseStatus == TodoParseStatus.NONE })
    }

    @Test
    fun `invalid ISO calendar dates fail closed and budget truncation preserves surrogate pairs (2026-12-13 N1 N2)`() {
        val parsed = DeepSeekAiRepository.parseQuickTodoBatchPayload(
            rawText = """{"items":[{"t":"提交材料","desc":"","d":"2026-02-30 09:00","p":2,"g":[],"s":[],"u":false,"ra":0,"rm":0}]}"""
        ).single()
        assertEquals(null, parsed.dueDate)

        // "Hi😀World": 'H'(0), 'i'(1), highSurrogate(2), lowSurrogate(3)
        assertEquals("Hi", DeepSeekAiRepository.truncateSafelyByCodeUnits("Hi😀World", 3))
        assertEquals("Hi😀", DeepSeekAiRepository.truncateSafelyByCodeUnits("Hi😀World", 4))
    }

    @Test
    fun `LocalTodoParser resolves midnight 12 across early morning, tonight, night and noon (Issue 102)`() {
        val earlyMorning = (LocalTodoParser.parse("凌晨12点取快递", now = baseNow) as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("2026-12-13 00:00", earlyMorning.dueDate)

        val earlyMorningMinutes = (LocalTodoParser.parse("凌晨12:30交电费", now = baseNow) as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("2026-12-13 00:30", earlyMorningMinutes.dueDate)

        val tonight = (LocalTodoParser.parse("今晚12点吃药", now = baseNow) as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("2026-12-13 00:00", tonight.dueDate)

        val night = (LocalTodoParser.parse("晚上12点睡前检查", now = baseNow) as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("2026-12-13 00:00", night.dueDate)

        val noon = (LocalTodoParser.parse("中午12点吃饭", now = LocalDateTime.of(2026, 12, 12, 10, 0)) as LocalTodoParseOutcome.Hit).items.single()
        assertEquals("2026-12-12 12:00", noon.dueDate)
    }

    @Test
    fun `commitAiDrafts keeps only failed drafts on partial failure so retry does not duplicate succeeded tasks (Issue 101)`() = runTest {
        val api = TrackingVikunjaApi()
        val todoDao = MemTodoDao()
        val pendingDao = MemPendingDao()
        val repo = buildTodoRepository(api, todoDao, pendingDao, hasToken = true)

        val payloadJson = """{"items":[
            |{"t":"草稿A","desc":"","d":"2026-12-13 09:00","p":1,"g":[],"s":[],"u":false,"ra":0,"rm":0},
            |{"t":"草稿B","desc":"","d":"2026-12-13 10:00","p":2,"g":[],"s":[],"u":false,"ra":0,"rm":0},
            |{"t":"草稿C","desc":"","d":"2026-12-13 11:00","p":3,"g":[],"s":[],"u":false,"ra":0,"rm":0}
            |]}""".trimMargin()
        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest) =
                    DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(content = payloadJson)
                            )
                        )
                    )
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val viewModel = TodoViewModel(repo, FakeWeather(), aiRepo)
        viewModel.analyzeNaturalLanguage("导入三条测试草稿", splitComplex = true)
        advanceUntilIdle()
        assertEquals(3, viewModel.aiQuickAddState.value.drafts.size)

        // 将第 2 条草稿日期改为非法日期模拟部分校验失败
        val invalidDraft = viewModel.aiQuickAddState.value.drafts[1].copy(dueDate = "2026-02-30 10:00")
        viewModel.updateAiDraft(1, invalidDraft)

        var firstResult: Pair<Int, Int>? = null
        viewModel.commitAiDrafts { created, failed -> firstResult = created to failed }
        advanceUntilIdle()

        assertEquals(2 to 1, firstResult)
        assertEquals(listOf("草稿B"), viewModel.aiQuickAddState.value.drafts.map { it.title })
        assertEquals(2, todoDao.getAllTodos().size)

        // 修正失败草稿的日期并二次提交，仅补创建 草稿B，绝不重复创建 草稿A / 草稿C
        val fixedDraft = viewModel.aiQuickAddState.value.drafts.single().copy(dueDate = "2026-12-13 10:00")
        viewModel.updateAiDraft(0, fixedDraft)

        var secondResult: Pair<Int, Int>? = null
        viewModel.commitAiDrafts { created, failed -> secondResult = created to failed }
        advanceUntilIdle()

        assertEquals(1 to 0, secondResult)
        assertTrue(viewModel.aiQuickAddState.value.drafts.isEmpty())
        val finalTitles = todoDao.getAllTodos().map { it.title }.sorted()
        assertEquals(listOf("草稿A", "草稿B", "草稿C"), finalTitles)
    }

    private fun buildTodoRepository(
        api: VikunjaApiService,
        todoDao: TodoDao,
        pendingDao: PendingActionDao,
        hasToken: Boolean
    ): TodoRepository {
        val syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingDao,
            todoDao = todoDao,
            memoDao = StubMemoDao(),
            vikunjaApi = api,
            memosApi = StubMemosApi(),
            tokenManager = FixedAiTokenManager(vikunjaToken = if (hasToken) "tk_valid" else ""),
            todoAlarmScheduler = TodoAlarmScheduler(),
            feedbackApi = { StubFeedbackApi() },
            json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        )
        return TodoRepository(
            vikunjaApi = api,
            todoDao = todoDao,
            syncEngine = syncEngine,
            alarmScheduler = TodoAlarmScheduler()
        )
    }

    private class FakeWeather : WeatherProvider {
        override fun getFormattedTodayDate(): String = "2026-12-12 · 周六"
        override suspend fun fetchCurrentWeather(forceRefresh: Boolean): String = "晴 16°C"
    }

    private class FixedAiTokenManager(
        private val model: String = AppConfig.DEFAULT_AI_MODEL,
        private val vikunjaToken: String = "tk_valid"
    ) : TokenManager() {
        override fun getCachedDeepSeekApiKey(): String = "sk-test-ai-key"
        override fun getCachedDeepSeekModel(): String = model
        override fun getCachedAiBaseUrl(): String = AppConfig.DEFAULT_AI_BASE_URL
        override suspend fun getVikunjaToken(): String = vikunjaToken
        override fun getCachedVikunjaToken(): String = vikunjaToken
        override fun getCachedMemosToken(): String = ""
    }

    private class MemTodoDao : TodoDao {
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

    private class MemPendingDao : PendingActionDao {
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
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> =
            list.value.filter { it.entityType == entityType }
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> =
            list.value.filter { it.entityType == "TODO" }.map { it.localEntityId }
        override suspend fun getReferencedDeleteMemoIds(): List<String> = emptyList()
    }

    private class TrackingVikunjaApi : VikunjaApiService {
        private var nextId = 100L
        private val tasks = mutableListOf<VikunjaTaskDto>()

        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> =
            if (page == 1) tasks.toList() else emptyList()

        override suspend fun getTask(taskId: Long): VikunjaTaskDto =
            tasks.firstOrNull { it.id == taskId }
                ?: throw HttpException(Response.error<Any>(404, "".toResponseBody("text/plain".toMediaTypeOrNull())))

        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            val created = newTask.copy(id = nextId++)
            tasks.add(created)
            return created
        }

        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
            val updated = task.copy(id = taskId)
            val idx = tasks.indexOfFirst { it.id == taskId }
            if (idx >= 0) tasks[idx] = updated else tasks.add(updated)
            return updated
        }

        override suspend fun deleteTask(taskId: Long) {
            tasks.removeAll { it.id == taskId }
        }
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

    private class StubMemosApi : MemosApiService {
        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse()
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse = SignInResponse(user = UserDto(name = "users/1", username = "tester"))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest) = CreatePersonalAccessTokenResponse()
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse = MemosResponse()
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto = MemoDto(name = "memos/1", content = request.content)
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto = MemoAttachmentDto()
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto = MemoDto(name = name, content = request.content)
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    private class StubFeedbackApi : FeedbackApiService {
        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> =
            Response.success(FeedbackResponse(code = 0, message = "ok"))
        override suspend fun getFeedbackList(limit: Int, cursor: String?, status: String?, type: String?, since: String?): Response<FeedbackListResponse> =
            Response.success(FeedbackListResponse(code = 0, count = 0))
    }
}
