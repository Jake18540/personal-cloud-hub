package online.liukoushuiblog.hub.core.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import online.liukoushuiblog.hub.core.security.HubAccountScope
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class TodoAlarmScheduler private constructor(
    private val context: Context?,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, false)

    constructor() : this(null, true)

    private val alarmManager = context?.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    private val inMemorySnoozes = java.util.concurrent.ConcurrentHashMap<String, PersistedSnooze>()

    internal data class PersistedSnooze(
        val todoId: Long,
        val title: String,
        val description: String,
        val dueDate: String?,
        val triggerAtMillis: Long,
        val isUrgent: Boolean,
        val accountId: String = HubAccountScope.currentAccount()
    )

    companion object {
        private const val TAG = "TodoAlarmScheduler"
        private const val SNOOZE_PREFS_NAME = "todo_snooze_alarms"
        private const val SNOOZE_KEY_PREFIX = "snooze_"
        private const val SCHEDULED_IDS_PREFS = "todo_scheduled_alarm_ids"
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
        internal const val MAX_BATCH_ALARMS = 100
        internal const val ACTION_RESCHEDULE_NEXT_BATCH = "online.liukoushuiblog.hub.ACTION_RESCHEDULE_NEXT_BATCH"
        internal const val REQUEST_CODE_BATCH_REPLENISH = 0x5F000001
        private const val MIN_REPLENISH_DELAY_MS = 5_000L
        private const val REPLENISH_LEAD_TIME_MS = 60_000L

        private val _deferredReminderCountFlow = kotlinx.coroutines.flow.MutableStateFlow(0)
        val deferredReminderCountFlow: kotlinx.coroutines.flow.StateFlow<Int> = _deferredReminderCountFlow

        internal data class RescheduleBatchPlan(
            val scheduledBatch: List<Pair<TodoItem, Long>>,
            val deferredCount: Int,
            val replenishTriggerAtMillis: Long?
        )

        internal fun buildRescheduleBatchPlan(
            todos: List<TodoItem>,
            nowMillis: Long,
            maxBatch: Int = MAX_BATCH_ALARMS
        ): RescheduleBatchPlan {
            val futureTodos = todos
                .asSequence()
                .filter { !it.done && !it.dueDate.isNullOrBlank() }
                .mapNotNull { todo ->
                    val trigger = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate)
                    if (trigger != null && trigger > nowMillis) todo to trigger else null
                }
                .sortedBy { it.second }
                .toList()

            if (futureTodos.size <= maxBatch) {
                return RescheduleBatchPlan(
                    scheduledBatch = futureTodos,
                    deferredCount = 0,
                    replenishTriggerAtMillis = null
                )
            }

            val batch = futureTodos.take(maxBatch)
            val overflow = futureTodos.drop(maxBatch)
            val firstDeferredTrigger = overflow.first().second
            val lastBatchTrigger = batch.last().second
            val desiredTrigger = minOf(
                firstDeferredTrigger - REPLENISH_LEAD_TIME_MS,
                lastBatchTrigger + 1_000L
            )
            return RescheduleBatchPlan(
                scheduledBatch = batch,
                deferredCount = overflow.size,
                replenishTriggerAtMillis = maxOf(nowMillis + MIN_REPLENISH_DELAY_MS, desiredTrigger)
            )
        }

        // #123：按 (accountId, todoId) 复合哈希隔离 RequestCode，彻底避免换号后同 todoId 冲突
        private fun compositeHash(accountId: String, todoId: Long): Int {
            val cleanAcc = HubAccountScope.normalizeAccountId(accountId)
            val raw = (cleanAcc.hashCode() * 31) xor (todoId xor (todoId ushr 32)).toInt()
            return raw and 0x3FFFFFFF
        }

        fun getReminderRequestCode(todoId: Long, accountId: String = HubAccountScope.currentAccount()): Int =
            compositeHash(accountId, todoId)
        fun getSnoozeRequestCode(todoId: Long, accountId: String = HubAccountScope.currentAccount()): Int =
            compositeHash(accountId, todoId) or 0x40000000
        fun getDdlPreAlertRequestCode(todoId: Long, accountId: String = HubAccountScope.currentAccount()): Int =
            compositeHash(accountId, todoId) or Int.MIN_VALUE

        internal fun matchesCurrentAccount(intentAccountId: String?, currentAccount: String = HubAccountScope.currentAccount()): Boolean {
            if (intentAccountId.isNullOrBlank()) return true
            return HubAccountScope.normalizeAccountId(intentAccountId) == HubAccountScope.normalizeAccountId(currentAccount)
        }
    }

    private fun currentAccount(): String = HubAccountScope.currentAccount()

    private fun snoozeKey(todoId: Long, accountId: String = currentAccount()): String =
        "${SNOOZE_KEY_PREFIX}${HubAccountScope.normalizeAccountId(accountId)}_$todoId"

    private fun recordScheduledTodoId(todoId: Long, accountId: String = currentAccount()) {
        val prefs = context?.getSharedPreferences(SCHEDULED_IDS_PREFS, Context.MODE_PRIVATE) ?: return
        val key = "ids_${HubAccountScope.normalizeAccountId(accountId)}"
        val existing = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (existing.add(todoId.toString())) {
            prefs.edit().putStringSet(key, existing).apply()
        }
    }

    private fun unrecordScheduledTodoId(todoId: Long, accountId: String = currentAccount()) {
        val prefs = context?.getSharedPreferences(SCHEDULED_IDS_PREFS, Context.MODE_PRIVATE) ?: return
        val key = "ids_${HubAccountScope.normalizeAccountId(accountId)}"
        val existing = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: return
        if (existing.remove(todoId.toString())) {
            prefs.edit().putStringSet(key, existing).apply()
        }
    }

    /** #123：切号/登出前全量撤销指定账号的所有已排定闹钟、稍后提醒、DDL 胶囊与通知。 */
    open fun cancelAllForAccount(accountId: String) {
        val cleanAcc = HubAccountScope.normalizeAccountId(accountId)
        val prefs = context?.getSharedPreferences(SCHEDULED_IDS_PREFS, Context.MODE_PRIVATE)
        val key = "ids_$cleanAcc"
        val ids = prefs?.getStringSet(key, emptySet())?.mapNotNull { it.toLongOrNull() } ?: emptyList()
        for (id in ids) {
            cancelPendingIntent(getReminderRequestCode(id, cleanAcc))
            cancelPendingIntent(getSnoozeRequestCode(id, cleanAcc))
            cancelDdlPreAlertForAccount(id, cleanAcc)
            dismissNotificationAndRinging(id, stopFocus = false)
            inMemorySnoozes.remove(snoozeKey(id, cleanAcc))
        }
        prefs?.edit()?.remove(key)?.apply()
        val snoozePrefs = context?.getSharedPreferences(SNOOZE_PREFS_NAME, Context.MODE_PRIVATE)
        val prefix = "${SNOOZE_KEY_PREFIX}${cleanAcc}_"
        val snoozeEditor = snoozePrefs?.edit()
        snoozePrefs?.all?.keys?.filter { it.startsWith(prefix) }?.forEach { snoozeEditor?.remove(it) }
        snoozeEditor?.apply()
        cancelBatchReplenishTrigger()
    }

    /**
     * 为指定Vikunja任务注册系统级到期提醒闹钟
     */
    open fun scheduleReminder(todo: TodoItem) {
        if (alarmManager == null || todo.done || todo.dueDate.isNullOrBlank()) {
            cancelReminder(todo.id)
            return
        }

        val triggerAtMillis = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate)
        if (triggerAtMillis == null) {
            cancelReminder(todo.id)
            return
        }
        val now = System.currentTimeMillis()

        // 若任务截止时间已经早于当前时间，则无需再注册过去时间的闹钟
        if (triggerAtMillis <= now) {
            cancelReminder(todo.id)
            return
        }

        val acc = currentAccount()
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = "online.liukoushuiblog.hub.ACTION_TODO_ALARM"
            putExtra(EXTRA_ACCOUNT_ID, acc)
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todo.id)
            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, todo.title)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DESC, todo.description)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE, todo.dueDate)
            putExtra(TodoNotificationHelper.EXTRA_IS_URGENT, todo.isUrgent)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            getReminderRequestCode(todo.id, acc),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        recordScheduledTodoId(todo.id, acc)
        setAlarmCompat(triggerAtMillis, pendingIntent, isUrgent = todo.isUrgent)

        val preAlertAt = triggerAtMillis - LiveUpdateCapsuleAdapter.DDL_WARNING_WINDOW_MS
        if (todo.priority >= 3 && preAlertAt > now) {
            scheduleDdlPreAlert(todo, preAlertAt)
            context?.let { LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(it, todo.id) }
        } else {
            cancelDdlPreAlert(todo.id)
            if (todo.priority >= 3 && triggerAtMillis > now) {
                context?.let { ctx ->
                    FocusTimerCoordinator.restoreSessionIfNeeded(ctx)
                    val focusedId = FocusTimerCoordinator.state.value
                        .takeIf { s -> s.status == FocusTimerStatus.RUNNING || s.status == FocusTimerStatus.PAUSED }
                        ?.todoId
                    if (focusedId != todo.id) {
                        LiveUpdateCapsuleAdapter.showDdlCapsule(
                            context = ctx,
                            todo = todo,
                            dueEpochMs = triggerAtMillis,
                            forceImmediate = false
                        )
                    }
                }
            } else {
                context?.let { LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(it, todo.id) }
            }
        }
    }

    private fun scheduleDdlPreAlert(todo: TodoItem, triggerAtMillis: Long) {
        if (alarmManager == null || context == null) return
        val acc = currentAccount()
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = LiveUpdateCapsuleAdapter.ACTION_DDL_PRE_ALERT
            putExtra(EXTRA_ACCOUNT_ID, acc)
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todo.id)
            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, todo.title)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DESC, todo.description)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE, todo.dueDate)
            putExtra(TodoNotificationHelper.EXTRA_IS_URGENT, todo.isUrgent)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            getDdlPreAlertRequestCode(todo.id, acc),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        recordScheduledTodoId(todo.id, acc)
        setAlarmCompat(triggerAtMillis, pendingIntent, isUrgent = false)
    }

    open fun cancelDdlPreAlert(todoId: Long) {
        cancelDdlPreAlertForAccount(todoId, currentAccount())
    }

    private fun cancelDdlPreAlertForAccount(todoId: Long, accountId: String) {
        if (alarmManager == null || context == null) return
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = LiveUpdateCapsuleAdapter.ACTION_DDL_PRE_ALERT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            getDdlPreAlertRequestCode(todoId, accountId),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    /**
     * 推迟提醒 (Snooze): 在当前时间后延 N 分钟触发
     * 使用独立 requestCode 空间，杜绝被周期数据同步与全量重排静默取消
     */
    open fun scheduleSnooze(
        todoId: Long,
        title: String,
        description: String,
        dueDate: String?,
        snoozeMinutes: Int = 15,
        isUrgent: Boolean = false
    ) {
        val triggerAtMillis = System.currentTimeMillis() + (snoozeMinutes * 60 * 1000L)
        val entry = PersistedSnooze(
            todoId = todoId,
            title = title,
            description = description,
            dueDate = dueDate,
            triggerAtMillis = triggerAtMillis,
            isUrgent = isUrgent
        )
        savePersistedSnooze(entry)
        dispatchSnoozeToAlarmManager(entry)
    }

    internal open fun dispatchSnoozeToAlarmManager(entry: PersistedSnooze) {
        if (alarmManager == null) return

        val acc = entry.accountId.ifBlank { currentAccount() }
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = "online.liukoushuiblog.hub.ACTION_TODO_ALARM"
            putExtra(EXTRA_ACCOUNT_ID, acc)
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, entry.todoId)
            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, entry.title)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DESC, entry.description)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE, entry.dueDate)
            putExtra(TodoNotificationHelper.EXTRA_IS_URGENT, entry.isUrgent)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            getSnoozeRequestCode(entry.todoId, acc),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        recordScheduledTodoId(entry.todoId, acc)
        setAlarmCompat(entry.triggerAtMillis, pendingIntent, isUrgent = entry.isUrgent)
    }

    private fun savePersistedSnooze(entry: PersistedSnooze) {
        val acc = entry.accountId.ifBlank { currentAccount() }
        val k = snoozeKey(entry.todoId, acc)
        inMemorySnoozes[k] = entry.copy(accountId = acc)
        val prefs = context?.getSharedPreferences(SNOOZE_PREFS_NAME, Context.MODE_PRIVATE) ?: return
        try {
            val json = org.json.JSONObject().apply {
                put("todoId", entry.todoId)
                put("accountId", acc)
                put("title", entry.title)
                put("description", entry.description)
                put("dueDate", entry.dueDate ?: org.json.JSONObject.NULL)
                put("triggerAtMillis", entry.triggerAtMillis)
                put("isUrgent", entry.isUrgent)
            }.toString()
            prefs.edit().putString(k, json).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist snooze for ${entry.todoId}", e)
        }
    }

    private fun removePersistedSnooze(todoId: Long) {
        val k = snoozeKey(todoId)
        inMemorySnoozes.remove(k)
        val prefs = context?.getSharedPreferences(SNOOZE_PREFS_NAME, Context.MODE_PRIVATE) ?: return
        try {
            prefs.edit().remove(k).apply()
        } catch (_: Exception) {}
    }

    internal fun loadPersistedSnoozes(): List<PersistedSnooze> {
        val acc = currentAccount()
        val prefix = "${SNOOZE_KEY_PREFIX}${HubAccountScope.normalizeAccountId(acc)}_"
        val prefs = context?.getSharedPreferences(SNOOZE_PREFS_NAME, Context.MODE_PRIVATE)
            ?: return inMemorySnoozes.filterKeys { it.startsWith(prefix) }.values.toList()
        val result = mutableListOf<PersistedSnooze>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(prefix) || value !is String) continue
            try {
                val obj = org.json.JSONObject(value)
                val id = obj.optLong("todoId", -1L)
                val trigger = obj.optLong("triggerAtMillis", 0L)
                if (id != -1L && trigger > 0L) {
                    result.add(
                        PersistedSnooze(
                            todoId = id,
                            title = obj.optString("title"),
                            description = obj.optString("description"),
                            dueDate = if (obj.isNull("dueDate")) null else obj.optString("dueDate"),
                            triggerAtMillis = trigger,
                            isUrgent = obj.optBoolean("isUrgent", false),
                            accountId = obj.optString("accountId", acc)
                        )
                    )
                }
            } catch (_: Exception) {}
        }
        return result
    }

    /**
     * 统一精确闹钟调度与权限/异常降级兼容
     * 修复 W3: 恢复分级调度
     * 1. 紧急Vikunja (isUrgent = true)：优先采用 AlarmManager.setAlarmClock (系统最高优先级精准闹钟)，
     *    享有穿透 Doze 硬件唤醒、状态栏闹钟展示与 Android 10+ 后台启动 Activity (BAL) 特权豁免；
     * 2. 普通Vikunja (isUrgent = false)：采用 setExactAndAllowWhileIdle (或 setAndAllowWhileIdle)，
     *    避免系统“下一次闹钟”与状态栏闹钟图标被普通Vikunja泛滥抢占；
     * 3. 最终兜底 setAndAllowWhileIdle / set，保障全机型兼容不崩溃。
     */
    private fun setAlarmCompat(triggerAtMillis: Long, pendingIntent: PendingIntent, isUrgent: Boolean) {
        if (alarmManager == null) return

        if (isUrgent) {
            // 1. 紧急Vikunja：优先尝试 AlarmClockInfo (系统最高优先级精准闹钟)
            try {
                val showIntent = Intent(context, online.liukoushuiblog.hub.MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("NAVIGATE_TO", "todo")
                }
                val showPendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    showIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val clockInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showPendingIntent)
                alarmManager.setAlarmClock(clockInfo, pendingIntent)
                Log.i(TAG, "Urgent alarm scheduled via setAlarmClock at $triggerAtMillis")
                return
            } catch (e: Exception) {
                Log.w(TAG, "Urgent setAlarmClock failed, falling back to setExactAndAllowWhileIdle: ${e.message}")
            }
        }

        // 2. 普通Vikunja或紧急闹钟降级：setExactAndAllowWhileIdle
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    Log.w(TAG, "Exact alarms restricted or not permitted by user. Falling back to inexact/while-idle reminder.")
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
            Log.i(TAG, "Alarm scheduled via exact/while-idle at $triggerAtMillis (isUrgent=$isUrgent)")
        } catch (e: Exception) {
            Log.w(TAG, "Exact alarm schedule failed, falling back to inexact set: ${e.message}")
            try {
                alarmManager.set(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            } catch (fallbackEx: Exception) {
                Log.e(TAG, "Alarm schedule completely failed", fallbackEx)
            }
        }
    }

    /**
     * 取消指定任务的到期定时闹钟（不影响 Snooze）
     */
    open fun cancelReminder(todoId: Long) {
        unrecordScheduledTodoId(todoId)
        cancelPendingIntent(getReminderRequestCode(todoId))
    }

    /**
     * 取消指定任务的 Snooze 延后闹钟（同步清理持久化记录）
     */
    open fun cancelSnooze(todoId: Long) {
        removePersistedSnooze(todoId)
        cancelPendingIntent(getSnoozeRequestCode(todoId))
    }

    /**
     * 彻底清除任务的所有定时闹钟（包括到期提醒与 Snooze）
     */
    open fun cancelAllForTodo(todoId: Long) {
        cancelReminder(todoId)
        cancelSnooze(todoId)
        cancelDdlPreAlert(todoId)
    }

    open fun remapFocusTimerTodoId(oldId: Long, newId: Long) {
        try {
            FocusTimerCoordinator.remapTodoId(context, oldId, newId)
        } catch (_: Exception) {}
    }

    open fun dismissNotificationAndRinging(todoId: Long) {
        dismissNotificationAndRinging(todoId, stopFocus = true)
    }

    open fun dismissNotificationAndRinging(todoId: Long, stopFocus: Boolean) {
        val ctx = context ?: return
        try {
            TodoNotificationHelper.cancelNotification(ctx, todoId)
        } catch (_: Exception) {}
        try {
            LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(ctx, todoId)
        } catch (_: Exception) {}
        if (stopFocus) {
            try {
                FocusTimerCoordinator.restoreSessionIfNeeded(ctx)
                if (FocusTimerCoordinator.state.value.todoId == todoId) {
                    FocusTimerCoordinator.stop(ctx)
                }
            } catch (_: Exception) {}
        }
        try {
            UrgentAlarmPlayer.stopIfActiveFor(todoId)
        } catch (_: Exception) {}
    }

    private fun cancelPendingIntent(requestCode: Int) {
        if (alarmManager == null) return
        val intent = Intent(context, TodoAlarmReceiver::class.java).apply {
            action = "online.liukoushuiblog.hub.ACTION_TODO_ALARM"
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    internal open fun scheduleBatchReplenishTrigger(triggerAtMillis: Long) {
        if (alarmManager == null || context == null) return
        val intent = Intent(context, BootReceiver::class.java).apply {
            action = ACTION_RESCHEDULE_NEXT_BATCH
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BATCH_REPLENISH,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        setAlarmCompat(triggerAtMillis, pendingIntent, isUrgent = false)
    }

    internal open fun cancelBatchReplenishTrigger() {
        if (alarmManager == null || context == null) return
        val intent = Intent(context, BootReceiver::class.java).apply {
            action = ACTION_RESCHEDULE_NEXT_BATCH
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BATCH_REPLENISH,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    /**
     * 批量重新校验并调度所有Vikunja任务
     * 防护设计：
     * 1. 单批最多调度最近 100 个有效闹钟，规避系统 500 个并发精确闹钟硬上限与大量 Binder 开销；
     *    若仍有超过 100 条远期未完成任务，自动登记下一批补位唤醒闹钟并在 UI 暴露延迟计数（W1 修复）
     * 2. 对已过期但未完成的任务仅取消 reminder，保留用户主动设置的 snooze
     * 3. 全过程 try-catch 拦截任何潜在异常，杜绝异常向上穿透破坏网络刷新
     */
    open fun rescheduleAll(todos: List<TodoItem>) {
        try {
            val now = System.currentTimeMillis()
            val plan = buildRescheduleBatchPlan(todos, now)

            for ((todo, _) in plan.scheduledBatch) {
                scheduleReminder(todo)
            }

            _deferredReminderCountFlow.value = plan.deferredCount
            if (plan.deferredCount > 0 && plan.replenishTriggerAtMillis != null) {
                Log.w(
                    TAG,
                    "${plan.deferredCount} todos deferred beyond $MAX_BATCH_ALARMS alarm batch limit; scheduling replenishment at ${plan.replenishTriggerAtMillis}"
                )
                scheduleBatchReplenishTrigger(plan.replenishTriggerAtMillis)
            } else {
                cancelBatchReplenishTrigger()
            }

            // 修复 R6: 对账取消逻辑仅针对「已完成」或「已无有效未来截止时间」的任务
            // 严禁将超出 100 限制但仍处于未来的既有提醒主动取消！
            for (todo in todos) {
                if (todo.done) {
                    cancelAllForTodo(todo.id)
                    dismissNotificationAndRinging(todo.id)
                } else if (todo.dueDate.isNullOrBlank()) {
                    cancelReminder(todo.id)
                } else {
                    val trigger = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate)
                    if (trigger == null || trigger <= now) {
                        cancelReminder(todo.id)
                    }
                }
            }

            // 修复 N2 (问题125): 重建持久化 Snooze 延后闹钟，防止设备重启/应用升级/时区变更后稍后提醒丢失
            val activeTodoIds = todos.asSequence().filter { !it.done }.map { it.id }.toSet()
            for (snooze in loadPersistedSnoozes()) {
                if (snooze.todoId in activeTodoIds && snooze.triggerAtMillis > now) {
                    dispatchSnoozeToAlarmManager(snooze)
                } else {
                    removePersistedSnooze(snooze.todoId)
                }
            }

            context?.let { ctx ->
                FocusTimerCoordinator.restoreSessionIfNeeded(ctx)
                val focusedId = FocusTimerCoordinator.state.value
                    .takeIf { s -> s.status == FocusTimerStatus.RUNNING || s.status == FocusTimerStatus.PAUSED }
                    ?.todoId
                LiveUpdateCapsuleAdapter.reconcileDdlCapsule(ctx, todos, focusedTodoId = focusedId, nowWallMs = now)
            }
        } catch (e: Exception) {
            Log.w(TAG, "rescheduleAll encountered non-critical error", e)
        }
    }
}
