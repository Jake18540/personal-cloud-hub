package online.liukoushuiblog.hub.core.notification

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.R
import online.liukoushuiblog.hub.core.datastore.DataStoreFocusSessionStorage
import online.liukoushuiblog.hub.core.datastore.FocusSessionStorage
import online.liukoushuiblog.hub.core.datastore.PersistedFocusSession
import java.util.Locale

enum class FocusTimerStatus {
    IDLE,
    RUNNING,
    PAUSED,
    COMPLETED
}

data class FocusTimerState(
    val todoId: Long = -1L,
    val todoTitle: String = "",
    val totalSeconds: Int = 25 * 60,
    val remainingSeconds: Int = 25 * 60,
    val status: FocusTimerStatus = FocusTimerStatus.IDLE,
    val checklistCompleted: Int = 0,
    val checklistTotal: Int = 0
)

object FocusTimerCoordinator {
    private const val TAG = "FocusTimerCoordinator"
    const val CHANNEL_ID_FOCUS_TIMER = "focus_timer_channel"
    const val CHANNEL_ID_FOCUS_TIMER_LIVE = "focus_timer_live_channel"
    const val CHANNEL_ID_FOCUS_DONE = "focus_done_channel"
    const val NOTIFICATION_ID_FOCUS = 9201
    const val NOTIFICATION_ID_FOCUS_DONE = 9202
    const val ACTION_FOCUS_TOGGLE_PAUSE = "online.liukoushuiblog.hub.ACTION_FOCUS_TOGGLE_PAUSE"
    const val ACTION_FOCUS_STOP = "online.liukoushuiblog.hub.ACTION_FOCUS_STOP"
    const val ACTION_FOCUS_COMPLETE_TODO = "online.liukoushuiblog.hub.ACTION_FOCUS_COMPLETE_TODO"
    const val ACTION_FOCUS_ADD_10_MINUTES = "online.liukoushuiblog.hub.ACTION_FOCUS_ADD_10_MINUTES"
    const val ACTION_FOCUS_COMPLETED = "online.liukoushuiblog.hub.ACTION_FOCUS_COMPLETED"
    const val EXTRA_FOCUS_COMPLETED = "EXTRA_FOCUS_COMPLETED"
    private const val REQUEST_CODE_FOCUS_TOGGLE_PAUSE = 9211
    private const val REQUEST_CODE_FOCUS_STOP = 9212
    private const val REQUEST_CODE_FOCUS_COMPLETE = 9213
    private const val REQUEST_CODE_FOCUS_ADD_10M = 9214
    private const val REQUEST_CODE_FOCUS_COMPLETED_ALARM = 9215

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val stateLock = Any()
    private var tickJob: Job? = null
    private var persistJob: Job? = null
    private val _state = MutableStateFlow(FocusTimerState())
    val state: StateFlow<FocusTimerState> = _state.asStateFlow()

    @Volatile
    private var currentEndAtEpochMs: Long = 0L

    @Volatile
    private var lastOngoingDispatchElapsedMs: Long? = null

    @Volatile
    private var storageOverride: FocusSessionStorage? = null

    @Volatile
    private var defaultStorage: FocusSessionStorage? = null

    @Volatile
    private var hasHydratedFromStorage: Boolean = false

    internal var clockElapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() }
    internal var nowWallClockMsProvider: () -> Long = { System.currentTimeMillis() }
    internal var completionAlarmScheduler: ((Context, Long) -> Unit)? = null
    internal var completionAlarmCanceller: ((Context) -> Unit)? = null
    internal var ongoingNotificationDispatcher: ((Context, FocusTimerState) -> Unit)? = null
    internal var completedNotificationDispatcher: ((Context, FocusTimerState) -> Unit)? = null
    internal var notificationCanceller: ((Context, Int) -> Unit)? = null

    internal fun resetForTest(
        storage: FocusSessionStorage? = null,
        wallClockMsProvider: () -> Long = { System.currentTimeMillis() },
        elapsedMsProvider: () -> Long = { SystemClock.elapsedRealtime() },
        alarmScheduler: ((Context, Long) -> Unit)? = null,
        alarmCanceller: ((Context) -> Unit)? = null,
        ongoingNotifier: ((Context, FocusTimerState) -> Unit)? = null,
        completedNotifier: ((Context, FocusTimerState) -> Unit)? = null,
        canceller: ((Context, Int) -> Unit)? = null
    ) {
        synchronized(stateLock) {
            tickJob?.cancel()
            tickJob = null
            persistJob?.cancel()
            persistJob = null
            storageOverride = storage
            defaultStorage = null
            hasHydratedFromStorage = false
            currentEndAtEpochMs = 0L
            lastOngoingDispatchElapsedMs = null
            nowWallClockMsProvider = wallClockMsProvider
            clockElapsedMsProvider = elapsedMsProvider
            completionAlarmScheduler = alarmScheduler
            completionAlarmCanceller = alarmCanceller
            ongoingNotificationDispatcher = ongoingNotifier
            completedNotificationDispatcher = completedNotifier
            notificationCanceller = canceller
            lastCompletedNotifState = null
            _state.value = FocusTimerState()
        }
    }

    suspend fun awaitPendingPersistence() {
        persistJob?.join()
    }

    internal suspend fun awaitPersistenceForTest() {
        persistJob?.join()
    }

    internal fun simulateProcessDeathForTest() {
        synchronized(stateLock) {
            tickJob?.cancel()
            tickJob = null
            hasHydratedFromStorage = false
            currentEndAtEpochMs = 0L
            lastOngoingDispatchElapsedMs = null
            lastCompletedNotifState = null
            _state.value = FocusTimerState()
        }
    }

    private fun resolveStorage(context: Context?): FocusSessionStorage? {
        storageOverride?.let { return it }
        if (context == null) return defaultStorage
        return defaultStorage ?: synchronized(stateLock) {
            defaultStorage ?: DataStoreFocusSessionStorage(context.applicationContext).also {
                defaultStorage = it
            }
        }
    }

    private fun enqueuePersistence(context: Context?, session: PersistedFocusSession?) {
        val activeStorage = resolveStorage(context) ?: return
        val prev = persistJob
        persistJob = scope.launch {
            runCatching { prev?.join() }
            runCatching {
                if (session == null || (session.status == FocusTimerStatus.IDLE && session.lastCompletedTodoId == -1L)) {
                    activeStorage.clear()
                } else {
                    activeStorage.save(session)
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist focus session: ${err.message}")
            }
        }
    }

    private fun toPersistedSession(state: FocusTimerState, endAtEpochMs: Long): PersistedFocusSession =
        PersistedFocusSession(
            status = state.status,
            todoId = state.todoId,
            todoTitle = state.todoTitle,
            totalSeconds = state.totalSeconds,
            remainingSeconds = state.remainingSeconds,
            endAtEpochMs = endAtEpochMs,
            checklistCompleted = state.checklistCompleted,
            checklistTotal = state.checklistTotal
        )

    fun formatCountdown(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val mins = safe / 60
        val secs = safe % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    fun computeProgress(totalSeconds: Int, remainingSeconds: Int): Float {
        if (totalSeconds <= 0) return 0f
        val elapsed = (totalSeconds - remainingSeconds).coerceIn(0, totalSeconds)
        return (elapsed.toFloat() / totalSeconds.toFloat()).coerceIn(0f, 1f)
    }

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ongoing = NotificationChannel(
                CHANNEL_ID_FOCUS_TIMER_LIVE,
                "待办专注实时胶囊进度",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "以系统实时胶囊/通知栏展示当前番茄专注倒计时"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            }
            val done = NotificationChannel(
                CHANNEL_ID_FOCUS_DONE,
                "待办专注完成提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "专注计时结束后弹出完成提醒"
                enableVibration(true)
            }
            nm.createNotificationChannel(ongoing)
            nm.createNotificationChannel(done)
        }
    }

    /**
     * 冷启动 / 进程重建 / 通知动作唤醒时恢复持久化专注会话，防止 9201 胶囊空转或孤儿残留（问题 111 修复）。
     */
    fun restoreSessionIfNeeded(context: Context?, autoTick: Boolean = true): FocusTimerState {
        if (hasHydratedFromStorage && _state.value.status != FocusTimerStatus.IDLE) {
            return _state.value
        }
        val activeStorage = resolveStorage(context) ?: run {
            hasHydratedFromStorage = true
            return _state.value
        }
        // 问题112：runCatching 会把 runBlocking 的 CancellationException 吞掉并回落 IDLE，
        // 随后误撤 9201 与完成闹钟。取消必须原样抛出；读失败则保持现状，不写状态。
        // 问题115：同步入口只读内存快照，未预热时不阻塞主线程、不写状态；由异步 load 完成后应用。
        val persisted = try {
            activeStorage.peekCached()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load persisted focus session: ${e.message}")
            return _state.value
        }
        if (persisted == null) {
            scope.launch(Dispatchers.IO) {
                val loaded = try {
                    activeStorage.load()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to asynchronously load persisted focus session: ${e.message}")
                    return@launch
                }
                applyRestoredSession(context?.applicationContext, loaded, autoTick)
            }
            return _state.value
        }
        return applyRestoredSession(context, persisted, autoTick)
    }

    private fun applyRestoredSession(
        context: Context?,
        persisted: PersistedFocusSession,
        autoTick: Boolean
    ): FocusTimerState {
        synchronized(stateLock) {
            if (hasHydratedFromStorage) return _state.value
            hasHydratedFromStorage = true

            val appCtx = context?.applicationContext
            when (persisted.status) {
                FocusTimerStatus.RUNNING -> {
                    val nowMs = nowWallClockMsProvider()
                    val remainingMs = persisted.endAtEpochMs - nowMs
                    if (persisted.endAtEpochMs > 0L && remainingMs > 0L) {
                        val remainingSecs = ((remainingMs + 999L) / 1000L).toInt()
                            .coerceIn(1, persisted.totalSeconds.coerceAtLeast(1))
                        val restored = FocusTimerState(
                            todoId = persisted.todoId,
                            todoTitle = persisted.todoTitle.ifBlank { "专注当前待办" },
                            totalSeconds = persisted.totalSeconds.coerceAtLeast(remainingSecs),
                            remainingSeconds = remainingSecs,
                            status = FocusTimerStatus.RUNNING,
                            checklistCompleted = persisted.checklistCompleted,
                            checklistTotal = persisted.checklistTotal
                        )
                        currentEndAtEpochMs = persisted.endAtEpochMs
                        _state.value = restored
                        appCtx?.let {
                            createNotificationChannels(it)
                            scheduleCompletionAlarm(it, persisted.endAtEpochMs)
                            updateOngoingNotification(it, restored, forceImmediate = true)
                        }
                        if (autoTick) {
                            launchTicker(appCtx)
                        }
                        return restored
                    } else {
                        val settled = FocusTimerState(
                            todoId = persisted.todoId,
                            todoTitle = persisted.todoTitle.ifBlank { "专注当前待办" },
                            totalSeconds = persisted.totalSeconds.coerceAtLeast(1),
                            remainingSeconds = 0,
                            status = FocusTimerStatus.COMPLETED,
                            checklistCompleted = persisted.checklistCompleted,
                            checklistTotal = persisted.checklistTotal
                        )
                        currentEndAtEpochMs = 0L
                        _state.value = settled
                        lastCompletedNotifState = settled
                        enqueuePersistence(
                            appCtx,
                            PersistedFocusSession(
                                status = FocusTimerStatus.IDLE,
                                lastCompletedTodoId = settled.todoId,
                                lastCompletedTitle = settled.todoTitle,
                                lastCompletedTotalSeconds = settled.totalSeconds
                            )
                        )
                        appCtx?.let {
                            createNotificationChannels(it)
                            cancelCompletionAlarm(it)
                            cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS)
                            postCompletedNotification(it, settled)
                        }
                        return settled
                    }
                }

                FocusTimerStatus.PAUSED -> {
                    val restored = FocusTimerState(
                        todoId = persisted.todoId,
                        todoTitle = persisted.todoTitle.ifBlank { "专注当前待办" },
                        totalSeconds = persisted.totalSeconds.coerceAtLeast(1),
                        remainingSeconds = persisted.remainingSeconds.coerceAtLeast(1),
                        status = FocusTimerStatus.PAUSED,
                        checklistCompleted = persisted.checklistCompleted,
                        checklistTotal = persisted.checklistTotal
                    )
                    currentEndAtEpochMs = 0L
                    _state.value = restored
                    appCtx?.let {
                        createNotificationChannels(it)
                        cancelCompletionAlarm(it)
                        updateOngoingNotification(it, restored, forceImmediate = true)
                    }
                    return restored
                }

                FocusTimerStatus.IDLE, FocusTimerStatus.COMPLETED -> {
                    currentEndAtEpochMs = 0L
                    _state.value = FocusTimerState()
                    if (persisted.status == FocusTimerStatus.COMPLETED) {
                        enqueuePersistence(appCtx, null)
                    }
                    appCtx?.let {
                        cancelCompletionAlarm(it)
                        cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS)
                    }
                    return _state.value
                }
            }
        }
    }

    fun start(
        context: Context?,
        todoId: Long,
        todoTitle: String,
        durationMinutes: Int = 25,
        autoTick: Boolean = true,
        checklistCompleted: Int = 0,
        checklistTotal: Int = 0
    ) {
        val safeSeconds = (durationMinutes.coerceIn(1, 180)) * 60
        val cleanTitle = todoTitle.ifBlank { "专注当前待办" }
        val safeTotalChecklist = checklistTotal.coerceAtLeast(0)
        val safeDoneChecklist = checklistCompleted.coerceIn(0, safeTotalChecklist)
        val endAtMs = nowWallClockMsProvider() + safeSeconds * 1000L

        val nextState = synchronized(stateLock) {
            tickJob?.cancel()
            lastOngoingDispatchElapsedMs = null
            hasHydratedFromStorage = true
            currentEndAtEpochMs = endAtMs
            FocusTimerState(
                todoId = todoId,
                todoTitle = cleanTitle,
                totalSeconds = safeSeconds,
                remainingSeconds = safeSeconds,
                status = FocusTimerStatus.RUNNING,
                checklistCompleted = safeDoneChecklist,
                checklistTotal = safeTotalChecklist
            ).also { _state.value = it }
        }

        enqueuePersistence(context, toPersistedSession(nextState, endAtMs))
        context?.let { ctx ->
            val appCtx = ctx.applicationContext
            createNotificationChannels(appCtx)
            if (todoId > 0L) {
                LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(appCtx, todoId)
            }
            scheduleCompletionAlarm(appCtx, endAtMs)
            updateOngoingNotification(appCtx, nextState, forceImmediate = true)
        }
        if (autoTick) {
            launchTicker(context?.applicationContext)
        }
    }

    fun showCompletedFromNotification(todoId: Long, todoTitle: String) {
        synchronized(stateLock) {
            if (_state.value.status == FocusTimerStatus.RUNNING || _state.value.status == FocusTimerStatus.PAUSED) {
                return
            }
            hasHydratedFromStorage = true
            currentEndAtEpochMs = 0L
            _state.value = FocusTimerState(
                todoId = todoId,
                todoTitle = todoTitle.ifBlank { "专注当前待办" },
                totalSeconds = 25 * 60,
                remainingSeconds = 0,
                status = FocusTimerStatus.COMPLETED
            )
        }
    }

    fun updateChecklistProgress(context: Context?, completed: Int, total: Int) {
        restoreSessionIfNeeded(context, autoTick = true)
        val updated = synchronized(stateLock) {
            val cur = _state.value
            if (cur.status == FocusTimerStatus.IDLE) return
            val safeTotal = total.coerceAtLeast(0)
            val safeDone = completed.coerceIn(0, safeTotal)
            if (cur.checklistCompleted == safeDone && cur.checklistTotal == safeTotal) return
            cur.copy(checklistCompleted = safeDone, checklistTotal = safeTotal).also { _state.value = it }
        }
        enqueuePersistence(context, toPersistedSession(updated, currentEndAtEpochMs))
        context?.let { updateOngoingNotification(it.applicationContext, updated, forceImmediate = true) }
    }

    fun togglePause(context: Context?, autoTick: Boolean = true) {
        restoreSessionIfNeeded(context, autoTick = autoTick)
        val appCtx = context?.applicationContext
        synchronized(stateLock) {
            val cur = _state.value
            when (cur.status) {
                FocusTimerStatus.RUNNING -> {
                    tickJob?.cancel()
                    tickJob = null
                    val nowMs = nowWallClockMsProvider()
                    val remainingSecs = if (currentEndAtEpochMs > 0L) {
                        ((currentEndAtEpochMs - nowMs + 999L).coerceAtLeast(1000L) / 1000L).toInt()
                            .coerceAtMost(cur.totalSeconds.coerceAtLeast(cur.remainingSeconds))
                    } else {
                        cur.remainingSeconds
                    }
                    currentEndAtEpochMs = 0L
                    val paused = cur.copy(
                        status = FocusTimerStatus.PAUSED,
                        remainingSeconds = remainingSecs.coerceAtLeast(1)
                    )
                    _state.value = paused
                    enqueuePersistence(appCtx, toPersistedSession(paused, 0L))
                    appCtx?.let {
                        cancelCompletionAlarm(it)
                        updateOngoingNotification(it, paused, forceImmediate = true)
                    }
                }

                FocusTimerStatus.PAUSED -> {
                    val endAtMs = nowWallClockMsProvider() + cur.remainingSeconds.coerceAtLeast(1) * 1000L
                    currentEndAtEpochMs = endAtMs
                    val resumed = cur.copy(status = FocusTimerStatus.RUNNING)
                    _state.value = resumed
                    enqueuePersistence(appCtx, toPersistedSession(resumed, endAtMs))
                    appCtx?.let {
                        scheduleCompletionAlarm(it, endAtMs)
                        updateOngoingNotification(it, resumed, forceImmediate = true)
                    }
                    if (autoTick) {
                        launchTicker(appCtx)
                    }
                }

                else -> Unit
            }
        }
    }

    fun addMinutes(context: Context?, minutes: Int = 5) {
        restoreSessionIfNeeded(context, autoTick = true)
        val appCtx = context?.applicationContext
        val updated = synchronized(stateLock) {
            val cur = _state.value
            if (cur.status == FocusTimerStatus.IDLE) return
            val delta = minutes * 60
            val nextTotal = (cur.totalSeconds + delta).coerceAtLeast(60)
            val nextRemaining = (cur.remainingSeconds + delta).coerceAtLeast(1)
            if (cur.status == FocusTimerStatus.RUNNING) {
                val baseEnd = currentEndAtEpochMs.takeIf { it > 0L }
                    ?: (nowWallClockMsProvider() + cur.remainingSeconds * 1000L)
                currentEndAtEpochMs = (baseEnd + delta * 1000L).coerceAtLeast(nowWallClockMsProvider() + 1000L)
            }
            cur.copy(
                totalSeconds = nextTotal,
                remainingSeconds = nextRemaining
            ).also { _state.value = it }
        }
        enqueuePersistence(appCtx, toPersistedSession(updated, currentEndAtEpochMs))
        appCtx?.let {
            if (updated.status == FocusTimerStatus.RUNNING && currentEndAtEpochMs > 0L) {
                scheduleCompletionAlarm(it, currentEndAtEpochMs)
            }
            updateOngoingNotification(it, updated, forceImmediate = true)
        }
    }

    @Volatile
    private var lastCompletedNotifState: FocusTimerState? = null

    /**
     * 离线临时Vikunja promote 为服务端正 ID 时，原子迁移专注绑定 ID 与通知 Extras（含 COMPLETED 与 9202 通知，问题 118 修复）。
     */
    fun remapTodoId(context: Context?, oldId: Long, newId: Long): Boolean {
        if (oldId == newId) return false
        restoreSessionIfNeeded(context, autoTick = true)
        val appCtx = context?.applicationContext
        val persistedCompleted = resolveStorage(appCtx)?.let { st ->
            runCatching { st.peekCached() }.getOrNull()
        }?.takeIf { it.lastCompletedTodoId == oldId }

        var migratedCompletedState: FocusTimerState? = null
        val updated = synchronized(stateLock) {
            val cur = _state.value
            when {
                cur.status != FocusTimerStatus.IDLE && cur.todoId == oldId -> {
                    val next = cur.copy(todoId = newId)
                    _state.value = next
                    if (next.status == FocusTimerStatus.COMPLETED) {
                        lastCompletedNotifState = next
                        migratedCompletedState = next
                    }
                    next
                }
                lastCompletedNotifState?.todoId == oldId -> {
                    val next = lastCompletedNotifState!!.copy(todoId = newId)
                    lastCompletedNotifState = next
                    migratedCompletedState = next
                    next
                }
                persistedCompleted != null -> {
                    val next = FocusTimerState(
                        todoId = newId,
                        todoTitle = persistedCompleted.lastCompletedTitle.ifBlank { "专注待办" },
                        totalSeconds = persistedCompleted.lastCompletedTotalSeconds,
                        remainingSeconds = 0,
                        status = FocusTimerStatus.COMPLETED
                    )
                    lastCompletedNotifState = next
                    migratedCompletedState = next
                    next
                }
                else -> return false
            }
        }
        if (updated.status == FocusTimerStatus.RUNNING || updated.status == FocusTimerStatus.PAUSED) {
            enqueuePersistence(appCtx, toPersistedSession(updated, currentEndAtEpochMs))
            appCtx?.let { updateOngoingNotification(it, updated, forceImmediate = true) }
        } else if (migratedCompletedState != null) {
            enqueuePersistence(
                appCtx,
                PersistedFocusSession(
                    status = FocusTimerStatus.IDLE,
                    lastCompletedTodoId = newId,
                    lastCompletedTitle = migratedCompletedState!!.todoTitle,
                    lastCompletedTotalSeconds = migratedCompletedState!!.totalSeconds
                )
            )
            appCtx?.let {
                cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS_DONE)
                postCompletedNotification(it, migratedCompletedState!!)
            }
        }
        return true
    }

    fun onCompletionAlarmFired(context: Context) {
        val appCtx = context.applicationContext
        restoreSessionIfNeeded(appCtx, autoTick = false)
        synchronized(stateLock) {
            val cur = _state.value
            if (cur.status != FocusTimerStatus.RUNNING) {
                return
            }
            val nowMs = nowWallClockMsProvider()
            if (currentEndAtEpochMs > nowMs + 1500L) {
                scheduleCompletionAlarm(appCtx, currentEndAtEpochMs)
                return
            }
            tickJob?.cancel()
            tickJob = null
            lastOngoingDispatchElapsedMs = null
            currentEndAtEpochMs = 0L
            val completed = cur.copy(remainingSeconds = 0, status = FocusTimerStatus.COMPLETED)
            _state.value = completed
            lastCompletedNotifState = completed
            enqueuePersistence(
                appCtx,
                PersistedFocusSession(
                    status = FocusTimerStatus.IDLE,
                    lastCompletedTodoId = completed.todoId,
                    lastCompletedTitle = completed.todoTitle,
                    lastCompletedTotalSeconds = completed.totalSeconds
                )
            )
            cancelCompletionAlarm(appCtx)
            cancelNotificationCompat(appCtx, NOTIFICATION_ID_FOCUS)
            postCompletedNotification(appCtx, completed)
        }
    }

    /** #123：账号切换时取消旧账号内存计时/通知/完成闹钟，清理缓存并按新账号作用域重新恢复。 */
    fun onAccountSwitched(context: Context?, previousAccount: String, newAccount: String) {
        if (previousAccount == newAccount) return
        val appCtx = context?.applicationContext
        synchronized(stateLock) {
            tickJob?.cancel()
            tickJob = null
            lastOngoingDispatchElapsedMs = null
            hasHydratedFromStorage = false
            currentEndAtEpochMs = 0L
            lastCompletedNotifState = null
            _state.value = FocusTimerState()
            resolveStorage(appCtx)?.invalidateCache()
        }
        appCtx?.let {
            cancelCompletionAlarm(it)
            cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS)
            cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS_DONE)
            restoreSessionIfNeeded(it, autoTick = true)
        }
    }

    fun stop(context: Context?) {
        val appCtx = context?.applicationContext
        synchronized(stateLock) {
            tickJob?.cancel()
            tickJob = null
            lastOngoingDispatchElapsedMs = null
            hasHydratedFromStorage = true
            currentEndAtEpochMs = 0L
            _state.value = FocusTimerState()
        }
        enqueuePersistence(appCtx, null)
        appCtx?.let {
            cancelCompletionAlarm(it)
            cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS)
            cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS_DONE)
        }
    }

    internal fun stepOneSecondForTest(): FocusTimerState {
        val cur = _state.value
        if (cur.status != FocusTimerStatus.RUNNING) return cur
        val nextRemaining = (cur.remainingSeconds - 1).coerceAtLeast(0)
        val next = if (nextRemaining <= 0) {
            currentEndAtEpochMs = 0L
            cur.copy(remainingSeconds = 0, status = FocusTimerStatus.COMPLETED)
        } else {
            if (currentEndAtEpochMs > 0L) {
                currentEndAtEpochMs = (currentEndAtEpochMs - 1000L).coerceAtLeast(nowWallClockMsProvider())
            }
            cur.copy(remainingSeconds = nextRemaining)
        }
        _state.value = next
        return next
    }

    private fun tickOnceFromWallClock(): FocusTimerState {
        synchronized(stateLock) {
            val cur = _state.value
            if (cur.status != FocusTimerStatus.RUNNING) return cur
            val nextRemaining = if (currentEndAtEpochMs > 0L) {
                val remMs = currentEndAtEpochMs - nowWallClockMsProvider()
                if (remMs <= 0L) 0 else ((remMs + 999L) / 1000L).toInt()
            } else {
                (cur.remainingSeconds - 1).coerceAtLeast(0)
            }
            val next = if (nextRemaining <= 0) {
                currentEndAtEpochMs = 0L
                cur.copy(remainingSeconds = 0, status = FocusTimerStatus.COMPLETED)
            } else {
                cur.copy(remainingSeconds = nextRemaining)
            }
            _state.value = next
            return next
        }
    }

    private fun launchTicker(appContext: Context?) {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                delay(1000L)
                val next = tickOnceFromWallClock()
                if (next.status == FocusTimerStatus.COMPLETED) {
                    lastOngoingDispatchElapsedMs = null
                    enqueuePersistence(appContext, null)
                    appContext?.let {
                        cancelCompletionAlarm(it)
                        cancelNotificationCompat(it, NOTIFICATION_ID_FOCUS)
                        postCompletedNotification(it, next)
                    }
                    break
                } else if (next.status == FocusTimerStatus.RUNNING) {
                    appContext?.let { updateOngoingNotification(it, next, forceImmediate = false) }
                } else {
                    break
                }
            }
        }
    }

    private fun buildCompletionAlarmPendingIntent(context: Context, createIfMissing: Boolean): PendingIntent? {
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = ACTION_FOCUS_COMPLETED
        }
        val flags = if (createIfMissing) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(context, REQUEST_CODE_FOCUS_COMPLETED_ALARM, intent, flags)
    }

    private fun scheduleCompletionAlarm(context: Context, triggerAtMillis: Long) {
        completionAlarmScheduler?.let { custom ->
            custom(context, triggerAtMillis)
            return
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildCompletionAlarmPendingIntent(context, createIfMissing = true) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Exact focus alarm schedule failed, falling back: ${e.message}")
            runCatching { alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent) }
        }
    }

    private fun cancelCompletionAlarm(context: Context) {
        completionAlarmCanceller?.let { custom ->
            custom(context)
            return
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildCompletionAlarmPendingIntent(context, createIfMissing = false) ?: return
        runCatching {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    private fun cancelNotificationCompat(context: Context, notificationId: Int) {
        notificationCanceller?.let { custom ->
            custom(context, notificationId)
            return
        }
        runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
    }

    private fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun buildFocusPendingIntent(
        context: Context,
        state: FocusTimerState,
        completedNotification: Boolean = false
    ): PendingIntent {
        val intent = Intent(context, TodoFocusActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, state.todoId)
            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, state.todoTitle)
            if (completedNotification) {
                putExtra(EXTRA_FOCUS_COMPLETED, true)
            }
        }
        return PendingIntent.getActivity(
            context,
            if (completedNotification) NOTIFICATION_ID_FOCUS_DONE else NOTIFICATION_ID_FOCUS,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildFocusActionIntent(
        context: Context,
        action: String,
        requestCode: Int,
        todoId: Long = -1L
    ): PendingIntent {
        val intent = Intent(context, TodoActionReceiver::class.java).apply {
            this.action = action
            if (todoId != -1L) {
                putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todoId)
            }
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun updateOngoingNotification(
        context: Context,
        state: FocusTimerState,
        forceImmediate: Boolean = false
    ) {
        ongoingNotificationDispatcher?.let { custom ->
            custom(context, state)
            return
        }
        if (!canNotify(context)) return
        val nowElapsed = clockElapsedMsProvider()
        if (!LiveUpdateCapsuleAdapter.shouldDispatchOngoingUpdate(nowElapsed, lastOngoingDispatchElapsedMs, forceImmediate)) {
            return
        }
        lastOngoingDispatchElapsedMs = nowElapsed

        val spec = LiveUpdateCapsuleAdapter.buildFocusCapsuleSpec(
            state = state,
            channelId = CHANNEL_ID_FOCUS_TIMER_LIVE,
            notificationId = NOTIFICATION_ID_FOCUS
        )
        val pauseOrResumeLabel = if (state.status == FocusTimerStatus.PAUSED) "继续" else "暂停"
        val actions = listOf(
            CapsuleActionSpec(
                title = "完成",
                pendingIntent = buildFocusActionIntent(
                    context = context,
                    action = ACTION_FOCUS_COMPLETE_TODO,
                    requestCode = REQUEST_CODE_FOCUS_COMPLETE,
                    todoId = state.todoId
                )
            ),
            CapsuleActionSpec(
                title = "延后 10 分钟",
                pendingIntent = buildFocusActionIntent(
                    context = context,
                    action = ACTION_FOCUS_ADD_10_MINUTES,
                    requestCode = REQUEST_CODE_FOCUS_ADD_10M,
                    todoId = state.todoId
                )
            ),
            CapsuleActionSpec(
                title = pauseOrResumeLabel,
                pendingIntent = buildFocusActionIntent(
                    context = context,
                    action = ACTION_FOCUS_TOGGLE_PAUSE,
                    requestCode = REQUEST_CODE_FOCUS_TOGGLE_PAUSE,
                    todoId = state.todoId
                )
            )
        )
        val notification = LiveUpdateCapsuleAdapter.buildNotification(
            context = context,
            spec = spec,
            smallIconRes = R.drawable.ic_quick_memo,
            contentIntent = buildFocusPendingIntent(context, state, completedNotification = false),
            actions = actions
        )
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_FOCUS, notification)
    }

    private fun postCompletedNotification(context: Context, state: FocusTimerState) {
        lastCompletedNotifState = state
        completedNotificationDispatcher?.let { custom ->
            custom(context, state)
            return
        }
        if (!canNotify(context)) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_FOCUS_DONE)
            .setSmallIcon(R.drawable.ic_quick_memo)
            .setContentTitle("专注完成：${state.todoTitle}")
            .setContentText("点击打开计时页，可一键标为已完成并自动顺延周期任务")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(buildFocusPendingIntent(context, state, completedNotification = true))
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_FOCUS_DONE, notification)
    }
}
