package online.liukoushuiblog.hub.widget

import android.content.Context
import androidx.glance.appwidget.updateAll

/** E19：换号/退出切号后主动刷新两类桌面微件（Vikunja时间轴 + 4x1 快捷捕获）。 */
suspend fun refreshAllWidgets(context: Context) {
    runCatching { TodoGlanceWidget().updateAll(context) }
    runCatching { QuickCaptureGlanceWidget().updateAll(context) }
}
