package online.liukoushuiblog.hub.core.notification

import online.liukoushuiblog.hub.core.datastore.FocusSessionStorage
import online.liukoushuiblog.hub.core.datastore.PersistedFocusSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #123 回归单测：验证账号切换后闹钟 requestCode、广播归属校验与专注计时器状态完全隔离。
 */
class AccountSwitchIsolationTest {

    @Test
    fun `request codes for identical todoId differ across accounts`() {
        val todoId = 42L
        assertNotEquals(
            TodoAlarmScheduler.getReminderRequestCode(todoId, "LiuKoushui"),
            TodoAlarmScheduler.getReminderRequestCode(todoId, "demo_tenant_c")
        )
        assertNotEquals(
            TodoAlarmScheduler.getSnoozeRequestCode(todoId, "LiuKoushui"),
            TodoAlarmScheduler.getSnoozeRequestCode(todoId, "demo_tenant_c")
        )
        assertNotEquals(
            TodoAlarmScheduler.getDdlPreAlertRequestCode(todoId, "LiuKoushui"),
            TodoAlarmScheduler.getDdlPreAlertRequestCode(todoId, "demo_tenant_c")
        )
    }

    @Test
    fun `matchesCurrentAccount rejects stale cross-account broadcasts`() {
        assertTrue(TodoAlarmScheduler.matchesCurrentAccount("LiuKoushui", "LiuKoushui"))
        assertTrue(TodoAlarmScheduler.matchesCurrentAccount("demo_tenant_c", "demo_tenant_c"))
        assertTrue(TodoAlarmScheduler.matchesCurrentAccount(null, "demo_tenant_c"))
        assertTrue(TodoAlarmScheduler.matchesCurrentAccount("", "demo_tenant_c"))
        assertFalse(TodoAlarmScheduler.matchesCurrentAccount("LiuKoushui", "demo_tenant_c"))
        assertFalse(TodoAlarmScheduler.matchesCurrentAccount("demo_tenant_b", "demo_tenant_a"))
    }

    @Test
    fun `focus timer coordinator resets active session on account switch`() {
        val fakeStorage = object : FocusSessionStorage {
            private var saved = PersistedFocusSession()
            var invalidated = false
            override suspend fun load(): PersistedFocusSession = saved
            override fun loadBlocking(): PersistedFocusSession = saved
            override fun invalidateCache() { invalidated = true }
            override suspend fun save(session: PersistedFocusSession) { saved = session }
            override suspend fun clear() { saved = PersistedFocusSession() }
        }
        FocusTimerCoordinator.resetForTest(storage = fakeStorage)
        FocusTimerCoordinator.start(
            context = null,
            todoId = 7L,
            todoTitle = "Account A secret task",
            durationMinutes = 25,
            autoTick = false
        )
        assertEquals(FocusTimerStatus.RUNNING, FocusTimerCoordinator.state.value.status)

        FocusTimerCoordinator.onAccountSwitched(context = null, previousAccount = "LiuKoushui", newAccount = "demo_tenant_c")
        assertEquals(FocusTimerStatus.IDLE, FocusTimerCoordinator.state.value.status)
        assertEquals(-1L, FocusTimerCoordinator.state.value.todoId)
        assertEquals("", FocusTimerCoordinator.state.value.todoTitle)
        assertTrue(fakeStorage.invalidated)
    }
}
