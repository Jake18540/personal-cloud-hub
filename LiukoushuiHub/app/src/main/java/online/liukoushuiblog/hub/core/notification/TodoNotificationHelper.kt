package online.liukoushuiblog.hub.core.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import online.liukoushuiblog.hub.MainActivity
import online.liukoushuiblog.hub.R
import online.liukoushuiblog.hub.core.util.AutoStartHelper
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.stripSyncTag

object TodoNotificationHelper {

    const val CHANNEL_ID_TODO_REMINDERS = "todo_reminders_channel"
    private const val CHANNEL_NAME = "待办任务到期提醒"
    private const val CHANNEL_DESCRIPTION = "在待办事项达到截止时间时弹出系统通知与声音震动提醒"

    const val CHANNEL_ID_URGENT_ALERTS_BASE = "urgent_alerts_v5"
    const val CHANNEL_ID_URGENT_ALERTS_DND = "urgent_alerts_v5_dnd"
    private const val CHANNEL_URGENT_NAME = "紧急待办全屏强提醒"
    private const val CHANNEL_URGENT_DESCRIPTION = "在紧急待办到期时全屏亮屏告警与持续振铃"

    internal enum class RequestSlot(val offset: Int) {
        NOTIFICATION_AND_CONTENT(0),
        ACTION_COMPLETE(1),
        ACTION_SNOOZE(2),
        URGENT_FULL_SCREEN(3)
    }

    /**
     * 折叠 64-bit todoId 高低位生成稳定的 32-bit 非负 ID 与隔离槽位，避免 toInt() 截断与 ×10 溢出冲突（N3 / 问题126）。
     */
    internal fun stableNotificationId(todoId: Long, slot: RequestSlot = RequestSlot.NOTIFICATION_AND_CONTENT): Int {
        val folded = (todoId xor (todoId ushr 32)).toInt()
        val base = folded and 0x0FFFFFFF
        return (base shl 2) or (slot.offset and 0x3)
    }

    /**
     * 获取当前上下文应采用的紧急通知渠道 ID
     * 若已授予勿扰访问权限则采用专属的 DND 穿透渠道，确保 setBypassDnd(true) 真实生效且渠道配置不可变
     */
    fun getUrgentAlertsChannelId(context: Context): String {
        return if (AutoStartHelper.isNotificationPolicyAccessGranted(context)) {
            CHANNEL_ID_URGENT_ALERTS_DND
        } else {
            CHANNEL_ID_URGENT_ALERTS_BASE
        }
    }

    const val ACTION_COMPLETE_TODO = "online.liukoushuiblog.hub.ACTION_COMPLETE_TODO"
    const val ACTION_SNOOZE_TODO = "online.liukoushuiblog.hub.ACTION_SNOOZE_TODO"

    const val EXTRA_TODO_ID = "EXTRA_TODO_ID"
    const val EXTRA_TODO_TITLE = "EXTRA_TODO_TITLE"
    const val EXTRA_TODO_DESC = "EXTRA_TODO_DESC"
    const val EXTRA_TODO_DUE_DATE = "EXTRA_TODO_DUE_DATE"
    const val EXTRA_IS_URGENT = "EXTRA_IS_URGENT"

    private const val PREFS_UNDELIVERED_REMINDERS = "todo_undelivered_reminders"
    private const val KEY_UNDELIVERED_IDS = "undelivered_todo_ids"
    private const val KEY_LATEST_UNDELIVERED_TITLE = "latest_undelivered_title"

    private val _undeliveredReminderCountFlow = kotlinx.coroutines.flow.MutableStateFlow(0)
    val undeliveredReminderCountFlow: kotlinx.coroutines.flow.StateFlow<Int> = _undeliveredReminderCountFlow

    private val _latestUndeliveredTitleFlow = kotlinx.coroutines.flow.MutableStateFlow("")
    val latestUndeliveredTitleFlow: kotlinx.coroutines.flow.StateFlow<String> = _latestUndeliveredTitleFlow

    fun isNotificationChannelEnabled(context: Context, channelId: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return true
            val channel = nm.getNotificationChannel(channelId) ?: return true
            return channel.importance != NotificationManager.IMPORTANCE_NONE
        }
        return true
    }

    internal fun dispatchNotificationWithPermissionCheck(
        notificationsEnabled: Boolean,
        postFn: () -> Unit,
        onBlockedFn: () -> Unit
    ): Boolean {
        return if (notificationsEnabled) {
            postFn()
            true
        } else {
            onBlockedFn()
            false
        }
    }

    @Synchronized
    fun refreshUndeliveredState(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_UNDELIVERED_REMINDERS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_UNDELIVERED_IDS, emptySet()).orEmpty()
            _undeliveredReminderCountFlow.value = ids.size
            _latestUndeliveredTitleFlow.value = prefs.getString(KEY_LATEST_UNDELIVERED_TITLE, "").orEmpty()
        } catch (_: Exception) {}
    }

    @Synchronized
    internal fun recordUndeliveredReminder(context: Context, todoId: Long, title: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS_UNDELIVERED_REMINDERS, Context.MODE_PRIVATE)
            val updated = prefs.getStringSet(KEY_UNDELIVERED_IDS, emptySet()).orEmpty().toMutableSet()
            updated.add(todoId.toString())
            prefs.edit()
                .putStringSet(KEY_UNDELIVERED_IDS, updated)
                .putString(KEY_LATEST_UNDELIVERED_TITLE, title)
                .apply()
            _undeliveredReminderCountFlow.value = updated.size
            _latestUndeliveredTitleFlow.value = title
        } catch (e: Exception) {
            android.util.Log.w("TodoNotificationHelper", "Failed to record undelivered reminder $todoId", e)
        }
    }

    @Synchronized
    fun clearUndeliveredReminders(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_UNDELIVERED_REMINDERS, Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
        } catch (_: Exception) {}
        _undeliveredReminderCountFlow.value = 0
        _latestUndeliveredTitleFlow.value = ""
    }

    @Synchronized
    internal fun clearUndeliveredReminderForTodo(context: Context, todoId: Long) {
        try {
            val prefs = context.getSharedPreferences(PREFS_UNDELIVERED_REMINDERS, Context.MODE_PRIVATE)
            val updated = prefs.getStringSet(KEY_UNDELIVERED_IDS, emptySet()).orEmpty().toMutableSet()
            if (updated.remove(todoId.toString())) {
                val editor = prefs.edit().putStringSet(KEY_UNDELIVERED_IDS, updated)
                if (updated.isEmpty()) {
                    editor.remove(KEY_LATEST_UNDELIVERED_TITLE)
                }
                editor.apply()
                _undeliveredReminderCountFlow.value = updated.size
                if (updated.isEmpty()) {
                    _latestUndeliveredTitleFlow.value = ""
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * 初始化普通Vikunja提醒通知渠道
     */
    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val existing = notificationManager.getNotificationChannel(CHANNEL_ID_TODO_REMINDERS)
            if (existing == null) {
                val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val channel = NotificationChannel(
                    CHANNEL_ID_TODO_REMINDERS,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = CHANNEL_DESCRIPTION
                    enableLights(true)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 300, 200, 300)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                    setSound(soundUri, audioAttributes)
                }
                notificationManager.createNotificationChannel(channel)
            }
        }
    }

    /**
     * 初始化紧急Vikunja高优先全屏通知渠道 (ALARM 级别音频与循环强震动)
     * 修复 W1: 解决同 ID 删除后重建恢复旧配置导致 setBypassDnd 失效与自持删除循环的问题
     * 当用户已授权勿扰时分配独立渠道 ID (urgent_alerts_v5_dnd)，仅在渠道不存在时新建，保障幂等与穿透生效
     */
    fun createUrgentNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return

            // 清理旧版无法穿透勿扰或不可变历史渠道 (v1, v2, v3, v4)
            val legacyChannels = listOf(
                "urgent_alerts_channel",
                "urgent_alerts_v2",
                "urgent_alerts_v3",
                "urgent_alerts_v4"
            )
            for (legacy in legacyChannels) {
                try {
                    notificationManager.deleteNotificationChannel(legacy)
                } catch (_: Exception) {}
            }

            val hasDndPermission = AutoStartHelper.isNotificationPolicyAccessGranted(context)
            val targetChannelId = if (hasDndPermission) CHANNEL_ID_URGENT_ALERTS_DND else CHANNEL_ID_URGENT_ALERTS_BASE

            val existing = notificationManager.getNotificationChannel(targetChannelId)
            // 幂等守护：仅在目标渠道不存在时新建，绝不进行同一 ID 的 delete -> create 空操作
            if (existing == null) {
                val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()

                val channel = NotificationChannel(
                    targetChannelId,
                    CHANNEL_URGENT_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = CHANNEL_URGENT_DESCRIPTION
                    enableLights(true)
                    lightColor = android.graphics.Color.RED
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 800, 300, 800, 300)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                    setSound(alarmUri, audioAttributes)
                    if (hasDndPermission) {
                        setBypassDnd(true)
                    }
                }
                notificationManager.createNotificationChannel(channel)
            }

            // 若已授权勿扰并启用了 DND 渠道，仅在基础渠道无活跃前台通知时清理，防止正在展示的紧急告警被误撤下
            if (hasDndPermission) {
                try {
                    val hasActiveOnBase = notificationManager.activeNotifications.any {
                        it.notification.channelId == CHANNEL_ID_URGENT_ALERTS_BASE
                    }
                    if (!hasActiveOnBase) {
                        notificationManager.deleteNotificationChannel(CHANNEL_ID_URGENT_ALERTS_BASE)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * 发送Vikunja任务到期系统级悬浮通知，返回是否实际投递成功；若通知权限被关闭则记录未送达状态
     */
    fun showTodoReminderNotification(
        context: Context,
        todoId: Long,
        title: String,
        description: String,
        dueDate: String?
    ): Boolean {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: run {
                android.util.Log.w("TodoNotificationHelper", "NotificationManager unavailable; cannot post reminder for todo $todoId")
                recordUndeliveredReminder(context, todoId, title)
                return false
            }

        createNotificationChannel(context)

        // 1. 点击通知主体：打开 App 并导航到Vikunja页面
        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "todo")
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            stableNotificationId(todoId, RequestSlot.NOTIFICATION_AND_CONTENT),
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 2. 通知栏动作一：标为已完成
        val completeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = ACTION_COMPLETE_TODO
            putExtra(EXTRA_TODO_ID, todoId)
        }
        val completePendingIntent = PendingIntent.getBroadcast(
            context,
            stableNotificationId(todoId, RequestSlot.ACTION_COMPLETE),
            completeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 3. 通知栏动作二：推迟 15 分钟再提醒 (Snooze)
        val snoozeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = ACTION_SNOOZE_TODO
            putExtra(EXTRA_TODO_ID, todoId)
            putExtra(EXTRA_TODO_TITLE, title)
            putExtra(EXTRA_TODO_DESC, description)
            putExtra(EXTRA_TODO_DUE_DATE, dueDate)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            stableNotificationId(todoId, RequestSlot.ACTION_SNOOZE),
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val formattedDate = DateTimeUtils.formatIsoToLocal(dueDate)
        val displayDescription = stripSyncTag(description)
        val contentText = if (formattedDate.isNotBlank()) {
            if (displayDescription.isNotBlank()) "⏰ 截止: $formattedDate · $displayDescription" else "⏰ 截止时间: $formattedDate"
        } else {
            displayDescription.ifBlank { "任务到期提醒" }
        }

        val defaultSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_TODO_REMINDERS)
            .setSmallIcon(R.drawable.ic_quick_memo)
            .setContentTitle("待办到期：$title")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(defaultSoundUri)
            .setVibrate(longArrayOf(0, 300, 200, 300))
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "标为完成", completePendingIntent)
            .addAction(0, "稍后 15 分钟", snoozePendingIntent)
            .build()

        return dispatchNotificationWithPermissionCheck(
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                isNotificationChannelEnabled(context, CHANNEL_ID_TODO_REMINDERS),
            postFn = {
                notificationManager.notify(stableNotificationId(todoId, RequestSlot.NOTIFICATION_AND_CONTENT), notification)
                clearUndeliveredReminderForTodo(context, todoId)
            },
            onBlockedFn = {
                android.util.Log.w("TodoNotificationHelper", "Notifications disabled; standard reminder suppressed for todo $todoId ($title)")
                recordUndeliveredReminder(context, todoId, title)
            }
        )
    }

    /**
     * 发送紧急Vikunja全屏强提醒通知（含 fullScreenIntent 亮屏唤醒与锁屏告警），返回是否实际投递
     */
    fun showUrgentFullScreenNotification(
        context: Context,
        todoId: Long,
        title: String,
        description: String,
        dueDate: String?
    ): Boolean {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: run {
                android.util.Log.w("TodoNotificationHelper", "NotificationManager unavailable; cannot post urgent notification for todo $todoId")
                recordUndeliveredReminder(context, todoId, title)
                return false
            }

        createUrgentNotificationChannel(context)

        // 1. 全屏与点击跳转 Intent：打开 TodoAlertActivity
        val alertIntent = Intent(context, TodoAlertActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TODO_ID, todoId)
            putExtra(EXTRA_TODO_TITLE, title)
            putExtra(EXTRA_TODO_DESC, description)
            putExtra(EXTRA_TODO_DUE_DATE, dueDate)
            putExtra(EXTRA_IS_URGENT, true)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            stableNotificationId(todoId, RequestSlot.URGENT_FULL_SCREEN),
            alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 2. 通知栏动作一：标为已完成
        val completeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = ACTION_COMPLETE_TODO
            putExtra(EXTRA_TODO_ID, todoId)
        }
        val completePendingIntent = PendingIntent.getBroadcast(
            context,
            stableNotificationId(todoId, RequestSlot.ACTION_COMPLETE),
            completeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 3. 通知栏动作二：稍后 10 分钟提醒
        val snoozeIntent = Intent(context, TodoActionReceiver::class.java).apply {
            action = ACTION_SNOOZE_TODO
            putExtra(EXTRA_TODO_ID, todoId)
            putExtra(EXTRA_TODO_TITLE, title)
            putExtra(EXTRA_TODO_DESC, description)
            putExtra(EXTRA_TODO_DUE_DATE, dueDate)
            putExtra(EXTRA_IS_URGENT, true)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            stableNotificationId(todoId, RequestSlot.ACTION_SNOOZE),
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val formattedDate = DateTimeUtils.formatIsoToLocal(dueDate)
        val displayDescription = stripSyncTag(description)
        val contentText = if (formattedDate.isNotBlank()) {
            if (displayDescription.isNotBlank()) "截止: $formattedDate · $displayDescription" else "截止时间: $formattedDate"
        } else {
            displayDescription.ifBlank { "待办已到期" }
        }

        val alarmSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val targetChannelId = getUrgentAlertsChannelId(context)
        val notification = NotificationCompat.Builder(context, targetChannelId)
            .setSmallIcon(R.drawable.ic_quick_memo)
            .setContentTitle("到期提醒：$title")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText("待办已到期\n$contentText"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(alarmSoundUri, android.media.AudioManager.STREAM_ALARM)
            .setVibrate(longArrayOf(0, 800, 300, 800, 300))
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setContentIntent(fullScreenPendingIntent)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(0, "标为完成", completePendingIntent)
            .addAction(0, "稍后 10 分钟", snoozePendingIntent)
            .build()

        return dispatchNotificationWithPermissionCheck(
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                isNotificationChannelEnabled(context, targetChannelId),
            postFn = {
                notificationManager.notify(stableNotificationId(todoId, RequestSlot.NOTIFICATION_AND_CONTENT), notification)
                clearUndeliveredReminderForTodo(context, todoId)
            },
            onBlockedFn = {
                android.util.Log.w("TodoNotificationHelper", "Notifications disabled; urgent visual notification suppressed for todo $todoId ($title)")
                recordUndeliveredReminder(context, todoId, title)
            }
        )
    }

    /**
     * 清除指定Vikunja的通知（兼容旧截断 ID 清理以平滑过渡）
     */
    fun cancelNotification(context: Context, todoId: Long) {
        clearUndeliveredReminderForTodo(context, todoId)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val stableId = stableNotificationId(todoId, RequestSlot.NOTIFICATION_AND_CONTENT)
        notificationManager.cancel(stableId)
        val legacyId = todoId.toInt()
        if (legacyId != stableId) {
            notificationManager.cancel(legacyId)
        }
    }
}
