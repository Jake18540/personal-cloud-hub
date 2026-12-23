package online.liukoushuiblog.hub.core.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import online.liukoushuiblog.hub.MainActivity
import online.liukoushuiblog.hub.R
import online.liukoushuiblog.hub.core.util.AutoStartHelper
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import java.util.Locale

enum class LiveUpdateCapabilityStatus {
    READY,
    PERMISSION_REQUIRED,
    FALLBACK_LEGACY_OS
}

data class CapsuleActionSpec(
    val title: CharSequence,
    val pendingIntent: PendingIntent
)

data class LiveUpdateSpec(
    val notificationId: Int,
    val channelId: String,
    val title: String,
    val contentText: String,
    val chipText: String,
    val progress: Int,
    val progressMax: Int,
    val ongoing: Boolean,
    val targetEndEpochMs: Long? = null,
    val showChronometerCountdown: Boolean = false
)

data class DdlWarningCandidate(
    val todo: TodoItem,
    val dueEpochMs: Long
)

/**
 * 原生 Android 16+ (API 36) Live Updates 实时胶囊通知兼容适配器。
 * - 聚焦当前Vikunja / 番茄专注：展示 3~5 字符短胶囊（`24:09` 或 `2/5项`）+ `ProgressStyle` 进度 + `完成`/`延后 10 分钟`/`暂停` 动作；
 * - 高优先级 DDL 临近截止预警：距离截止不足 30 分钟时自动上岛展示倒计时胶囊，点击 `已完成` 立即调用 `NotificationManager.cancel()` 收起；
 * - API < 36 或未开启推广通知权限时平滑降级为标准 `NotificationCompat.Builder` 倒计时进度条，绝不阻塞主流程。
 */
object LiveUpdateCapsuleAdapter {

    const val ANDROID_16_API_LEVEL = 36
    const val PERMISSION_POST_PROMOTED_NOTIFICATIONS = "android.permission.POST_PROMOTED_NOTIFICATIONS"
    const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"
    const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    const val NOTIFICATION_MIN_REFRESH_INTERVAL_MS = 5_000L

    const val CHANNEL_ID_DDL_CAPSULE = "todo_ddl_capsule_channel"
    const val NOTIFICATION_ID_DDL_CAPSULE = 9203
    const val DDL_WARNING_WINDOW_MS = 30 * 60_000L
    const val DDL_SNOOZE_SUPPRESS_MS = 10 * 60_000L
    const val ACTION_DDL_PRE_ALERT = "online.liukoushuiblog.hub.ACTION_TODO_DDL_PRE_ALERT"
    const val ACTION_DDL_SNOOZE_10M = "online.liukoushuiblog.hub.ACTION_TODO_DDL_SNOOZE_10M"
    const val EXTRA_FROM_DDL_CAPSULE = "EXTRA_FROM_DDL_CAPSULE"

    private const val REQUEST_CODE_DDL_OPEN_APP = 9220
    private const val REQUEST_CODE_DDL_COMPLETE = 9221
    private const val REQUEST_CODE_DDL_SNOOZE = 9222

    @Volatile
    private var activeDdlTodoId: Long? = null

    @Volatile
    private var activeDdlKey: String? = null

    @Volatile
    private var lastDdlDispatchElapsedMs: Long? = null

    @Volatile
    private var suppressedDdlKey: String? = null

    @Volatile
    private var suppressedDdlUntilWallMs: Long = 0L

    /**
     * 严格控制顶部胶囊短文本长度（不超过 5~6 字符），避免系统状态栏胶囊折行或截断。
     */
    fun formatCapsuleChipText(
        remainingSeconds: Int,
        status: FocusTimerStatus,
        checklistCompleted: Int = 0,
        checklistTotal: Int = 0
    ): String = when (status) {
        FocusTimerStatus.PAUSED -> "暂停"
        FocusTimerStatus.COMPLETED -> "已完成"
        FocusTimerStatus.IDLE -> "待专注"
        FocusTimerStatus.RUNNING -> {
            if (checklistTotal > 0) {
                val safeDone = checklistCompleted.coerceIn(0, checklistTotal)
                "${safeDone}/${checklistTotal}项"
            } else {
                val safe = remainingSeconds.coerceAtLeast(0)
                val mins = safe / 60
                val secs = safe % 60
                if (mins >= 100) {
                    "${mins}分"
                } else {
                    String.format(Locale.US, "%02d:%02d", mins, secs)
                }
            }
        }
    }

    /**
     * 依据指导书频控规范，常规倒计时刷新节流至 >= 5s/次；关键状态切换（启/停/加时/完成）立刻下发。
     */
    fun shouldDispatchOngoingUpdate(
        nowElapsedMs: Long,
        lastDispatchedElapsedMs: Long?,
        forceImmediate: Boolean
    ): Boolean {
        if (forceImmediate || lastDispatchedElapsedMs == null) return true
        val delta = nowElapsedMs - lastDispatchedElapsedMs
        return delta < 0L || delta >= NOTIFICATION_MIN_REFRESH_INTERVAL_MS
    }

    fun buildFocusCapsuleSpec(
        state: FocusTimerState,
        channelId: String = FocusTimerCoordinator.CHANNEL_ID_FOCUS_TIMER_LIVE,
        notificationId: Int = FocusTimerCoordinator.NOTIFICATION_ID_FOCUS,
        nowWallMs: Long = System.currentTimeMillis()
    ): LiveUpdateSpec {
        val isRunning = state.status == FocusTimerStatus.RUNNING
        val isPaused = state.status == FocusTimerStatus.PAUSED
        val statusPrefix = when (state.status) {
            FocusTimerStatus.PAUSED -> "已暂停"
            FocusTimerStatus.COMPLETED -> "已完成"
            else -> "正在专注"
        }
        val countdown = FocusTimerCoordinator.formatCountdown(state.remainingSeconds)
        val hasChecklist = state.checklistTotal > 0
        val safeDone = state.checklistCompleted.coerceIn(0, state.checklistTotal.coerceAtLeast(0))

        val (progress, progressMax) = if (hasChecklist) {
            safeDone to state.checklistTotal
        } else {
            val safeTotal = state.totalSeconds.coerceAtLeast(1)
            val elapsed = (safeTotal - state.remainingSeconds).coerceIn(0, safeTotal)
            elapsed to safeTotal
        }

        val contentText = when {
            hasChecklist && isPaused -> "已暂停 · 子任务 $safeDone/${state.checklistTotal} · 剩余 $countdown"
            hasChecklist -> "子任务进度 $safeDone/${state.checklistTotal} · 剩余 $countdown"
            isPaused -> "已暂停 · 剩余 $countdown"
            else -> "剩余 $countdown"
        }

        return LiveUpdateSpec(
            notificationId = notificationId,
            channelId = channelId,
            title = "$statusPrefix：${state.todoTitle}",
            contentText = contentText,
            chipText = formatCapsuleChipText(
                remainingSeconds = state.remainingSeconds,
                status = state.status,
                checklistCompleted = safeDone,
                checklistTotal = state.checklistTotal
            ),
            progress = progress,
            progressMax = progressMax,
            ongoing = isRunning || isPaused,
            targetEndEpochMs = if (isRunning) nowWallMs + state.remainingSeconds.coerceAtLeast(0) * 1000L else null,
            showChronometerCountdown = isRunning
        )
    }

    /**
     * 筛选距离截止不足 30 分钟且尚未完成的高优先级（priority >= 3）Vikunja，
     * 返回截止时间最近的一条；若当前正在番茄专注该任务，则避免重复上岛。
     */
    fun selectUrgentDdlCandidate(
        todos: List<TodoItem>,
        focusedTodoId: Long? = null,
        suppressedKey: String? = null,
        suppressedUntilMs: Long = 0L,
        nowWallMs: Long = System.currentTimeMillis()
    ): DdlWarningCandidate? {
        return todos
            .asSequence()
            .filter { !it.done && it.priority >= 3 && !it.dueDate.isNullOrBlank() }
            .filter { focusedTodoId == null || it.id != focusedTodoId }
            .mapNotNull { todo ->
                val dueMs = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate) ?: return@mapNotNull null
                val remainingMs = dueMs - nowWallMs
                if (remainingMs in 1L..DDL_WARNING_WINDOW_MS) {
                    val key = "${todo.id}_${todo.dueDate.orEmpty()}"
                    if (suppressedKey == key && nowWallMs < suppressedUntilMs) {
                        null
                    } else {
                        DdlWarningCandidate(todo = todo, dueEpochMs = dueMs)
                    }
                } else {
                    null
                }
            }
            .minByOrNull { it.dueEpochMs }
    }

    fun buildDdlWarningCapsuleSpec(
        todo: TodoItem,
        dueEpochMs: Long,
        nowWallMs: Long = System.currentTimeMillis()
    ): LiveUpdateSpec {
        val remainingMs = (dueEpochMs - nowWallMs).coerceAtLeast(1_000L)
        val remainingMinutes = ((remainingMs + 59_999L) / 60_000L).toInt().coerceIn(1, 30)
        val elapsedMinutes = (30 - remainingMinutes).coerceIn(0, 30)
        val formattedDue = DateTimeUtils.formatIsoToLocal(todo.dueDate).ifBlank { "即将到期" }

        return LiveUpdateSpec(
            notificationId = NOTIFICATION_ID_DDL_CAPSULE,
            channelId = CHANNEL_ID_DDL_CAPSULE,
            title = "临近截止：${todo.title}",
            contentText = "高优待办将于 $formattedDue 截止（约剩 $remainingMinutes 分钟）",
            chipText = "剩${remainingMinutes}分",
            progress = elapsedMinutes,
            progressMax = 30,
            ongoing = true,
            targetEndEpochMs = dueEpochMs,
            showChronometerCountdown = true
        )
    }

    fun createDdlCapsuleChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID_DDL_CAPSULE,
                "高优待办临近截止胶囊预警",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "高优先级待办距离截止不足 30 分钟时在状态栏提示"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun showDdlCapsule(
        context: Context,
        todo: TodoItem,
        dueEpochMs: Long,
        forceImmediate: Boolean = true
    ) {
        if (!canNotify(context)) return
        val key = "${todo.id}_${todo.dueDate.orEmpty()}"
        val nowElapsed = SystemClock.elapsedRealtime()
        val sameKey = activeDdlKey == key
        if (!forceImmediate && sameKey && !shouldDispatchOngoingUpdate(nowElapsed, lastDdlDispatchElapsedMs, false)) {
            return
        }

        createDdlCapsuleChannel(context)
        val spec = buildDdlWarningCapsuleSpec(todo, dueEpochMs)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE_DDL_OPEN_APP,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val completeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = TodoNotificationHelper.ACTION_COMPLETE_TODO
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todo.id)
            putExtra(EXTRA_FROM_DDL_CAPSULE, true)
        }
        val completePendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_DDL_COMPLETE,
            completeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = ACTION_DDL_SNOOZE_10M
            putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todo.id)
            putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, todo.title)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DESC, todo.description)
            putExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE, todo.dueDate)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_DDL_SNOOZE,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val actions = listOf(
            CapsuleActionSpec("已完成", completePendingIntent),
            CapsuleActionSpec("延后 10 分钟", snoozePendingIntent)
        )
        val notification = buildNotification(
            context = context,
            spec = spec,
            smallIconRes = R.drawable.ic_quick_memo,
            contentIntent = contentIntent,
            actions = actions
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID_DDL_CAPSULE, notification)
        activeDdlTodoId = todo.id
        activeDdlKey = key
        lastDdlDispatchElapsedMs = nowElapsed
    }

    fun cancelDdlCapsule(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(NOTIFICATION_ID_DDL_CAPSULE) }
        activeDdlTodoId = null
        activeDdlKey = null
        lastDdlDispatchElapsedMs = null
    }

    fun cancelDdlCapsuleIfShowingTodo(context: Context, todoId: Long) {
        if (activeDdlTodoId == todoId) {
            cancelDdlCapsule(context)
        }
    }

    fun suppressDdlForSnooze(
        todoId: Long,
        dueDate: String?,
        durationMs: Long = DDL_SNOOZE_SUPPRESS_MS,
        nowWallMs: Long = System.currentTimeMillis()
    ) {
        suppressedDdlKey = "${todoId}_${dueDate.orEmpty()}"
        suppressedDdlUntilWallMs = nowWallMs + durationMs.coerceAtLeast(60_000L)
    }

    fun reconcileDdlCapsule(
        context: Context,
        todos: List<TodoItem>,
        focusedTodoId: Long? = null,
        nowWallMs: Long = System.currentTimeMillis()
    ) {
        val candidate = selectUrgentDdlCandidate(
            todos = todos,
            focusedTodoId = focusedTodoId,
            suppressedKey = suppressedDdlKey,
            suppressedUntilMs = suppressedDdlUntilWallMs,
            nowWallMs = nowWallMs
        )
        if (candidate != null) {
            val candidateKey = "${candidate.todo.id}_${candidate.todo.dueDate.orEmpty()}"
            showDdlCapsule(
                context = context,
                todo = candidate.todo,
                dueEpochMs = candidate.dueEpochMs,
                forceImmediate = activeDdlKey != candidateKey
            )
        } else {
            cancelDdlCapsule(context)
        }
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

    fun isAndroid16OrAbove(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= ANDROID_16_API_LEVEL

    fun canPostPromotedNotifications(context: Context): Boolean {
        if (!isAndroid16OrAbove()) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return runCatching {
            val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
            (method.invoke(nm) as? Boolean) == true
        }.getOrDefault(false)
    }

    fun getCapabilityStatus(context: Context): LiveUpdateCapabilityStatus = when {
        !isAndroid16OrAbove() -> LiveUpdateCapabilityStatus.FALLBACK_LEGACY_OS
        canPostPromotedNotifications(context) -> LiveUpdateCapabilityStatus.READY
        else -> LiveUpdateCapabilityStatus.PERMISSION_REQUIRED
    }

    fun openPromotionSettings(context: Context) {
        if (isAndroid16OrAbove()) {
            val opened = runCatching {
                val intent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (opened) return
        }
        AutoStartHelper.openAppNotificationSettings(context)
    }

    fun buildNotification(
        context: Context,
        spec: LiveUpdateSpec,
        smallIconRes: Int,
        contentIntent: PendingIntent?,
        actions: List<CapsuleActionSpec> = emptyList()
    ): Notification {
        if (isAndroid16OrAbove()) {
            val promoted = runCatching {
                buildAndroid16LiveUpdateNotification(context, spec, smallIconRes, contentIntent, actions)
            }.getOrNull()
            if (promoted != null) return promoted
        }
        return buildFallbackCompatNotification(context, spec, smallIconRes, contentIntent, actions)
    }

    private fun buildAndroid16LiveUpdateNotification(
        context: Context,
        spec: LiveUpdateSpec,
        smallIconRes: Int,
        contentIntent: PendingIntent?,
        actions: List<CapsuleActionSpec>
    ): Notification {
        val builder = Notification.Builder(context, spec.channelId)
            .setSmallIcon(smallIconRes)
            .setContentTitle(spec.title)
            .setContentText(spec.contentText)
            .setOngoing(spec.ongoing)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })

        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (spec.showChronometerCountdown && spec.targetEndEpochMs != null) {
            builder.setWhen(spec.targetEndEpochMs)
            builder.setShowWhen(true)
            builder.setUsesChronometer(true)
            builder.setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
            builder.setUsesChronometer(false)
        }
        actions.forEach { action ->
            val nativeAction = Notification.Action.Builder(
                null as Icon?,
                action.title,
                action.pendingIntent
            ).build()
            builder.addAction(nativeAction)
        }

        applyAndroid16LiveUpdateMethods(builder, spec)
        return builder.build()
    }

    private fun applyAndroid16LiveUpdateMethods(
        builder: Notification.Builder,
        spec: LiveUpdateSpec
    ) {
        val builderClass = Notification.Builder::class.java
        builderClass.getMethod("setRequestPromotedOngoing", java.lang.Boolean.TYPE)
            .invoke(builder, true)
        builderClass.getMethod("setShortCriticalText", String::class.java)
            .invoke(builder, spec.chipText)

        val progressStyleClass = Class.forName("android.app.Notification\$ProgressStyle")
        val segmentClass = Class.forName("android.app.Notification\$ProgressStyle\$Segment")
        val progressStyle = progressStyleClass.getDeclaredConstructor().newInstance()
        val segment = segmentClass.getDeclaredConstructor(Integer.TYPE)
            .newInstance(spec.progressMax.coerceAtLeast(1))
        progressStyleClass.getMethod("addProgressSegment", segmentClass)
            .invoke(progressStyle, segment)
        progressStyleClass.getMethod("setProgress", Integer.TYPE)
            .invoke(progressStyle, spec.progress.coerceIn(0, spec.progressMax.coerceAtLeast(1)))
        builderClass.getMethod("setStyle", Notification.Style::class.java)
            .invoke(builder, progressStyle as Notification.Style)
    }

    private fun buildFallbackCompatNotification(
        context: Context,
        spec: LiveUpdateSpec,
        smallIconRes: Int,
        contentIntent: PendingIntent?,
        actions: List<CapsuleActionSpec>
    ): Notification {
        val builder = NotificationCompat.Builder(context, spec.channelId)
            .setSmallIcon(smallIconRes)
            .setContentTitle(spec.title)
            .setContentText(spec.contentText)
            .setProgress(spec.progressMax.coerceAtLeast(1), spec.progress.coerceIn(0, spec.progressMax.coerceAtLeast(1)), false)
            .setOngoing(spec.ongoing)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (spec.showChronometerCountdown && spec.targetEndEpochMs != null) {
            builder.setWhen(spec.targetEndEpochMs)
            builder.setShowWhen(true)
            builder.setUsesChronometer(true)
            builder.setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
            builder.setUsesChronometer(false)
        }
        actions.forEach { action ->
            builder.addAction(0, action.title, action.pendingIntent)
        }
        return builder.build()
    }
}
