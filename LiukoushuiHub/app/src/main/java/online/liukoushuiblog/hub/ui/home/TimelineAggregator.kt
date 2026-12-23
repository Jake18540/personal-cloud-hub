package online.liukoushuiblog.hub.ui.home

import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.CourseEntity
import online.liukoushuiblog.hub.core.database.TodoEntity
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

enum class TimelineItemKind {
    COURSE,
    TODO,
    EXAM
}

enum class TimelineProgressStatus {
    ENDED,
    UPCOMING,
    DUE_SOON
}

data class HomeTimelineItem(
    val id: String,
    val kind: TimelineItemKind,
    val title: String,
    val subtitle: String,
    val timeLabel: String,
    val sortMinutes: Int,
    val status: TimelineProgressStatus,
    val priority: Int = 0,
    val isUrgent: Boolean = false,
    val targetRoute: String
)

data class WeeklyBarStat(
    val dayLabel: String,
    val date: LocalDate,
    val completedCount: Int,
    val isToday: Boolean
)

/**
 * CS-101 完整实证校历课表与期末考试（严格对齐 prep/timetable-full.json + prep/timetable.json）：
 * - 第1周周一：2026-08-31；自动精准映射第5周节假日调休及周六补课（第8-11周）。
 */
object TimetableSeedData {

    val SEMESTER_START_DATE: LocalDate = LocalDate.of(2026, 8, 31)

    val seedActiveWeeks: Map<String, Set<Int>> = mapOf(
        "c_mon_1" to ((1..4) + (6..17)).toSet(),
        "c_mon_2" to ((1..4) + (6..17)).toSet(),
        "c_mon_3" to ((1..4) + (6..11)).toSet(),
        "c_tue_1" to ((3..4) + (6..15)).toSet(),
        "c_tue_2" to ((1..4) + (6..15)).toSet(),
        "c_tue_3" to ((1..4) + (6..9)).toSet(),
        "c_tue_4a" to setOf(1, 2, 3, 4, 6, 7, 11, 12, 13),
        "c_tue_4b" to setOf(8, 9, 10, 14, 15, 16, 17),
        "c_wed_1" to ((1..4) + (6..17)).toSet(),
        "c_wed_2" to ((1..4) + (6..17)).toSet(),
        "c_wed_3" to ((1..4) + (6..11)).toSet(),
        "c_thu_2" to ((3..4) + (6..15)).toSet(),
        "c_thu_3" to ((1..4) + (6..13)).toSet(),
        "c_thu_4" to ((1..4) + (6..9)).toSet(),
        "c_fri_2" to ((1..4) + (6..15)).toSet(),
        "c_sat_2a" to setOf(8, 9, 10),
        "c_sat_2b" to setOf(11)
    )

    val seedWeekLabels: Map<String, String> = mapOf(
        "c_mon_1" to "1-4, 6-17周",
        "c_mon_2" to "1-4, 6-17周",
        "c_mon_3" to "1-4, 6-11周",
        "c_tue_1" to "3-4, 6-15周",
        "c_tue_2" to "1-4, 6-15周",
        "c_tue_3" to "1-4, 6-9周",
        "c_tue_4a" to "1-4, 6-7, 11-13周",
        "c_tue_4b" to "8-10, 14-17周",
        "c_wed_1" to "1-4, 6-17周",
        "c_wed_2" to "1-4, 6-17周",
        "c_wed_3" to "1-4, 6-11周",
        "c_thu_2" to "3-4, 6-15周",
        "c_thu_3" to "1-4, 6-13周",
        "c_thu_4" to "1-4, 6-9周",
        "c_fri_2" to "1-4, 6-15周",
        "c_sat_2a" to "8-10周（调课）",
        "c_sat_2b" to "11周（调课）"
    )

    val defaultItems: List<CourseEntity> = listOf(
        CourseEntity("c_mon_1", "电力电子技术", "李珊珊", "12-C203", 1, "08:30", "10:05", 1, 17),
        CourseEntity("c_mon_2", "Course B (Sample)", "陈海文", "12-A216", 1, "10:25", "12:00", 1, 17),
        CourseEntity("c_mon_3", "电器理论基础", "庞玲玲", "12-C104", 1, "14:00", "15:35", 1, 11),
        CourseEntity("c_tue_1", "自动控制原理", "孙震峰", "12-C404", 2, "08:30", "10:05", 3, 15),
        CourseEntity("c_tue_2", "高电压技术", "潘如政", "12-D201", 2, "10:25", "12:00", 1, 15),
        CourseEntity("c_tue_3", "电工材料及应用", "张长庚", "12-C504", 2, "14:00", "15:35", 1, 9),
        CourseEntity("c_tue_4a", "Course A (Sample)", "Instructor A", "Room-101", 2, "15:55", "17:30", 1, 13),
        CourseEntity("c_tue_4b", "Course A (Sample)", "Instructor B", "Room-101", 2, "15:55", "17:30", 8, 17),
        CourseEntity("c_wed_1", "Course B (Sample)", "陈海文", "12-A216", 3, "08:30", "10:05", 1, 17),
        CourseEntity("c_wed_2", "电力电子技术", "李珊珊", "12-C203", 3, "10:25", "12:00", 1, 17),
        CourseEntity("c_wed_3", "电器理论基础", "庞玲玲", "12-C103", 3, "14:00", "15:35", 1, 11),
        CourseEntity("c_thu_2", "自动控制原理", "孙震峰", "12-C301", 4, "10:25", "12:00", 3, 15),
        CourseEntity("c_thu_3", "高电压技术", "潘如政", "12-D203", 4, "14:00", "15:35", 1, 13),
        CourseEntity("c_thu_4", "电工材料及应用", "张长庚", "12-C504", 4, "15:55", "17:30", 1, 9),
        CourseEntity("c_fri_2", "Course B (Sample)", "陈海文", "12-C108", 5, "10:25", "12:00", 1, 15),
        CourseEntity("c_sat_2a", "Course A (Sample)", "Instructor B", "Room-101", 6, "10:25", "12:00", 8, 10),
        CourseEntity("c_sat_2b", "Course A (Sample)", "Instructor A", "Room-101", 6, "10:25", "12:00", 11, 11),
        CourseEntity("e_01", "自动控制原理（期末考试）", "任课教师", "考场待公布", 4, "14:00", "16:00", kind = "EXAM", examDate = "2027-01-14"),
        CourseEntity("e_02", "Course B (Sample)（期末考试）", "陈海文", "考场待公布", 5, "10:20", "12:20", kind = "EXAM", examDate = "2027-01-15"),
        CourseEntity("e_03", "电力电子技术（期末考试）", "李珊珊", "考场待公布", 5, "14:00", "16:00", kind = "EXAM", examDate = "2027-01-15")
    )

    private val seedIds: Set<String> = defaultItems.map { it.id }.toSet()

    fun isSeedCourse(id: String): Boolean = id in seedIds

    fun currentSemesterWeek(date: LocalDate = LocalDate.now()): Int {
        val diffDays = ChronoUnit.DAYS.between(SEMESTER_START_DATE, date)
        if (diffDays < 0) return 1
        return ((diffDays / 7L).toInt() + 1).coerceIn(1, 20)
    }

    fun isCourseActiveInWeek(course: CourseEntity, week: Int): Boolean {
        val exactSet = seedActiveWeeks[course.id]
        if (exactSet != null) {
            return week in exactSet
        }
        if (week !in course.startWeek..course.endWeek) return false
        return when (course.parity.uppercase()) {
            "ODD" -> week % 2 == 1
            "EVEN" -> week % 2 == 0
            else -> true
        }
    }

    fun isCourseActiveOnDate(course: CourseEntity, date: LocalDate): Boolean {
        if (course.kind != "COURSE") return false
        if (course.weekday != date.dayOfWeek.value) return false
        val diffDays = ChronoUnit.DAYS.between(SEMESTER_START_DATE, date)
        if (diffDays < 0) return false
        val week = (diffDays / 7L).toInt() + 1
        return isCourseActiveInWeek(course, week)
    }

    fun formatWeekLabel(course: CourseEntity): String =
        seedWeekLabels[course.id] ?: "第 ${course.startWeek}-${course.endWeek} 周"

    suspend fun ensureSeedCourses(courseDao: CourseDao) {
        // 第二期 · 朋友空白专属版：仅主账号种子灌入预设课表；好友账号主动清理任何历史残留的主账号种子课表，只保留用户自建/导入课程。
        if (!online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) {
            courseDao.deleteByIds(seedIds.toList())
            return
        }
        val existing = courseDao.getAll()
        val customs = existing.filter { it.id.startsWith("custom_") }
        val existingSeedCount = existing.count { it.id in seedIds }
        if (existingSeedCount != defaultItems.size || existing.any { it.id !in seedIds && !it.id.startsWith("custom_") }) {
            courseDao.clearAll()
            courseDao.upsertAll(defaultItems + customs)
        }
    }
}

object TimelineAggregator {

    fun buildTodayTimeline(
        courses: List<CourseEntity>,
        todos: List<TodoEntity>,
        today: LocalDate = LocalDate.now(),
        nowTime: LocalTime = LocalTime.now()
    ): List<HomeTimelineItem> {
        val nowMinutes = nowTime.hour * 60 + nowTime.minute
        val todayStr = today.toString()

        val result = mutableListOf<HomeTimelineItem>()

        // 1. 今日课程（按校历周次精准过滤第5周节假与结课周）
        courses.filter { TimetableSeedData.isCourseActiveOnDate(it, today) }.forEach { c ->
            val startMin = parseHhMmMinutes(c.startTime) ?: 0
            val endMin = parseHhMmMinutes(c.endTime) ?: (startMin + 95)
            val status = if (nowMinutes > endMin) TimelineProgressStatus.ENDED else TimelineProgressStatus.UPCOMING
            result.add(
                HomeTimelineItem(
                    id = "course_${c.id}",
                    kind = TimelineItemKind.COURSE,
                    title = c.name,
                    subtitle = "${c.room} · ${c.teacher}",
                    timeLabel = c.startTime,
                    sortMinutes = startMin,
                    status = status,
                    targetRoute = "hub://timetable"
                )
            )
        }

        // 2. 今日考试
        courses.filter { it.kind == "EXAM" && it.examDate == todayStr }.forEach { e ->
            val startMin = parseHhMmMinutes(e.startTime) ?: 540
            val status = when {
                nowMinutes > startMin + 120 -> TimelineProgressStatus.ENDED
                startMin - nowMinutes in 0..120 -> TimelineProgressStatus.DUE_SOON
                else -> TimelineProgressStatus.UPCOMING
            }
            result.add(
                HomeTimelineItem(
                    id = "exam_${e.id}",
                    kind = TimelineItemKind.EXAM,
                    title = e.name,
                    subtitle = "${e.room} · 考试日",
                    timeLabel = e.startTime,
                    sortMinutes = startMin,
                    status = status,
                    priority = 3,
                    isUrgent = true,
                    targetRoute = "hub://timetable"
                )
            )
        }

        // 3. 今日截止Vikunja（无时间Vikunja不进时间线，仅计入顶部未完成数）
        todos.forEach { t ->
            val due = t.dueDate?.trim().orEmpty()
            if (due.isBlank()) return@forEach
            val parsedDt = parseTodoDateTime(due) ?: return@forEach
            if (parsedDt.toLocalDate() != today) return@forEach

            val dueMin = parsedDt.hour * 60 + parsedDt.minute
            val diffMin = Duration.between(LocalDateTime.of(today, nowTime), parsedDt).toMinutes()
            val status = when {
                t.done -> TimelineProgressStatus.ENDED
                diffMin in 0..120 || t.isUrgent -> TimelineProgressStatus.DUE_SOON
                diffMin < 0 -> TimelineProgressStatus.DUE_SOON
                else -> TimelineProgressStatus.UPCOMING
            }
            result.add(
                HomeTimelineItem(
                    id = "todo_${t.id}",
                    kind = TimelineItemKind.TODO,
                    title = t.title,
                    subtitle = if (t.done) "已完成" else "待办截止",
                    timeLabel = parsedDt.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")),
                    sortMinutes = dueMin,
                    status = status,
                    priority = t.priority,
                    isUrgent = t.isUrgent,
                    targetRoute = "hub://todos/${t.id}"
                )
            )
        }

        return result.sortedBy { it.sortMinutes }
    }

    fun countTomorrowItems(
        courses: List<CourseEntity>,
        todos: List<TodoEntity>,
        today: LocalDate = LocalDate.now()
    ): Int {
        val tomorrow = today.plusDays(1)
        val tomorrowStr = tomorrow.toString()
        val courseCount = courses.count { TimetableSeedData.isCourseActiveOnDate(it, tomorrow) }
        val examCount = courses.count { it.kind == "EXAM" && it.examDate == tomorrowStr }
        val todoCount = todos.count { !it.done && parseTodoDateTime(it.dueDate)?.toLocalDate() == tomorrow }
        return courseCount + examCount + todoCount
    }

    fun buildWeeklyBars(
        todos: List<TodoEntity>,
        today: LocalDate = LocalDate.now()
    ): List<WeeklyBarStat> {
        val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
        val labels = listOf("一", "二", "三", "四", "五", "六", "日")
        return (0..6).map { offset ->
            val date = monday.plusDays(offset.toLong())
            val completedOnDay = todos.count { t ->
                if (!t.done) return@count false
                val d = parseTodoDateTime(t.dueDate)?.toLocalDate() ?: parseTodoDateTime(t.created)?.toLocalDate()
                d == date
            }
            WeeklyBarStat(
                dayLabel = labels[offset],
                date = date,
                completedCount = completedOnDay,
                isToday = date == today
            )
        }
    }

    private fun parseHhMmMinutes(raw: String): Int? {
        val parts = raw.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return h * 60 + m
    }

    private fun parseTodoDateTime(raw: String?): LocalDateTime? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.trim()
        return try {
            java.time.OffsetDateTime.parse(clean)
                .atZoneSameInstant(java.time.ZoneId.systemDefault())
                .toLocalDateTime()
        } catch (_: Exception) {
            try {
                LocalDateTime.parse(clean.take(19))
            } catch (_: Exception) {
                try {
                    LocalDate.parse(clean.take(10)).atTime(23, 59)
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
