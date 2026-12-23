package online.liukoushuiblog.hub.ui.todo.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

internal enum class TodoCalendarScope {
    MONTH,
    WEEK
}

internal data class CalendarDayIndicators(
    val activeCount: Int = 0,
    val completedCount: Int = 0,
    val hasOverdue: Boolean = false,
    val hasUrgent: Boolean = false
)

/**
 * 构建完整月视图 7 列网格（周一为每周首日，非本月补 null）
 */
internal fun buildMonthCalendarGrid(yearMonth: YearMonth): List<LocalDate?> {
    val firstDay = yearMonth.atDay(1)
    val leadingBlanks = (firstDay.dayOfWeek.value - DayOfWeek.MONDAY.value + 7) % 7
    val totalDays = yearMonth.lengthOfMonth()
    val cells = ArrayList<LocalDate?>(leadingBlanks + totalDays + 7)
    repeat(leadingBlanks) { cells.add(null) }
    for (day in 1..totalDays) {
        cells.add(yearMonth.atDay(day))
    }
    while (cells.size % 7 != 0) {
        cells.add(null)
    }
    return cells
}

/**
 * 构建选中日期所在周（周一至周日）的 7 天列表
 */
internal fun buildWeekCalendarDays(anchorDate: LocalDate): List<LocalDate> {
    val monday = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return (0..6).map { offset -> monday.plusDays(offset.toLong()) }
}

/**
 * 按本地时区将有合法截止时间的Vikunja分组到对应 [LocalDate]
 */
internal fun groupTodosByLocalDate(
    todos: List<TodoItem>,
    zoneId: ZoneId = ZoneId.systemDefault()
): Map<LocalDate, List<TodoItem>> {
    val grouped = LinkedHashMap<LocalDate, MutableList<TodoItem>>()
    for (todo in todos) {
        val epoch = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate) ?: continue
        val localDate = Instant.ofEpochMilli(epoch).atZone(zoneId).toLocalDate()
        grouped.getOrPut(localDate) { mutableListOf() }.add(todo)
    }
    return grouped
}

internal fun resolveDayIndicators(
    dayTodos: List<TodoItem>,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault()
): CalendarDayIndicators {
    if (dayTodos.isEmpty()) return CalendarDayIndicators()
    val active = dayTodos.filter { !it.done }
    val completed = dayTodos.size - active.size
    val nowMillis = System.currentTimeMillis()
    val hasOverdue = active.any { todo ->
        val epoch = DateTimeUtils.parseIsoToEpochMillis(todo.dueDate) ?: return@any false
        val date = Instant.ofEpochMilli(epoch).atZone(zoneId).toLocalDate()
        date.isBefore(today) || epoch < nowMillis
    }
    val hasUrgent = active.any { it.isUrgent || it.priority >= 3 }
    return CalendarDayIndicators(
        activeCount = active.size,
        completedCount = completed,
        hasOverdue = hasOverdue,
        hasUrgent = hasUrgent
    )
}

@Composable
internal fun TodoCalendarCard(
    todos: List<TodoItem>,
    selectedDate: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
    modifier: Modifier = Modifier
) {
    var calendarScope by rememberSaveable { mutableStateOf(TodoCalendarScope.MONTH) }
    var visibleMonthStr by rememberSaveable { mutableStateOf(YearMonth.from(selectedDate).toString()) }
    val visibleMonth = remember(visibleMonthStr) { YearMonth.parse(visibleMonthStr) }
    val today = remember { LocalDate.now() }
    val groupedByDate = remember(todos) { groupTodosByLocalDate(todos) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (calendarScope == TodoCalendarScope.MONTH) {
                                visibleMonthStr = visibleMonth.minusMonths(1).toString()
                            } else {
                                val prev = selectedDate.minusWeeks(1)
                                onSelectDate(prev)
                                visibleMonthStr = YearMonth.from(prev).toString()
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一周期")
                    }
                    Text(
                        text = if (calendarScope == TodoCalendarScope.MONTH) {
                            visibleMonth.format(DateTimeFormatter.ofPattern("yyyy年M月"))
                        } else {
                            val week = buildWeekCalendarDays(selectedDate)
                            "${week.first().monthValue}/${week.first().dayOfMonth} - ${week.last().monthValue}/${week.last().dayOfMonth}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = {
                            if (calendarScope == TodoCalendarScope.MONTH) {
                                visibleMonthStr = visibleMonth.plusMonths(1).toString()
                            } else {
                                val next = selectedDate.plusWeeks(1)
                                onSelectDate(next)
                                visibleMonthStr = YearMonth.from(next).toString()
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一周期")
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            onSelectDate(today)
                            visibleMonthStr = YearMonth.from(today).toString()
                        },
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("今天", fontSize = 11.sp)
                    }
                    FilterChip(
                        selected = calendarScope == TodoCalendarScope.WEEK,
                        onClick = {
                            calendarScope = if (calendarScope == TodoCalendarScope.MONTH) {
                                TodoCalendarScope.WEEK
                            } else {
                                TodoCalendarScope.MONTH
                            }
                        },
                        label = {
                            Text(
                                text = if (calendarScope == TodoCalendarScope.MONTH) "月视图" else "周视图",
                                fontSize = 11.sp
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val cells: List<LocalDate?> = if (calendarScope == TodoCalendarScope.MONTH) {
                remember(visibleMonth) { buildMonthCalendarGrid(visibleMonth) }
            } else {
                remember(selectedDate) { buildWeekCalendarDays(selectedDate) }
            }

            cells.chunked(7).forEach { weekRow ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    weekRow.forEach { day ->
                        if (day == null) {
                            Spacer(modifier = Modifier.weight(1f).height(46.dp))
                        } else {
                            val isSelected = day == selectedDate
                            val isToday = day == today
                            val indicators = resolveDayIndicators(groupedByDate[day].orEmpty(), today)
                            val dotColor = when {
                                indicators.activeCount == 0 && indicators.completedCount > 0 -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                                indicators.hasOverdue || indicators.hasUrgent -> Color(0xFFDC2626)
                                indicators.activeCount > 0 -> MaterialTheme.colorScheme.primary
                                else -> Color.Transparent
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        when {
                                            isSelected -> MaterialTheme.colorScheme.primary
                                            isToday -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                            else -> Color.Transparent
                                        }
                                    )
                                    .clickable {
                                        onSelectDate(day)
                                        visibleMonthStr = YearMonth.from(day).toString()
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = day.dayOfMonth.toString(),
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> MaterialTheme.colorScheme.onPrimary
                                        isToday -> MaterialTheme.colorScheme.onPrimaryContainer
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .background(
                                            color = if (isSelected && dotColor != Color.Transparent) {
                                                MaterialTheme.colorScheme.onPrimary
                                            } else {
                                                dotColor
                                            },
                                            shape = CircleShape
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
