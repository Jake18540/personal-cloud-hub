package online.liukoushuiblog.hub.core.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.repository.TodoRepository
import javax.inject.Inject

@AndroidEntryPoint
class TodoActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var todoRepository: TodoRepository

    @Inject
    lateinit var todoDao: TodoDao

    @Inject
    lateinit var alarmScheduler: TodoAlarmScheduler

    companion object {
        private const val TAG = "TodoActionReceiver"

        /**
         * 先写库持久化，成功后才撤销响铃/通知/闹钟等可见副作用；若写库失败则返回错误且保留提醒现场 (N2 修复)。
         */
        internal suspend fun executeCompleteTodoPersistFirst(
            todoId: Long,
            fetchTodo: suspend (Long) -> TodoEntity?,
            toggleDone: suspend (TodoItem) -> Result<TodoItem>,
            onAlreadyDoneOrMissing: () -> Unit,
            onSucceeded: () -> Unit,
            onFailed: (Throwable?) -> Unit
        ) {
            try {
                val entity = fetchTodo(todoId)
                if (entity == null || entity.done) {
                    onAlreadyDoneOrMissing()
                    return
                }
                val result = toggleDone(entity.toDomain())
                if (result.isSuccess) {
                    onSucceeded()
                } else {
                    onFailed(result.exceptionOrNull())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailed(e)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val targetAccount = intent.getStringExtra(TodoAlarmScheduler.EXTRA_ACCOUNT_ID)
        if (!TodoAlarmScheduler.matchesCurrentAccount(targetAccount)) {
            Log.w(TAG, "Discarding stale cross-account todo action (target=$targetAccount)")
            return
        }
        val action = intent.action
        if (action == FocusTimerCoordinator.ACTION_FOCUS_TOGGLE_PAUSE ||
            action == FocusTimerCoordinator.ACTION_FOCUS_STOP ||
            action == FocusTimerCoordinator.ACTION_FOCUS_ADD_10_MINUTES
        ) {
            val appCtx = context.applicationContext
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    FocusTimerCoordinator.restoreSessionIfNeeded(appCtx)
                    when (action) {
                        FocusTimerCoordinator.ACTION_FOCUS_TOGGLE_PAUSE -> FocusTimerCoordinator.togglePause(appCtx)
                        FocusTimerCoordinator.ACTION_FOCUS_STOP -> FocusTimerCoordinator.stop(appCtx)
                        FocusTimerCoordinator.ACTION_FOCUS_ADD_10_MINUTES -> FocusTimerCoordinator.addMinutes(appCtx, 10)
                    }
                    FocusTimerCoordinator.awaitPendingPersistence()
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        val todoId = intent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
        if (action == FocusTimerCoordinator.ACTION_FOCUS_COMPLETE_TODO && todoId == -1L) {
            val appCtx = context.applicationContext
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    FocusTimerCoordinator.stop(appCtx)
                    FocusTimerCoordinator.awaitPendingPersistence()
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        if (todoId == -1L) return

        val appContext = context.applicationContext
        val fromDdlCapsule = intent.getBooleanExtra(LiveUpdateCapsuleAdapter.EXTRA_FROM_DDL_CAPSULE, false)
        val fromFocusCompleteAction = action == FocusTimerCoordinator.ACTION_FOCUS_COMPLETE_TODO

        when (action) {
            TodoNotificationHelper.ACTION_COMPLETE_TODO,
            FocusTimerCoordinator.ACTION_FOCUS_COMPLETE_TODO -> {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        FocusTimerCoordinator.restoreSessionIfNeeded(appContext)
                        executeCompleteTodoPersistFirst(
                            todoId = todoId,
                            fetchTodo = { id -> todoDao.getTodoById(id) },
                            toggleDone = { item -> todoRepository.toggleTaskDone(item) },
                            onAlreadyDoneOrMissing = {
                                UrgentAlarmPlayer.stopIfActiveFor(todoId)
                                TodoNotificationHelper.cancelNotification(appContext, todoId)
                                if (fromDdlCapsule) {
                                    LiveUpdateCapsuleAdapter.cancelDdlCapsule(appContext)
                                } else {
                                    LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(appContext, todoId)
                                }
                                if (fromFocusCompleteAction || FocusTimerCoordinator.state.value.todoId == todoId) {
                                    FocusTimerCoordinator.stop(appContext)
                                }
                                alarmScheduler.cancelAllForTodo(todoId)
                            },
                            onSucceeded = {
                                UrgentAlarmPlayer.stopIfActiveFor(todoId)
                                TodoNotificationHelper.cancelNotification(appContext, todoId)
                                if (fromDdlCapsule) {
                                    LiveUpdateCapsuleAdapter.cancelDdlCapsule(appContext)
                                } else {
                                    LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(appContext, todoId)
                                }
                                if (fromFocusCompleteAction || FocusTimerCoordinator.state.value.todoId == todoId) {
                                    FocusTimerCoordinator.stop(appContext)
                                }
                                alarmScheduler.cancelAllForTodo(todoId)
                            },
                            onFailed = { err ->
                                Log.e(TAG, "Failed to persist todo completion for $todoId; preserving notification & alarms", err)
                                Handler(Looper.getMainLooper()).post {
                                    Toast.makeText(
                                        appContext,
                                        "标记完成失败，请打开应用重试",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                        FocusTimerCoordinator.awaitPendingPersistence()
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            LiveUpdateCapsuleAdapter.ACTION_DDL_SNOOZE_10M -> {
                val fallbackDue = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE)
                val fallbackTitle = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty().ifBlank { "待办任务" }
                val fallbackDesc = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DESC).orEmpty()
                LiveUpdateCapsuleAdapter.cancelDdlCapsule(appContext)
                LiveUpdateCapsuleAdapter.suppressDdlForSnooze(todoId, fallbackDue)
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val entity = todoDao.getTodoById(todoId)
                        if (entity != null && !entity.done) {
                            LiveUpdateCapsuleAdapter.suppressDdlForSnooze(todoId, entity.dueDate)
                            alarmScheduler.scheduleSnooze(
                                todoId = todoId,
                                title = entity.title.ifBlank { fallbackTitle },
                                description = entity.description,
                                dueDate = entity.dueDate ?: fallbackDue,
                                snoozeMinutes = 10,
                                isUrgent = entity.isUrgent
                            )
                        }
                    } catch (_: Exception) {
                        alarmScheduler.scheduleSnooze(
                            todoId = todoId,
                            title = fallbackTitle,
                            description = fallbackDesc,
                            dueDate = fallbackDue,
                            snoozeMinutes = 10,
                            isUrgent = true
                        )
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            TodoNotificationHelper.ACTION_SNOOZE_TODO -> {
                // 1. 立即停止对应Vikunja的强提醒振铃并清除当前通知（不误伤并发其他Vikunja）
                UrgentAlarmPlayer.stopIfActiveFor(todoId)
                TodoNotificationHelper.cancelNotification(context, todoId)
                LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(appContext, todoId)

                // 2. 回查 Room 获取最新Vikunja字段并校验未完成/未被删，防止使用通知触发时的过期 Intent extras
                val fallbackTitle = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty().ifBlank { "待办任务" }
                val fallbackDesc = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DESC).orEmpty()
                val fallbackDueDate = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE)
                val fallbackUrgent = intent.getBooleanExtra(TodoNotificationHelper.EXTRA_IS_URGENT, false)

                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val entity = todoDao.getTodoById(todoId)
                        if (entity == null || entity.done) {
                            return@launch
                        }
                        val title = entity.title.ifBlank { fallbackTitle }
                        val isUrgent = entity.isUrgent
                        alarmScheduler.scheduleSnooze(
                            todoId = todoId,
                            title = title,
                            description = entity.description,
                            dueDate = entity.dueDate ?: fallbackDueDate,
                            snoozeMinutes = if (isUrgent) 10 else 15,
                            isUrgent = isUrgent
                        )
                    } catch (_: Exception) {
                        alarmScheduler.scheduleSnooze(
                            todoId = todoId,
                            title = fallbackTitle,
                            description = fallbackDesc,
                            dueDate = fallbackDueDate,
                            snoozeMinutes = if (fallbackUrgent) 10 else 15,
                            isUrgent = fallbackUrgent
                        )
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
