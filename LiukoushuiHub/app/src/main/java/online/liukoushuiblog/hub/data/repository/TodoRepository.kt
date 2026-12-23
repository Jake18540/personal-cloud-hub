package online.liukoushuiblog.hub.data.repository

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.core.sync.OfflineSyncWorker
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.model.VikunjaTaskDto
import online.liukoushuiblog.hub.data.model.sortedForDisplay
import online.liukoushuiblog.hub.data.model.toDomain
import online.liukoushuiblog.hub.data.model.toVikunjaDto
import online.liukoushuiblog.hub.widget.TodoGlanceWidget
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TodoRepository private constructor(
    private val context: Context?,
    private val vikunjaApi: VikunjaApiService,
    private val todoDao: TodoDao,
    private val syncEngine: OfflineSyncEngine,
    private val alarmScheduler: TodoAlarmScheduler,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vikunjaApi: VikunjaApiService,
        todoDao: TodoDao,
        syncEngine: OfflineSyncEngine,
        alarmScheduler: TodoAlarmScheduler
    ) : this(context, vikunjaApi, todoDao, syncEngine, alarmScheduler, false)

    constructor(
        vikunjaApi: VikunjaApiService,
        todoDao: TodoDao,
        syncEngine: OfflineSyncEngine,
        alarmScheduler: TodoAlarmScheduler
    ) : this(null, vikunjaApi, todoDao, syncEngine, alarmScheduler, true)

    companion object {
        const val DEFAULT_PROJECT_ID = 1L
        private const val TAG = "TodoRepository"

        /** 当前待办账号的默认项目 id（私有数据库首次登录时由服务端返回并保存；旧数据回落 1）。 */
        fun resolvedTodoProjectId(): Long =
            online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedTodoProjectId()
                ?.takeIf { it > 0 } ?: DEFAULT_PROJECT_ID
    }

    // 修复 N3: 单调自增序列生成器，结合持久化存储防护系统时钟回拨可能导致的主键碰撞风险
    private val tempIdCounter: AtomicLong by lazy {
        val prefs = context?.getSharedPreferences("todo_id_generator", Context.MODE_PRIVATE)
        val lastIssued = prefs?.getLong("last_issued_temp_id", 0L) ?: 0L
        val now = System.currentTimeMillis()
        val initial = if (now > lastIssued) now else lastIssued + 1000L
        prefs?.edit()?.putLong("last_issued_temp_id", initial)?.apply()
        AtomicLong(initial)
    }
    // 修复 R7: 追踪内存中正在发起的建单任务，杜绝弱网耗时期间被并发的孤儿回收逻辑误删
    private val inFlightTempIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    // 修复 W9 (问题107): 保护并发 create/update/toggle 与全量快照淘汰之间的互斥与时间水位
    private val repoMutationMutex = kotlinx.coroutines.sync.Mutex()
    private val recentlyMutatedTodoTimestamps = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    private fun markTodoRecentlyMutated(todoId: Long, nowMillis: Long = System.currentTimeMillis()) {
        if (todoId > 0L) {
            recentlyMutatedTodoTimestamps[todoId] = nowMillis
            val cutoff = nowMillis - 120_000L
            recentlyMutatedTodoTimestamps.entries.removeIf { it.value < cutoff }
        }
    }

    // 离线待同步操作数流
    val pendingSyncCountFlow: Flow<Int> = syncEngine.pendingCountFlow

    // 死信失败操作数流 (永久性错误无法同步)
    val deadLetterCountFlow: Flow<Int> = syncEngine.deadLetterCountFlow

    suspend fun retryDeadLetters() {
        syncEngine.retryAllDeadLetters()
        context?.let { OfflineSyncWorker.schedule(it, forceReplace = true) }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            syncEngine.processPendingQueue()
        }
    }

    suspend fun clearDeadLetters() {
        syncEngine.clearAllDeadLetters()
    }

    // 本地 Room 响应式数据流 (离线优先)
    val localTodosFlow: Flow<List<TodoItem>> = todoDao.getAllTodosFlow().map { entities ->
        entities.map { it.toDomain() }
    }

    suspend fun getLocalTodoById(id: Long): TodoItem? = todoDao.getTodoById(id)?.toDomain()

    suspend fun hasVikunjaCredentials(): Boolean = syncEngine.hasVikunjaCredentials()

    /**
     * 极速同步: 直接与 Vikunja 真实源同步，并更新本地 Room 缓存
     */
    suspend fun fetchFastTodos(): Result<List<TodoItem>> = fetchAllTasksFromVikunja()

    /**
     * 完整同步: 向 Vikunja 后端同步所有任务并刷新本地 Room 数据库
     * 采用增量保护合并策略：循环拉取全部页码打破 100 条截断上限；严格保护本地未同步、死信及枚举期间并发新建/变更的Vikunja，杜绝误删误冲
     */
    suspend fun fetchAllTasksFromVikunja(): Result<List<TodoItem>> = runCatchingCancellable {
        // 关键闸门 P1 & Gate 1: 当未配置 Vikunja凭据 时，直接返回本地Vikunja，零网络请求
        if (!syncEngine.hasVikunjaCredentials()) {
            Log.w(TAG, "fetchAllTasksFrom待办: 未配置 待办凭据，仅加载本地待办 (单机模式)")
            return@runCatchingCancellable todoDao.getAllTodos().map { it.toDomain() }
        }

        // 1. 领养未配置凭据期间在本地离线创建的负数任务至同步队列 (修复 59)
        migrateLocalTasksToSyncQueue()

        // 2. 尝试先行消化积压的离线同步队列
        try {
            syncEngine.processPendingQueue()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}

        // 3. 记录枚举起始水位，循环分页拉取全部远端Vikunja任务，破除 100 条硬上限
        val enumStartMillis = System.currentTimeMillis()
        val allTasks = mutableListOf<VikunjaTaskDto>()
        var currentPage = 1
        val pageSize = 100
        var isEnumerationComplete = false

        while (true) {
            val pageTasks = vikunjaApi.getAllTasks(page = currentPage, perPage = pageSize)
            if (pageTasks.isEmpty()) {
                isEnumerationComplete = true
                break
            }
            allTasks.addAll(pageTasks)
            // 修复 R1: 严禁将 size < pageSize 作为完成判定（服务端 maxitemsperpage 上限会导致多页被截断而误判完成并误删未返回行）
            // 仅以 pageTasks.isEmpty() 作为终局判定；达到安全上限时标记未完成跳过删除
            if (currentPage >= 50) {
                // 达到 5000 条安全保护上限，判定为未完整枚举，绝不执行本地清理
                isEnumerationComplete = false
                break
            }
            currentPage++
        }

        // 4. 在仓库级突变互斥锁内执行对账删除与覆盖写回，防止枚举期间并发 createTask/updateTask/toggleTaskDone 刚提升的正数行与闹钟被旧快照误删
        var sortedItems: List<TodoItem> = emptyList()
        repoMutationMutex.lock()
        try {
            val pendingTodoIds = syncEngine.getPendingTodoIds()
            val deadLetterTodoIds = syncEngine.getDeadLetterTodoIds()
            val allReferencedTodoIds = syncEngine.getAllReferencedTodoIds()
            val mutatedDuringOrAfterEnum = recentlyMutatedTodoTimestamps.entries
                .asSequence()
                .filter { it.value >= enumStartMillis }
                .map { it.key }
                .toSet()
            val preservedIds = pendingTodoIds + deadLetterTodoIds + mutatedDuringOrAfterEnum

            val currentLocalEntities = todoDao.getAllTodos()
            val localUrgentMap = currentLocalEntities.associate { it.id to it.isUrgent }
            // 将历史遗留的非 UTC Z 格式 (+08:00 等) 本地 dueDate 原地归一化，确保 Room ORDER BY dueDate 严格按时间顺序排列
            for (localEntity in currentLocalEntities) {
                val rawDue = localEntity.dueDate
                if (!rawDue.isNullOrBlank()) {
                    val canonical = DateTimeUtils.normalizeIsoToUtc(rawDue)
                    if (canonical != null && canonical != rawDue) {
                        todoDao.insert(localEntity.copy(dueDate = canonical))
                    }
                }
            }

            sortedItems = allTasks.map { dto ->
                val domain = dto.toDomain()
                val preservedUrgent = domain.isUrgent || (localUrgentMap[domain.id] == true)
                domain.copy(isUrgent = preservedUrgent)
            }.sortedForDisplay()
            val remoteIds = sortedItems.map { it.id }.toSet()

            // 4. 安全移除远端已物理删除且本地无 pending/死信/枚举期并发变更的任务
            // 关键约束 W1: 仅在完整枚举成功时才执行删除，若异常中断或触碰最大页数上限则跳过删除只做 upsert
            if (isEnumerationComplete) {
                for (localEntity in currentLocalEntities) {
                    if (localEntity.id > 0 && localEntity.id !in remoteIds && localEntity.id !in preservedIds) {
                        // 修复 W2 & Nit 2 & 问题121: 删除本地行时同步取消其精确闹钟、延后提醒与常驻通知
                        alarmScheduler.cancelAllForTodo(localEntity.id)
                        dismissNotificationAndRinging(localEntity.id)
                        todoDao.deleteById(localEntity.id)
                    }
                }
            }

            // 4.5. 负数临时孤儿行回收机制
            // 关键修复 50 & 59: 仅当负数行既不在待同步列表、也不在死信队列中（即不在 allReferencedTodoIds 中）且未在内存 inflight 时才判定为历史崩溃残留孤儿行安全清理
            for (localEntity in currentLocalEntities) {
                if (localEntity.id < 0 && localEntity.id !in allReferencedTodoIds && localEntity.id !in inFlightTempIds) {
                    Log.w(TAG, "Cleaning up orphan negative task ${localEntity.id}: ${localEntity.title}")
                    alarmScheduler.cancelAllForTodo(localEntity.id)
                    todoDao.deleteById(localEntity.id)
                }
            }

            // 5. 写入远端最新数据，但排除本地尚未同步、死信保留或并发新改动的条目，杜绝覆盖本地修改 (关键修复 50 & 107)
            val toUpsert = sortedItems.filter { it.id !in preservedIds }
            if (toUpsert.isNotEmpty()) {
                todoDao.insertAll(toUpsert.map { it.toEntity() })
            }
        } finally {
            repoMutationMutex.unlock()
        }

        triggerWidgetUpdate()

        // 6. 修复 W5: 闹钟重排与网络刷新结果彻底解耦，捕获所有非致命异常，绝不拖垮刷新结果
        try {
            val latestLocal = todoDao.getAllTodos().map { it.toDomain() }
            alarmScheduler.rescheduleAll(latestLocal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "rescheduleAll failed non-critically", e)
        }

        sortedItems
    }

    /**
     * 切换任务完成状态 (乐观更新本地 + 离线优先队列机制，兼容 Vikunja 周期Vikunja推进下一期与闹钟重排)
     */
    suspend fun toggleTaskDone(task: TodoItem): Result<TodoItem> = runCatchingCancellable {
        val hasCreds = syncEngine.hasVikunjaCredentials()
        // 以互斥锁内的最新本地状态作为基准翻转，防止快照连点或重放前触发反向写入 (W3)
        repoMutationMutex.lock()
        val updated = try {
            val authoritative = todoDao.getTodoById(task.id)?.toDomain() ?: task
            val next = if (!hasCreds && !authoritative.done && authoritative.isRecurring) {
                authoritative.copy(
                    done = false,
                    dueDate = online.liukoushuiblog.hub.data.model.TodoRecurrenceUtils.advanceDueDateUtc(
                        currentDueDate = authoritative.dueDate,
                        repeatAfter = authoritative.repeatAfter,
                        repeatMode = authoritative.repeatMode
                    )
                )
            } else {
                authoritative.copy(done = !authoritative.done)
            }
            markTodoRecentlyMutated(next.id)
            todoDao.insert(next.toEntity())
            next
        } finally {
            repoMutationMutex.unlock()
        }
        reconcileReminderAndWidget(updated, stopCurrentAlert = updated.done || updated.isRecurring)
        // 关键闸门 P1 & Gate 1: 当未配置 Vikunja凭据 时，本地操作即终局，绝不发网络请求与入队
        if (!hasCreds) {
            return@runCatchingCancellable updated
        }
        val enqueueToggle = suspend {
            syncEngine.enqueueAction(
                entityType = "TODO",
                actionType = "TOGGLE_DONE",
                localEntityId = task.id.toString(),
                payloadJson = """{"done":${updated.done}}"""
            )
            context?.let { OfflineSyncWorker.schedule(it) }
            updated
        }
        if (task.id < 0) {
            return@runCatchingCancellable enqueueToggle()
        }
        try {
            val remoteBaseline = vikunjaApi.getTask(task.id)
            val remoteUpdated = vikunjaApi.updateTask(task.id, remoteBaseline.copy(done = updated.done))
            val merged = remoteUpdated.toDomain().copy(isUrgent = updated.isUrgent)
            repoMutationMutex.lock()
            try {
                markTodoRecentlyMutated(merged.id)
                todoDao.insert(merged.toEntity())
            } finally {
                repoMutationMutex.unlock()
            }
            // 对齐服务端权威状态：若为周期Vikunja，Vikunja 会保持 done=false 并推后 dueDate，此处必须立即重排下一期闹钟
            reconcileReminderAndWidget(merged, stopCurrentAlert = merged.done)
            merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 离线优先降级：持久化记录至离线队列，由 WorkManager 恢复重试，保障离线操作不回滚不丢失
            enqueueToggle()
        }
    }.onFailure { if (it is CancellationException) throw it }

    /**
     * 创建新Vikunja任务 (乐观落库 + 离线队列降级，支持飞行模式无网随手记)
     */
    suspend fun createTask(
        title: String,
        description: String = "",
        priority: Int = 0,
        dueDate: String? = null,
        isUrgent: Boolean = false,
        repeatAfter: Long = 0L,
        repeatMode: Int = 0,
        projectId: Long = DEFAULT_PROJECT_ID,
        onLocalPersisted: ((TodoItem) -> Unit)? = null,
        onPromoted: ((oldTempId: Long, syncedTask: TodoItem) -> Unit)? = null
    ): Result<TodoItem> = runCatchingCancellable {
        val effectiveProjectId = if (projectId == DEFAULT_PROJECT_ID) resolvedTodoProjectId() else projectId
        val normalizedDueDate = resolveValidatedDueDate(dueDate)
        val cleanRepeatAfter = repeatAfter.coerceAtLeast(0L)
        val cleanRepeatMode = repeatMode.coerceIn(0, 2)
        // 修复 W3 & N3: 使用原子单调递增负数并持久化种子，防护时钟回拨碰撞
        val seq = tempIdCounter.incrementAndGet()
        try {
            context?.getSharedPreferences("todo_id_generator", Context.MODE_PRIVATE)
                ?.edit()?.putLong("last_issued_temp_id", seq)?.apply()
        } catch (_: Exception) {}
        val tempId = -seq
        inFlightTempIds.add(tempId)
        try {
            val localTask = TodoItem(
                id = tempId,
                title = title,
                description = description,
                done = false,
                priority = priority,
                dueDate = normalizedDueDate,
                isUrgent = isUrgent,
                repeatAfter = cleanRepeatAfter,
                repeatMode = cleanRepeatMode
            )
            // 关键闸门 P1 & Gate 1: 当未配置 Vikunja凭据 时，本地操作即终局，绝不发网络请求与入队
            if (!syncEngine.hasVikunjaCredentials()) {
                todoDao.insert(localTask.toEntity())
                onLocalPersisted?.invoke(localTask)
                reconcileReminderAndWidget(localTask, stopCurrentAlert = false)
                return@runCatchingCancellable localTask
            }

            // 关键原子事务改造 (Vikunja 4 / 问题 76):
            // 本地落库负数实体与离线 pending_actions 队列动作合并至单一数据库事务中原子提交。
            // 杜绝先存负数实体、在网络请求前或途中进程被杀导致负数孤儿行失去队列引用而被误删。
            val clientSyncKey = java.util.UUID.randomUUID().toString()
            val payload = buildTodoPayload(
                title = title,
                description = description,
                priority = priority,
                dueDate = normalizedDueDate,
                isUrgent = isUrgent,
                repeatAfter = cleanRepeatAfter,
                repeatMode = cleanRepeatMode,
                projectId = effectiveProjectId,
                clientSyncKey = clientSyncKey
            )
            val pendingAction = PendingActionEntity(
                entityType = "TODO",
                actionType = "CREATE",
                localEntityId = tempId.toString(),
                payloadJson = payload
            )

            val actionId = todoDao.insertTodoWithPendingAction(localTask.toEntity(), pendingAction)
            onLocalPersisted?.invoke(localTask)
            triggerWidgetUpdate()
            if (!localTask.done && !localTask.dueDate.isNullOrBlank()) {
                alarmScheduler.scheduleReminder(localTask)
            }

            // 构造带 clientSyncKey 幂等埋标的 DTO 发起远端建单
            val baseDto = localTask.toVikunjaDto()
            val dtoToCreate = if (baseDto.description.isBlank()) {
                baseDto.copy(description = "<!--sync:$clientSyncKey-->")
            } else {
                baseDto.copy(description = "${baseDto.description}\n<!--sync:$clientSyncKey-->")
            }

            val created = try {
                vikunjaApi.createTask(effectiveProjectId, dtoToCreate).toDomain().copy(isUrgent = isUrgent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 远端建单因网络或服务端抖动失败：动作已在上述事务中持久化入队，只需唤醒 Worker 重试
                context?.let { OfflineSyncWorker.schedule(it) }
                return@runCatchingCancellable localTask
            }

            // 远端建单成功后的本地后处理：在互斥锁与数据库事务中原子将临时负数行替换为远端正数行，
            // 若建单途中并发发生了 AI 结构化回填或用户编辑（如 updateTask），保留本地最新字段并向远端补推同步
            var finalCreated = created
            var needsRemotePatch = false
            try {
                repoMutationMutex.lock()
                try {
                    val localBeforePromote = todoDao.getTodoById(tempId)?.toDomain()
                    val hasConcurrentUpdate = localBeforePromote != null && (
                        localBeforePromote.title != localTask.title ||
                            localBeforePromote.description != localTask.description ||
                            localBeforePromote.priority != localTask.priority ||
                            localBeforePromote.dueDate != localTask.dueDate ||
                            localBeforePromote.isUrgent != localTask.isUrgent ||
                            localBeforePromote.repeatAfter != localTask.repeatAfter ||
                            localBeforePromote.repeatMode != localTask.repeatMode ||
                            localBeforePromote.done != localTask.done
                        )
                    finalCreated = if (hasConcurrentUpdate && localBeforePromote != null) {
                        needsRemotePatch = true
                        created.copy(
                            title = localBeforePromote.title,
                            description = online.liukoushuiblog.hub.data.model.preserveOrAppendSyncTag(
                                localBeforePromote.description,
                                created.description
                            ),
                            done = localBeforePromote.done,
                            priority = localBeforePromote.priority,
                            dueDate = localBeforePromote.dueDate,
                            isUrgent = localBeforePromote.isUrgent,
                            repeatAfter = localBeforePromote.repeatAfter,
                            repeatMode = localBeforePromote.repeatMode
                        )
                    } else {
                        created
                    }
                    markTodoRecentlyMutated(finalCreated.id)
                    todoDao.promoteTempTodoToSynced(tempId, finalCreated.toEntity(), actionId)
                } finally {
                    repoMutationMutex.unlock()
                }
                if (needsRemotePatch) {
                    try {
                        vikunjaApi.updateTask(finalCreated.id, finalCreated.toVikunjaDto())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        syncEngine.enqueueAction(
                            entityType = "TODO",
                            actionType = "UPDATE_DETAIL",
                            localEntityId = finalCreated.id.toString(),
                            payloadJson = buildTodoPayload(
                                title = finalCreated.title,
                                description = finalCreated.description,
                                priority = finalCreated.priority,
                                dueDate = finalCreated.dueDate,
                                isUrgent = finalCreated.isUrgent,
                                repeatAfter = finalCreated.repeatAfter,
                                repeatMode = finalCreated.repeatMode
                            )
                        )
                        context?.let { OfflineSyncWorker.schedule(it) }
                    }
                }
                onPromoted?.invoke(tempId, finalCreated)
                online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.remapTodoId(context, tempId, finalCreated.id)
                alarmScheduler.cancelAllForTodo(tempId)
                dismissNotificationAndRinging(tempId)
                if (!finalCreated.done && !finalCreated.dueDate.isNullOrBlank()) {
                    alarmScheduler.scheduleReminder(finalCreated)
                }
                triggerWidgetUpdate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Local post-processing failed after createTask success for id ${created.id}: ${e.message}", e)
            }
            finalCreated
        } finally {
            inFlightTempIds.remove(tempId)
        }
    }

    /**
     * 编辑Vikunja任务详情 (更新标题、描述、优先级、截止日期、强提醒、重复周期，乐观更新本地 + 离线队列降级)
     */
    suspend fun updateTask(
        task: TodoItem,
        title: String,
        description: String = "",
        priority: Int = 0,
        dueDate: String? = null,
        isUrgent: Boolean = false,
        repeatAfter: Long = task.repeatAfter,
        repeatMode: Int = task.repeatMode
    ): Result<TodoItem> = runCatchingCancellable {
        val normalizedDueDate = resolveValidatedDueDate(dueDate)
        val cleanRepeatAfter = repeatAfter.coerceAtLeast(0L)
        val cleanRepeatMode = repeatMode.coerceIn(0, 2)
        // 关键保护 B4 & N1: updateTask 时保留已有的 sync tag，并显式写入或剥离强提醒控制标记
        val syncPreservedDescription = online.liukoushuiblog.hub.data.model.preserveOrAppendSyncTag(description, task.description)
        val finalDescription = online.liukoushuiblog.hub.data.model.syncUrgentMarker(syncPreservedDescription, isUrgent)
        val updated = task.copy(
            title = title,
            description = finalDescription,
            priority = priority,
            dueDate = normalizedDueDate,
            isUrgent = isUrgent,
            repeatAfter = cleanRepeatAfter,
            repeatMode = cleanRepeatMode
        )
        repoMutationMutex.lock()
        try {
            markTodoRecentlyMutated(updated.id)
            todoDao.insert(updated.toEntity())
        } finally {
            repoMutationMutex.unlock()
        }
        reconcileReminderAndWidget(updated, stopCurrentAlert = false)
        // 关键闸门 P1 & Gate 1: 当未配置 Vikunja凭据 时，本地操作即终局，绝不发网络请求与入队
        if (!syncEngine.hasVikunjaCredentials()) {
            return@runCatchingCancellable updated
        }
        val enqueueUpdate = suspend {
            val payload = buildTodoPayload(
                title = title,
                description = finalDescription,
                priority = priority,
                dueDate = normalizedDueDate,
                isUrgent = isUrgent,
                repeatAfter = cleanRepeatAfter,
                repeatMode = cleanRepeatMode
            )
            syncEngine.enqueueAction(
                entityType = "TODO",
                actionType = "UPDATE_DETAIL",
                localEntityId = task.id.toString(),
                payloadJson = payload
            )
            context?.let { OfflineSyncWorker.schedule(it) }
            updated
        }
        if (task.id < 0) {
            return@runCatchingCancellable enqueueUpdate()
        }
        try {
            val remote = vikunjaApi.updateTask(task.id, updated.toVikunjaDto()).toDomain().copy(isUrgent = isUrgent)
            repoMutationMutex.lock()
            try {
                markTodoRecentlyMutated(remote.id)
                todoDao.insert(remote.toEntity())
            } finally {
                repoMutationMutex.unlock()
            }
            reconcileReminderAndWidget(remote, stopCurrentAlert = remote.done)
            remote
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 离线优先降级：网络异常时持久化入队，由 WorkManager 恢复重试，保障离线编辑不回滚
            enqueueUpdate()
        }
    }

    /**
     * 删除任务 (乐观删除本地 + 离线队列降级)
     */
    suspend fun deleteTask(task: TodoItem): Result<Unit> = runCatchingCancellable {
        todoDao.deleteById(task.id)
        triggerWidgetUpdate()
        alarmScheduler.cancelAllForTodo(task.id)
        dismissNotificationAndRinging(task.id)
        // 关键闸门 P1 & Gate 1: 当未配置 Vikunja凭据 时，本地删除即终局，绝不发网络请求与入队
        if (!syncEngine.hasVikunjaCredentials()) {
            return@runCatchingCancellable
        }
        val enqueueDelete = suspend {
            syncEngine.enqueueAction(
                entityType = "TODO",
                actionType = "DELETE",
                localEntityId = task.id.toString()
            )
            context?.let { OfflineSyncWorker.schedule(it) }
        }
        if (task.id < 0) {
            enqueueDelete()
            return@runCatchingCancellable
        }
        try {
            vikunjaApi.deleteTask(task.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 离线优先降级：网络异常时持久化入队，由 WorkManager 恢复重试，保障离线删除不回滚
            enqueueDelete()
        }
    }

    /**
     * 事务级批量删除Vikunja（#12 修复）：一次性在 Room 中原子移除并同步清理闹钟/通知/小组件，杜绝逐条删除回闪。
     */
    suspend fun deleteTasksBatch(tasks: List<TodoItem>): Result<Unit> = runCatchingCancellable {
        if (tasks.isEmpty()) return@runCatchingCancellable
        val ids = tasks.map { it.id }.distinct()
        val hasCredentials = syncEngine.hasVikunjaCredentials()
        // 问题113/116：本地删除与负数临时 ID 的 DELETE 入队必须同事务（原 deleteTodosBatchTransactional 零调用）。
        val pendingDeletes = if (hasCredentials) {
            tasks.filter { it.id < 0L }.map { task ->
                PendingActionEntity(
                    entityType = "TODO",
                    actionType = "DELETE",
                    localEntityId = task.id.toString()
                )
            }
        } else {
            emptyList()
        }
        todoDao.deleteTodosBatchTransactional(ids, pendingDeletes)
        triggerWidgetUpdate()
        ids.forEach { id ->
            alarmScheduler.cancelAllForTodo(id)
            dismissNotificationAndRinging(id)
        }
        if (!hasCredentials) return@runCatchingCancellable
        // 问题113：远端删除阶段不可被 UI 作用域取消打断，避免“本地已删、远端未删、队列无记录”的幽灵回归。
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            var enqueuedOffline = false
            for (task in tasks.filter { it.id >= 0L }) {
                try {
                    vikunjaApi.deleteTask(task.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    syncEngine.enqueueAction(
                        entityType = "TODO",
                        actionType = "DELETE",
                        localEntityId = task.id.toString()
                    )
                    enqueuedOffline = true
                }
            }
            if (enqueuedOffline) {
                context?.let { OfflineSyncWorker.schedule(it) }
            }
        }
    }

    /**
     * 将未配置凭据期间在本地离线单机创建的负数Vikunja任务，迁移领养至离线同步队列
     * 避免用户在后续配置 Vikunja凭据 时被孤儿清理机制物理删除 (修复 Blocker 59)
     */
    suspend fun migrateLocalTasksToSyncQueue() {
        if (!syncEngine.hasVikunjaCredentials()) return
        val allReferencedTodoIds = syncEngine.getAllReferencedTodoIds()
        val currentLocalEntities = todoDao.getAllTodos()
        var enqueuedCount = 0
        for (localEntity in currentLocalEntities) {
            if (localEntity.id < 0 && localEntity.id !in allReferencedTodoIds && localEntity.id !in inFlightTempIds) {
                Log.i(TAG, "Adopting unmanaged local task ${localEntity.id} (${localEntity.title}) into sync queue")
                val payload = buildTodoPayload(
                    title = localEntity.title,
                    description = localEntity.description,
                    priority = localEntity.priority,
                    dueDate = DateTimeUtils.normalizeIsoToUtc(localEntity.dueDate) ?: localEntity.dueDate,
                    isUrgent = localEntity.isUrgent,
                    repeatAfter = localEntity.repeatAfter,
                    repeatMode = localEntity.repeatMode,
                    projectId = resolvedTodoProjectId()
                )
                syncEngine.enqueueAction(
                    entityType = "TODO",
                    actionType = "CREATE",
                    localEntityId = localEntity.id.toString(),
                    payloadJson = payload
                )
                enqueuedCount++
            }
        }
        if (enqueuedCount > 0) {
            context?.let { OfflineSyncWorker.schedule(it) }
        }
    }

    private fun resolveValidatedDueDate(dueDate: String?): String? =
        when (val parsed = DateTimeUtils.parseDeadlineInput(dueDate)) {
            DateTimeUtils.DeadlineParseResult.Empty -> null
            is DateTimeUtils.DeadlineParseResult.Valid -> parsed.utcIso
            is DateTimeUtils.DeadlineParseResult.Invalid -> throw IllegalArgumentException(parsed.reason)
        }

    private fun buildTodoPayload(
        title: String,
        description: String,
        priority: Int,
        dueDate: String?,
        isUrgent: Boolean? = null,
        repeatAfter: Long? = null,
        repeatMode: Int? = null,
        projectId: Long? = null,
        clientSyncKey: String? = null
    ): String {
        val obj = org.json.JSONObject()
        obj.put("title", title)
        obj.put("description", description)
        obj.put("priority", priority)
        obj.put("dueDate", dueDate.orEmpty())
        if (isUrgent != null) {
            obj.put("isUrgent", isUrgent)
        }
        if (repeatAfter != null) {
            obj.put("repeatAfter", repeatAfter)
        }
        if (repeatMode != null) {
            obj.put("repeatMode", repeatMode)
        }
        if (projectId != null) {
            obj.put("projectId", projectId)
        }
        if (!clientSyncKey.isNullOrBlank()) {
            obj.put("clientSyncKey", clientSyncKey)
        }
        return obj.toString()
    }

    private suspend fun reconcileReminderAndWidget(todo: TodoItem, stopCurrentAlert: Boolean) {
        triggerWidgetUpdate()
        if (todo.done || todo.dueDate.isNullOrBlank()) {
            alarmScheduler.cancelAllForTodo(todo.id)
            if (stopCurrentAlert) {
                dismissNotificationAndRinging(todo.id)
            }
        } else {
            if (stopCurrentAlert) {
                dismissNotificationAndRinging(todo.id)
            }
            alarmScheduler.scheduleReminder(todo)
        }
    }

    private suspend fun triggerWidgetUpdate() {
        try {
            context?.let { TodoGlanceWidget().updateAll(it) }
        } catch (_: Exception) {
        }
    }

    /**
     * 修复 W1 (问题121): 应用内完成/删除Vikunja时同步撤销系统常驻通知并停止当前Vikunja的强提醒振铃
     */
    private fun dismissNotificationAndRinging(todoId: Long) {
        try {
            online.liukoushuiblog.hub.core.notification.UrgentAlarmPlayer.stopIfActiveFor(todoId)
            context?.let {
                online.liukoushuiblog.hub.core.notification.TodoNotificationHelper.cancelNotification(it, todoId)
            }
        } catch (_: Exception) {
        }
    }
}
