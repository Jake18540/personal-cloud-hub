package online.liukoushuiblog.hub.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import online.liukoushuiblog.hub.core.notification.FocusTimerStatus
import online.liukoushuiblog.hub.core.security.HubAccountScope

private val Context.focusSessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "focus_session")

data class PersistedFocusSession(
    val status: FocusTimerStatus = FocusTimerStatus.IDLE,
    val todoId: Long = -1L,
    val todoTitle: String = "",
    val totalSeconds: Int = 25 * 60,
    val remainingSeconds: Int = 25 * 60,
    val endAtEpochMs: Long = 0L,
    val checklistCompleted: Int = 0,
    val checklistTotal: Int = 0,
    val lastCompletedTodoId: Long = -1L,
    val lastCompletedTitle: String = "",
    val lastCompletedTotalSeconds: Int = 25 * 60
)

interface FocusSessionStorage {
    suspend fun load(): PersistedFocusSession
    fun loadBlocking(): PersistedFocusSession
    /**
     * 问题115：不阻塞主线程地读取内存快照；null 表示尚未预热（由调用方异步补齐后再恢复）。
     * 默认回退 loadBlocking() 以兼容内存替身/测试实现。
     */
    fun peekCached(): PersistedFocusSession? = loadBlocking()
    fun invalidateCache() {}
    suspend fun save(session: PersistedFocusSession)
    suspend fun clear()
}

class DataStoreFocusSessionStorage(
    context: Context,
    private val accountIdProvider: () -> String = { HubAccountScope.currentAccount() }
) : FocusSessionStorage {
    private val appContext = context.applicationContext
    private val dataStore = appContext.focusSessionDataStore
    private val warmupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cachedAccount: String? = null
    @Volatile private var cached: PersistedFocusSession? = null
    @Volatile private var warmupStarted: Boolean = false

    private fun keyPrefix(account: String = accountIdProvider()): String =
        "acct_${HubAccountScope.normalizeAccountId(account)}_"

    override suspend fun load(): PersistedFocusSession {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        val loaded = fromPreferences(dataStore.data.first(), account)
        cachedAccount = account
        cached = loaded
        return loaded
    }

    override fun loadBlocking(): PersistedFocusSession {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        if (cachedAccount == account) cached?.let { return it }
        return runBlocking { load() }
    }

    override fun peekCached(): PersistedFocusSession? {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        if (cachedAccount == account) cached?.let { return it }
        if (!warmupStarted || cachedAccount != account) {
            warmupStarted = true
            warmupScope.launch { runCatching { load() } }
        }
        return null
    }

    override fun invalidateCache() {
        cachedAccount = null
        cached = null
        warmupStarted = false
    }

    override suspend fun save(session: PersistedFocusSession) {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        val p = keyPrefix(account)
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("${p}status")] = session.status.name
            prefs[longPreferencesKey("${p}todo_id")] = session.todoId
            prefs[stringPreferencesKey("${p}todo_title")] = session.todoTitle
            prefs[intPreferencesKey("${p}total_seconds")] = session.totalSeconds
            prefs[intPreferencesKey("${p}remaining_seconds")] = session.remainingSeconds
            prefs[longPreferencesKey("${p}end_at_epoch_ms")] = session.endAtEpochMs
            prefs[intPreferencesKey("${p}checklist_completed")] = session.checklistCompleted
            prefs[intPreferencesKey("${p}checklist_total")] = session.checklistTotal
            prefs[longPreferencesKey("${p}last_completed_todo_id")] = session.lastCompletedTodoId
            prefs[stringPreferencesKey("${p}last_completed_title")] = session.lastCompletedTitle
            prefs[intPreferencesKey("${p}last_completed_total_seconds")] = session.lastCompletedTotalSeconds
        }
        cachedAccount = account
        cached = session
    }

    override suspend fun clear() {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        val p = keyPrefix(account)
        dataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey("${p}status"))
            prefs.remove(longPreferencesKey("${p}todo_id"))
            prefs.remove(stringPreferencesKey("${p}todo_title"))
            prefs.remove(intPreferencesKey("${p}total_seconds"))
            prefs.remove(intPreferencesKey("${p}remaining_seconds"))
            prefs.remove(longPreferencesKey("${p}end_at_epoch_ms"))
            prefs.remove(intPreferencesKey("${p}checklist_completed"))
            prefs.remove(intPreferencesKey("${p}checklist_total"))
            prefs.remove(longPreferencesKey("${p}last_completed_todo_id"))
            prefs.remove(stringPreferencesKey("${p}last_completed_title"))
            prefs.remove(intPreferencesKey("${p}last_completed_total_seconds"))
        }
        cachedAccount = account
        cached = PersistedFocusSession()
    }

    private fun fromPreferences(prefs: Preferences, account: String): PersistedFocusSession {
        val p = keyPrefix(account)
        val rawStatus = prefs[stringPreferencesKey("${p}status")]
        val status = rawStatus?.let {
            runCatching { FocusTimerStatus.valueOf(it) }.getOrNull()
        } ?: FocusTimerStatus.IDLE
        return PersistedFocusSession(
            status = status,
            todoId = prefs[longPreferencesKey("${p}todo_id")] ?: -1L,
            todoTitle = prefs[stringPreferencesKey("${p}todo_title")].orEmpty(),
            totalSeconds = (prefs[intPreferencesKey("${p}total_seconds")] ?: (25 * 60)).coerceAtLeast(1),
            remainingSeconds = (prefs[intPreferencesKey("${p}remaining_seconds")] ?: (25 * 60)).coerceAtLeast(0),
            endAtEpochMs = prefs[longPreferencesKey("${p}end_at_epoch_ms")] ?: 0L,
            checklistCompleted = (prefs[intPreferencesKey("${p}checklist_completed")] ?: 0).coerceAtLeast(0),
            checklistTotal = (prefs[intPreferencesKey("${p}checklist_total")] ?: 0).coerceAtLeast(0),
            lastCompletedTodoId = prefs[longPreferencesKey("${p}last_completed_todo_id")] ?: -1L,
            lastCompletedTitle = prefs[stringPreferencesKey("${p}last_completed_title")].orEmpty(),
            lastCompletedTotalSeconds = (prefs[intPreferencesKey("${p}last_completed_total_seconds")] ?: (25 * 60)).coerceAtLeast(1)
        )
    }
}
