package online.liukoushuiblog.hub.core.notification

import android.content.Context
import android.content.ContextWrapper
import online.liukoushuiblog.hub.core.datastore.FocusSessionStorage
import online.liukoushuiblog.hub.core.datastore.PersistedFocusSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FocusTimerCoordinatorTest {

    private class InMemoryFocusSessionStorage : FocusSessionStorage {
        var current: PersistedFocusSession = PersistedFocusSession()
        var saveCount: Int = 0
        var clearCount: Int = 0

        override suspend fun load(): PersistedFocusSession = current
        override fun loadBlocking(): PersistedFocusSession = current
        override suspend fun save(session: PersistedFocusSession) {
            saveCount++
            current = session
        }

        override suspend fun clear() {
            clearCount++
            current = PersistedFocusSession()
        }
    }

    private val dummyContext: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    @Before
    fun setUp() {
        FocusTimerCoordinator.resetForTest()
    }

    @After
    fun tearDown() {
        FocusTimerCoordinator.resetForTest()
    }

    @Test
    fun `start persists RUNNING session and restoreSessionIfNeeded resumes remaining seconds and alarm after process death`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        var nowMs = 1_800_000_000_000L
        val scheduledAlarms = mutableListOf<Long>()
        val ongoingUpdates = mutableListOf<FocusTimerState>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            alarmScheduler = { _, triggerAt -> scheduledAlarms += triggerAt },
            ongoingNotifier = { _, state -> ongoingUpdates += state }
        )

        FocusTimerCoordinator.start(
            context = dummyContext,
            todoId = 101L,
            todoTitle = "完成电力电子作业",
            durationMinutes = 25,
            autoTick = false,
            checklistCompleted = 2,
            checklistTotal = 5
        )
        FocusTimerCoordinator.awaitPersistenceForTest()

        assertEquals(1_800_000_000_000L + 1500_000L, storage.current.endAtEpochMs)
        assertEquals(FocusTimerStatus.RUNNING, storage.current.status)
        assertEquals(listOf(1_800_001_500_000L), scheduledAlarms)

        // Simulate OS killing the process and restarting 5 minutes (300s) later
        FocusTimerCoordinator.simulateProcessDeathForTest()
        assertEquals(FocusTimerStatus.IDLE, FocusTimerCoordinator.state.value.status)

        nowMs += 300_000L
        scheduledAlarms.clear()
        ongoingUpdates.clear()

        val restored = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        assertEquals(FocusTimerStatus.RUNNING, restored.status)
        assertEquals(101L, restored.todoId)
        assertEquals("完成电力电子作业", restored.todoTitle)
        assertEquals(1200, restored.remainingSeconds)
        assertEquals(2, restored.checklistCompleted)
        assertEquals(5, restored.checklistTotal)
        assertEquals(listOf(1_800_001_500_000L), scheduledAlarms)
        assertEquals(1, ongoingUpdates.size)
    }

    @Test
    fun `restoreSessionIfNeeded settles expired RUNNING session across deadline cancels 9201 and posts 9202 once`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        var nowMs = 1_800_000_000_000L
        val cancelledNotifications = mutableListOf<Int>()
        val cancelledAlarms = mutableListOf<Boolean>()
        val completedNotifs = mutableListOf<FocusTimerState>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            alarmCanceller = { cancelledAlarms += true },
            ongoingNotifier = { _, _ -> },
            completedNotifier = { _, state -> completedNotifs += state },
            canceller = { _, id -> cancelledNotifications += id }
        )

        FocusTimerCoordinator.start(dummyContext, todoId = 202L, todoTitle = "高电压复习", durationMinutes = 10, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        // Kill process and fast-forward past completion deadline (12 minutes later)
        FocusTimerCoordinator.simulateProcessDeathForTest()
        nowMs += 720_000L

        val restored = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        assertEquals(FocusTimerStatus.COMPLETED, restored.status)
        assertEquals(0, restored.remainingSeconds)
        assertTrue(FocusTimerCoordinator.NOTIFICATION_ID_FOCUS in cancelledNotifications)
        assertTrue(cancelledAlarms.isNotEmpty())
        assertEquals(1, completedNotifs.size)
        assertEquals(FocusTimerStatus.IDLE, storage.current.status)

        // Subsequent cold start must remain idempotent and NOT re-post completed notification
        FocusTimerCoordinator.simulateProcessDeathForTest()
        val secondRestore = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        assertEquals(FocusTimerStatus.IDLE, secondRestore.status)
        assertEquals(1, completedNotifs.size)
    }

    @Test
    fun `restoreSessionIfNeeded preserves PAUSED state after process death and notification togglePause addMinutes work`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        var nowMs = 1_800_000_000_000L
        val scheduledAlarms = mutableListOf<Long>()
        val cancelledAlarms = mutableListOf<Boolean>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            alarmScheduler = { _, triggerAt -> scheduledAlarms += triggerAt },
            alarmCanceller = { cancelledAlarms += true },
            ongoingNotifier = { _, _ -> }
        )

        FocusTimerCoordinator.start(dummyContext, todoId = 303L, todoTitle = "实验报告", durationMinutes = 25, autoTick = false)
        nowMs += 300_000L // elapsed 5 mins -> 20 mins remaining
        FocusTimerCoordinator.togglePause(dummyContext, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        assertEquals(FocusTimerStatus.PAUSED, storage.current.status)
        assertEquals(1200, storage.current.remainingSeconds)
        assertTrue(cancelledAlarms.isNotEmpty())

        // Simulate process death while paused for 1 hour -> paused remaining must stay 1200s
        FocusTimerCoordinator.simulateProcessDeathForTest()
        nowMs += 3_600_000L
        scheduledAlarms.clear()

        // Clicking notification "继续" triggers restore + togglePause -> RUNNING with 1200s + new alarm
        FocusTimerCoordinator.togglePause(dummyContext, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()
        assertEquals(FocusTimerStatus.RUNNING, FocusTimerCoordinator.state.value.status)
        assertEquals(1200, FocusTimerCoordinator.state.value.remainingSeconds)
        assertEquals(listOf(nowMs + 1200_000L), scheduledAlarms)

        // Clicking "+10m" extends to 1800s and updates alarm
        FocusTimerCoordinator.addMinutes(dummyContext, 10)
        FocusTimerCoordinator.awaitPersistenceForTest()
        assertEquals(1800, FocusTimerCoordinator.state.value.remainingSeconds)
        assertEquals(nowMs + 1800_000L, storage.current.endAtEpochMs)
    }

    @Test
    fun `restoreSessionIfNeeded cancels orphan 9201 notification when storage is IDLE`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        val cancelledNotifications = mutableListOf<Int>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            canceller = { _, id -> cancelledNotifications += id }
        )

        val restored = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        assertEquals(FocusTimerStatus.IDLE, restored.status)
        assertEquals(listOf(FocusTimerCoordinator.NOTIFICATION_ID_FOCUS), cancelledNotifications)
    }

    @Test
    fun `onCompletionAlarmFired finishes session across deadline cancels 9201 and posts 9202`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        var nowMs = 1_800_000_000_000L
        val cancelledNotifications = mutableListOf<Int>()
        val completedNotifs = mutableListOf<FocusTimerState>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            ongoingNotifier = { _, _ -> },
            completedNotifier = { _, state -> completedNotifs += state },
            canceller = { _, id -> cancelledNotifications += id }
        )

        FocusTimerCoordinator.start(dummyContext, todoId = 404L, todoTitle = "到点闹钟测试", durationMinutes = 5, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        FocusTimerCoordinator.simulateProcessDeathForTest()
        nowMs += 300_000L // exact 5 mins later

        FocusTimerCoordinator.onCompletionAlarmFired(dummyContext)
        FocusTimerCoordinator.awaitPersistenceForTest()

        assertEquals(FocusTimerStatus.COMPLETED, FocusTimerCoordinator.state.value.status)
        assertEquals(FocusTimerStatus.IDLE, storage.current.status)
        assertTrue(FocusTimerCoordinator.NOTIFICATION_ID_FOCUS in cancelledNotifications)
        assertEquals(1, completedNotifs.size)
    }

    @Test
    fun `remapTodoId migrates active session from tempId to serverId without stopping countdown`() = kotlinx.coroutines.test.runTest {
        val storage = InMemoryFocusSessionStorage()
        var nowMs = 1_800_000_000_000L
        val ongoingUpdates = mutableListOf<FocusTimerState>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            ongoingNotifier = { _, state -> ongoingUpdates += state }
        )

        FocusTimerCoordinator.start(dummyContext, todoId = -101L, todoTitle = "离线速记待办", durationMinutes = 25, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        val migrated = FocusTimerCoordinator.remapTodoId(dummyContext, oldId = -101L, newId = 8848L)
        FocusTimerCoordinator.awaitPersistenceForTest()

        assertTrue(migrated)
        assertEquals(FocusTimerStatus.RUNNING, FocusTimerCoordinator.state.value.status)
        assertEquals(8848L, FocusTimerCoordinator.state.value.todoId)
        assertEquals(1500, FocusTimerCoordinator.state.value.remainingSeconds)
        assertEquals(8848L, storage.current.todoId)
        assertEquals(8848L, ongoingUpdates.last().todoId)
    }

    @Test
    fun `restoreSessionIfNeeded keeps state on IO failure and rethrows CancellationException (Issue 112)`() = kotlinx.coroutines.test.runTest {
        val cancelled = mutableListOf<Int>()
        val failing = object : FocusSessionStorage {
            override suspend fun load(): PersistedFocusSession = PersistedFocusSession()
            override fun loadBlocking(): PersistedFocusSession = throw IllegalStateException("disk failure")
            override suspend fun save(session: PersistedFocusSession) {}
            override suspend fun clear() {}
        }
        FocusTimerCoordinator.resetForTest(
            storage = failing,
            canceller = { _, id -> cancelled += id }
        )
        val state = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        assertEquals(FocusTimerStatus.IDLE, state.status)
        assertTrue(cancelled.isEmpty())

        val cancelling = object : FocusSessionStorage {
            override suspend fun load(): PersistedFocusSession = PersistedFocusSession()
            override fun loadBlocking(): PersistedFocusSession = throw kotlinx.coroutines.CancellationException("cancelled")
            override suspend fun save(session: PersistedFocusSession) {}
            override suspend fun clear() {}
        }
        FocusTimerCoordinator.resetForTest(storage = cancelling)
        var thrown = false
        try {
            FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            thrown = true
        }
        assertTrue(thrown)
    }
}
