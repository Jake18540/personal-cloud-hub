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
    @Volatile private var generation: Long = 0L

    private fun keyPrefix(account: String = accountIdProvider()): String =
        "acct_${HubAccountScope.normalizeAccountId(account)}_"

    override suspend fun load(): PersistedFocusSession {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        val gen = generation
        val prefs = dataStore.data.first()
        val p = keyPrefix(account)
        val hasPrefixedStatus = prefs[stringPreferencesKey("${p}status")] != null
        val isMain = account.equals(online.liukoushuiblog.hub.core.security.HubAccountVault.HUB_ADMIN_USERNAME, ignoreCase = true)
        val loaded = fromPreferences(prefs, account)
        if (!hasPrefixedStatus && isMain && prefs[stringPreferencesKey("status")] != null) {
            runCatching {
                dataStore.edit { mutable ->
                    if (mutable[stringPreferencesKey("${p}status")] == null && mutable[stringPreferencesKey("status")] != null) {
                        mutable[stringPreferencesKey("${p}status")] = loaded.status.name
                        mutable[longPreferencesKey("${p}todo_id")] = loaded.todoId
                        mutable[stringPreferencesKey("${p}todo_title")] = loaded.todoTitle
                        mutable[intPreferencesKey("${p}total_seconds")] = loaded.totalSeconds
                        mutable[intPreferencesKey("${p}remaining_seconds")] = loaded.remainingSeconds
                        mutable[longPreferencesKey("${p}end_at_epoch_ms")] = loaded.endAtEpochMs
                        mutable[intPreferencesKey("${p}checklist_completed")] = loaded.checklistCompleted
                        mutable[intPreferencesKey("${p}checklist_total")] = loaded.checklistTotal
                        mutable[longPreferencesKey("${p}last_completed_todo_id")] = loaded.lastCompletedTodoId
                        mutable[stringPreferencesKey("${p}last_completed_title")] = loaded.lastCompletedTitle
                        mutable[intPreferencesKey("${p}last_completed_total_seconds")] = loaded.lastCompletedTotalSeconds
                        mutable.remove(stringPreferencesKey("status"))
                        mutable.remove(longPreferencesKey("todo_id"))
                        mutable.remove(stringPreferencesKey("todo_title"))
                        mutable.remove(intPreferencesKey("total_seconds"))
                        mutable.remove(intPreferencesKey("remaining_seconds"))
                        mutable.remove(longPreferencesKey("end_at_epoch_ms"))
                        mutable.remove(intPreferencesKey("checklist_completed"))
                        mutable.remove(intPreferencesKey("checklist_total"))
                        mutable.remove(longPreferencesKey("last_completed_todo_id"))
                        mutable.remove(stringPreferencesKey("last_completed_title"))
                        mutable.remove(intPreferencesKey("last_completed_total_seconds"))
                    }
                }
            }
        }
        if (generation == gen) {
            cachedAccount = account
            cached = loaded
        }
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
        generation += 1L
        cachedAccount = null
        cached = null
        warmupStarted = false
    }

    override suspend fun save(session: PersistedFocusSession) {
        val account = HubAccountScope.normalizeAccountId(accountIdProvider())
        generation += 1L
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
        generation += 1L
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
        val useLegacy = rawStatus == null &&
            account.equals(online.liukoushuiblog.hub.core.security.HubAccountVault.HUB_ADMIN_USERNAME, ignoreCase = true)
        val effPrefix = if (useLegacy && prefs[stringPreferencesKey("status")] != null) "" else p
        val status = (prefs[stringPreferencesKey("${effPrefix}status")])?.let {
            runCatching { FocusTimerStatus.valueOf(it) }.getOrNull()
        } ?: FocusTimerStatus.IDLE
        return PersistedFocusSession(
            status = status,
            todoId = prefs[longPreferencesKey("${effPrefix}todo_id")] ?: -1L,
            todoTitle = prefs[stringPreferencesKey("${effPrefix}todo_title")].orEmpty(),
            totalSeconds = (prefs[intPreferencesKey("${effPrefix}total_seconds")] ?: (25 * 60)).coerceAtLeast(1),
            remainingSeconds = (prefs[intPreferencesKey("${effPrefix}remaining_seconds")] ?: (25 * 60)).coerceAtLeast(0),
            endAtEpochMs = prefs[longPreferencesKey("${effPrefix}end_at_epoch_ms")] ?: 0L,
            checklistCompleted = (prefs[intPreferencesKey("${effPrefix}checklist_completed")] ?: 0).coerceAtLeast(0),
            checklistTotal = (prefs[intPreferencesKey("${effPrefix}checklist_total")] ?: 0).coerceAtLeast(0),
            lastCompletedTodoId = prefs[longPreferencesKey("${effPrefix}last_completed_todo_id")] ?: -1L,
            lastCompletedTitle = prefs[stringPreferencesKey("${effPrefix}last_completed_title")].orEmpty(),
            lastCompletedTotalSeconds = (prefs[intPreferencesKey("${effPrefix}last_completed_total_seconds")] ?: (25 * 60)).coerceAtLeast(1)
        )
    }
}
