package online.liukoushuiblog.hub.core.notification

import online.liukoushuiblog.hub.data.model.TodoItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.format.DateTimeFormatter

class LiveUpdateCapsuleAdapterTest {

    @After
    fun tearDown() {
        FocusTimerCoordinator.stop(null)
    }

    @Test
    fun `formatCapsuleChipText keeps capsule label concise across timer and checklist states`() {
        val runningShort = LiveUpdateCapsuleAdapter.formatCapsuleChipText(
            remainingSeconds = 24 * 60 + 9,
            status = FocusTimerStatus.RUNNING
        )
        assertEquals("24:09", runningShort)
        assertTrue(runningShort.length <= 6)

        val checklistChip = LiveUpdateCapsuleAdapter.formatCapsuleChipText(
            remainingSeconds = 24 * 60 + 9,
            status = FocusTimerStatus.RUNNING,
            checklistCompleted = 2,
            checklistTotal = 5
        )
        assertEquals("2/5项", checklistChip)
        assertTrue(checklistChip.length <= 5)

        val runningLong = LiveUpdateCapsuleAdapter.formatCapsuleChipText(
            remainingSeconds = 120 * 60,
            status = FocusTimerStatus.RUNNING
        )
        assertEquals("120分", runningLong)
        assertTrue(runningLong.length <= 6)

        assertEquals("暂停", LiveUpdateCapsuleAdapter.formatCapsuleChipText(300, FocusTimerStatus.PAUSED))
        assertEquals("已完成", LiveUpdateCapsuleAdapter.formatCapsuleChipText(0, FocusTimerStatus.COMPLETED))
        assertEquals("待专注", LiveUpdateCapsuleAdapter.formatCapsuleChipText(0, FocusTimerStatus.IDLE))
    }

    @Test
    fun `shouldDispatchOngoingUpdate enforces 5-second throttle and allows immediate state changes`() {
        assertTrue(
            LiveUpdateCapsuleAdapter.shouldDispatchOngoingUpdate(
                nowElapsedMs = 1_000L,
                lastDispatchedElapsedMs = null,
                forceImmediate = false
            )
        )
        assertFalse(
            LiveUpdateCapsuleAdapter.shouldDispatchOngoingUpdate(
                nowElapsedMs = 5_999L,
                lastDispatchedElapsedMs = 1_000L,
                forceImmediate = false
            )
        )
        assertTrue(
            LiveUpdateCapsuleAdapter.shouldDispatchOngoingUpdate(
                nowElapsedMs = 6_000L,
                lastDispatchedElapsedMs = 1_000L,
                forceImmediate = false
            )
        )
        assertTrue(
            LiveUpdateCapsuleAdapter.shouldDispatchOngoingUpdate(
                nowElapsedMs = 1_500L,
                lastDispatchedElapsedMs = 1_000L,
                forceImmediate = true
            )
        )
    }

    @Test
    fun `buildFocusCapsuleSpec supports both pure timer and checklist progress modes`() {
        val nowMs = 1_700_000_000_000L
        val runningState = FocusTimerState(
            todoId = 7L,
            todoTitle = "整理电机实验数据",
            totalSeconds = 1500,
            remainingSeconds = 900,
            status = FocusTimerStatus.RUNNING
        )
        val runningSpec = LiveUpdateCapsuleAdapter.buildFocusCapsuleSpec(
            state = runningState,
            nowWallMs = nowMs
        )
        assertEquals(FocusTimerCoordinator.CHANNEL_ID_FOCUS_TIMER_LIVE, runningSpec.channelId)
        assertEquals("正在专注：整理电机实验数据", runningSpec.title)
        assertEquals("剩余 15:00", runningSpec.contentText)
        assertEquals("15:00", runningSpec.chipText)
        assertEquals(600, runningSpec.progress)
        assertEquals(1500, runningSpec.progressMax)
        assertTrue(runningSpec.ongoing)
        assertTrue(runningSpec.showChronometerCountdown)
        assertEquals(nowMs + 900_000L, runningSpec.targetEndEpochMs)

        val checklistSpec = LiveUpdateCapsuleAdapter.buildFocusCapsuleSpec(
            state = runningState.copy(checklistCompleted = 2, checklistTotal = 5),
            nowWallMs = nowMs
        )
        assertEquals("2/5项", checklistSpec.chipText)
        assertEquals(2, checklistSpec.progress)
        assertEquals(5, checklistSpec.progressMax)
        assertEquals("子任务进度 2/5 · 剩余 15:00", checklistSpec.contentText)

        val pausedSpec = LiveUpdateCapsuleAdapter.buildFocusCapsuleSpec(
            state = runningState.copy(status = FocusTimerStatus.PAUSED),
            nowWallMs = nowMs
        )
        assertEquals("已暂停：整理电机实验数据", pausedSpec.title)
        assertEquals("暂停", pausedSpec.chipText)
        assertTrue(pausedSpec.ongoing)
        assertFalse(pausedSpec.showChronometerCountdown)
        assertNull(pausedSpec.targetEndEpochMs)
    }

    @Test
    fun `FocusTimerCoordinator tracks checklist progress and 10-minute extensions cleanly`() {
        FocusTimerCoordinator.start(
            context = null,
            todoId = 18L,
            todoTitle = "写周报",
            durationMinutes = 25,
            autoTick = false,
            checklistCompleted = 1,
            checklistTotal = 4
        )
        assertEquals(1, FocusTimerCoordinator.state.value.checklistCompleted)
        assertEquals(4, FocusTimerCoordinator.state.value.checklistTotal)

        FocusTimerCoordinator.updateChecklistProgress(null, completed = 3, total = 4)
        assertEquals(3, FocusTimerCoordinator.state.value.checklistCompleted)

        FocusTimerCoordinator.addMinutes(null, 10)
        assertEquals(35 * 60, FocusTimerCoordinator.state.value.totalSeconds)
        assertEquals(35 * 60, FocusTimerCoordinator.state.value.remainingSeconds)
    }

    @Test
    fun `selectUrgentDdlCandidate filters priority window focus overlap and snooze suppression`() {
        val nowMs = 1_765_000_000_000L
        fun isoAtOffsetMinutes(offsetMin: Long): String =
            DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(nowMs + offsetMin * 60_000L))

        val todos = listOf(
            // 1. 已完成高优（应忽略）
            TodoItem(id = 1L, title = "已完成高优", done = true, priority = 3, dueDate = isoAtOffsetMinutes(10)),
            // 2. 中优先级（应忽略）
            TodoItem(id = 2L, title = "中优即将截止", done = false, priority = 2, dueDate = isoAtOffsetMinutes(8)),
            // 3. 超过 30 分钟的高优（应忽略）
            TodoItem(id = 3L, title = "远期高优", done = false, priority = 3, dueDate = isoAtOffsetMinutes(45)),
            // 4. 正在番茄专注中的高优（应避让）
            TodoItem(id = 4L, title = "正在专注高优", done = false, priority = 3, dueDate = isoAtOffsetMinutes(5)),
            // 5. 合格且最早截止的高优
            TodoItem(id = 5L, title = "高优交材料", done = false, priority = 3, dueDate = isoAtOffsetMinutes(18)),
            // 6. 另一个较晚的合格高优
            TodoItem(id = 6L, title = "高优开会准备", done = false, priority = 3, dueDate = isoAtOffsetMinutes(28))
        )

        val candidate = LiveUpdateCapsuleAdapter.selectUrgentDdlCandidate(
            todos = todos,
            focusedTodoId = 4L,
            nowWallMs = nowMs
        )
        assertNotNull(candidate)
        assertEquals(5L, candidate!!.todo.id)

        val ddlSpec = LiveUpdateCapsuleAdapter.buildDdlWarningCapsuleSpec(
            todo = candidate.todo,
            dueEpochMs = candidate.dueEpochMs,
            nowWallMs = nowMs
        )
        assertEquals("临近截止：高优交材料", ddlSpec.title)
        assertEquals("剩18分", ddlSpec.chipText)
        assertTrue(ddlSpec.chipText.length <= 5)
        assertEquals(12, ddlSpec.progress)
        assertEquals(30, ddlSpec.progressMax)
        assertTrue(ddlSpec.showChronometerCountdown)
        assertEquals(candidate.dueEpochMs, ddlSpec.targetEndEpochMs)

        // 若 id=5 被用户点延后 10 分钟，期间应退让给 id=6
        val afterSnooze = LiveUpdateCapsuleAdapter.selectUrgentDdlCandidate(
            todos = todos,
            focusedTodoId = 4L,
            suppressedKey = "5_${candidate.todo.dueDate}",
            suppressedUntilMs = nowMs + 600_000L,
            nowWallMs = nowMs
        )
        assertNotNull(afterSnooze)
        assertEquals(6L, afterSnooze!!.todo.id)
    }

    @Test
    fun `ddl pre-alert request code never collides with reminder or snooze request codes`() {
        for (id in listOf(1L, 42L, 9_000_000_000_001L, -100L)) {
            val rem = TodoAlarmScheduler.getReminderRequestCode(id)
            val snooze = TodoAlarmScheduler.getSnoozeRequestCode(id)
            val pre = TodoAlarmScheduler.getDdlPreAlertRequestCode(id)
            assertNotEquals(rem, pre)
            assertNotEquals(snooze, pre)
        }
        assertFalse(LiveUpdateCapsuleAdapter.isAndroid16OrAbove(35))
        assertTrue(LiveUpdateCapsuleAdapter.isAndroid16OrAbove(36))
    }
}
