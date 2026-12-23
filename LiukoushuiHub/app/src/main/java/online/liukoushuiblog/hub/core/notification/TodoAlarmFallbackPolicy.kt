package online.liukoushuiblog.hub.core.notification

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Android 10+ 后台弹窗 (BAL) 判定与紧急响铃兜底策略。
 */
internal object TodoAlarmFallbackPolicy {

    /**
     * 仅当应用当前位于前台进程，或已获 SYSTEM_ALERT_WINDOW 悬浮窗授权时，
     * 从 BroadcastReceiver 直接调用 Context.startActivity() 才具备可靠的 BAL 豁免依据；
     * 否则 Android 10+ 可能静默丢弃启动且不抛异常。
     */
    fun canBypassBackgroundLaunchRestriction(context: Context): Boolean {
        val inForeground = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val pkgName = context.packageName
            am?.runningAppProcesses?.any { proc ->
                proc.processName == pkgName &&
                    proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } == true
        } catch (_: Exception) {
            false
        }
        if (inForeground) return true

        return try {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(context)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 决定是否触发 UrgentAlarmPlayer 响铃/振动兜底：
     * - 仅当当前 todoId 尚未被接管响铃时才评估（避免多条紧急Vikunja并发互相屏蔽）；
     * - 应用级通知关闭、目标通知渠道被静音/禁用或全屏 Intent 权限受限时必须无条件触发；
     * - 否则仅在确认 BAL 可绕过且 startActivity 未抛异常时暂缓等待接管确认，否则立即触发兜底。
     */
    fun shouldTriggerFallbackAlarm(
        notificationsEnabled: Boolean,
        channelEnabled: Boolean = true,
        canUseFullScreen: Boolean,
        canBypassBal: Boolean,
        directLaunchThrown: Boolean,
        isAlreadyAlerting: Boolean
    ): Boolean {
        if (!notificationsEnabled || !channelEnabled || !canUseFullScreen) {
            return true
        }
        val directLaunchConfirmed = canBypassBal && !directLaunchThrown
        return !directLaunchConfirmed && !isAlreadyAlerting
    }
}
