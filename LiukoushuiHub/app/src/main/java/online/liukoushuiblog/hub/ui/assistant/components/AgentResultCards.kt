package online.liukoushuiblog.hub.ui.assistant.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.agent.AgentStepTrace
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 《AI 助手消息渲染规划》方案二：结构化结果卡片。
 * 工具返回的 dataJson 不再只当作自由文本喂给模型，而是按 entityType 映射为具体卡片：
 * 课表/考试卡、Vikunja卡、VanBlog卡、运维卡；无可用结构时回退 Markdown（由上层决定）。
 */
@Serializable
data class ScheduleCardCourse(
    val name: String = "",
    val teacher: String = "",
    val room: String = "",
    val weekday: Int = 0,
    val time: String = "",
    val weeks: String = ""
)

@Serializable
data class ScheduleCardExam(
    val name: String = "",
    val date: String = "",
    val time: String = ""
)

@Serializable
data class ScheduleCardPayload(
    val currentWeek: Int = 0,
    val courses: List<ScheduleCardCourse> = emptyList(),
    val exams: List<ScheduleCardExam> = emptyList()
)

@Serializable
data class TodoCardItem(
    val id: Long = 0,
    val title: String = "",
    val done: Boolean = false,
    val priority: Int = 0,
    val due: String = ""
)

@Serializable
data class BlogCardItem(
    val id: String = "",
    val title: String = "",
    val excerpt: String = "",
    val permalink: String = ""
)

object AgentResultCardParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseSchedule(raw: String): ScheduleCardPayload? =
        runCatching { json.decodeFromString<ScheduleCardPayload>(raw) }.getOrNull()

    fun parseTodos(raw: String): List<TodoCardItem>? =
        runCatching { json.decodeFromString<List<TodoCardItem>>(raw) }.getOrNull()

    fun parseBlogs(raw: String): List<BlogCardItem>? =
        runCatching { json.decodeFromString<List<BlogCardItem>>(raw) }.getOrNull()
}

@Composable
internal fun AgentResultCard(
    trace: AgentStepTrace,
    onOpenRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    when (trace.entityType) {
        "schedule" -> ScheduleResultCard(trace, onOpenRoute, modifier)
        "todo" -> TodoResultCard(trace, onOpenRoute, modifier)
        "blog" -> BlogResultCard(trace, onOpenRoute, modifier)
        "ops" -> OpsResultCard(trace, onOpenRoute, modifier)
    }
}

@Composable
private fun CardShell(
    title: String,
    trace: AgentStepTrace,
    onOpenRoute: (String) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                trace.navigateRoute?.let { route ->
                    Text(
                        text = "查看 →",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onOpenRoute(route) }
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun ScheduleResultCard(trace: AgentStepTrace, onOpenRoute: (String) -> Unit, modifier: Modifier = Modifier) {
    val payload = remember(trace.dataJson) { AgentResultCardParser.parseSchedule(trace.dataJson) } ?: return
    val today = LocalDate.now().dayOfWeek.value
    CardShell("第${payload.currentWeek}周 · 课表与考试", trace, onOpenRoute, modifier) {
        if (payload.courses.isEmpty()) {
            Text("本周暂无课程", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        payload.courses.groupBy { it.weekday }.toSortedMap().forEach { (day, list) ->
            Text(
                text = "周${weekdayZh(day)}" + if (day == today) " · 今天" else "",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
            list.sortedBy { it.time }.forEach { c ->
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "${c.time} · ${c.name}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${c.room} · ${c.teacher} · ${c.weeks}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        payload.exams.forEach { e ->
            Text(
                text = "考试 · ${e.name} · ${e.date} ${e.time}${countdownDays(e.date)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun TodoResultCard(trace: AgentStepTrace, onOpenRoute: (String) -> Unit, modifier: Modifier = Modifier) {
    val items = remember(trace.dataJson) { AgentResultCardParser.parseTodos(trace.dataJson) } ?: return
    CardShell("待办 · ${items.size} 条", trace, onOpenRoute, modifier) {
        if (items.isEmpty()) {
            Text("没有符合条件的待办", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(20.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(2.dp),
                        color = priorityColor(item.priority),
                        modifier = Modifier.fillMaxWidth().height(20.dp)
                    ) {}
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.due.isNotBlank()) {
                        Text(
                            text = "截止 ${item.due}${countdownDays(item.due.take(10))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (item.done) {
                    Text("已完成", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
    }
}

@Composable
private fun BlogResultCard(trace: AgentStepTrace, onOpenRoute: (String) -> Unit, modifier: Modifier = Modifier) {
    val posts = remember(trace.dataJson) { AgentResultCardParser.parseBlogs(trace.dataJson) } ?: return
    CardShell("博客文章 · ${posts.size} 篇", trace, onOpenRoute, modifier) {
        posts.forEach { p ->
            Column {
                Text(
                    text = p.title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (p.excerpt.isNotBlank()) {
                    Text(
                        text = p.excerpt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun OpsResultCard(trace: AgentStepTrace, onOpenRoute: (String) -> Unit, modifier: Modifier = Modifier) {
    CardShell("云中枢运行状态", trace, onOpenRoute, modifier) {
        Text(trace.summary, style = MaterialTheme.typography.bodySmall)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "运维看板包含服务雷达、SSL 与热备详情",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun weekdayZh(day: Int): String = when (day) {
    1 -> "一"
    2 -> "二"
    3 -> "三"
    4 -> "四"
    5 -> "五"
    6 -> "六"
    else -> "日"
}

private fun countdownDays(date: String): String {
    val days = runCatching { ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(date)) }.getOrNull() ?: return ""
    return when {
        days > 0 -> " · 倒计时${days}天"
        days == 0L -> " · 今天"
        else -> " · 已过期"
    }
}

@Composable
private fun priorityColor(priority: Int) =
    when {
        priority >= 3 -> MaterialTheme.colorScheme.error
        priority == 2 -> MaterialTheme.colorScheme.tertiary
        priority == 1 -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
