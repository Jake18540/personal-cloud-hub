package online.liukoushuiblog.hub.core.notification

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.data.model.TodoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TodoAlarmPolicyAndSchedulerTest {

    @Test
    fun `background silent BAL drop without already alerting still triggers audio fallback`() {
        assertTrue(
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                canUseFullScreen = true,
                canBypassBal = false,
                directLaunchThrown = false,
                isAlreadyAlerting = false
            )
        )
    }

    @Test
    fun `foreground or overlay direct launch skips fallback when notifications and FSI are enabled`() {
        assertFalse(
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                canUseFullScreen = true,
                canBypassBal = true,
                directLaunchThrown = false,
                isAlreadyAlerting = false
            )
        )
    }

    @Test
    fun `directLaunchThrown even with BAL bypass still triggers audio fallback`() {
        assertTrue(
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                canUseFullScreen = true,
                canBypassBal = true,
                directLaunchThrown = true,
                isAlreadyAlerting = false
            )
        )
    }

    @Test
    fun `disabled notifications or FSI always triggers audio fallback`() {
        assertTrue(
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = false,
                canUseFullScreen = true,
                canBypassBal = true,
                directLaunchThrown = false,
                isAlreadyAlerting = true
            )
        )
        assertTrue(
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                canUseFullScreen = false,
                canBypassBal = true,
                directLaunchThrown = false,
                isAlreadyAlerting = true
            )
        )
    }

    @Test
    fun `rescheduleAll cancels reminder when dueDate is unparseable or cleared`() {
        val cancelledReminderIds = mutableListOf<Long>()
        val scheduler = object : TodoAlarmScheduler() {
            override fun cancelReminder(todoId: Long) {
                cancelledReminderIds.add(todoId)
            }
        }

        scheduler.rescheduleAll(
            listOf(
                TodoItem(id = 42L, title = "Bad due date", dueDate = "not-a-valid-iso-date", done = false),
                TodoItem(id = 43L, title = "Empty due date", dueDate = "", done = false)
            )
        )

        assertEquals(listOf(42L, 43L), cancelledReminderIds)
    }

    @Test
    fun `TodoAlertActivity DB check rejects deleted or completed todos (W1 Issue 121)`() = runTest {
        val dao = FakeCheckTodoDao(
            mapOf(
                10L to TodoItem(id = 10L, title = "Done", done = true, priority = 3, isUrgent = true).toEntity(),
                11L to TodoItem(id = 11L, title = "Active", done = false, priority = 3, isUrgent = true).toEntity()
            )
        )

        assertFalse(TodoAlertActivity.isTodoStillActiveForAlert(dao, -1L))
        assertFalse(TodoAlertActivity.isTodoStillActiveForAlert(dao, 999L))
        assertFalse(TodoAlertActivity.isTodoStillActiveForAlert(dao, 10L))
        assertTrue(TodoAlertActivity.isTodoStillActiveForAlert(dao, 11L))
    }

    @Test
    fun `UrgentAlarmPlayer releaseMediaPlayerSafely still invokes release when stop throws in Preparing state (W2 Issue 122)`() {
        var releaseCount = 0
        UrgentAlarmPlayer.releaseMediaPlayerSafely(
            stopFn = { throw IllegalStateException("stop called in Preparing state") },
            resetFn = { throw IllegalStateException("reset failed") },
            releaseFn = { releaseCount++ }
        )
        assertEquals(1, releaseCount)

        assertFalse(
            "Orphaned session callback must be rejected even if isAlerting is true",
            UrgentAlarmPlayer.shouldAcceptAsyncPlayerCallback(
                callbackSession = 1L,
                activeSession = 2L,
                isCurrentPlayer = false,
                alerting = true
            )
        )
        assertTrue(
            UrgentAlarmPlayer.shouldAcceptAsyncPlayerCallback(
                callbackSession = 2L,
                activeSession = 2L,
                isCurrentPlayer = true,
                alerting = true
            )
        )
    }

    @Test
    fun `rescheduleAll restores persisted active snooze across reboot and drops done todo snooze (N2 Issue 125)`() {
        val dispatchedSnoozes = mutableListOf<Long>()
        val scheduler = object : TodoAlarmScheduler() {
            override fun dispatchSnoozeToAlarmManager(entry: PersistedSnooze) {
                dispatchedSnoozes.add(entry.todoId)
            }
        }

        scheduler.scheduleSnooze(todoId = 101L, title = "Active Snoozed", description = "", dueDate = null, snoozeMinutes = 15, isUrgent = true)
        scheduler.scheduleSnooze(todoId = 102L, title = "Completed Before Reboot", description = "", dueDate = null, snoozeMinutes = 15, isUrgent = false)
        dispatchedSnoozes.clear()

        scheduler.rescheduleAll(
            listOf(
                TodoItem(id = 101L, title = "Active Snoozed", done = false, isUrgent = true),
                TodoItem(id = 102L, title = "Completed Before Reboot", done = true, isUrgent = false)
            )
        )

        assertEquals(listOf(101L), dispatchedSnoozes)
        assertEquals(1, scheduler.loadPersistedSnoozes().size)
        assertEquals(101L, scheduler.loadPersistedSnoozes().single().todoId)
    }

    @Test
    fun `stableNotificationId avoids 32-bit epoch truncation collisions and isolates action slots (N3 Issue 126)`() {
        val id1 = -1763210000000L
        val id2 = id1 - (1L shl 32) // identical low 32 bits as id1!
        assertEquals(id1.toInt(), id2.toInt())

        val notif1 = TodoNotificationHelper.stableNotificationId(id1, TodoNotificationHelper.RequestSlot.NOTIFICATION_AND_CONTENT)
        val notif2 = TodoNotificationHelper.stableNotificationId(id2, TodoNotificationHelper.RequestSlot.NOTIFICATION_AND_CONTENT)
        assertNotEquals("Epoch IDs differing only in upper 32 bits must not collide", notif1, notif2)

        val slots = TodoNotificationHelper.RequestSlot.values().map { slot ->
            TodoNotificationHelper.stableNotificationId(id1, slot)
        }.toSet()
        assertEquals(4, slots.size)
        assertTrue(slots.all { it >= 0 })
    }

    @Test
    fun `rescheduleAll with 150 future todos schedules batch replenishment for 101st item and updates deferred count (W1)`() {
        val scheduledReminders = mutableListOf<Long>()
        val replenishTriggers = mutableListOf<Long>()
        var cancelledReplenish = 0
        val scheduler = object : TodoAlarmScheduler() {
            override fun scheduleReminder(todo: TodoItem) {
                scheduledReminders.add(todo.id)
            }

            override fun scheduleBatchReplenishTrigger(triggerAtMillis: Long) {
                replenishTriggers.add(triggerAtMillis)
            }

            override fun cancelBatchReplenishTrigger() {
                cancelledReplenish++
            }
        }

        val baseNow = System.currentTimeMillis()
        val todos150 = (1..150).map { idx ->
            TodoItem(
                id = idx.toLong(),
                title = "Future Task #$idx",
                done = false,
                dueDate = Instant.ofEpochMilli(baseNow + idx * 120_000L).toString()
            )
        }.reversed() // 故意乱序输入，验证按触发时间升序调度前 100 条

        scheduler.rescheduleAll(todos150)

        assertEquals(100, scheduledReminders.size)
        assertEquals((1L..100L).toList(), scheduledReminders)
        assertEquals(50, TodoAlarmScheduler.deferredReminderCountFlow.value)
        assertEquals("超出 100 条时必须注册下一批补位触发闹钟", 1, replenishTriggers.size)
        val replenishAt = replenishTriggers.single()
        val task101Due = baseNow + 101 * 120_000L
        assertTrue("补位触发时间必须早于第 101 条到期时刻", replenishAt < task101Due)

        // 当缩减至 <= 100 条时，延迟计数归零并取消补位闹钟
        scheduledReminders.clear()
        scheduler.rescheduleAll(todos150.take(20))
        assertEquals(0, TodoAlarmScheduler.deferredReminderCountFlow.value)
        assertEquals(1, cancelledReplenish)
    }

    @Test
    fun `disabled notification invokes blocked fallback tracker instead of silently dropping reminder (N1)`() {
        var postedCount = 0
        var blockedCount = 0

        val blockedResult = TodoNotificationHelper.dispatchNotificationWithPermissionCheck(
            notificationsEnabled = false,
            postFn = { postedCount++ },
            onBlockedFn = { blockedCount++ }
        )
        assertFalse(blockedResult)
        assertEquals(0, postedCount)
        assertEquals(1, blockedCount)

        val postedResult = TodoNotificationHelper.dispatchNotificationWithPermissionCheck(
            notificationsEnabled = true,
            postFn = { postedCount++ },
            onBlockedFn = { blockedCount++ }
        )
        assertTrue(postedResult)
        assertEquals(1, postedCount)
        assertEquals(1, blockedCount)
    }

    @Test
    fun `executeCompleteTodoPersistFirst preserves notification on DB failure and cancels only after commit (N2)`() = runTest {
        val events = mutableListOf<String>()
        val activeTodo = TodoItem(id = 777L, title = "Persist First", done = false).toEntity()

        // 1. 持久化返回失败时，严禁提前撤通知/撤闹钟，必须触发失败回调
        TodoActionReceiver.executeCompleteTodoPersistFirst(
            todoId = 777L,
            fetchTodo = { activeTodo },
            toggleDone = {
                events.add("toggle_fail")
                Result.failure(RuntimeException("Room write timeout"))
            },
            onAlreadyDoneOrMissing = { events.add("clear_missing") },
            onSucceeded = { events.add("clear_success") },
            onFailed = { err ->
                assertNotNull(err)
                events.add("on_failed")
            }
        )
        assertEquals(listOf("toggle_fail", "on_failed"), events)

        // 2. 持久化抛出异常时，同样不得误清提醒副作用
        events.clear()
        TodoActionReceiver.executeCompleteTodoPersistFirst(
            todoId = 777L,
            fetchTodo = { activeTodo },
            toggleDone = {
                events.add("toggle_throw")
                throw IllegalStateException("Disk full")
            },
            onAlreadyDoneOrMissing = { events.add("clear_missing") },
            onSucceeded = { events.add("clear_success") },
            onFailed = { events.add("on_failed") }
        )
        assertEquals(listOf("toggle_throw", "on_failed"), events)

        // 3. 持久化成功后，按顺序清理副作用
        events.clear()
        TodoActionReceiver.executeCompleteTodoPersistFirst(
            todoId = 777L,
            fetchTodo = { activeTodo },
            toggleDone = { item ->
                events.add("toggle_ok")
                Result.success(item.copy(done = true))
            },
            onAlreadyDoneOrMissing = { events.add("clear_missing") },
            onSucceeded = { events.add("clear_success") },
            onFailed = { events.add("on_failed") }
        )
        assertEquals(listOf("toggle_ok", "clear_success"), events)
    }

    @Test
    fun `disabled urgent channel forces audio fallback and concurrent urgent todo uses per-todo alerting check (Issue 173)`() {
        assertTrue(
            "只禁用紧急通知渠道时即便总开关开启也必须触发振铃兜底",
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                channelEnabled = false,
                canUseFullScreen = true,
                canBypassBal = true,
                directLaunchThrown = false,
                isAlreadyAlerting = false
            )
        )
        assertFalse(
            "当前 todoId 已确认接管响铃且通知/FSI正常时不应重复起铃",
            TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                notificationsEnabled = true,
                channelEnabled = true,
                canUseFullScreen = true,
                canBypassBal = false,
                directLaunchThrown = true,
                isAlreadyAlerting = true
            )
        )
    }

    @Test
    fun `UrgentAlarmPlayer shouldStopOnActivityDestroy preserves active session during config changes (Issue 207)`() {
        assertFalse(
            "配置变更重建 Activity 时严禁停止正在响铃的会话",
            UrgentAlarmPlayer.shouldStopOnActivityDestroy(isChangingConfigurations = true)
        )
        assertTrue(
            "非配置变更正常退出页面时应停止响铃",
            UrgentAlarmPlayer.shouldStopOnActivityDestroy(isChangingConfigurations = false)
        )
        assertFalse(
            "未处于响铃状态时 attachTimeoutCallback 应返回 false 并触发完整 start",
            UrgentAlarmPlayer.attachTimeoutCallback(todoId = 123L) {}
        )
    }

    @Test
    fun `UrgentAlarmPlayer AlarmSessionCoordinator swaps session atomically on concurrent urgent todo (2026-12-13 W1)`() {
        val coordinator = UrgentAlarmPlayer.AlarmSessionCoordinator()
        var stopPrevCalls = 0
        var activeAudioOwner = -1L

        // 1. 待办 101 启动响铃
        val startA = coordinator.onStartRequested(
            requestedTodoId = 101L,
            hasActiveAudioHandle = false,
            stopPreviousSession = { stopPrevCalls++ }
        )
        assertTrue(startA)
        activeAudioOwner = coordinator.audioOwnerTodoId
        assertEquals(101L, coordinator.activeTodoId)
        assertEquals(101L, activeAudioOwner)
        val tokenA = coordinator.sessionToken

        // 2. 同待办 101 再次触发（如 Receiver + Activity 同入）：仅续期不重建音频
        val renewA = coordinator.onStartRequested(
            requestedTodoId = 101L,
            hasActiveAudioHandle = true,
            stopPreviousSession = { stopPrevCalls++ }
        )
        assertFalse(renewA)
        assertEquals(0, stopPrevCalls)
        assertEquals(tokenA, coordinator.sessionToken)

        // 3. 并发待办 202 触发：必须先停掉 101 的音频并建立属于 202 的新会话
        val startB = coordinator.onStartRequested(
            requestedTodoId = 202L,
            hasActiveAudioHandle = true,
            stopPreviousSession = {
                stopPrevCalls++
                activeAudioOwner = -1L
            }
        )
        assertTrue(startB)
        activeAudioOwner = coordinator.audioOwnerTodoId
        assertEquals(1, stopPrevCalls)
        assertTrue(coordinator.sessionToken > tokenA)
        assertEquals(202L, coordinator.activeTodoId)
        assertEquals(202L, activeAudioOwner)

        // 4. 完成 101 不误停 202；完成 202 才释放 202 会话
        var performStopCalls = 0
        assertFalse(coordinator.stopIfActiveFor(101L) { performStopCalls++ })
        assertEquals(0, performStopCalls)
        assertTrue(coordinator.isAlerting)

        assertTrue(
            coordinator.stopIfActiveFor(202L) {
                performStopCalls++
                activeAudioOwner = -1L
                coordinator.onStopped()
            }
        )
        assertEquals(1, performStopCalls)
        assertFalse(coordinator.isAlerting)
        assertEquals(-1L, coordinator.activeTodoId)
        assertEquals(-1L, activeAudioOwner)
    }

    @Test
    fun `rescheduleAll dismisses notifications and ringing when synced todo becomes done (2026-12-13 W2)`() {
        val cancelledIds = mutableListOf<Long>()
        val dismissedIds = mutableListOf<Long>()
        val scheduler = object : TodoAlarmScheduler() {
            override fun scheduleReminder(todo: TodoItem) {}
            override fun cancelAllForTodo(todoId: Long) { cancelledIds.add(todoId) }
            override fun dismissNotificationAndRinging(todoId: Long) { dismissedIds.add(todoId) }
        }

        scheduler.rescheduleAll(
            listOf(
                TodoItem(id = 77L, title = "他端已完成待办", done = true, dueDate = "2026-12-13T10:00:00Z", isUrgent = true),
                TodoItem(id = 78L, title = "未完成待办", done = false, dueDate = null)
            )
        )

        assertEquals(listOf(77L), cancelledIds)
        assertEquals(listOf(77L), dismissedIds)
    }

    private class FakeCheckTodoDao(private val map: Map<Long, TodoEntity>) : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(map.values.toList())
        override suspend fun getAllTodos(): List<TodoEntity> = map.values.toList()
        override suspend fun getActiveTodos(): List<TodoEntity> = map.values.filter { !it.done }
        override suspend fun countAllTodos(): Int = map.size
        override suspend fun countActiveTodos(): Int = map.values.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 0L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = map[id]
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() {}
    }
}
