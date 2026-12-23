package online.liukoushuiblog.hub.core.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.*
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import online.liukoushuiblog.hub.data.repository.TodoRepository
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class OfflineSyncEngineTest {

    private lateinit var fakePendingActionDao: FakePendingActionDao
    private lateinit var fakeTodoDao: FakeTodoDao
    private lateinit var fakeMemoDao: FakeMemoDao
    private lateinit var fakeVikunjaApi: FakeVikunjaApiService
    private lateinit var fakeMemosApi: FakeMemosApiService
    private lateinit var fakeTokenManager: FakeTokenManager
    private lateinit var fakeAlarmScheduler: FakeTodoAlarmScheduler
    private lateinit var fakeFeedbackApi: FakeFeedbackApiService
    private lateinit var engine: OfflineSyncEngine

    @Before
    fun setUp() {
        fakePendingActionDao = FakePendingActionDao()
        fakeTodoDao = FakeTodoDao(fakePendingActionDao)
        fakeMemoDao = FakeMemoDao()
        fakeVikunjaApi = FakeVikunjaApiService()
        fakeMemosApi = FakeMemosApiService()
        fakeTokenManager = FakeTokenManager()
        fakeAlarmScheduler = FakeTodoAlarmScheduler()
        fakeFeedbackApi = FakeFeedbackApiService()

        engine = OfflineSyncEngine(
            pendingActionDao = fakePendingActionDao,
            todoDao = fakeTodoDao,
            memoDao = fakeMemoDao,
            vikunjaApi = fakeVikunjaApi,
            memosApi = fakeMemosApi,
            tokenManager = fakeTokenManager,
            todoAlarmScheduler = fakeAlarmScheduler,
            feedbackApi = { fakeFeedbackApi },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
    }

    /**
     * 测试 1 (问题 51 幂等对账验证):
     * 当本地队列重放 CREATE 动作时，若服务端因之前的尝试已成功落库（description 中带有该动作的 clientSyncKey 埋标），
     * 引擎通过 GET 对账准确检索到远端任务，直接复用远端实体并完成出队，严禁重复向远端发出 POST 建单请求。
     */
    @Test
    fun testIdempotencyReconciliationReusesRemoteTaskInsteadOfDuplicatingPost() = runTest {
        val syncKey = "client-sync-uuid-1234"
        val localTempId = -1001L

        // 模拟远端在此前已成功建单（例如上一次网络在接收响应前超时，导致本地未收到结果但服务端已创建）
        val remoteExistingTask = VikunjaTaskDto(
            id = 8888L,
            title = "Idempotent Task",
            description = "Some description\n<!--sync:$syncKey-->",
            done = false
        )
        fakeVikunjaApi.remoteTasks.add(remoteExistingTask)

        // 本地 Room 数据库中存在待同步的临时实体
        fakeTodoDao.insert(
            TodoItem(
                id = localTempId,
                title = "Idempotent Task",
                description = "Some description",
                done = false
            ).toEntity()
        )

        // 队列中持久化的待办建单动作（payload 中固化了 clientSyncKey）
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 1L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = localTempId.toString(),
                payloadJson = """{"title":"Idempotent Task","description":"Some description","clientSyncKey":"$syncKey","projectId":1}"""
            )
        )

        // 执行离线同步队列消化
        val result = engine.processPendingQueue()

        // 验证：
        // 1. 同步结果判定为成功，且无失败
        assertEquals(1, result.successCount)
        assertEquals(0, result.failedCount)

        // 2. 核心保障：createTask 绝对没有被再次调用（0 次重复 POST）
        assertEquals(0, fakeVikunjaApi.createTaskCallCount)

        // 3. 待同步队列安全出队
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())

        // 4. 本地临时 ID (-1001L) 被清理，并替换为远端真实 ID (8888L) 的实体
        assertNull(fakeTodoDao.getTodoById(localTempId))
        val savedInDb = fakeTodoDao.getTodoById(8888L)
        assertNotNull(savedInDb)
        assertEquals("Idempotent Task", savedInDb?.title)
    }

    /**
     * 测试 2 (问题 53 五态机与死信流转验证):
     * 1. 瞬时网络异常 (IOException / 5xx) 触发 TransientRetry，不消耗永久重试预算 retryCount，保障断网时不误入死信；
     * 2. 客户端不可恢复异常 (422 HTTP 客户端错误) 逐次消耗重试预算，达上限 8 次后安全转入死信队列，绝不静默删除丢数据。
     */
    @Test
    fun testDeadLetterTransitionForPermanentErrorsAndBudgetProtectionForTransientErrors() = runTest {
        // --- 阶段 A: 瞬态网络故障 (TransientRetry 保护) ---
        val transientSyncKey = "transient-sync-uuid-5678"
        val localTempId1 = -2001L
        fakeTodoDao.insert(TodoItem(id = localTempId1, title = "Transient Task").toEntity())

        val transientActionId = fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 10L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = localTempId1.toString(),
                payloadJson = """{"title":"Transient Task","clientSyncKey":"$transientSyncKey","projectId":1}"""
            )
        )

        // 模拟对账 GET 阶段发生网络超时异常 (瞬态故障)
        fakeVikunjaApi.getTasksFailure = IOException("SocketTimeoutException: Connection timed out")

        val transientResult = engine.processPendingQueue()
        assertTrue(transientResult.hasRetryableErrors)

        // 核心验证：动作仍留在正常 pending 队列中，retryCount 保持为 0（永久重试预算未被消耗），独立 transientRetryCount 递增为 1
        val pendingAfterTransient = fakePendingActionDao.getAllPendingActions()
        assertEquals(1, pendingAfterTransient.size)
        val actionAfterTransient = pendingAfterTransient.first()
        assertEquals(0, actionAfterTransient.retryCount)
        assertEquals(1, actionAfterTransient.transientRetryCount)
        assertFalse(actionAfterTransient.isDeadLetter)
        assertTrue(actionAfterTransient.lastError?.contains("Connection timed out") == true)

        // --- 阶段 B: 永久性客户端错误 (PermanentFailure 扣减预算至死信) ---
        fakeVikunjaApi.getTasksFailure = null // 网络恢复，GET 正常返回空列表
        // 模拟创建任务时服务端返回 422 客户端格式错误 (不可自动恢复的业务错误)
        val responseBody = """{"message":"Unprocessable Entity"}""".toResponseBody("application/json".toMediaTypeOrNull())
        val permanentHttpException = HttpException(Response.error<Any>(422, responseBody))
        fakeVikunjaApi.createTaskFailure = permanentHttpException

        // 连续触发同步引擎重试，直至消耗完 8 次永久重试预算
        for (i in 1..8) {
            engine.processPendingQueue()
        }

        // 核心验证：
        // 1. 正常待处理队列已为空（不再无休止死循环重试）
        val pendingAfterPermanent = fakePendingActionDao.getAllPendingActions()
        assertTrue(pendingAfterPermanent.isEmpty())

        // 2. 动作安全转入死信队列 (isDeadLetter = true)，数据未丢失，等待用户后续手动干预或查看
        val deadLetters = fakePendingActionDao.getAllDeadLetterActions()
        assertEquals(1, deadLetters.size)
        val deadLetterAction = deadLetters.first()
        assertTrue(deadLetterAction.isDeadLetter)
        assertEquals(transientActionId, deadLetterAction.actionId)
        assertEquals(localTempId1.toString(), deadLetterAction.localEntityId)
    }

    /**
     * 测试 3 (问题 50 & 52 孤儿清理隔离与远端覆盖保护验证):
     * 在全量同步与孤儿回收时：
     * 1. 无任何引用且远端已删除的任务 (ID 100L) 作为孤儿行被正常清理；
     * 2. 属于死信队列的任务 (ID 200L) 绝不被孤儿清理误删，且远端拉回的旧数据绝不覆盖本地修改；
     * 3. 属于待同步队列的负数任务 (ID -300L) 绝不被负数孤儿清理回收。
     */
    @Test
    fun testOrphanCleanupAndUpsertIsolationProtectsDeadLettersAndPendingActions() = runTest {
        // 1. 本地 Room 数据库中预置三个任务：
        // - Task 100L: 正数已同步任务，远端已删除，本地无动作 -> 应作为孤儿清理
        // - Task 200L: 正数任务，在死信队列中 -> 必须保留，且远端旧数据不得覆盖本地修改
        // - Task -300L: 负数临时任务，在待同步队列中 -> 必须保留
        fakeTodoDao.insert(TodoItem(id = 100L, title = "Orphan Task to be deleted").toEntity())
        fakeTodoDao.insert(TodoItem(id = 200L, title = "Dead Letter Task", description = "Local un-synced edits").toEntity())
        fakeTodoDao.insert(TodoItem(id = -300L, title = "Pending Local Task", description = "Draft").toEntity())

        // 注册 -300L 的待同步动作 (isDeadLetter = false)
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 101L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = "-300",
                payloadJson = """{"title":"Pending Local Task"}""",
                isDeadLetter = false
            )
        )

        // 注册 200L 的死信动作 (isDeadLetter = true)
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 102L,
                entityType = "TODO",
                actionType = "UPDATE_DETAIL",
                localEntityId = "200",
                payloadJson = """{"title":"Dead Letter Task"}""",
                isDeadLetter = true
            )
        )

        // 远端返回两项：Task 200L（远端旧数据）和 Task 400L（远端新增任务）
        fakeVikunjaApi.remoteTasks.add(VikunjaTaskDto(id = 200L, title = "Remote Outdated Title", description = "Outdated remote text"))
        fakeVikunjaApi.remoteTasks.add(VikunjaTaskDto(id = 400L, title = "New Remote Task", description = "Fresh remote text"))

        // 模拟队列先行消费时网络断开/服务故障，使得 -300L 仍滞留在待处理队列中
        fakeVikunjaApi.createTaskFailure = IOException("Simulated network timeout during queue drain")

        val repo = TodoRepository(
            vikunjaApi = fakeVikunjaApi,
            todoDao = fakeTodoDao,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )

        // 执行完整同步
        val fetchResult = repo.fetchAllTasksFromVikunja()
        assertTrue(fetchResult.isSuccess)

        // 验证：
        // 1. Task 100L 孤儿行被正常删除
        assertNull(fakeTodoDao.getTodoById(100L))

        // 2. Task 200L (死信任务) 被完整保留，且本地改动未被远端旧数据覆盖！
        val preserved200 = fakeTodoDao.getTodoById(200L)
        assertNotNull(preserved200)
        assertEquals("Dead Letter Task", preserved200?.title)
        assertEquals("Local un-synced edits", preserved200?.description)

        // 3. Task -300L (本地待同步负数临时任务) 被完整保留，未被孤儿清理删掉
        val preserved300 = fakeTodoDao.getTodoById(-300L)
        assertNotNull(preserved300)
        assertEquals("Pending Local Task", preserved300?.title)

        // 4. Task 400L (远端新增条目) 成功写入本地
        val newRemote400 = fakeTodoDao.getTodoById(400L)
        assertNotNull(newRemote400)
        assertEquals("New Remote Task", newRemote400?.title)
    }

    /**
     * 测试 4 (A1 遗留项: Memos 幂等对账与 Filter 精确匹配验证):
     * 当本地队列重放 Memos CREATE 动作时，若远端已存在该 clientSyncKey 的便签，
     * 引擎通过 带 filter 参数的 GET 对账精确检索到远端 memo，更新本地 Room 缓存，
     * 绝不重复调用 createMemo（0 次重复 POST）。
     */
    @Test
    fun testMemoIdempotencyReconciliationReusesRemoteMemoInsteadOfDuplicatingPost() = runTest {
        val syncKey = "memo-sync-uuid-9999"
        val localMemoId = "memos/local_123456"

        val remoteMemo = MemoDto(
            name = "memos/remote_777",
            content = "My diary entry\n<!--sync:$syncKey-->",
            visibility = "PRIVATE"
        )
        fakeMemosApi.remoteMemos.add(remoteMemo)

        fakeMemoDao.insertMemo(
            MemoDto(
                name = localMemoId,
                content = "My diary entry",
                visibility = "PRIVATE"
            ).toEntity()
        )

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 50L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = localMemoId,
                payloadJson = """{"content":"My diary entry","visibility":"PRIVATE","clientSyncKey":"$syncKey"}"""
            )
        )

        val result = engine.processPendingQueue()

        assertEquals(1, result.successCount)
        assertEquals(0, result.failedCount)
        // 核心断言：createMemo 绝对没有被重复调用（0 次重复 POST）
        assertEquals(0, fakeMemosApi.createMemoCallCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
        assertNull(fakeMemoDao.memos[localMemoId])
        assertNotNull(fakeMemoDao.memos["memos/remote_777"])
    }

    /**
     * 测试 5 (A2 遗留项 & P1: PrerequisiteWait 状态与凭据就绪唤醒验证):
     * 1. 当 Token 为空时，动作进入 PrerequisiteWait 留队等待；
     * 2. 不消耗 retryCount 预算，不转死信，hasRetryableErrors 为 false（WorkManager 零退避空转）；
     * 3. 远端 API 零请求；
     * 4. 凭据补全就绪后，再次触发队列能够正常出队并同步成功。
     */
    @Test
    fun testPrerequisiteWaitHoldsActionWithoutPenaltyWhenTokenIsBlank() = runTest {
        // 阶段 A: Vikunja Token 为空
        fakeTokenManager.vikunjaToken = ""

        val actionId = fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 60L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = "-6001",
                payloadJson = """{"title":"Waiting Task"}"""
            )
        )
        fakeTodoDao.insert(TodoItem(id = -6001L, title = "Waiting Task").toEntity())

        val result = engine.processPendingQueue()

        // 核心验证：
        // 1. 无重试性错误（WorkManager 不会陷入无限退避重试循环）
        assertFalse(result.hasRetryableErrors)
        assertEquals(1, result.prerequisiteWaitCount)
        assertEquals(0, result.failedCount)
        assertEquals(0, result.deadLetterCount)

        // 2. 动作安全留队，不消耗重试预算，不转死信
        val pending = fakePendingActionDao.getAllPendingActions()
        assertEquals(1, pending.size)
        val action = pending.first()
        assertEquals(actionId, action.actionId)
        assertEquals(0, action.retryCount)
        assertFalse(action.isDeadLetter)

        // 3. 远端 API 零调用
        assertEquals(0, fakeVikunjaApi.createTaskCallCount)
        assertEquals(0, fakeVikunjaApi.getTasksCallCount)

        // 阶段 B: 凭据就绪后被唤醒消费
        fakeTokenManager.vikunjaToken = "tk_valid_token_123"
        val drainResult = engine.processPendingQueue()
        assertEquals(1, drainResult.successCount)
        assertEquals(1, fakeVikunjaApi.createTaskCallCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
    }

    /**
     * 测试 6 (P1 Gate 1: TodoRepository 在无凭据公众模式下的纯本地单机保障):
     * 当 Token 为空时，TodoRepository 执行创建、切换、修改、删除均只操作本地 Room，
     * 绝对不发起任何远端 HTTP 请求，绝对不入队离线同步队列。
     */
    @Test
    fun testTodoRepositoryLocalModeWhenCredentialsMissing() = runTest {
        fakeTokenManager.vikunjaToken = ""

        val repo = TodoRepository(
            todoDao = fakeTodoDao,
            vikunjaApi = fakeVikunjaApi,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )

        val taskResult = repo.createTask(title = "Local Only Task")
        assertTrue(taskResult.isSuccess)
        val task = taskResult.getOrThrow()

        // 核心验证：
        // 1. 本地 Room 成功存储该任务
        assertNotNull(fakeTodoDao.getTodoById(task.id))
        // 2. 远端 API 零调用
        assertEquals(0, fakeVikunjaApi.createTaskCallCount)
        // 3. 同步队列零入队
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())

        // 切换完成状态
        val toggleResult = repo.toggleTaskDone(task)
        assertTrue(toggleResult.isSuccess)
        assertEquals(0, fakeVikunjaApi.updateTaskCallCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())

        // 删除任务
        val deleteResult = repo.deleteTask(task)
        assertTrue(deleteResult.isSuccess)
        assertEquals(0, fakeVikunjaApi.deleteTaskCallCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
    }

    /**
     * 测试 7 (凭据治理: AppConfig 零硬编码凭据校验):
     * 确保客户端发布包与代码中不包含任何内置可用凭据，全部凭据均通过 Hub 主账号独立签发保存。
     */
    @Test
    fun testAppConfigConstantsAreClean() {
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_VIKUNJA_TOKEN)
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_HALO_PAT)
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_VANBLOG_TOKEN)
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_GITHUB_PAT)
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_MEMOS_TOKEN)
        val aiKey = online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_AI_API_KEY
        assertTrue(aiKey.isEmpty() || aiKey.startsWith("sk-"))
        assertEquals("", online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_NOTICE_ADMIN_TOKEN)
    }

    /**
     * 测试 8 (AI 链路空 Key 本地阻断门禁):
     * 当 DeepSeek API Key 为空时，DeepSeekAiRepository 本地直接返回错误并友好提示，
     * 绝不发起任何远端 HTTP 请求。
     */
    @Test
    fun testDeepSeekAiRepositoryRejectsWhenApiKeyIsBlank() = runTest {
        var networkCallCount = 0
        val fakeDeepSeekApi = object : online.liukoushuiblog.hub.data.api.DeepSeekApiService {
            override suspend fun createChatCompletion(
                authHeader: String?,
                request: online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
            ): online.liukoushuiblog.hub.data.model.DeepSeekChatResponse {
                networkCallCount++
                throw IllegalStateException("Should not be called")
            }
        }

        fakeTokenManager.aiBaseUrl = "https://api.deepseek.com/v1/"
        fakeTokenManager.deepSeekApiKey = ""

        val aiRepo = online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository(
            apiService = fakeDeepSeekApi,
            tokenManager = fakeTokenManager,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        )

        val result = aiRepo.analyzeMemoToTodo("随手记：周五下午两点开会")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("请先前往「设置」配置您的 AI 访问密钥") == true)
        assertEquals(0, networkCallCount)
    }

    /**
     * 测试 9 (问题 60 修复验证):
     * 当 localEntity 为空时，TOGGLE_DONE 必须先从远端获取基准任务 DTO，
     * 绝不能以「待办事项」占位覆盖远端任务的真实标题和描述。
     */
    @Test
    fun testToggleDoneFetchesRemoteBaselineWhenLocalEntityIsNull() = runTest {
        val remoteTask = VikunjaTaskDto(
            id = 88L,
            title = "核心战略汇报",
            description = "需附带最新第三季度业务报表",
            done = false,
            priority = 3,
            dueDate = "2026-11-15T18:00:00Z"
        )
        fakeVikunjaApi.remoteTasks.add(remoteTask)
        assertNull(fakeTodoDao.getTodoById(88L))

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 1L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = "88",
                payloadJson = """{"done":true}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(1, result.successCount)
        assertEquals(0, result.failedCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)

        val updatedRemote = fakeVikunjaApi.remoteTasks.first { it.id == 88L }
        assertTrue(updatedRemote.done)
        assertEquals("核心战略汇报", updatedRemote.title)
        assertEquals("需附带最新第三季度业务报表", updatedRemote.description)
        assertEquals(3, updatedRemote.priority)
        assertEquals("2026-11-15T18:00:00Z", updatedRemote.dueDate)
    }

    /**
     * 测试 9b (问题 176 修复验证):
     * 即使本地 Room 已缓存旧快照行，TOGGLE_DONE 仍先读取远端最新基线再仅翻转 done，
     * 绝不把陈旧的本地标题/备注/优先级/截止时间覆盖到远端。
     */
    @Test
    fun testToggleDonePreservesRemoteEditsWhenLocalEntityIsStale() = runTest {
        val taskId = 89L
        fakeTodoDao.insert(
            TodoItem(
                id = taskId,
                title = "旧标题",
                description = "旧备注",
                priority = 1,
                dueDate = "2026-11-10T08:00:00Z",
                done = false
            ).toEntity()
        )
        fakeVikunjaApi.remoteTasks.add(
            VikunjaTaskDto(
                id = taskId,
                title = "远端已更新标题",
                description = "远端已更新备注",
                priority = 3,
                dueDate = "2026-11-20T12:00:00Z",
                done = false
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 19L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = taskId.toString(),
                payloadJson = """{"done":true}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(1, result.successCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)

        val remoteAfter = fakeVikunjaApi.remoteTasks.first { it.id == taskId }
        assertTrue(remoteAfter.done)
        assertEquals("远端已更新标题", remoteAfter.title)
        assertEquals("远端已更新备注", remoteAfter.description)
        assertEquals(3, remoteAfter.priority)
        assertEquals("2026-11-20T12:00:00Z", remoteAfter.dueDate)
    }

    /**
     * 测试 10 (问题 60 404 Drop 验证):
     * 当任务在远端已被物理删除 (404) 时，TOGGLE_DONE 判定为无效动作直接 Drop 出队。
     */
    @Test
    fun testToggleDoneDropsActionWhenRemoteTaskReturns404() = runTest {
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 2L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = "999",
                payloadJson = """{"done":true}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(0, result.successCount)
        assertEquals(0, result.failedCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)
    }

    /**
     * 测试 11 (Warning W2 修复验证):
     * 当本地便签实体不存在时，MEMO CREATE 动作返回 Drop，杜绝假成功。
     */
    @Test
    fun testMemoCreateDropsActionWhenLocalEntityMissing() = runTest {
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 3L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = "memos/missing_local_memo",
                payloadJson = """{"content":"测试"}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(0, result.successCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)
        assertEquals(0, fakeMemosApi.createMemoCallCount)
    }

    /**
     * 测试 12 (问题 59 修复验证):
     * 未配置凭据时创建的本地负数 ID 任务，在用户配置 Vikunja Token 并拉取时，
     * 自动领养入队为 CREATE 动作，绝不被孤儿清理机制误删。
     */
    @Test
    fun testAdoptUnmanagedLocalNegativeTasksIntoSyncQueue() = runTest {
        val todoRepo = TodoRepository(
            vikunjaApi = fakeVikunjaApi,
            todoDao = fakeTodoDao,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )

        // 模拟未登录状态下本地创建的负数任务
        val offlineTask = TodoItem(
            id = -101L,
            title = "离线无凭据下记录的私密待办",
            description = "重要灵感",
            done = false,
            priority = 2,
            dueDate = "2026-11-20T10:00:00Z",
            isUrgent = true
        ).toEntity()
        fakeTodoDao.insert(offlineTask)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)

        // 用户配置了 Vikunja Token
        fakeTokenManager.vikunjaToken = "user_vikunja_token"
        assertTrue(engine.hasVikunjaCredentials())

        // 触发迁移领养
        todoRepo.migrateLocalTasksToSyncQueue()

        val pendingActions = fakePendingActionDao.getAllPendingActions()
        assertEquals(1, pendingActions.size)
        val action = pendingActions.first()
        assertEquals("TODO", action.entityType)
        assertEquals("CREATE", action.actionType)
        assertEquals("-101", action.localEntityId)

        // 随后模拟远端处于离线重试状态，列表同步执行时孤儿清理机制绝不删除它
        fakeVikunjaApi.createTaskFailure = IOException("Network down")
        todoRepo.fetchAllTasksFromVikunja()
        val localEntitiesOffline = fakeTodoDao.getAllTodos()
        assertTrue("离线未同步完成前，孤儿清理机制严禁删除该临时负数行", localEntitiesOffline.any { it.id == -101L })

        // 随后网络恢复，建单成功，临时负数行被成功晋升为正式远端正数行
        fakeVikunjaApi.createTaskFailure = null
        todoRepo.fetchAllTasksFromVikunja()
        val localEntitiesOnline = fakeTodoDao.getAllTodos()
        assertTrue("建单成功后应由正式正数行承接", localEntitiesOnline.any { it.title == "离线无凭据下记录的私密待办" && it.id > 0 })
    }

    /**
     * 测试 13 (反馈离线队列同步消费验证):
     * 当 pending_actions 队列存在 entityType="FEEDBACK" 动作时，
     * 引擎调用 feedbackApi 提交；成功时出队，网络异常时保留在队列中等待重试。
     */
    @Test
    fun testProcessFeedbackActionInSyncQueue() = runTest {
        val payload = """{"type":"bug","severity":"medium","title":"离线同步测试反馈","content":"详细描述内容大于十个字"}"""
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 101L,
                entityType = "FEEDBACK",
                actionType = "CREATE",
                localEntityId = "client-uuid-101",
                payloadJson = payload
            )
        )

        // 1. 网络异常场景：返回 TransientRetry，动作保留在队列中，不扣减重试次数
        fakeFeedbackApi.shouldFailWithNetwork = true
        val retryResult = engine.processPendingQueue()
        assertEquals(0, retryResult.successCount)
        assertEquals(1, fakePendingActionDao.getAllPendingActions().size)

        // 2. 网络恢复场景：成功同步，返回 Success，动作安全出队
        fakeFeedbackApi.shouldFailWithNetwork = false
        val successResult = engine.processPendingQueue()
        assertEquals(1, successResult.successCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)
    }

    /**
     * 测试 14 (反馈创建前置对账验证 - W4 修复):
     * 当队列中的 FEEDBACK 动作重试时，若远端已存在相同 clientSyncKey 的反馈，
     * 前置对账命中，判定成功并出队，绝不发起重复提交。
     */
    @Test
    fun testProcessFeedbackActionReconciliationAvoidsDuplicate() = runTest {
        val syncKey = "test-sync-key-12345"
        val payload = """{"type":"bug","severity":"medium","title":"对账测试","content":"详细描述内容大于十个字","clientSyncKey":"$syncKey"}"""
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 102L,
                entityType = "FEEDBACK",
                actionType = "CREATE",
                localEntityId = "client-uuid-102",
                payloadJson = payload
            )
        )

        fakeFeedbackApi.existingItems.add(
            FeedbackItem(
                id = "memos/already-created",
                createdAt = "2026-11-10T10:00:00Z",
                updatedAt = "2026-11-10T10:00:00Z",
                type = "bug",
                severity = "medium",
                title = "对账测试",
                content = "详细描述内容大于十个字",
                status = "open",
                url = "https://memos.example.com/m/already-created",
                clientSyncKey = syncKey
            )
        )

        val beforeSubmitCount = fakeFeedbackApi.submitCount
        val result = engine.processPendingQueue()

        assertEquals(1, result.successCount)
        assertEquals(0, fakePendingActionDao.getAllPendingActions().size)
        assertEquals(beforeSubmitCount, fakeFeedbackApi.submitCount)
    }

    /**
     * 测试 14b (§5 补充覆盖):
     * 当 feedbackApi Provider 返回 null（例如服务端未配置或未注入）时，
     * 引擎应返回 TransientRetry，保留动作在队列中且不扣减 retryCount。
     */
    @Test
    fun testProcessFeedbackActionReturnsTransientRetryWhenFeedbackApiNull() = runTest {
        val engineWithNullFeedbackApi = OfflineSyncEngine(
            pendingActionDao = fakePendingActionDao,
            todoDao = fakeTodoDao,
            memoDao = fakeMemoDao,
            vikunjaApi = fakeVikunjaApi,
            memosApi = fakeMemosApi,
            tokenManager = fakeTokenManager,
            todoAlarmScheduler = fakeAlarmScheduler,
            feedbackApi = null,
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 103L,
                entityType = "FEEDBACK",
                actionType = "CREATE",
                localEntityId = "client-uuid-103",
                payloadJson = """{"type":"bug","severity":"medium","title":"空Provider测试","content":"详细描述内容大于十个字"}"""
            )
        )

        val result = engineWithNullFeedbackApi.processPendingQueue()
        val remaining = fakePendingActionDao.getAllPendingActions()

        assertEquals(0, result.successCount)
        assertEquals(1, remaining.size)
        assertEquals(0, remaining.first().retryCount)
    }

    /**
     * 测试 14c (2026-11-17 W1 / 问题112):
     * 同批消费 [TODO CREATE(-501), TODO DELETE(-501)] 后，不仅远端完成创建与删除，
     * 本地由 CREATE 写入的正数远端待办行也必须被 DELETE 清除，绝不残留幽灵任务。
     */
    @Test
    fun testSameBatchCreateAndDeleteRemovesPromotedTodoFromLocalDao() = runTest {
        val localTempId = -501L
        val syncKey = "create-then-delete-sync-key"
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 104L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = localTempId.toString(),
                payloadJson = """{"title":"Temp Task","clientSyncKey":"$syncKey","projectId":1}"""
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 105L,
                entityType = "TODO",
                actionType = "DELETE",
                localEntityId = localTempId.toString()
            )
        )

        val result = engine.processPendingQueue()

        assertEquals(2, result.successCount)
        assertEquals(1, fakeVikunjaApi.createTaskCallCount)
        assertEquals(1, fakeVikunjaApi.deleteTaskCallCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
        assertTrue("Local promoted todo row must be removed after same-batch DELETE", fakeTodoDao.todos.isEmpty())
    }

    /**
     * 测试 14d (2026-11-17 W2 / 问题82 复开):
     * FEEDBACK 对账 GET 抛异常时必须 fail-safe 返回 TransientRetry 并保留动作，严禁放行 POST submitFeedback。
     */
    @Test
    fun testProcessFeedbackActionReconciliationGetFailureReturnsTransientRetryWithoutPosting() = runTest {
        val payload = """{"type":"bug","severity":"medium","title":"对账异常不重投","content":"详细描述内容大于十个字","clientSyncKey":"sync-get-fail-1"}"""
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 106L,
                entityType = "FEEDBACK",
                actionType = "CREATE",
                localEntityId = "client-uuid-106",
                payloadJson = payload
            )
        )

        fakeFeedbackApi.shouldFailReconciliationGet = true
        val result = engine.processPendingQueue()

        assertEquals(0, fakeFeedbackApi.submitCount)
        assertEquals(0, result.successCount)
        assertTrue(result.hasRetryableErrors)
        assertEquals(1, fakePendingActionDao.getAllPendingActions().size)
    }

    /**
     * 测试 14e (2026-11-17 W2 / 问题82 分页窗覆盖):
     * 当目标 clientSyncKey 位于第 2 页游标分页结果中时，对账能继续翻页命中并跳过 POST。
     */
    @Test
    fun testProcessFeedbackActionReconciliationPaginatesBeyondFirstPage() = runTest {
        val syncKey = "paginated-sync-key-99"
        val payload = """{"type":"bug","severity":"medium","title":"跨页对账","content":"详细描述内容大于十个字","clientSyncKey":"$syncKey"}"""
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 107L,
                entityType = "FEEDBACK",
                actionType = "CREATE",
                localEntityId = "client-uuid-107",
                payloadJson = payload
            )
        )

        val page1Item = FeedbackItem(
            id = "memos/other-1", createdAt = "2026-11-10T10:00:00Z", updatedAt = "2026-11-10T10:00:00Z",
            type = "bug", severity = "low", title = "Other", content = "Other body text", status = "open", url = "https://example.com/1",
            clientSyncKey = "other-key"
        )
        val page2Item = page1Item.copy(id = "memos/matched-page2", clientSyncKey = syncKey)

        fakeFeedbackApi.pagedResponses[null] = FeedbackListResponse(
            code = 0,
            count = 1,
            nextCursor = "cursor-page-2",
            items = listOf(page1Item)
        )
        fakeFeedbackApi.pagedResponses["cursor-page-2"] = FeedbackListResponse(
            code = 0,
            count = 1,
            nextCursor = null,
            items = listOf(page2Item)
        )

        val result = engine.processPendingQueue()

        assertEquals(1, result.successCount)
        assertEquals(0, fakeFeedbackApi.submitCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
    }

    /**
     * 测试 14f (2026-11-17 N2 / 问题114):
     * 清理死信队列时，同步回收已死信 MEMO 动作关联的离线暂存图片文件，防止 filesDir 无限增长。
     */
    @Test
    fun testClearAllDeadLettersDeletesMemoTempFiles() = runTest {
        val tempImg = java.io.File.createTempFile("dead_letter_img_", ".jpg")
        tempImg.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(tempImg.exists())

        val escapedPath = tempImg.absolutePath.replace("\\", "\\\\")
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 108L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = "memos/local_dead_1",
                payloadJson = """{"tempFilesToDelete":["$escapedPath"]}""",
                isDeadLetter = true,
                lastError = "Simulated permanent failure"
            )
        )

        engine.clearAllDeadLetters()

        assertTrue(fakePendingActionDao.getAllDeadLetterActions().isEmpty())
        assertFalse("Temp image referenced by cleared dead-letter MEMO must be deleted", tempImg.exists())
    }

    /**
     * 测试 15 (待办 1 验证 / Warning W4 / 问题 73):
     * 瞬态重试计数跨进程生命周期持久化与死信兜底触发:
     * 1. 发生瞬态网络异常后，重试计数被固化写入 lastError 中；
     * 2. 重建 OfflineSyncEngine 模拟手机重启/后台被杀，引擎能正确从 lastError 恢复重试计数值；
     * 3. 超过 7 天兜底窗口且累计瞬态重试 >= 3 次时，安全触发转入死信队列，绝不无限隐蔽重试。
     */
    @Test
    fun testTransientRetryCountPersistsAcrossEngineRecreationsAndTriggersDeadLetter() = runTest {
        val syncKey = "transient-persist-key-1"
        val localTempId = -3001L
        fakeTodoDao.insert(TodoItem(id = localTempId, title = "Transient Persist Task").toEntity())

        val actionId = fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 150L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = localTempId.toString(),
                payloadJson = """{"title":"Transient Persist Task","clientSyncKey":"$syncKey","projectId":1}""",
                createdAt = System.currentTimeMillis() - (8L * 24 * 3600 * 1000L) // 8 天前创建的老动作
            )
        )

        // 模拟网络异常
        fakeVikunjaApi.getTasksFailure = IOException("Connection reset by peer")

        // 第 1 次重试
        engine.processPendingQueue()
        val actionAfterFirst = fakePendingActionDao.actions.first { it.actionId == actionId }
        assertEquals(1, actionAfterFirst.transientRetryCount)
        assertTrue(actionAfterFirst.lastError?.contains("Connection reset by peer") == true)

        // 第 2 次重试
        engine.processPendingQueue()
        val actionAfterSecond = fakePendingActionDao.actions.first { it.actionId == actionId }
        assertEquals(2, actionAfterSecond.transientRetryCount)
        assertEquals(0, actionAfterSecond.retryCount)

        // 核心验证点：重建 OfflineSyncEngine 模拟设备重启/进程强杀，其内存 transientRetryCounts 为空
        val newEngine = OfflineSyncEngine(
            pendingActionDao = fakePendingActionDao,
            todoDao = fakeTodoDao,
            memoDao = fakeMemoDao,
            vikunjaApi = fakeVikunjaApi,
            memosApi = fakeMemosApi,
            tokenManager = fakeTokenManager,
            todoAlarmScheduler = fakeAlarmScheduler,
            feedbackApi = { fakeFeedbackApi },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )

        // 第 3 次重试：newEngine 从独立 transientRetryCount 列恢复计数 2，并累加至 3
        // 此时满足 actionAge > 7d 且 transientCount >= 3，必须自动打入死信并保留首次错误历史与 deadLetterReason
        val thirdResult = newEngine.processPendingQueue()

        assertEquals(1, thirdResult.deadLetterCount)
        val deadLetters = fakePendingActionDao.getAllDeadLetterActions()
        assertEquals(1, deadLetters.size)
        val deadLetter = deadLetters.first()
        assertEquals(actionId, deadLetter.actionId)
        assertTrue(deadLetter.isDeadLetter)
        assertTrue("deadLetterReason 应包含超过7天且连续重试3次的死信原因", deadLetter.deadLetterReason?.contains("超过 7 天且连续重试 3 次") == true)
        assertTrue("lastError 应保留首次失败现场", deadLetter.lastError?.contains("Connection reset by peer") == true)
        assertTrue("lastError 应追加死信触发原因", deadLetter.lastError?.contains("超过 7 天且连续重试 3 次") == true)
    }

    /**
     * 测试 16 (待办 2 验证 / Warning W5 / 问题 74):
     * 日记离线多附件上传幂等复用与防孤儿文件:
     * 1. 首次同步上传了离线附件，但在后续 createMemo 时遇到网络中断；
     * 2. 已上传附件被持久化记录到 payload 中；
     * 3. 下一轮重试时，直接复用已上传的资源，绝不重复调用 uploadAttachment 造成服务端孤儿堆积。
     */
    @Test
    fun testMemoAttachmentUploadIdempotentReusePreventsDuplicateUploads() = runTest {
        val tempImg1 = java.io.File.createTempFile("memo_test_img1", ".jpg")
        val tempImg2 = java.io.File.createTempFile("memo_test_img2", ".jpg")
        tempImg1.writeBytes(byteArrayOf(1, 2, 3, 4))
        tempImg2.writeBytes(byteArrayOf(5, 6, 7, 8))

        val localMemoId = "memos/local_attach_123"
        val att1 = MemoAttachmentDto(filename = "img1.jpg", externalLink = "file://${tempImg1.absolutePath}")
        val att2 = MemoAttachmentDto(filename = "img2.jpg", externalLink = "file://${tempImg2.absolutePath}")

        fakeMemoDao.insertMemo(
            MemoDto(
                name = localMemoId,
                content = "Multi-attachment diary",
                visibility = "PRIVATE",
                attachments = listOf(att1, att2)
            ).toEntity()
        )

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 160L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = localMemoId,
                payloadJson = """{"clientSyncKey":"memo-attach-key-1"}"""
            )
        )

        // 模拟附件上传成功，但在调用 createMemo 时抛出网络超时异常
        fakeMemosApi.createMemoFailure = IOException("Connection timed out while creating memo")

        val firstResult = engine.processPendingQueue()
        assertTrue(firstResult.hasRetryableErrors)
        // 验证两个附件首次已完成上传
        assertEquals(2, fakeMemosApi.uploadAttachmentCallCount)

        // 验证 payloadJson 中已记录了已上传附件状态
        val actionInQueue = fakePendingActionDao.actions.first { it.actionId == 160L }
        assertTrue(actionInQueue.payloadJson.contains("alreadyUploadedAttachments"))
        assertTrue(actionInQueue.payloadJson.contains("tempFilesToDelete"))

        // 模拟网络恢复，启动第二轮重试
        fakeMemosApi.createMemoFailure = null
        val secondResult = engine.processPendingQueue()

        assertEquals(1, secondResult.successCount)
        // 核心验证：uploadAttachment 绝对没有被重复调用（仍保持为 2，没有变成 4！）
        assertEquals(2, fakeMemosApi.uploadAttachmentCallCount)
        assertEquals(2, fakeMemosApi.createMemoCallCount) // 第一次失败 + 第二次成功
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())

        // 验证本地临时文件在成功落库后被妥善清理
        assertFalse(tempImg1.exists())
        assertFalse(tempImg2.exists())
    }

    /**
     * 测试 17 (待办 3 验证 / 问题 75):
     * Memos 远端刷新快照与离线队列写入互斥与保护:
     * 1. 刚刚同步成功的日记受 30 秒保护窗口保护，不被服务端稍旧的全局快照清空冲掉；
     * 2. 本地处于待删除 (DELETE) 状态的日记，在下拉刷新拉到旧快照时被自动过滤，绝不在界面死灰复燃。
     */
    @Test
    fun testMemosRefreshPreservesRecentlySyncedMemosAndFiltersPendingDeletes() = runTest {
        val repo = online.liukoushuiblog.hub.data.repository.MemosRepository(
            apiService = fakeMemosApi,
            memoDao = fakeMemoDao,
            tokenManager = fakeTokenManager,
            syncEngine = engine
        )

        // 1. 同步一条新日记，获得 remote_1
        fakeMemoDao.insertMemo(MemoDto(name = "memos/local_new_1", content = "Fresh memo").toEntity())
        fakePendingActionDao.insertAction(
            PendingActionEntity(actionId = 171L, entityType = "MEMO", actionType = "CREATE", localEntityId = "memos/local_new_1")
        )
        engine.processPendingQueue()

        // 验证已生成并保护
        val syncedMemo = fakeMemoDao.memos["memos/remote_1"]
        assertNotNull(syncedMemo)
        assertTrue(engine.getRecentlySyncedMemoNames().contains("memos/remote_1"))

        // 2. 本地队列中存在删除旧日记 (memos/remote_deleted_9) 的待办动作
        fakePendingActionDao.insertAction(
            PendingActionEntity(actionId = 172L, entityType = "MEMO", actionType = "DELETE", localEntityId = "memos/remote_deleted_9")
        )

        // 3. 模拟服务端返回的全局快照（服务端尚未包含最新的 memos/remote_1，且仍包含已被本地删除的 memos/remote_deleted_9）
        fakeMemosApi.remoteMemos.clear()
        fakeMemosApi.remoteMemos.add(MemoDto(name = "memos/remote_deleted_9", content = "Zombie memo"))
        fakeMemosApi.remoteMemos.add(MemoDto(name = "memos/remote_existing_8", content = "Normal memo"))

        // 4. 触发 refreshMemos
        val refreshResult = repo.refreshMemos()
        assertTrue(refreshResult.isSuccess)

        // 核心验证点 A: 刚同步成功的 memos/remote_1 受到保护，未被陈旧快照清空！
        assertNotNull("刚同步成功的日记必须保留在数据库中", fakeMemoDao.memos["memos/remote_1"])

        // 核心验证点 B: 处于待删除队列的 memos/remote_deleted_9 绝不被旧快照重新插回数据库！
        assertNull("待删除队列中的日记严禁被旧快照死灰复燃", fakeMemoDao.memos["memos/remote_deleted_9"])

        // 普通快照条目正常存在
        assertNotNull(fakeMemoDao.memos["memos/remote_existing_8"])
    }

    /**
     * 测试 18 (待办 4 验证 / 问题 76):
     * 待办本地创建负数行与离线队列入队的事务原子性与孤儿保护:
     * 1. createTask 在网络不可用时，原子写入本地负数行与 CREATE pending_action；
     * 2. 负数行从落库第一微秒起就拥有队列强引用，在孤儿清理扫描时受到百分之百保护；
     * 3. 网络恢复后，临时负数行原子晋升为正数行并出队。
     */
    @Test
    fun testTodoCreateTaskInsertsNegativeRowAndPendingActionAtomically() = runTest {
        val repo = TodoRepository(
            vikunjaApi = fakeVikunjaApi,
            todoDao = fakeTodoDao,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )

        // 模拟网络故障
        fakeVikunjaApi.createTaskFailure = IOException("Offline network simulated")

        val taskResult = repo.createTask(title = "Atomic Offline Task", description = "Draft note")
        assertTrue(taskResult.isSuccess)
        val localTask = taskResult.getOrThrow()
        val tempId = localTask.id
        assertTrue("离线创建的任务 ID 必须为负数", tempId < 0)

        // 核心验证点 1: 本地负数行与 pending_actions 队列原子双写入
        assertNotNull("本地数据库必须存有该临时负数行", fakeTodoDao.getTodoById(tempId))
        val pendingList = fakePendingActionDao.getAllPendingActions()
        assertEquals(1, pendingList.size)
        val action = pendingList.first()
        assertEquals("TODO", action.entityType)
        assertEquals("CREATE", action.actionType)
        assertEquals(tempId.toString(), action.localEntityId)

        // 核心验证点 2: 负数行被 allReferencedTodoIds 严格索引，孤儿清理绝对无法误删它
        val referencedIds = engine.getAllReferencedTodoIds()
        assertTrue(referencedIds.contains(tempId))

        // 执行一次全量网络拉取与孤儿清理
        repo.fetchAllTasksFromVikunja()
        assertNotNull("孤儿清理机制绝不能误删已入队保护的负数临时任务", fakeTodoDao.getTodoById(tempId))

        // 核心验证点 3: 网络恢复后，正常执行队列消化，负数行被原子替换为远端正数行
        fakeVikunjaApi.createTaskFailure = null
        val syncResult = engine.processPendingQueue()
        assertEquals(1, syncResult.successCount)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())

        assertNull("临时负数行已被安全清除", fakeTodoDao.getTodoById(tempId))
        val allTodos = fakeTodoDao.getAllTodos()
        assertTrue("临时行已升级为正式正数行", allTodos.any { it.title == "Atomic Offline Task" && it.id > 0 })
    }

    @Test
    fun `19_updateTask with displayDescription preserves hidden sync tag across edits`() = runTest {
        val repo = TodoRepository(
            vikunjaApi = fakeVikunjaApi,
            todoDao = fakeTodoDao,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )

        val createdResult = repo.createTask(title = "高电压考试", description = "")
        assertTrue(createdResult.isSuccess)
        val created = createdResult.getOrThrow()

        assertTrue("远端存储必须保留同步对账标记", created.description.contains("<!--sync:"))
        assertEquals("无用户备注时展示属性必须返回空串", "", created.displayDescription)

        val syncTagMatch = Regex("""<!--sync:[a-zA-Z0-9_-]+-->""").find(created.description)?.value
        assertNotNull(syncTagMatch)

        // 模拟用户在编辑框（初始值为 created.displayDescription）中输入新备注并保存
        val editedResult = repo.updateTask(
            task = created,
            title = "高电压考试",
            description = "带计算器和准考证"
        )
        assertTrue(editedResult.isSuccess)
        val edited = editedResult.getOrThrow()
        assertEquals("带计算器和准考证", edited.displayDescription)
        assertTrue("编辑后必须保留原始同步标记", edited.description.contains(syncTagMatch!!))

        // 模拟用户再次清空备注保存
        val clearedResult = repo.updateTask(
            task = edited,
            title = "高电压考试",
            description = ""
        )
        assertTrue(clearedResult.isSuccess)
        val cleared = clearedResult.getOrThrow()
        assertEquals("", cleared.displayDescription)
        assertEquals(syncTagMatch, cleared.description)
    }

    @Test
    fun `testUpdateDetailNormalizesDueDateToUtcAndPreservesSyncTag`() = runTest {
        val taskId = 5050L
        val rawDesc = "原备注\n<!--sync:task-sync-w9-->"
        fakeVikunjaApi.remoteTasks.add(
            VikunjaTaskDto(
                id = taskId,
                title = "旧标题",
                description = rawDesc,
                dueDate = "2026-11-15T10:00:00Z",
                priority = 1,
                done = false
            )
        )
        fakeTodoDao.insert(
            TodoItem(
                id = taskId,
                title = "旧标题",
                description = rawDesc,
                dueDate = "2026-11-15T10:00:00Z",
                priority = 1,
                done = false
            ).toEntity()
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                entityType = "TODO",
                actionType = "UPDATE_DETAIL",
                localEntityId = taskId.toString(),
                payloadJson = """{"title":"新标题","description":"新备注","priority":3,"dueDate":"2026-11-20T18:00:00+08:00","done":false}"""
            )
        )

        engine.processPendingQueue()

        val savedRemote = fakeVikunjaApi.remoteTasks.first { it.id == taskId }
        assertEquals("2026-11-20T10:00:00Z", savedRemote.dueDate)
        assertEquals("新备注\n<!--sync:task-sync-w9-->", savedRemote.description)
        val savedLocal = fakeTodoDao.getTodoById(taskId)
        assertNotNull(savedLocal)
        assertEquals("2026-11-20T10:00:00Z", savedLocal!!.dueDate)
        assertEquals("新备注", savedLocal.toDomain().displayDescription)
    }

    @Test
    fun testRetryDeadLetterResetsAgeBaselinePreventingImmediateReDeadLetterAfter3TransientFailures() = runTest {
        val tenDaysAgo = System.currentTimeMillis() - (10L * 24 * 3600 * 1000L)
        val taskId = 301L
        fakeTodoDao.insert(TodoItem(id = taskId, title = "超7天死信重放").toEntity())
        fakeVikunjaApi.remoteTasks.add(VikunjaTaskDto(id = taskId, title = "超7天死信重放"))
        val actionId = fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 501L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = taskId.toString(),
                payloadJson = """{"done":true}""",
                createdAt = tenDaysAgo,
                isDeadLetter = true,
                lastError = "超过 7 天"
            )
        )

        engine.retryDeadLetter(actionId)
        val afterReset = fakePendingActionDao.actions.first { it.actionId == actionId }
        assertFalse(afterReset.isDeadLetter)
        assertTrue("retryDeadLetter 必须刷新计时基线", afterReset.createdAt > tenDaysAgo)

        fakeVikunjaApi.updateTaskFailure = IOException("Transient network error")
        repeat(3) {
            val res = engine.processPendingQueue()
            assertEquals(0, res.deadLetterCount)
            assertTrue(res.hasRetryableErrors)
        }
        val stillPending = fakePendingActionDao.getAllPendingActions()
        assertEquals("重试后前 3 次瞬态失败绝不应立即打回死信", 1, stillPending.size)
        assertTrue(fakePendingActionDao.getAllDeadLetterActions().isEmpty())
    }

    @Test
    fun testMemoSameFilenameDifferentAttachmentsBothUploadInsteadOfIncorrectReuse() = runTest {
        val dirA = kotlin.io.path.createTempDirectory("memo_dup_a").toFile()
        val dirB = kotlin.io.path.createTempDirectory("memo_dup_b").toFile()
        val fileA = java.io.File(dirA, "image.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val fileB = java.io.File(dirB, "image.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val localMemoId = "memos/local_same_filename_1"
        fakeMemoDao.insertMemo(
            MemoDto(
                name = localMemoId,
                content = "Two different image.jpg photos",
                visibility = "PRIVATE",
                attachments = listOf(
                    MemoAttachmentDto(filename = "image.jpg", externalLink = "file://${fileA.absolutePath}"),
                    MemoAttachmentDto(filename = "image.jpg", externalLink = "file://${fileB.absolutePath}")
                )
            ).toEntity()
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 502L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = localMemoId,
                payloadJson = """{"clientSyncKey":"same-name-key"}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(1, result.successCount)
        assertEquals("两张同名不同图的附件必须各上传 1 次（共 2 次），不能误复用", 2, fakeMemosApi.uploadAttachmentCallCount)
        assertTrue(fileA.exists().not())
        assertTrue(fileB.exists().not())
        dirA.deleteRecursively()
        dirB.deleteRecursively()
    }

    @Test
    fun testTransientRetryCountAndErrorHistorySurviveInterleavedPermanentFailureAndRestart() = runTest {
        val localTempId = -3099L
        fakeTodoDao.insert(TodoItem(id = localTempId, title = "Interleaved Error Task").toEntity())
        val actionId = fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 509L,
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = localTempId.toString(),
                payloadJson = """{"title":"Interleaved Error Task","clientSyncKey":"interleave-key","projectId":1}"""
            )
        )

        // 1. 先经历 2 次瞬态网络超时
        fakeVikunjaApi.getTasksFailure = IOException("First transient DNS timeout")
        engine.processPendingQueue()
        engine.processPendingQueue()

        // 2. 随后经历 1 次永久客户端错误 422（不得覆盖 transientRetryCount，也不得抹除首次瞬态失败现场）
        fakeVikunjaApi.getTasksFailure = null
        val body = """{"message":"Unprocessable Payload"}""".toResponseBody("application/json".toMediaTypeOrNull())
        fakeVikunjaApi.createTaskFailure = HttpException(Response.error<Any>(422, body))
        engine.processPendingQueue()

        val midState = fakePendingActionDao.actions.first { it.actionId == actionId }
        assertEquals(2, midState.transientRetryCount)
        assertEquals(1, midState.retryCount)
        assertTrue("永久失败不得抹除首次瞬态原因", midState.lastError?.contains("First transient DNS timeout") == true)
        assertTrue("应追加 422 错误详情", midState.lastError?.contains("422") == true)

        // 3. 模拟进程重启后再次遭遇瞬态故障，transientRetryCount 必须从 2 续增到 3，而非归零重置
        fakeVikunjaApi.createTaskFailure = null
        fakeVikunjaApi.getTasksFailure = IOException("Post-restart transient reset")
        val restartedEngine = OfflineSyncEngine(
            pendingActionDao = fakePendingActionDao,
            todoDao = fakeTodoDao,
            memoDao = fakeMemoDao,
            vikunjaApi = fakeVikunjaApi,
            memosApi = fakeMemosApi,
            tokenManager = fakeTokenManager,
            todoAlarmScheduler = fakeAlarmScheduler,
            feedbackApi = { fakeFeedbackApi },
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        )
        restartedEngine.processPendingQueue()

        val afterRestart = fakePendingActionDao.actions.first { it.actionId == actionId }
        assertEquals(3, afterRestart.transientRetryCount)
        assertEquals(1, afterRestart.retryCount)
        assertTrue(afterRestart.lastError?.contains("First transient DNS timeout") == true)
        assertTrue(afterRestart.lastError?.contains("Post-restart transient reset") == true)

        // 4. 再连续 7 次 422 触发死信：deadLetterReason 记录终端原因，lastError 保留首次现场与历史链路
        fakeVikunjaApi.getTasksFailure = null
        fakeVikunjaApi.createTaskFailure = HttpException(Response.error<Any>(422, body))
        repeat(7) {
            restartedEngine.processPendingQueue()
        }
        val dead = fakePendingActionDao.getAllDeadLetterActions().single { it.actionId == actionId }
        assertTrue(dead.isDeadLetter)
        assertTrue(dead.deadLetterReason?.contains("422") == true)
        assertTrue(dead.lastError?.contains("First transient DNS timeout") == true)

        // 5. 手动重试死信后，瞬态计数与死信原因必须同步清零
        restartedEngine.retryDeadLetter(actionId)
        val resetAction = fakePendingActionDao.actions.single { it.actionId == actionId }
        assertEquals(0, resetAction.transientRetryCount)
        assertEquals(0, resetAction.retryCount)
        assertEquals(null, resetAction.deadLetterReason)
        assertEquals(null, resetAction.lastError)
    }

    // =========================================================================
    // 手写 Fake 组件（无 Mockito 运行时依赖，完全遵循 Kotlin 协程与确定性内存模型）
    // =========================================================================

    class FakePendingActionDao : PendingActionDao {
        val actions = mutableListOf<PendingActionEntity>()
        private var idCounter = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> =
            flowOf(actions.filter { !it.isDeadLetter })

        override suspend fun getAllPendingActions(): List<PendingActionEntity> =
            actions.filter { !it.isDeadLetter }

        override fun getPendingCountFlow(): Flow<Int> =
            flowOf(actions.count { !it.isDeadLetter })

        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> =
            flowOf(actions.filter { it.isDeadLetter })

        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> =
            actions.filter { it.isDeadLetter }

        override fun getDeadLetterCountFlow(): Flow<Int> =
            flowOf(actions.count { it.isDeadLetter })

        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId == 0L) idCounter++ else action.actionId
            val item = action.copy(actionId = id)
            actions.removeAll { it.actionId == id }
            actions.add(item)
            return id
        }

        override suspend fun deleteActionById(actionId: Long) {
            actions.removeAll { it.actionId == actionId }
        }

        override suspend fun updateRetry(actionId: Long, error: String?) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(retryCount = old.retryCount + 1, lastError = error)
            }
        }

        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(transientRetryCount = transientRetryCount, lastError = error)
            }
        }

        override suspend fun updateLastError(actionId: Long, error: String?) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(lastError = error)
            }
        }

        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(isDeadLetter = true, lastError = error, deadLetterReason = reason)
            }
        }

        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(
                    isDeadLetter = false,
                    retryCount = 0,
                    transientRetryCount = 0,
                    lastError = null,
                    deadLetterReason = null,
                    createdAt = resetCreatedAt
                )
            }
        }

        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {
            for (i in actions.indices) {
                if (actions[i].isDeadLetter) {
                    actions[i] = actions[i].copy(
                        isDeadLetter = false,
                        retryCount = 0,
                        transientRetryCount = 0,
                        lastError = null,
                        deadLetterReason = null,
                        createdAt = resetCreatedAt
                    )
                }
            }
        }

        override suspend fun clearAllDeadLetters() {
            actions.removeAll { it.isDeadLetter }
        }

        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) {
                val old = actions[idx]
                actions[idx] = old.copy(payloadJson = payloadJson)
            }
        }

        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> {
            return actions.filter { it.entityType == entityType && !it.isDeadLetter }
        }

        override suspend fun getDeadLetterTodoIds(): List<String> {
            return actions.filter { it.entityType == "TODO" && it.isDeadLetter }.map { it.localEntityId }
        }

        override suspend fun getAllReferencedTodoIds(): List<String> {
            return actions.filter { it.entityType == "TODO" }.map { it.localEntityId }.distinct()
        }

        override suspend fun getReferencedDeleteMemoIds(): List<String> {
            return actions.filter { it.entityType == "MEMO" && it.actionType == "DELETE" && !it.isDeadLetter }.map { it.localEntityId }.distinct()
        }

        override suspend fun remapTodoEntityId(oldId: String, newId: String) {
            for (i in actions.indices) {
                if (actions[i].entityType == "TODO" && actions[i].localEntityId == oldId) {
                    actions[i] = actions[i].copy(localEntityId = newId)
                }
            }
        }

        override suspend fun remapMemoEntityId(oldId: String, newId: String) {
            for (i in actions.indices) {
                if (actions[i].entityType == "MEMO" && actions[i].localEntityId == oldId) {
                    actions[i] = actions[i].copy(localEntityId = newId)
                }
            }
        }
    }

    class FakeTodoDao(var pendingActionDao: PendingActionDao? = null) : TodoDao {
        val todos = mutableMapOf<Long, TodoEntity>()

        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(todos.values.toList())
        override suspend fun getAllTodos(): List<TodoEntity> = todos.values.toList()
        override suspend fun getActiveTodos(): List<TodoEntity> = todos.values.filter { !it.done }.take(10)
        override suspend fun countAllTodos(): Int = todos.size
        override suspend fun countActiveTodos(): Int = todos.values.count { !it.done }

        override suspend fun insertAll(todos: List<TodoEntity>) {
            todos.forEach { this.todos[it.id] = it }
        }

        override suspend fun insert(todo: TodoEntity) {
            todos[todo.id] = todo
        }

        override suspend fun insertPendingAction(action: PendingActionEntity): Long {
            return pendingActionDao?.insertAction(action) ?: 0L
        }

        override suspend fun deletePendingActionById(actionId: Long) {
            pendingActionDao?.deleteActionById(actionId)
        }

        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {
            pendingActionDao?.remapTodoEntityId(oldId, newId)
        }

        override suspend fun getTodoById(id: Long): TodoEntity? = todos[id]

        override suspend fun deleteById(id: Long) {
            todos.remove(id)
        }

        override suspend fun deleteByIds(ids: List<Long>) {
            ids.forEach { todos.remove(it) }
        }

        override suspend fun searchTodos(query: String): List<TodoEntity> {
            return todos.values.filter { it.title.contains(query) || it.description.contains(query) }
        }

        override suspend fun clearAll() {
            todos.clear()
        }
    }

    class FakeMemoDao : MemoDao {
        val memos = mutableMapOf<String, MemoEntity>()

        override fun getAllMemos(): Flow<List<MemoEntity>> = flowOf(memos.values.toList())

        override suspend fun insertMemos(memos: List<MemoEntity>) {
            memos.forEach { this.memos[it.name] = it }
        }

        override suspend fun insertMemo(memo: MemoEntity) {
            memos[memo.name] = memo
        }

        override suspend fun deleteByName(name: String) {
            memos.remove(name)
        }

        override suspend fun clearRemoteMemos() {
            memos.entries.removeAll { !it.key.startsWith("memos/local_") }
        }

        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {
            memos.entries.removeAll { !it.key.startsWith("memos/local_") && it.key !in preservedNames }
        }

        override suspend fun getLocalMemos(): List<MemoEntity> =
            memos.values.filter { it.name.startsWith("memos/local_") }

        override suspend fun searchMemos(query: String): List<MemoEntity> =
            memos.values.filter { it.content.contains(query) }

        override suspend fun clearAll() {
            memos.clear()
        }
    }

    class FakeVikunjaApiService : VikunjaApiService {
        val remoteTasks = mutableListOf<VikunjaTaskDto>()
        var createTaskCallCount = 0
        var updateTaskCallCount = 0
        var deleteTaskCallCount = 0
        var getTasksCallCount = 0
        var getTasksFailure: Exception? = null
        var createTaskFailure: Exception? = null
        var updateTaskFailure: Exception? = null
        private var nextRemoteId = 1000L

        override suspend fun getAllTasks(
            page: Int,
            perPage: Int,
            sortBy: List<String>,
            orderBy: List<String>,
            s: String?
        ): List<VikunjaTaskDto> {
            getTasksCallCount++
            getTasksFailure?.let { throw it }
            if (page > 1) return emptyList()
            return if (!s.isNullOrBlank()) {
                remoteTasks.filter { it.description.contains(s) || it.title.contains(s) }
            } else {
                remoteTasks.toList()
            }
        }

        override suspend fun getTask(taskId: Long): VikunjaTaskDto {
            return remoteTasks.firstOrNull { it.id == taskId }
                ?: throw HttpException(Response.error<Any>(404, "Not Found".toResponseBody("text/plain".toMediaTypeOrNull())))
        }

        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto {
            updateTaskCallCount++
            updateTaskFailure?.let { throw it }
            val idx = remoteTasks.indexOfFirst { it.id == taskId }
            if (idx != -1) {
                val updated = task.copy(id = taskId)
                remoteTasks[idx] = updated
                return updated
            }
            throw IOException("Task $taskId not found for update")
        }

        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto {
            createTaskCallCount++
            createTaskFailure?.let { throw it }
            val created = newTask.copy(id = nextRemoteId++)
            remoteTasks.add(created)
            return created
        }

        override suspend fun deleteTask(taskId: Long) {
            deleteTaskCallCount++
            remoteTasks.removeAll { it.id == taskId }
        }
    }

    class FakeMemosApiService : MemosApiService {
        val remoteMemos = mutableListOf<MemoDto>()
        var createMemoCallCount = 0
        var getMemosCallCount = 0
        var getMemosFailure: Exception? = null

        override suspend fun getUsers(): ListUsersResponse = ListUsersResponse(users = emptyList())
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse =
            SignInResponse(user = UserDto(name = "users/1", username = request.passwordCredentials.username))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest): CreatePersonalAccessTokenResponse =
            CreatePersonalAccessTokenResponse(token = "token_123")
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse {
            getMemosCallCount++
            getMemosFailure?.let { throw it }
            return if (!filter.isNullOrBlank()) {
                val syncKeyMatch = Regex("""<!--sync:([a-zA-Z0-9_-]+)-->""").find(filter)?.value
                val matched = remoteMemos.filter { memo ->
                    if (syncKeyMatch != null) memo.content.contains(syncKeyMatch) else true
                }
                MemosResponse(memos = matched)
            } else {
                MemosResponse(memos = remoteMemos.take(pageSize))
            }
        }
        var uploadAttachmentCallCount = 0
        var createMemoFailure: Exception? = null

        override suspend fun createMemo(request: CreateMemoRequest): MemoDto {
            createMemoCallCount++
            createMemoFailure?.let { throw it }
            val created = MemoDto(name = "memos/remote_${remoteMemos.size + 1}", content = request.content, visibility = request.visibility, attachments = request.attachments)
            remoteMemos.add(created)
            return created
        }
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto {
            uploadAttachmentCallCount++
            return MemoAttachmentDto(filename = request.filename, type = request.type, name = "attachments/${request.filename}")
        }
        val updatedMemoNames = mutableListOf<String>()
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto {
            updatedMemoNames.add(name)
            return MemoDto(name = name, content = request.content, visibility = request.visibility)
        }
        override suspend fun deleteMemo(name: String): Response<Unit> = Response.success(Unit)
    }

    class FakeTokenManager(
        var vikunjaToken: String = "fake_vikunja_token",
        var memosToken: String = "fake_test_token",
        var memosUserId: String? = "1",
        var memosUsername: String? = "admin",
        var deepSeekApiKey: String = "",
        var aiBaseUrl: String = "https://api.deepseek.com/v1/"
    ) : TokenManager() {
        override fun getCachedVikunjaToken(): String = vikunjaToken
        override suspend fun getVikunjaToken(): String = vikunjaToken
        override fun getCachedMemosToken(): String = memosToken
        override suspend fun getMemosToken(): String = memosToken
        override fun getCachedMemosUserId(): String? = memosUserId
        override fun getCachedMemosUsername(): String? = memosUsername
        override fun getCachedDeepSeekApiKey(): String = deepSeekApiKey
        override fun getCachedAiBaseUrl(): String = aiBaseUrl
        override fun getCachedDeepSeekModel(): String = "deepseek-chat"
        override suspend fun saveDeepSeekConfig(apiKey: String, model: String) {
            deepSeekApiKey = apiKey
        }
    }

    class FakeTodoAlarmScheduler : TodoAlarmScheduler() {
        val scheduledTodos = mutableListOf<TodoItem>()
        val cancelledIds = mutableListOf<Long>()
        val cancelledReminderIds = mutableListOf<Long>()
        val dismissedIds = mutableListOf<Long>()
        val dismissedStopFocusFlags = mutableListOf<Pair<Long, Boolean>>()
        val remappedFocusIds = mutableListOf<Pair<Long, Long>>()
        val rescheduledSnapshots = mutableListOf<List<TodoItem>>()

        override fun scheduleReminder(todo: TodoItem) {
            scheduledTodos.add(todo)
        }
        override fun cancelReminder(todoId: Long) {
            cancelledReminderIds.add(todoId)
        }
        override fun cancelAllForTodo(todoId: Long) {
            cancelledIds.add(todoId)
        }
        override fun remapFocusTimerTodoId(oldId: Long, newId: Long) {
            remappedFocusIds.add(oldId to newId)
            online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.remapTodoId(null, oldId, newId)
        }
        override fun dismissNotificationAndRinging(todoId: Long) {
            dismissedIds.add(todoId)
        }
        override fun dismissNotificationAndRinging(todoId: Long, stopFocus: Boolean) {
            dismissedStopFocusFlags.add(todoId to stopFocus)
            dismissedIds.add(todoId)
        }
        override fun rescheduleAll(todos: List<TodoItem>) {
            rescheduledSnapshots.add(todos)
            super.rescheduleAll(todos)
        }
    }

    class FakeFeedbackApiService : FeedbackApiService {
        var shouldFailWithNetwork: Boolean = false
        var shouldFailReconciliationGet: Boolean = false
        var submitCount: Int = 0
        val existingItems = mutableListOf<FeedbackItem>()
        val pagedResponses = mutableMapOf<String?, FeedbackListResponse>()

        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> {
            submitCount++
            if (shouldFailWithNetwork) {
                throw IOException("Simulated network outage")
            }
            return Response.success(
                FeedbackResponse(
                    code = 0,
                    message = "ok",
                    data = FeedbackCreatedData(
                        id = "memos/fake-sync-memo",
                        url = "https://memos.example.com/m/fake-sync-memo",
                        status = "open",
                        createdAt = "2026-11-08T14:00:00Z"
                    )
                )
            )
        }

        override suspend fun getFeedbackList(
            limit: Int,
            cursor: String?,
            status: String?,
            type: String?,
            since: String?
        ): Response<FeedbackListResponse> {
            if (shouldFailReconciliationGet) {
                throw IOException("Simulated reconciliation GET outage")
            }
            pagedResponses[cursor]?.let { return Response.success(it) }
            return Response.success(FeedbackListResponse(code = 0, count = existingItems.size, items = existingItems))
        }
    }

    @Test
    fun `testToggleDoneDoesNotInferUrgentFromPriority3AndUpdateDetailSyncsUrgentMarker`() = runTest {
        val taskId = 8801L
        fakeVikunjaApi.remoteTasks.add(
            VikunjaTaskDto(
                id = taskId,
                title = "高优但非强提醒",
                description = "网页端创建",
                priority = 3,
                done = false
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 10L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = taskId.toString(),
                payloadJson = """{"done":true}"""
            )
        )
        engine.processPendingQueue()
        val afterToggle = fakeTodoDao.getTodoById(taskId)
        assertNotNull(afterToggle)
        assertFalse("无显式强提醒标记的高优任务不应被误判为强提醒", afterToggle!!.isUrgent)

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 11L,
                entityType = "TODO",
                actionType = "UPDATE_DETAIL",
                localEntityId = taskId.toString(),
                payloadJson = """{"title":"高优且开启强提醒","description":"已开启","priority":3,"dueDate":"2026-11-22T10:00:00Z","isUrgent":true}"""
            )
        )
        engine.processPendingQueue()
        val remoteUpdated = fakeVikunjaApi.remoteTasks.first { it.id == taskId }
        assertTrue(online.liukoushuiblog.hub.data.model.hasUrgentMarker(remoteUpdated.description))
        assertEquals("已开启", remoteUpdated.toDomain().displayDescription)
    }

    @Test
    fun `testFetchAndSyncUseAuthoritativeLocalStateForAlarmScheduling (W1 2026-11-29)`() = runTest {
        val taskId = 8901L
        val futureDue = java.time.Instant.now().plusSeconds(3600).toString()
        val delayedFutureDue = java.time.Instant.now().plusSeconds(7200).toString()

        // 本地待办已标记 done=true 且有挂起 TOGGLE_DONE 动作，远端仍滞后为 done=false + 未来截止时间
        fakeTodoDao.insert(
            TodoItem(
                id = taskId,
                title = "离线已完成待办",
                done = true,
                dueDate = futureDue
            ).toEntity()
        )
        fakeVikunjaApi.remoteTasks.add(
            VikunjaTaskDto(
                id = taskId,
                title = "离线已完成待办",
                done = false,
                dueDate = futureDue
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 910L,
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = taskId.toString(),
                payloadJson = """{"done":true}"""
            )
        )

        // 模拟写接口暂时 5xx 失败、读接口 GET 成功的全量刷新场景
        fakeVikunjaApi.updateTaskFailure = IOException("Temporary write outage")
        val repo = TodoRepository(
            vikunjaApi = fakeVikunjaApi,
            todoDao = fakeTodoDao,
            syncEngine = engine,
            alarmScheduler = fakeAlarmScheduler
        )
        val fetchRes = repo.fetchAllTasksFromVikunja()
        assertTrue(fetchRes.isSuccess)

        // 真实 rescheduleAll 收到的一定是本地权威 done=true 视图，因此绝不能为其调用 scheduleReminder，而必须 cancelAllForTodo
        assertTrue(fakeAlarmScheduler.scheduledTodos.none { it.id == taskId })
        assertTrue(taskId in fakeAlarmScheduler.cancelledIds)

        // 写接口恢复，执行 UPDATE_DETAIL 将 done 改回 false 且延期截止时间后，队列成功即刻补齐 scheduleReminder
        fakeVikunjaApi.updateTaskFailure = null
        fakeAlarmScheduler.scheduledTodos.clear()
        fakeAlarmScheduler.cancelledIds.clear()
        engine.processPendingQueue() // 消费完前面的 TOGGLE_DONE (done=true)
        assertTrue(taskId in fakeAlarmScheduler.cancelledIds)
        assertTrue(taskId in fakeAlarmScheduler.dismissedIds)

        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 911L,
                entityType = "TODO",
                actionType = "UPDATE_DETAIL",
                localEntityId = taskId.toString(),
                payloadJson = """{"title":"离线改期重排","done":false,"dueDate":"$delayedFutureDue"}"""
            )
        )
        engine.processPendingQueue()
        val rescheduled = fakeAlarmScheduler.scheduledTodos.lastOrNull { it.id == taskId }
        assertNotNull("UPDATE_DETAIL 成功后必须立即按落库行重排闹钟", rescheduled)
        assertFalse(rescheduled!!.done)
        assertEquals(delayedFutureDue, rescheduled.dueDate)
    }

    @Test
    fun `testMemoCreateRemapsSubsequentUpdateInSameBatch (Issue 199)`() = runTest {
        val localId = "memos/local_1700000000000_abcd1234"
        fakeMemoDao.insertMemo(
            MemoEntity(
                name = localId,
                content = "离线第一版正文",
                visibility = "PRIVATE",
                pinned = false,
                createTime = "2026-12-07T08:00:00Z",
                updateTime = "2026-12-07T08:00:00Z",
                tagsString = "",
                attachmentsJson = "[]"
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 950L,
                entityType = "MEMO",
                actionType = "CREATE",
                localEntityId = localId,
                payloadJson = """{"clientSyncKey":"memo_remap_key_199"}"""
            )
        )
        fakePendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 951L,
                entityType = "MEMO",
                actionType = "UPDATE",
                localEntityId = localId,
                payloadJson = """{"content":"离线追加修改后的正文","visibility":"PRIVATE"}"""
            )
        )

        val result = engine.processPendingQueue()
        assertEquals(2, result.successCount)
        assertEquals(0, result.droppedCount)
        assertEquals(listOf("memos/remote_1"), fakeMemosApi.updatedMemoNames)
        assertTrue(fakePendingActionDao.getAllPendingActions().isEmpty())
    }

    @Test
    fun `testOfflineCreatePromoteRemapsActiveFocusSessionWithoutStoppingTimer`() = runTest {
        online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.resetForTest()
        try {
            val tempId = -101L
            fakeTodoDao.insert(
                TodoItem(
                    id = tempId,
                    title = "正在专注的离线待办",
                    description = "",
                    done = false,
                    priority = 2,
                    dueDate = null,
                    isUrgent = false
                ).toEntity()
            )
            fakePendingActionDao.insertAction(
                PendingActionEntity(
                    actionId = 980L,
                    entityType = "TODO",
                    actionType = "CREATE",
                    localEntityId = tempId.toString(),
                    payloadJson = """{"title":"正在专注的离线待办","description":"","priority":2,"dueDate":"","clientSyncKey":"focus_promote_980"}"""
                )
            )

            online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.start(
                context = null,
                todoId = tempId,
                todoTitle = "正在专注的离线待办",
                durationMinutes = 25,
                autoTick = false
            )

            val result = engine.processPendingQueue()
            assertEquals(1, result.successCount)

            val promotedId = fakeTodoDao.getAllTodos()
                .first { it.title == "正在专注的离线待办" && it.id > 0 }
                .id
            assertTrue(tempId to promotedId in fakeAlarmScheduler.remappedFocusIds)
            assertTrue(tempId to false in fakeAlarmScheduler.dismissedStopFocusFlags)
            val focusState = online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.state.value
            assertEquals(
                online.liukoushuiblog.hub.core.notification.FocusTimerStatus.RUNNING,
                focusState.status
            )
            assertEquals(promotedId, focusState.todoId)
            assertEquals(1500, focusState.remainingSeconds)
        } finally {
            online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.resetForTest()
        }
    }
}
