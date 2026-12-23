package online.liukoushuiblog.hub.core.notification

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import javax.inject.Inject

@AndroidEntryPoint
class TodoAlarmReceiver : BroadcastReceiver() {

    @Inject
    lateinit var todoDao: TodoDao

    companion object {
        private const val TAG = "TodoAlarmReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val targetAccount = intent.getStringExtra(TodoAlarmScheduler.EXTRA_ACCOUNT_ID)
        if (!TodoAlarmScheduler.matchesCurrentAccount(targetAccount)) {
            Log.w(TAG, "Discarding stale cross-account alarm (target=$targetAccount)")
            return
        }
        if (intent.action == FocusTimerCoordinator.ACTION_FOCUS_COMPLETED) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hub:FocusTimerAlarmReceiver")?.apply {
                setReferenceCounted(false)
                acquire(5000L)
            }
            val pendingResult = goAsync()
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    FocusTimerCoordinator.onCompletionAlarmFired(appCtx)
                    FocusTimerCoordinator.awaitPendingPersistence()
                } finally {
                    try {
                        if (wakeLock?.isHeld == true) wakeLock.release()
                    } catch (_: Exception) {}
                    pendingResult.finish()
                }
            }
            return
        }

        val todoId = intent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
        if (todoId == -1L) return

        val fallbackTitle = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty().ifBlank { "待办任务" }
        val fallbackDesc = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DESC).orEmpty()
        val fallbackDueDate = intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE)

        // 规范：持有短暂 PARTIAL_WAKE_LOCK，保障在黑屏休眠状态下 CPU 持续运行直到通知分发完毕
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hub:TodoAlarmReceiver")?.apply {
            setReferenceCounted(false)
            acquire(5000L) // 兜底 5 秒自动超时释放
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 核心对账防幽灵 (R5): 闹钟触发时回查本地 Room 数据库
                // 若任务已被物理删除 (entity == null) 或已被用户标记为已完成，则直接丢弃，不弹出任何幽灵通知
                val entity = todoDao.getTodoById(todoId)
                if (entity == null || entity.done) {
                    Log.i(TAG, "Todo $todoId does not exist or is already marked done in database, discarding alarm")
                    LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(context.applicationContext, todoId)
                    return@launch
                }

                if (intent.action == LiveUpdateCapsuleAdapter.ACTION_DDL_PRE_ALERT) {
                    FocusTimerCoordinator.restoreSessionIfNeeded(context.applicationContext)
                    val dueEpochMs = DateTimeUtils.parseIsoToEpochMillis(entity.dueDate ?: fallbackDueDate)
                    val now = System.currentTimeMillis()
                    val focusedTodoId = FocusTimerCoordinator.state.value
                        .takeIf { it.status == FocusTimerStatus.RUNNING || it.status == FocusTimerStatus.PAUSED }
                        ?.todoId
                    if (entity.priority >= 3 &&
                        dueEpochMs != null &&
                        dueEpochMs > now &&
                        (dueEpochMs - now) <= LiveUpdateCapsuleAdapter.DDL_WARNING_WINDOW_MS &&
                        focusedTodoId != todoId
                    ) {
                        LiveUpdateCapsuleAdapter.showDdlCapsule(
                            context = context.applicationContext,
                            todo = entity.toDomain(),
                            dueEpochMs = dueEpochMs,
                            forceImmediate = true
                        )
                    }
                    return@launch
                }

                // 抵达真正截止时刻或延时提醒时，收起此前置 DDL 预警胶囊并切入正式提醒
                LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(context.applicationContext, todoId)

                val title = entity.title.ifBlank { fallbackTitle }
                val description = entity.description
                val dueDate = entity.dueDate ?: fallbackDueDate
                val isUrgent = entity.isUrgent

                if (isUrgent) {
                    Log.i(TAG, "Triggering URGENT full-screen alarm for todo $todoId: $title")

                    // 检查通知权限与 Android 14+ 全屏通知权限
                    val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    val canUseFullScreen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        notificationManager?.canUseFullScreenIntent() ?: true
                    } else {
                        true
                    }
                    val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    val urgentChannelId = TodoNotificationHelper.getUrgentAlertsChannelId(context)
                    val urgentChannelEnabled = TodoNotificationHelper.isNotificationChannelEnabled(context, urgentChannelId)

                    // 1. 规范：构建并发送具备 fullScreenIntent 的高优先级全屏通知
                    // • 黑屏/锁屏态：系统底层直接以全屏模式拉起 TodoAlertActivity (在 Activity 内接管持续振铃与高频脉冲震动)
                    // • 亮屏交互态：系统自适应展示顶部高优 Heads-up 悬浮横幅通知
                    TodoNotificationHelper.showUrgentFullScreenNotification(
                        context = context,
                        todoId = todoId,
                        title = title,
                        description = description,
                        dueDate = dueDate
                    )

                    // 2. 兼容前台/悬浮窗已授权态的主动弹窗尝试；后台无 BAL 豁免时 Android 10+ 会静默拦截且不抛异常
                    val canBypassBal = TodoAlarmFallbackPolicy.canBypassBackgroundLaunchRestriction(context)
                    var directLaunchThrown = false
                    try {
                        val alertIntent = Intent(context, TodoAlertActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todoId)
                            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, title)
                            putExtra(TodoNotificationHelper.EXTRA_TODO_DESC, description)
                            putExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE, dueDate)
                            putExtra(TodoNotificationHelper.EXTRA_IS_URGENT, true)
                        }
                        context.startActivity(alertIntent)
                        Log.i(TAG, "Direct startActivity invoked for TodoAlertActivity (canBypassBal=$canBypassBal)")
                    } catch (e: Exception) {
                        directLaunchThrown = true
                        Log.d(TAG, "Direct startActivity skipped or intercepted by BAL: ${e.message}")
                    }

                    // 3. 兜底保障（问题173）：不轻信「startActivity 未抛异常」，结合通知总开关/渠道开关/FSI 及振铃接管真实信号判定
                    val immediateFallback = TodoAlarmFallbackPolicy.shouldTriggerFallbackAlarm(
                        notificationsEnabled = notificationsEnabled,
                        channelEnabled = urgentChannelEnabled,
                        canUseFullScreen = canUseFullScreen,
                        canBypassBal = canBypassBal,
                        directLaunchThrown = directLaunchThrown,
                        isAlreadyAlerting = UrgentAlarmPlayer.isAlertingFor(todoId)
                    )
                    val shouldStartFallback = if (immediateFallback) {
                        true
                    } else if (!UrgentAlarmPlayer.isAlertingFor(todoId)) {
                        kotlinx.coroutines.delay(350L)
                        !UrgentAlarmPlayer.isAlertingFor(todoId)
                    } else {
                        false
                    }
                    if (shouldStartFallback) {
                        Log.w(
                            TAG,
                            "Triggering audio/vibration fallback (todoId=$todoId, notificationsEnabled=$notificationsEnabled, channelEnabled=$urgentChannelEnabled, canUseFullScreen=$canUseFullScreen, canBypassBal=$canBypassBal, directLaunchThrown=$directLaunchThrown, isAlertingForTodo=${UrgentAlarmPlayer.isAlertingFor(todoId)})"
                        )
                        UrgentAlarmPlayer.start(context.applicationContext, timeoutSeconds = 60, todoId = todoId)
                    }
                } else {
                    Log.i(TAG, "Triggering standard reminder notification for todo $todoId: $title")
                    val posted = TodoNotificationHelper.showTodoReminderNotification(
                        context = context,
                        todoId = todoId,
                        title = title,
                        description = description,
                        dueDate = dueDate
                    )
                    if (!posted) {
                        Log.w(TAG, "Standard reminder for todo $todoId ($title) could not be displayed because notifications are disabled")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in TodoAlarmReceiver processing", e)
            } finally {
                try {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                } catch (_: Exception) {}
                pendingResult.finish()
            }
        }
    }
}
