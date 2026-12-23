package online.liukoushuiblog.hub.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import online.liukoushuiblog.hub.MainActivity
import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.ui.home.HomeTimelineItem
import online.liukoushuiblog.hub.ui.home.TimelineAggregator
import online.liukoushuiblog.hub.ui.home.TimelineItemKind
import online.liukoushuiblog.hub.ui.home.TimetableSeedData
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 桌面 2x2/3x2「今日时间轴」微件：
 * 聚合当日课程表（CS-101）、今日Vikunja截止与期末考试，若今日无定时安排则退避展示未完成Vikunja。
 */
class TodoGlanceWidget : GlanceAppWidget() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WidgetEntryPoint {
        fun todoDao(): TodoDao
        fun courseDao(): CourseDao
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            WidgetEntryPoint::class.java
        )
        val todoDao = entryPoint.todoDao()
        val courseDao = entryPoint.courseDao()
        val todos = todoDao.getAllTodos()
        val rawCourses = courseDao.getAll()
        val courses = if (rawCourses.isEmpty() && online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) {
            TimetableSeedData.defaultItems
        } else {
            rawCourses
        }
        val today = LocalDate.now()
        val timelineItems = TimelineAggregator.buildTodayTimeline(courses, todos, today, LocalTime.now())
        val activeFallback = todoDao.getActiveTodos().map { it.toDomain() }
        val activeCount = todoDao.countActiveTodos()
        val dateLabel = today.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))

        provideContent {
            GlanceTheme {
                WidgetContent(
                    dateLabel = dateLabel,
                    timelineItems = timelineItems,
                    fallbackTitles = activeFallback.take(MAX_VISIBLE_ROWS).map { it.title },
                    activeTodoCount = activeCount
                )
            }
        }
    }

    @Composable
    private fun WidgetContent(
        dateLabel: String,
        timelineItems: List<HomeTimelineItem>,
        fallbackTitles: List<String>,
        activeTodoCount: Int
    ) {
        val context = androidx.glance.LocalContext.current
        val intent = Intent(context, MainActivity::class.java)
        val visibleTimeline = timelineItems.take(MAX_VISIBLE_ROWS)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.surface)
                .clickable(actionStartActivity(intent))
                .padding(12.dp)
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "今日时间轴 · $dateLabel",
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(
                        color = GlanceTheme.colors.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = "${activeTodoCount}待办",
                    style = TextStyle(
                        color = GlanceTheme.colors.secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }

            Spacer(modifier = GlanceModifier.height(6.dp))

            when {
                visibleTimeline.isNotEmpty() -> {
                    LazyColumn {
                        items(visibleTimeline) { item ->
                            val badge = when (item.kind) {
                                TimelineItemKind.COURSE -> "[课]"
                                TimelineItemKind.EXAM -> "[考]"
                                TimelineItemKind.TODO -> "[办]"
                            }
                            Row(
                                modifier = GlanceModifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${item.timeLabel} $badge",
                                    style = TextStyle(
                                        color = GlanceTheme.colors.primary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                )
                                Spacer(modifier = GlanceModifier.width(5.dp))
                                Text(
                                    text = item.title,
                                    modifier = GlanceModifier.defaultWeight(),
                                    style = TextStyle(
                                        color = GlanceTheme.colors.onSurface,
                                        fontSize = 12.sp
                                    )
                                )
                            }
                        }
                    }
                }
                fallbackTitles.isNotEmpty() -> {
                    LazyColumn {
                        items(fallbackTitles) { title ->
                            Text(
                                text = "☐ $title",
                                modifier = GlanceModifier.padding(vertical = 3.dp),
                                style = TextStyle(
                                    color = GlanceTheme.colors.onSurface,
                                    fontSize = 12.sp
                                )
                            )
                        }
                    }
                }
                else -> {
                    Box(
                        modifier = GlanceModifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "今日暂无定时课程或待办",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val MAX_VISIBLE_ROWS = 5
    }
}
