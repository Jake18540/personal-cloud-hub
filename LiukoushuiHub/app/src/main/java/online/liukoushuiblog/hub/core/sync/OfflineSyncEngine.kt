package online.liukoushuiblog.hub.core.sync

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.database.toDto
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.CreateAttachmentRequest
import online.liukoushuiblog.hub.data.model.CreateMemoRequest
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.model.UpdateMemoRequest
import online.liukoushuiblog.hub.data.model.VikunjaTaskDto
import online.liukoushuiblog.hub.data.model.preserveOrAppendSyncTag
import online.liukoushuiblog.hub.data.model.syncUrgentMarker
import online.liukoushuiblog.hub.data.model.toDomain
import online.liukoushuiblog.hub.data.model.toVikunjaDto
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.model.FeedbackRequest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 同步队列动作执行结果显式五态枚举:
 * - Success: 执行成功，动作安全出队
 * - Drop: 业务上不可恢复的错误（如远端已 404 删除），安全出队丢弃，不再重试
 * - TransientRetry: 瞬时性网络抖动/5xx，留队等待下轮重试，绝不消耗永久 retryCount 预算（防止断网秒入死信）
 * - PermanentFailure: 客户端永久性错误（400/422/格式不合法），消耗永久重试预算，达上限 (8次) 转入死信，绝不静默删除
 * - PrerequisiteWait: 前置依赖缺失（如未登录、Token 空、前置 CREATE 未完成），留队等待，绝不出队，不扣减重试预算
 */
enum class SyncOutcome {
    Success,
    Drop,
    TransientRetry,
    PermanentFailure,
    PrerequisiteWait
}

data class SyncResult(
    val scannedCount: Int = 0,
    val successCount: Int = 0,
    val droppedCount: Int = 0,
    val failedCount: Int = 0,
    val deadLetterCount: Int = 0,
    val prerequisiteWaitCount: Int = 0,
    val hasRetryableErrors: Boolean = false
) {
    val processedCount: Int get() = scannedCount
}

/**
 * 前置依赖任务（如新建任务 CREATE）尚未同步完成时抛出的内部等待异常
 * 明确区分于网络或服务端业务异常，严禁计入重试错误计数或导致动作被丢弃
 */
class PrerequisitePendingException(message: String) : Exception(message)

/**
 * 离线差分同步引擎
 * 负责离线动作持久化入队、网络恢复触发、按序 FIFO 消费与幂等错误重试
 */
@Singleton
class OfflineSyncEngine @Inject constructor(
    private val pendingActionDao: PendingActionDao,
    private val todoDao: TodoDao,
    private val memoDao: MemoDao,
    private val vikunjaApi: VikunjaApiService,
    private val memosApi: MemosApiService,
    private val tokenManager: TokenManager,
    private val todoAlarmScheduler: TodoAlarmScheduler,
    private val feedbackApi: dagger.Lazy<FeedbackApiService>? = null,
    private val json: Json? = null
) {

    companion object {
        private const val TAG = "OfflineSyncEngine"
        private const val MAX_RETRY_COUNT = 8
        private const val MAX_TRANSIENT_RETRY_LIMIT = 50
        private const val MAX_ACTION_AGE_MILLIS = 7L * 24 * 3600 * 1000L // 7 天跨进程兜底窗口
        private const val MAX_IMAGE_FILE_SIZE_BYTES = 8 * 1024 * 1024L // 8MB 单图硬门槛

        internal fun attachmentDedupeKey(index: Int, att: MemoAttachmentDto): String {
            val identity = att.externalLink ?: att.filename ?: att.name ?: ""
            return "$index|$identity"
        }

        internal fun mergeErrorHistory(
            previousError: String?,
            newError: String?,
            maxLength: Int = 600
        ): String? {
            val cleanNew = newError?.trim()?.takeIf { it.isNotBlank() }
            val cleanPrev = previousError?.trim()?.takeIf { it.isNotBlank() }
            if (cleanNew == null) return cleanPrev
            if (cleanPrev == null) return cleanNew.take(maxLength)

            val segments = cleanPrev.split(" | ")
                .map { it.trim() }
                .filter { it.isNotBlank() && it != "..." }
                .toMutableList()
            if (cleanNew in segments || segments.lastOrNull()?.contains(cleanNew) == true) {
                return cleanPrev
            }
            segments.add(cleanNew)
            val joined = segments.joinToString(" | ")
            if (joined.length <= maxLength) {
                return joined
            }
            val first = segments.first()
            val tail = segments.last()
            if (first == tail) return first.take(maxLength)
            val compact = "$first | ... | $tail"
            return if (compact.length <= maxLength) {
                compact
            } else {
                tail.take(maxLength)
            }
        }
    }

    // 关键并发互斥锁：防止下拉刷新、网络恢复 Worker 与周期 Worker 并发消费队列产生重复数据
    private val syncMutex = Mutex()
    private val transientRetryCounts = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private val recentlySyncedMemoNames = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val jsonParser: Json get() = json ?: Json { ignoreUnknownKeys = true; isLenient = true }

    private fun parseLegacyTransientCount(lastError: String?): Int {
        if (lastError.isNullOrBlank()) return 0
        val match = Regex("""\[(?:瞬态重试 #|RETRY:)(\d+)(?::\d+)?\]""").find(lastError)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    fun markMemoRecentlySynced(remoteName: String) {
        recentlySyncedMemoNames[remoteName] = System.currentTimeMillis()
    }

    fun getRecentlySyncedMemoNames(sinceMillis: Long = System.currentTimeMillis() - 30_000L): Set<String> {
        val now = System.currentTimeMillis()
        // 保留最近 10 分钟内的保护时间戳，避免超过 30 秒的长分页刷新途中失效 (N3)
        recentlySyncedMemoNames.entries.removeIf { now - it.value > 600_000L }
        return recentlySyncedMemoNames.filterValues { it >= sinceMillis }.keys.toSet()
    }

    suspend fun getPendingDeleteMemoNames(): Set<String> {
        return pendingActionDao.getReferencedDeleteMemoIds().toSet()
    }

    suspend fun getPendingMemoCreateIds(): Set<String> {
        return pendingActionDao.getPendingActionsByEntityType("MEMO")
            .filter { it.actionType == "CREATE" }
            .map { it.localEntityId }
            .toSet()
    }

    val pendingCountFlow: Flow<Int> = pendingActionDao.getPendingCountFlow()
    val deadLetterCountFlow: Flow<Int> = pendingActionDao.getDeadLetterCountFlow()
    val deadLetterActionsFlow: Flow<List<PendingActionEntity>> = pendingActionDao.getDeadLetterActionsFlow()

    suspend fun retryAllDeadLetters(nowMillis: Long = System.currentTimeMillis()) {
        transientRetryCounts.clear()
        pendingActionDao.retryAllDeadLetters(nowMillis)
    }

    suspend fun retryDeadLetter(actionId: Long, nowMillis: Long = System.currentTimeMillis()) {
        transientRetryCounts.remove(actionId)
        pendingActionDao.retryDeadLetter(actionId, nowMillis)
    }

    suspend fun clearAllDeadLetters() {
        transientRetryCounts.clear()
        val deadLetters = pendingActionDao.getAllDeadLetterActions()
        val deadIds = deadLetters.map { it.actionId }.toSet()
        val activePaths = collectActiveMemoFilePaths(excludingActionIds = deadIds)
        for (item in deadLetters) {
            Log.w(TAG, "Clearing dead letter action: id=${item.actionId}, type=${item.entityType}/${item.actionType}, entity=${item.localEntityId}, lastError=${item.lastError}")
            if (item.entityType == "MEMO") {
                cleanupMemoTempFiles(item, activePaths)
            }
        }
        pendingActionDao.clearAllDeadLetters()
    }

    private suspend fun collectActiveMemoFilePaths(excludingActionIds: Set<Long>): Set<String> {
        val paths = mutableSetOf<String>()
        val remainingActions = pendingActionDao.getPendingActionsByEntityType("MEMO")
            .filter { it.actionId !in excludingActionIds }
        for (act in remainingActions) {
            extractTempFilePathsFromPayload(act.payloadJson).forEach { paths.add(it) }
        }
        val activeLocalEntityIds = remainingActions.map { it.localEntityId }.toSet()
        if (activeLocalEntityIds.isNotEmpty()) {
            val localMemos = memoDao.getLocalMemos()
            for (memo in localMemos) {
                if (memo.name in activeLocalEntityIds) {
                    extractFileUriPathsFromMemo(memo).forEach { paths.add(it) }
                }
            }
        }
        return paths
    }

    suspend fun collectAllReferencedMemoFilePaths(): Set<String> {
        val paths = mutableSetOf<String>()
        paths.addAll(collectActiveMemoFilePaths(emptySet()))
        try {
            for (memo in memoDao.getAllMemos().first()) {
                extractFileUriPathsFromMemo(memo).forEach { paths.add(it) }
            }
        } catch (_: Exception) {}
        return paths
    }

    private fun extractTempFilePathsFromPayload(payloadJson: String): List<String> {
        if (payloadJson.isBlank()) return emptyList()
        return try {
            val obj = org.json.JSONObject(payloadJson)
            val result = mutableListOf<String>()
            val arr = obj.optJSONArray("tempFilesToDelete")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { result.add(it) }
                }
            } else {
                val raw = obj.optString("tempFilesToDelete")
                if (raw.isNotBlank()) {
                    val parsed = org.json.JSONArray(raw)
                    for (i in 0 until parsed.length()) {
                        parsed.optString(i).takeIf { it.isNotBlank() }?.let { result.add(it) }
                    }
                }
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun extractFileUriPathsFromMemo(entity: online.liukoushuiblog.hub.core.database.MemoEntity): List<String> {
        return try {
            entity.toDto().attachments.mapNotNull { att ->
                val link = att.externalLink
                if (link != null && link.startsWith("file://")) link.removePrefix("file://") else null
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun cleanupMemoTempFiles(
        action: PendingActionEntity,
        protectedPaths: Set<String>
    ) {
        val candidates = linkedSetOf<String>()
        candidates.addAll(extractTempFilePathsFromPayload(action.payloadJson))
        try {
            val matchingMemo = memoDao.getLocalMemos().find { it.name == action.localEntityId }
            if (matchingMemo != null) {
                candidates.addAll(extractFileUriPathsFromMemo(matchingMemo))
            }
        } catch (_: Exception) {}

        for (path in candidates) {
            if (path in protectedPaths) continue
            try {
                val f = File(path)
                if (f.exists() && f.isFile) {
                    f.delete()
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun getPendingTodoIds(): Set<Long> {
        return pendingActionDao.getPendingActionsByEntityType("TODO")
            .mapNotNull { it.localEntityId.toLongOrNull() }
            .toSet()
    }

    suspend fun getDeadLetterTodoIds(): Set<Long> {
        return pendingActionDao.getDeadLetterTodoIds()
            .mapNotNull { it.toLongOrNull() }
            .toSet()
    }

    suspend fun getAllReferencedTodoIds(): Set<Long> {
        return pendingActionDao.getAllReferencedTodoIds()
            .mapNotNull { it.toLongOrNull() }
            .toSet()
    }

    suspend fun hasVikunjaCredentials(): Boolean {
        return tokenManager.getVikunjaToken().isNotBlank()
    }

    suspend fun hasMemosCredentials(): Boolean {
        return tokenManager.getMemosToken().isNotBlank()
    }

    suspend fun enqueueAction(
        entityType: String,
        actionType: String,
        localEntityId: String,
        payloadJson: String = ""
    ): Long {
        // 关键闸门 P1 & Gate 2: 当对应服务的 Token 为空时，绝不入队脏动作，杜绝队列堆积与无效唤醒
        if (entityType == "TODO" && !hasVikunjaCredentials()) {
            Log.i(TAG, "[SyncQueue] 待办 token is blank, skipping enqueue for TODO action ($actionType)")
            return -1L
        }
        if (entityType == "MEMO" && !hasMemosCredentials()) {
            Log.i(TAG, "[SyncQueue] 日记 token is blank, skipping enqueue for MEMO action ($actionType)")
            return -1L
        }

        // 关键约束 B4: 幂等键必须在 enqueue 时即刻生成并落库，保障后续所有构造路径统一携带
        val finalPayload = if (actionType == "CREATE") {
            try {
                val obj = if (payloadJson.isNotBlank()) org.json.JSONObject(payloadJson) else org.json.JSONObject()
                if (!obj.has("clientSyncKey")) {
                    obj.put("clientSyncKey", java.util.UUID.randomUUID().toString())
                }
                obj.toString()
            } catch (_: Exception) {
                payloadJson
            }
        } else {
            payloadJson
        }

        val action = PendingActionEntity(
            entityType = entityType,
            actionType = actionType,
            localEntityId = localEntityId,
            payloadJson = finalPayload
        )
        return pendingActionDao.insertAction(action)
    }

    suspend fun processPendingQueue(): SyncResult = syncMutex.withLock {
        val queue = pendingActionDao.getAllPendingActions()
        if (queue.isEmpty()) {
            return SyncResult()
        }

        var successCount = 0
        var droppedCount = 0
        var failedCount = 0
        var deadLetterCount = 0
        var prerequisiteWaitCount = 0
        var hasRetryable = false
        val idRemap = mutableMapOf<String, String>()
        // 修复 N3 (问题115): 在循环外一次性构建 pending TODO/MEMO CREATE ID 集合，避免循环内 O(n²) 全表扫描
        val pendingTodoCreateIds = queue.asSequence()
            .filter { it.entityType == "TODO" && it.actionType == "CREATE" }
            .map { it.localEntityId }
            .toMutableSet()
        val pendingMemoCreateIds = queue.asSequence()
            .filter { it.entityType == "MEMO" && it.actionType == "CREATE" }
            .map { it.localEntityId }
            .toMutableSet()

        suspend fun moveToDeadLetter(actionItem: PendingActionEntity, reason: String) {
            transientRetryCounts.remove(actionItem.actionId)
            val mergedError = mergeErrorHistory(actionItem.lastError, reason)
            pendingActionDao.markDeadLetter(actionItem.actionId, mergedError, reason)
            if (actionItem.entityType == "TODO" && actionItem.actionType == "CREATE") {
                pendingTodoCreateIds.remove(actionItem.localEntityId)
            } else if (actionItem.entityType == "MEMO") {
                if (actionItem.actionType == "CREATE") {
                    pendingMemoCreateIds.remove(actionItem.localEntityId)
                }
                val activePaths = collectActiveMemoFilePaths(excludingActionIds = setOf(actionItem.actionId))
                cleanupMemoTempFiles(actionItem, activePaths)
            }
            deadLetterCount++
        }

        for (action in queue) {
            var exceptionForClassification: Exception? = null
            var stepFailureNote: String? = null
            val outcome: SyncOutcome = try {
                when (action.entityType) {
                    "TODO" -> processTodoAction(action, idRemap, pendingTodoCreateIds) { stepFailureNote = it }
                    "MEMO" -> processMemoAction(action, idRemap, pendingMemoCreateIds) { stepFailureNote = it }
                    "FEEDBACK" -> processFeedbackAction(action) { stepFailureNote = it }
                    else -> SyncOutcome.Drop
                }
            } catch (e: CancellationException) {
                // 关键约束 W3: 协程取消信号必须直接向上重抛，严禁吞入异常分类
                throw e
            } catch (e: Exception) {
                exceptionForClassification = e
                classifyException(e)
            }

            // 关键可观测性 W6: 队列消费结构化日志
            Log.i(TAG, "[SyncQueue] actionId=${action.actionId} entity=${action.entityType} action=${action.actionType} outcome=$outcome")

            when (outcome) {
                SyncOutcome.Success -> {
                    pendingActionDao.deleteActionById(action.actionId)
                    transientRetryCounts.remove(action.actionId)
                    if (action.entityType == "TODO" && action.actionType == "CREATE") {
                        pendingTodoCreateIds.remove(action.localEntityId)
                    } else if (action.entityType == "MEMO" && action.actionType == "CREATE") {
                        pendingMemoCreateIds.remove(action.localEntityId)
                    }
                    successCount++
                }
                SyncOutcome.Drop -> {
                    Log.w(TAG, "[SyncQueue] Dropping unrecoverable action ${action.actionId} (${action.entityType}/${action.actionType})")
                    pendingActionDao.deleteActionById(action.actionId)
                    transientRetryCounts.remove(action.actionId)
                    if (action.entityType == "TODO" && action.actionType == "CREATE") {
                        pendingTodoCreateIds.remove(action.localEntityId)
                    } else if (action.entityType == "MEMO") {
                        if (action.actionType == "CREATE") {
                            pendingMemoCreateIds.remove(action.localEntityId)
                        }
                        val activePaths = collectActiveMemoFilePaths(excludingActionIds = setOf(action.actionId))
                        cleanupMemoTempFiles(action, activePaths)
                    }
                    droppedCount++
                }
                SyncOutcome.PrerequisiteWait -> {
                    // 前置依赖缺失（如无 Token / 未登录 / 前置任务未完成），留队等待，绝不出队，不扣减重试预算
                    // 关键修复 P1: 绝不将 hasRetryable 置为 true，避免 WorkManager 盲目轮询重试
                    prerequisiteWaitCount++
                    Log.d(TAG, "[SyncQueue] Prerequisite pending for action ${action.actionId}: waiting without retry budget penalty")
                }
                SyncOutcome.TransientRetry -> {
                    // 瞬时故障（网络断开、5xx）：使用独立 transientRetryCount 列持久化计数，不污染也不受 lastError 覆盖影响
                    val persistedCount = if (action.transientRetryCount > 0) {
                        action.transientRetryCount
                    } else {
                        parseLegacyTransientCount(action.lastError)
                    }
                    val inMemoryCount = maxOf(transientRetryCounts[action.actionId] ?: 0, persistedCount)
                    val transientCount = inMemoryCount + 1
                    transientRetryCounts[action.actionId] = transientCount
                    val actionAgeMillis = System.currentTimeMillis() - action.createdAt
                    val currentError = exceptionForClassification?.localizedMessage ?: stepFailureNote ?: "Transient network error"

                    if (transientCount >= MAX_TRANSIENT_RETRY_LIMIT) {
                        Log.e(TAG, "[SyncQueue] Action ${action.actionId} reached MAX_TRANSIENT_RETRY_LIMIT ($MAX_TRANSIENT_RETRY_LIMIT), moved to DEAD LETTER")
                        moveToDeadLetter(action, exceptionForClassification?.localizedMessage ?: stepFailureNote ?: "Exceeded maximum transient retry attempts")
                    } else if (actionAgeMillis > MAX_ACTION_AGE_MILLIS && transientCount >= 3) {
                        Log.e(TAG, "[SyncQueue] Action ${action.actionId} exceeded 7 days limit and failed $transientCount times, moved to DEAD LETTER")
                        moveToDeadLetter(action, "超过 7 天且连续重试 $transientCount 次未能同步: $currentError")
                    } else {
                        hasRetryable = true
                        val mergedError = mergeErrorHistory(action.lastError, currentError)
                        pendingActionDao.updateTransientRetry(action.actionId, transientCount, mergedError)
                    }
                }
                SyncOutcome.PermanentFailure -> {
                    // 永久客户端错误（如 400/422 参数损坏）：消耗永久重试预算，不抹除 transientRetryCount 与历史错误上下文
                    val nextRetry = action.retryCount + 1
                    val currentError = exceptionForClassification?.localizedMessage ?: stepFailureNote
                    if (nextRetry >= MAX_RETRY_COUNT) {
                        Log.e(TAG, "[SyncQueue] Action ${action.actionId} reached MAX_RETRY_COUNT ($MAX_RETRY_COUNT), moved to DEAD LETTER")
                        moveToDeadLetter(action, currentError ?: "Permanent client error")
                    } else {
                        hasRetryable = true
                        failedCount++
                        val mergedError = mergeErrorHistory(action.lastError, currentError)
                        pendingActionDao.updateRetry(action.actionId, mergedError)
                    }
                }
            }
        }

        return SyncResult(
            scannedCount = queue.size,
            successCount = successCount,
            droppedCount = droppedCount,
            failedCount = failedCount,
            deadLetterCount = deadLetterCount,
            prerequisiteWaitCount = prerequisiteWaitCount,
            hasRetryableErrors = hasRetryable
        )
    }

    private suspend fun processTodoAction(
        action: PendingActionEntity,
        idRemap: MutableMap<String, String>,
        pendingTodoCreateIds: Set<String>,
        onFailureNote: (String) -> Unit = {}
    ): SyncOutcome {
        val rawLocalId = action.localEntityId
        val mappedIdStr = idRemap[rawLocalId] ?: rawLocalId
        val taskId = mappedIdStr.toLongOrNull() ?: return SyncOutcome.Drop

        // 关键闸门 P1: Vikunja凭据 为空表示前置依赖未就绪，返回 PrerequisiteWait 留队等待，绝不出队，绝不发 401 请求
        val token = tokenManager.getCachedVikunjaToken()
        if (token.isBlank()) {
            Log.w(TAG, "[SyncQueue] 待办 token is blank, action ${action.actionId} waiting in PrerequisiteWait")
            return SyncOutcome.PrerequisiteWait
        }

        when (action.actionType) {
            "CREATE" -> {
                val localEntity = todoDao.getTodoById(taskId)
                val payloadProjectId = try {
                    org.json.JSONObject(action.payloadJson).optLong("projectId", 1L)
                } catch (_: Exception) {
                    1L
                }
                // 2026-12-18：私有待办账号的默认项目不是 1（Vikunja 自建 Inbox id 各自自增）。
                // 旧队列里 payload 的 projectId=1（默认值）也要用当前账号的 todoProjectId 兜底，否则永远 403 待同步。
                val cachedProjectId = tokenManager.getCachedTodoProjectId()
                val targetProjectId = if (payloadProjectId <= 1L && cachedProjectId > 0L) cachedProjectId else payloadProjectId

                val clientSyncKey = try {
                    org.json.JSONObject(action.payloadJson).optString("clientSyncKey").ifBlank { null }
                } catch (_: Exception) {
                    null
                }

                // 关键对账机制 B4: 若存在 clientSyncKey，创建前先通过 GET 对账检索
                if (!clientSyncKey.isNullOrBlank()) {
                    val existingTask = try {
                        val searchResults = vikunjaApi.getAllTasks(s = clientSyncKey)
                        searchResults.firstOrNull { it.description.contains("<!--sync:$clientSyncKey-->") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 关键约束 B4: 对账 GET 失败必须 Retry，绝不盲目 POST 导致重复建单！
                        Log.w(TAG, "Reconciliation GET failed for action ${action.actionId}: ${e.message}, retrying safely")
                        onFailureNote(e.localizedMessage ?: e.message ?: "Reconciliation GET failed")
                        return SyncOutcome.TransientRetry
                    }

                    if (existingTask != null) {
                        Log.i(TAG, "Reconciliation match found for action ${action.actionId} with remote task ${existingTask.id}, recovering without duplicate create")
                        val created = existingTask.toDomain()
                        todoDao.deleteById(taskId)
                        val finalEntity = if (localEntity != null) {
                            created.copy(done = localEntity.done, isUrgent = localEntity.isUrgent).toEntity()
                        } else {
                            val isUrgentFromPayload = try {
                                org.json.JSONObject(action.payloadJson).optBoolean("isUrgent", false)
                            } catch (_: Exception) {
                                false
                            }
                            created.copy(isUrgent = isUrgentFromPayload).toEntity()
                        }
                        todoDao.insert(finalEntity)
                        idRemap[rawLocalId] = created.id.toString()
                        pendingActionDao.remapTodoEntityId(rawLocalId, created.id.toString())
                        todoAlarmScheduler.remapFocusTimerTodoId(taskId, created.id)
                        todoAlarmScheduler.cancelAllForTodo(taskId)
                        todoAlarmScheduler.dismissNotificationAndRinging(taskId, stopFocus = false)
                        if (!finalEntity.done && !finalEntity.dueDate.isNullOrBlank()) {
                            todoAlarmScheduler.scheduleReminder(finalEntity.toDomain())
                        }
                        return SyncOutcome.Success
                    }
                }

                val baseDto = if (localEntity != null) {
                    localEntity.toDomain().toVikunjaDto()
                } else {
                    try {
                        val json = org.json.JSONObject(action.payloadJson)
                        val urgent = json.optBoolean("isUrgent", false)
                        VikunjaTaskDto(
                            title = json.optString("title", "待办事项"),
                            description = syncUrgentMarker(json.optString("description", ""), urgent),
                            priority = json.optInt("priority", 0),
                            dueDate = json.optString("dueDate").ifBlank { null },
                            repeatAfter = json.optLong("repeatAfter", 0L).coerceAtLeast(0L),
                            repeatMode = json.optInt("repeatMode", 0).coerceIn(0, 2)
                        )
                    } catch (_: Exception) {
                        VikunjaTaskDto(title = "待办事项")
                    }
                }

                // 嵌入幂等标记到 description 末尾
                val dtoToCreate = if (!clientSyncKey.isNullOrBlank() && !baseDto.description.contains("<!--sync:$clientSyncKey-->")) {
                    val taggedDesc = if (baseDto.description.isBlank()) {
                        "<!--sync:$clientSyncKey-->"
                    } else {
                        "${baseDto.description}\n<!--sync:$clientSyncKey-->"
                    }
                    baseDto.copy(description = taggedDesc)
                } else {
                    baseDto
                }

                val created = vikunjaApi.createTask(projectId = targetProjectId, newTask = dtoToCreate).toDomain()

                // 移除本地临时实体，写入远端返回实体并同步保留最新勾选状态与强提醒标记
                todoDao.deleteById(taskId)
                val finalEntity = if (localEntity != null) {
                    created.copy(done = localEntity.done, isUrgent = localEntity.isUrgent).toEntity()
                } else {
                    val isUrgentFromPayload = try {
                        org.json.JSONObject(action.payloadJson).optBoolean("isUrgent", false)
                    } catch (_: Exception) {
                        false
                    }
                    created.copy(isUrgent = isUrgentFromPayload).toEntity()
                }
                todoDao.insert(finalEntity)

                idRemap[rawLocalId] = created.id.toString()
                pendingActionDao.remapTodoEntityId(rawLocalId, created.id.toString())

                todoAlarmScheduler.remapFocusTimerTodoId(taskId, created.id)
                todoAlarmScheduler.cancelAllForTodo(taskId)
                todoAlarmScheduler.dismissNotificationAndRinging(taskId, stopFocus = false)
                if (!finalEntity.done && !finalEntity.dueDate.isNullOrBlank()) {
                    todoAlarmScheduler.scheduleReminder(finalEntity.toDomain())
                }
                return SyncOutcome.Success
            }
            "TOGGLE_DONE", "UPDATE_DETAIL" -> {
                if (taskId <= 0) {
                    if (rawLocalId in pendingTodoCreateIds) {
                        return SyncOutcome.PrerequisiteWait
                    } else {
                        return SyncOutcome.Drop
                    }
                }
                val localEntity = todoDao.getTodoById(taskId)
                // 修复 问题176：TOGGLE_DONE 强制以远端最新快照作为基线，仅翻转 done，避免本地陈旧行覆盖多端修改的标题/备注/优先级/截止日期
                val baselineDto: VikunjaTaskDto = if (localEntity != null && action.actionType != "TOGGLE_DONE") {
                    localEntity.toDomain().toVikunjaDto()
                } else {
                    try {
                        vikunjaApi.getTask(taskId)
                    } catch (e: HttpException) {
                        if (e.code() == 404) {
                            Log.w(TAG, "Task $taskId no longer exists on remote (404), dropping action ${action.actionId}")
                            return SyncOutcome.Drop
                        }
                        throw e
                    }
                }

                val updateDto = if (action.actionType == "TOGGLE_DONE") {
                    val isDone = try {
                        org.json.JSONObject(action.payloadJson).optBoolean("done", baselineDto.done)
                    } catch (_: Exception) {
                        baselineDto.done
                    }
                    baselineDto.copy(done = isDone)
                } else {
                    val json = try {
                        org.json.JSONObject(action.payloadJson)
                    } catch (_: Exception) {
                        null
                    }
                    val title = json?.optString("title")?.takeIf { it.isNotBlank() } ?: baselineDto.title
                    var description = if (json != null && json.has("description")) {
                        json.optString("description")
                    } else {
                        baselineDto.description ?: ""
                    }
                    if (json != null && json.has("isUrgent")) {
                        description = syncUrgentMarker(description, json.optBoolean("isUrgent", false))
                    }
                    // 关键保护 B4: updateTask 时必须保留已有的 sync tag，防止用户编辑冲掉埋标
                    description = preserveOrAppendSyncTag(description, baselineDto.description)
                    val priority = if (json != null && json.has("priority")) {
                        json.optInt("priority")
                    } else {
                        baselineDto.priority
                    }
                    val dueDate = if (json != null && json.has("dueDate")) {
                        val rawDue = json.optString("dueDate").ifBlank { null }
                        DateTimeUtils.normalizeIsoToUtc(rawDue) ?: rawDue
                    } else {
                        baselineDto.dueDate?.let { DateTimeUtils.normalizeIsoToUtc(it) ?: it }
                    }
                    val done = if (json != null && json.has("done")) {
                        json.optBoolean("done")
                    } else {
                        baselineDto.done
                    }
                    val repeatAfter = if (json != null && json.has("repeatAfter")) {
                        json.optLong("repeatAfter", baselineDto.repeatAfter).coerceAtLeast(0L)
                    } else {
                        baselineDto.repeatAfter
                    }
                    val repeatMode = if (json != null && json.has("repeatMode")) {
                        json.optInt("repeatMode", baselineDto.repeatMode).coerceIn(0, 2)
                    } else {
                        baselineDto.repeatMode
                    }

                    baselineDto.copy(
                        title = title,
                        description = description,
                        priority = priority,
                        dueDate = dueDate,
                        done = done,
                        repeatAfter = repeatAfter,
                        repeatMode = repeatMode
                    )
                }

                if (updateDto.title.isBlank()) {
                    Log.w(TAG, "Task $taskId update title is blank, dropping action ${action.actionId}")
                    return SyncOutcome.Drop
                }

                try {
                    val remoteUpdated = vikunjaApi.updateTask(taskId, updateDto)
                    val remoteDomain = remoteUpdated.toDomain()
                    val mergedDomain = remoteDomain.copy(
                        isUrgent = localEntity?.isUrgent ?: remoteDomain.isUrgent
                    )
                    todoDao.insert(mergedDomain.toEntity())
                    // 修复 W1: 离线更新/标为完成后立即依据权威入库行对齐闹钟与通知状态（含周期Vikunja重排）
                    if (action.actionType == "TOGGLE_DONE") {
                        todoAlarmScheduler.dismissNotificationAndRinging(mergedDomain.id)
                    }
                    if (mergedDomain.done) {
                        todoAlarmScheduler.cancelAllForTodo(mergedDomain.id)
                        todoAlarmScheduler.dismissNotificationAndRinging(mergedDomain.id)
                    } else if (!mergedDomain.dueDate.isNullOrBlank()) {
                        todoAlarmScheduler.scheduleReminder(mergedDomain)
                    } else {
                        todoAlarmScheduler.cancelReminder(mergedDomain.id)
                    }
                } catch (e: HttpException) {
                    if (e.code() == 404) {
                        Log.w(TAG, "Task $taskId returned 404 on update, dropping action ${action.actionId}")
                        return SyncOutcome.Drop
                    }
                    throw e
                }
                return SyncOutcome.Success
            }
            "DELETE" -> {
                if (taskId <= 0) {
                    if (rawLocalId in pendingTodoCreateIds) {
                        return SyncOutcome.PrerequisiteWait
                    } else {
                        todoDao.deleteById(taskId)
                        todoAlarmScheduler.cancelAllForTodo(taskId)
                        return SyncOutcome.Drop
                    }
                }
                try {
                    vikunjaApi.deleteTask(taskId)
                } catch (e: HttpException) {
                    if (e.code() == 404) {
                        // 远端已删除，安全忽略出队
                    } else {
                        throw e
                    }
                }
                // 修复 W1 (问题112): 同批消费 [CREATE(-ts), DELETE(-ts)] 时 CREATE 会写入正数远端行，DELETE 必须同步清理本地正数行
                todoDao.deleteById(taskId)
                todoAlarmScheduler.cancelAllForTodo(taskId)
                return SyncOutcome.Success
            }
            else -> return SyncOutcome.Drop
        }
    }

    private suspend fun promoteCreatedMemo(
        localEntityId: String,
        remoteMemo: MemoDto,
        tempFilesToDelete: List<String>,
        idRemap: MutableMap<String, String>
    ): SyncOutcome {
        memoDao.deleteByName(localEntityId)
        val currentUserId = tokenManager.getCachedMemosUserId()
        val currentUsername = tokenManager.getCachedMemosUsername()
        val populated = remoteMemo.copy(
            creator = remoteMemo.creator ?: currentUserId,
            creatorName = currentUsername
        )
        memoDao.insertMemo(populated.toEntity())
        markMemoRecentlySynced(remoteMemo.name)
        // 问题 199 (I2)：重映射同批及跨批后续 MEMO 动作与当前本地 ID 的引用
        idRemap[localEntityId] = remoteMemo.name
        pendingActionDao.remapMemoEntityId(localEntityId, remoteMemo.name)
        tempFilesToDelete.forEach { path ->
            try { File(path).delete() } catch (_: Exception) {}
        }
        return SyncOutcome.Success
    }

    private suspend fun processMemoAction(
        action: PendingActionEntity,
        idRemap: MutableMap<String, String>,
        pendingMemoCreateIds: Set<String>,
        onFailureNote: (String) -> Unit = {}
    ): SyncOutcome {
        val token = tokenManager.getMemosToken().ifBlank { tokenManager.getCachedMemosToken() }
        if (token.isBlank()) {
            // 关键修复 W4: Token 为空表示前置依赖未就绪，返回 PrerequisiteWait 留队等待，绝不出队！
            Log.w(TAG, "[SyncQueue] 日记 token is blank, action ${action.actionId} waiting in PrerequisiteWait")
            return SyncOutcome.PrerequisiteWait
        }

        when (action.actionType) {
            "CREATE" -> {
                val localMemos = memoDao.getLocalMemos()
                val targetEntity = localMemos.find { it.name == action.localEntityId } ?: run {
                    Log.w(TAG, "Memo CREATE target entity ${action.localEntityId} not found locally, dropping action ${action.actionId}")
                    return SyncOutcome.Drop
                }
                val targetDto = targetEntity.toDto()

                val payloadObj = try {
                    if (action.payloadJson.isNotBlank()) org.json.JSONObject(action.payloadJson) else org.json.JSONObject()
                } catch (_: Exception) {
                    org.json.JSONObject()
                }
                val clientSyncKey = payloadObj.optString("clientSyncKey").ifBlank { null }

                // 关键优化 (Vikunja 2 / W5 & N2): 读取上一轮已成功上传的附件，使用「槽位索引 + 路径/文件名」作为幂等键避免同便签同名图相互覆盖
                val alreadyUploadedAttachmentsJson = payloadObj.optString("alreadyUploadedAttachments").ifBlank { null }
                val alreadyUploadedMap = linkedMapOf<String, MemoAttachmentDto>()
                if (!alreadyUploadedAttachmentsJson.isNullOrBlank()) {
                    try {
                        val decodedMap: Map<String, MemoAttachmentDto> = jsonParser.decodeFromString(alreadyUploadedAttachmentsJson)
                        alreadyUploadedMap.putAll(decodedMap)
                    } catch (_: Exception) {
                        try {
                            val list: List<MemoAttachmentDto> = jsonParser.decodeFromString(alreadyUploadedAttachmentsJson)
                            list.forEachIndexed { idx, item ->
                                val key = attachmentDedupeKey(idx, item)
                                if (key.isNotBlank()) {
                                    alreadyUploadedMap[key] = item
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }

                val tempFilesToDelete = mutableListOf<String>()
                val savedFilesJson = payloadObj.optString("tempFilesToDelete").ifBlank { null }
                if (!savedFilesJson.isNullOrBlank()) {
                    try {
                        val arr = org.json.JSONArray(savedFilesJson)
                        for (i in 0 until arr.length()) {
                            tempFilesToDelete.add(arr.getString(i))
                        }
                    } catch (_: Exception) {}
                }

                // 关键对账机制 W1: 若存在 clientSyncKey，创建前先通过 GET 对账检索
                if (!clientSyncKey.isNullOrBlank()) {
                    val existingMemo = try {
                        val resp = memosApi.getMemos(
                            pageSize = 100,
                            filter = "content.contains('<!--sync:$clientSyncKey-->')"
                        )
                        resp.memos.firstOrNull { it.content.contains("<!--sync:$clientSyncKey-->") }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Memo reconciliation GET failed for action ${action.actionId}: ${e.message}, retrying safely")
                        onFailureNote(e.localizedMessage ?: e.message ?: "Memo reconciliation GET failed")
                        return SyncOutcome.TransientRetry
                    }

                    if (existingMemo != null) {
                        Log.i(TAG, "Memo reconciliation match found for action ${action.actionId} with remote memo ${existingMemo.name}, recovering without duplicate create")
                        return promoteCreatedMemo(action.localEntityId, existingMemo, tempFilesToDelete, idRemap)
                    }
                }

                // 上传本地离线照片资源 (支持按位置+路径幂等断点复用与防孤儿文件)
                val uploadedAttachments = mutableListOf<MemoAttachmentDto>()
                var hasNewUploads = false

                targetDto.attachments.forEachIndexed { index, att ->
                    val link = att.externalLink
                    val key = attachmentDedupeKey(index, att)
                    if (alreadyUploadedMap.containsKey(key)) {
                        // 关键幂等复用：同一槽位上一轮已上传成功，直接复用，绝不重复调用 uploadAttachment
                        Log.i(TAG, "Reusing already uploaded attachment: $key for memo action ${action.actionId}")
                        uploadedAttachments.add(alreadyUploadedMap[key]!!)
                    } else if (link != null && link.startsWith("file://")) {
                        val filePath = link.removePrefix("file://")
                        val file = File(filePath)
                        if (file.exists() && file.isFile) {
                            // 硬门槛拦截 W2: 超过 8MB 拒绝处理，避免 OOM
                            if (file.length() > MAX_IMAGE_FILE_SIZE_BYTES) {
                                Log.e(TAG, "Memo photo file ${file.absolutePath} exceeds 8MB limit (${file.length()} bytes)")
                                return SyncOutcome.PermanentFailure
                            }

                            val base64 = java.util.Base64.getEncoder().encodeToString(file.readBytes())
                            val uploadReq = CreateAttachmentRequest(
                                filename = att.filename ?: "image_${System.currentTimeMillis()}.jpg",
                                type = att.type ?: "image/jpeg",
                                content = base64
                            )
                            val uploadResult = memosApi.uploadAttachment(uploadReq)
                            uploadedAttachments.add(uploadResult)
                            alreadyUploadedMap[key] = uploadResult
                            if (!tempFilesToDelete.contains(file.absolutePath)) {
                                tempFilesToDelete.add(file.absolutePath)
                            }
                            hasNewUploads = true
                        } else {
                            Log.w(TAG, "Local attachment file missing, skipping dead file:// ref: $filePath")
                        }
                    } else {
                        uploadedAttachments.add(att)
                    }
                }

                // 若有新上传的附件，立即持久化回写至 payloadJson，防止随后 createMemo 抛出异常时丢失已上传结果
                if (hasNewUploads) {
                    try {
                        payloadObj.put("alreadyUploadedAttachments", jsonParser.encodeToString(alreadyUploadedMap))
                        payloadObj.put("tempFilesToDelete", org.json.JSONArray(tempFilesToDelete))
                        pendingActionDao.updatePayloadJson(action.actionId, payloadObj.toString())
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to persist alreadyUploadedAttachments to payload: ${e.message}")
                    }
                }

                // 嵌入幂等标记到 memo content 末尾
                val finalContent = if (!clientSyncKey.isNullOrBlank() && !targetDto.content.contains("<!--sync:$clientSyncKey-->")) {
                    if (targetDto.content.isBlank()) {
                        "<!--sync:$clientSyncKey-->"
                    } else {
                        "${targetDto.content}\n<!--sync:$clientSyncKey-->"
                    }
                } else {
                    targetDto.content
                }

                // 创建云端日记
                val createReq = CreateMemoRequest(
                    content = finalContent,
                    visibility = targetDto.visibility,
                    attachments = uploadedAttachments
                )
                val remoteMemo = memosApi.createMemo(createReq)
                return promoteCreatedMemo(action.localEntityId, remoteMemo, tempFilesToDelete, idRemap)
            }
            "UPDATE" -> {
                val resolvedMemoName = idRemap[action.localEntityId] ?: action.localEntityId
                if (resolvedMemoName.isBlank()) {
                    return SyncOutcome.Drop
                }
                if (resolvedMemoName.startsWith("memos/local_")) {
                    return if (pendingMemoCreateIds.contains(resolvedMemoName)) {
                        SyncOutcome.PrerequisiteWait
                    } else {
                        SyncOutcome.Drop
                    }
                }
                val payloadObj = try {
                    if (action.payloadJson.isNotBlank()) org.json.JSONObject(action.payloadJson) else return SyncOutcome.Drop
                } catch (_: Exception) {
                    return SyncOutcome.Drop
                }
                val rawContent = payloadObj.optString("content")
                if (rawContent.isBlank()) return SyncOutcome.Drop
                val visibility = payloadObj.optString("visibility", "PRIVATE").ifBlank { "PRIVATE" }

                val existingEntity = try {
                    memoDao.getAllMemos().first().find { it.name == resolvedMemoName }
                } catch (_: Exception) {
                    null
                }
                val finalContent = preserveOrAppendSyncTag(rawContent, existingEntity?.content)
                val updated = memosApi.updateMemo(
                    resolvedMemoName,
                    UpdateMemoRequest(content = finalContent, visibility = visibility)
                )
                val currentUserId = tokenManager.getCachedMemosUserId()
                val currentUsername = tokenManager.getCachedMemosUsername()
                val populated = updated.copy(
                    creator = updated.creator ?: existingEntity?.creator ?: currentUserId,
                    creatorName = updated.creatorName ?: existingEntity?.creatorName ?: currentUsername
                )
                memoDao.insertMemo(populated.toEntity())
                markMemoRecentlySynced(populated.name)
                return SyncOutcome.Success
            }
            "DELETE" -> {
                val resolvedMemoName = idRemap[action.localEntityId] ?: action.localEntityId
                if (resolvedMemoName.startsWith("memos/local_")) {
                    return if (pendingMemoCreateIds.contains(resolvedMemoName)) {
                        SyncOutcome.PrerequisiteWait
                    } else {
                        SyncOutcome.Success
                    }
                }
                val resp = memosApi.deleteMemo(resolvedMemoName)
                if (resp.isSuccessful || resp.code() == 404) {
                    return SyncOutcome.Success
                }
                throw HttpException(resp)
            }
            else -> return SyncOutcome.Drop
        }
    }

    private fun classifyException(e: Exception): SyncOutcome {
        if (e is PrerequisitePendingException) {
            return SyncOutcome.PrerequisiteWait
        }
        if (isUnrecoverable(e)) {
            return SyncOutcome.Drop
        }
        if (isPermanentClientError(e)) {
            return SyncOutcome.PermanentFailure
        }
        return SyncOutcome.TransientRetry
    }

    private fun isUnrecoverable(e: Exception): Boolean {
        if (e is HttpException) {
            // 仅 404 (实体已在远端被物理删除) 确认为不可恢复错误而直接出队
            return e.code() == 404
        }
        return false
    }

    private fun isPermanentClientError(e: Exception): Boolean {
        // 1. 本地序列化解析失败或非法参数，载荷本身损坏或字段不合规，重放必然失败
        if (e is SerializationException || e is IllegalArgumentException) {
            return true
        }
        // 2. HTTP 4xx 客户端格式/载荷校验错误（如 400 Bad Request、422 Unprocessable Entity）
        // 排除：
        // - 401 Unauthorized / 403 Forbidden: 认证凭据失效或过期，属于可恢复状态，不可打入死信消耗重试
        // - 404 Not Found: 实体已在远端删除，由 isUnrecoverable 直接安全出队
        // - 408 Request Timeout: 请求超时，属网络瞬时错误
        // - 429 Too Many Requests: 接口频控限流，稍后重试即可
        if (e is HttpException) {
            val code = e.code()
            return code in 400..499 && code !in listOf(401, 403, 404, 408, 429)
        }
        return false
    }

    private suspend fun processFeedbackAction(
        action: PendingActionEntity,
        onFailureNote: (String) -> Unit = {}
    ): SyncOutcome {
        val api = feedbackApi?.get()
        val jsonParser = json
        if (api == null || jsonParser == null) {
            Log.w(TAG, "[SyncQueue] FeedbackApiService or Json not provided, cannot process FEEDBACK action")
            return SyncOutcome.TransientRetry
        }

        val payload = action.payloadJson
        if (payload.isBlank()) {
            Log.w(TAG, "[SyncQueue] FEEDBACK action ${action.actionId} has empty payload, dropping")
            return SyncOutcome.Drop
        }

        val request = try {
            jsonParser.decodeFromString<FeedbackRequest>(payload)
        } catch (e: Exception) {
            Log.e(TAG, "[SyncQueue] Failed to deserialize FEEDBACK action payload: ${e.message}", e)
            return SyncOutcome.PermanentFailure
        }

        val clientSyncKey = try {
            org.json.JSONObject(payload).optString("clientSyncKey").ifBlank { null }
        } catch (_: Exception) {
            null
        } ?: request.clientSyncKey

        // 关键对账机制 W4 (问题82 复开修复): 创建前按 cursor 分页检索 clientSyncKey；若对账 GET 失败或非 2xx 一律返回 TransientRetry，绝不盲目放行 POST
        if (!clientSyncKey.isNullOrBlank()) {
            val existingItem = try {
                var matched: online.liukoushuiblog.hub.data.model.FeedbackItem? = null
                var cursor: String? = null
                var page = 0
                val deadlineMs = System.currentTimeMillis() + 3_000L
                while (page < 20) {
                    val listResp = api.getFeedbackList(limit = 100, cursor = cursor)
                    if (!listResp.isSuccessful) {
                        Log.w(TAG, "[SyncQueue] FEEDBACK reconciliation GET HTTP ${listResp.code()} for action ${action.actionId}, retrying safely")
                        onFailureNote("FEEDBACK reconciliation GET HTTP ${listResp.code()}")
                        return SyncOutcome.TransientRetry
                    }
                    val body = listResp.body()
                    matched = body?.items?.firstOrNull { it.clientSyncKey == clientSyncKey }
                    if (matched != null) break
                    cursor = body?.nextCursor?.takeIf { it.isNotBlank() }
                    if (cursor == null || body?.items.isNullOrEmpty()) break
                    page++
                    if (System.currentTimeMillis() >= deadlineMs) {
                        Log.w(TAG, "[SyncQueue] FEEDBACK reconciliation hit 3s time budget at page=$page for action ${action.actionId}, aborting lookback safely")
                        onFailureNote("FEEDBACK reconciliation time budget exceeded at page=$page")
                        return SyncOutcome.TransientRetry
                    }
                }
                if (matched == null && cursor != null && page >= 20) {
                    Log.w(TAG, "[SyncQueue] FEEDBACK reconciliation reached max page limit ($page) for action ${action.actionId}")
                }
                matched
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[SyncQueue] FEEDBACK reconciliation GET failed for action ${action.actionId}: ${e.message}, retrying safely")
                onFailureNote(e.localizedMessage ?: e.message ?: "FEEDBACK reconciliation GET failed")
                return SyncOutcome.TransientRetry
            }

            if (existingItem != null) {
                Log.i(TAG, "[SyncQueue] FEEDBACK reconciliation match found for action ${action.actionId} with remote id ${existingItem.id}, recovering without duplicate create")
                return SyncOutcome.Success
            }
        }

        val finalRequest = if (request.clientSyncKey.isNullOrBlank() && !clientSyncKey.isNullOrBlank()) {
            request.copy(clientSyncKey = clientSyncKey)
        } else {
            request
        }

        return try {
            val response = api.submitFeedback(finalRequest)
            if (response.isSuccessful && response.body()?.code == 0) {
                Log.i(TAG, "[SyncQueue] FEEDBACK action ${action.actionId} synced successfully: ${response.body()?.data?.id}")
                SyncOutcome.Success
            } else {
                val httpCode = response.code()
                val apiCode = response.body()?.code ?: 0
                Log.w(TAG, "[SyncQueue] FEEDBACK action ${action.actionId} failed: HTTP $httpCode, apiCode=$apiCode")
                onFailureNote("FEEDBACK submit HTTP $httpCode (apiCode=$apiCode)")
                if (httpCode in 400..499 && httpCode != 408 && httpCode != 429) {
                    SyncOutcome.PermanentFailure
                } else {
                    SyncOutcome.TransientRetry
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "[SyncQueue] FEEDBACK action ${action.actionId} network error: ${e.message}")
            onFailureNote(e.localizedMessage ?: e.message ?: "FEEDBACK network error")
            SyncOutcome.TransientRetry
        }
    }
}
