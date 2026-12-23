package online.liukoushuiblog.hub.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import online.liukoushuiblog.hub.MainActivity

enum class QuickCaptureAction(val routeKey: String, val tabIndex: Int) {
    CREATE_MEMO("create_memo", 4),
    CREATE_TODO("create_todo", 1),
    VOICE_TODO("voice_todo", 1),
    AI_QUICK_TODO("ai_quick_todo", 1)
}

data class QuickLaunchRequest(
    val action: QuickCaptureAction,
    val requestSeq: Long
)

/**
 * 桌面 4x1 快捷捕获微件：一键直达「记日记」「建Vikunja」「AI 快建」对应弹窗，无需经过主页二次点击。
 */
class QuickCaptureGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            GlanceTheme {
                QuickCaptureWidgetContent()
            }
        }
    }

    @Composable
    private fun QuickCaptureWidgetContent() {
        val context = androidx.glance.LocalContext.current

        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.surface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QuickActionButton(
                title = "✍️ 日记",
                subtitle = "随手记",
                highlight = false,
                modifier = GlanceModifier.defaultWeight(),
                onClickIntent = buildLaunchIntent(context, QuickCaptureAction.CREATE_MEMO)
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            QuickActionButton(
                title = "☑️ 待办",
                subtitle = "新任务",
                highlight = false,
                modifier = GlanceModifier.defaultWeight(),
                onClickIntent = buildLaunchIntent(context, QuickCaptureAction.CREATE_TODO)
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            QuickActionButton(
                title = "🎙️ 语音",
                subtitle = "速记",
                highlight = false,
                modifier = GlanceModifier.defaultWeight(),
                onClickIntent = buildLaunchIntent(context, QuickCaptureAction.VOICE_TODO)
            )
            Spacer(modifier = GlanceModifier.width(6.dp))
            QuickActionButton(
                title = "✨ AI",
                subtitle = "拆解",
                highlight = true,
                modifier = GlanceModifier.defaultWeight(),
                onClickIntent = buildLaunchIntent(context, QuickCaptureAction.AI_QUICK_TODO)
            )
        }
    }

    @Composable
    private fun QuickActionButton(
        title: String,
        subtitle: String,
        highlight: Boolean,
        modifier: GlanceModifier,
        onClickIntent: Intent
    ) {
        val bgColor = if (highlight) {
            GlanceTheme.colors.primaryContainer
        } else {
            GlanceTheme.colors.secondaryContainer
        }
        val fgColor = if (highlight) {
            GlanceTheme.colors.onPrimaryContainer
        } else {
            GlanceTheme.colors.onSecondaryContainer
        }
        Box(
            modifier = modifier
                .fillMaxHeight()
                .cornerRadius(12.dp)
                .background(bgColor)
                .clickable(actionStartActivity(onClickIntent))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = GlanceModifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    style = TextStyle(
                        color = fgColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = subtitle,
                    style = TextStyle(
                        color = fgColor,
                        fontSize = 10.sp
                    )
                )
            }
        }
    }

    companion object {
        const val EXTRA_QUICK_ACTION = "QUICK_CAPTURE_ACTION"
        const val EXTRA_NAVIGATE_TO = "NAVIGATE_TO"

        fun buildLaunchIntent(context: Context, action: QuickCaptureAction): Intent =
            Intent(context, MainActivity::class.java).apply {
                this.action = Intent.ACTION_VIEW
                data = Uri.parse("liukoushuihub://quick/${action.routeKey}")
                putExtra(EXTRA_QUICK_ACTION, action.routeKey)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

        fun parseQuickCaptureAction(intent: Intent?): QuickCaptureAction? =
            resolveQuickCaptureAction(
                extraKey = intent?.getStringExtra(EXTRA_QUICK_ACTION),
                uriString = intent?.dataString
            )

        internal fun resolveQuickCaptureAction(
            extraKey: String?,
            uriString: String?
        ): QuickCaptureAction? {
            val cleanExtra = extraKey?.trim()?.takeIf { it.isNotBlank() }
            val uriSegment = uriString?.trim()?.substringAfterLast("/")?.takeIf { it.isNotBlank() }
            val rawKey = cleanExtra ?: uriSegment ?: return null
            return QuickCaptureAction.entries.firstOrNull { it.routeKey == rawKey }
        }
    }
}
