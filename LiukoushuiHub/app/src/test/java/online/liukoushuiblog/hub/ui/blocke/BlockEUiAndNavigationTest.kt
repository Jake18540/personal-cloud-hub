package online.liukoushuiblog.hub.ui.blocke

import online.liukoushuiblog.hub.core.database.CourseEntity
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.util.DeeplinkDispatcher
import online.liukoushuiblog.hub.core.util.DeeplinkTarget
import online.liukoushuiblog.hub.ui.home.TimelineAggregator
import online.liukoushuiblog.hub.ui.home.TimelineItemKind
import online.liukoushuiblog.hub.ui.home.TimetableSeedData
import online.liukoushuiblog.hub.ui.navigation.Screen
import online.liukoushuiblog.hub.ui.timetable.TimetableUiState
import online.liukoushuiblog.hub.widget.QuickCaptureAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class BlockEUiAndNavigationTest {

    private fun testTodo(
        id: Long,
        title: String,
        dueDate: String?,
        done: Boolean,
        priority: Int = 0
    ) = TodoEntity(
        id = id,
        title = title,
        description = "",
        done = done,
        priority = priority,
        dueDate = dueDate,
        hexColor = "",
        created = "2026-12-10T00:00:00Z"
    )

    @Test
    fun timelineAggregator_combinesCoursesTimedTodosAndExcludesUndatedOrDone() {
        val monday = LocalDate.of(2026, 12, 14) // Monday
        val todos = listOf(
            testTodo(id = 1L, title = "电力分析作业", dueDate = "2026-12-14T14:30:00", done = false, priority = 3),
            testTodo(id = 2L, title = "已完成上午待办", dueDate = "2026-12-14T09:00:00", done = true, priority = 2),
            testTodo(id = 3L, title = "无日期随手待办", dueDate = null, done = false, priority = 1),
            testTodo(id = 4L, title = "周二实验预习", dueDate = "2026-12-15T19:00:00", done = false, priority = 2)
        )

        // 2026-12-14 is Week 16 Monday: 08:30 电力电子技术, 10:25 Course B (Sample) (电器理论基础 ended in week 11!)
        val items = TimelineAggregator.buildTodayTimeline(
            courses = TimetableSeedData.defaultItems,
            todos = todos,
            today = monday,
            nowTime = LocalTime.of(9, 0)
        )

        assertEquals(4, items.size)
        assertEquals(listOf("08:30", "09:00", "10:25", "14:30"), items.map { it.timeLabel })
        assertEquals(TimelineItemKind.COURSE, items[0].kind)
        assertEquals("电力电子技术", items[0].title)
        assertEquals(TimelineItemKind.TODO, items[1].kind)
        assertEquals("已完成上午待办", items[1].title)
        assertEquals(online.liukoushuiblog.hub.ui.home.TimelineProgressStatus.ENDED, items[1].status)
        assertEquals(TimelineItemKind.TODO, items[3].kind)
        assertEquals("电力分析作业", items[3].title)

        // Tomorrow is Week 16 Tuesday (2026-12-15): 1 seeded course (毛概 Instructor B) + 1 todo (周二实验预习)
        val tomorrowCount = TimelineAggregator.countTomorrowItems(
            courses = TimetableSeedData.defaultItems,
            todos = todos,
            today = monday
        )
        assertEquals(2, tomorrowCount)
    }

    @Test
    fun timelineAggregator_builds7WeeklyBarsAccurateCounts() {
        val sunday = LocalDate.of(2026, 12, 20)
        val todos = listOf(
            testTodo(id = 10L, title = "Day0", dueDate = "2026-12-20T10:00:00", done = true),
            testTodo(id = 11L, title = "Day0-b", dueDate = "2026-12-20T12:00:00", done = true),
            testTodo(id = 12L, title = "Day-2", dueDate = "2026-12-18T12:00:00", done = true),
            testTodo(id = 13L, title = "Day-2 open", dueDate = "2026-12-18T18:00:00", done = false)
        )

        val bars = TimelineAggregator.buildWeeklyBars(todos, sunday)
        assertEquals(7, bars.size)
        assertTrue(bars.last().isToday)
        assertEquals(2, bars.last().completedCount)
        assertEquals(1, bars[4].completedCount) // 2026-12-18
    }

    @Test
    fun timetableSeedData_matchesFullElectrical2405CalendarAcrossWeeks() {
        val courses = TimetableSeedData.defaultItems.filter { it.kind == "COURSE" }
        val exams = TimetableSeedData.defaultItems.filter { it.kind == "EXAM" }

        assertEquals(17, courses.size)
        assertEquals(3, exams.size)
        assertTrue(courses.all { TimetableUiState.isSeedCourse(it.id) })
        assertFalse(TimetableUiState.isSeedCourse("custom_extra_1"))

        assertEquals(16, TimetableSeedData.currentSemesterWeek(LocalDate.of(2026, 12, 17)))
        // Week 5 is National Day break -> 0 active classes
        assertEquals(0, courses.count { TimetableSeedData.isCourseActiveInWeek(it, 5) })
        // Week 16 Thursday (2026-12-17) -> 0 active classes (高电压/自控/电工材料 ended before week 16)
        assertEquals(0, courses.count { TimetableSeedData.isCourseActiveOnDate(it, LocalDate.of(2026, 12, 17)) })
        // Week 8 Saturday -> 1 make-up 毛概 class with Instructor B
        val satWeek8 = courses.filter { it.weekday == 6 && TimetableSeedData.isCourseActiveInWeek(it, 8) }
        assertEquals(1, satWeek8.size)
        assertEquals("Instructor B", satWeek8.first().teacher)

        val customState = TimetableUiState(
            selectedWeek = 5,
            currentSemesterWeek = 16,
            todayWeekday = 1,
            courses = courses + CourseEntity(
                id = "custom_extra_1",
                name = "第5周专题研讨",
                teacher = "张老师",
                room = "12-B201",
                weekday = 4,
                startTime = "14:00",
                endTime = "15:35",
                startWeek = 5,
                endWeek = 5
            ),
            exams = exams
        )
        // Custom course shows in week 5 while all 17 seed courses skip National Day break
        assertEquals(1, customState.visibleCourses.size)
        assertEquals("custom_extra_1", customState.visibleCourses.first().id)
    }

    @Test
    fun deeplinkDispatcher_parsesAll17PlusRoutesAndLegacyAliases() {
        assertEquals(DeeplinkTarget.SwitchTab(0), DeeplinkDispatcher.parseRouteAction("hub://home"))
        assertEquals(DeeplinkTarget.SwitchTab(1), DeeplinkDispatcher.parseRouteAction("hub://todos"))
        assertEquals(DeeplinkTarget.SwitchTab(1), DeeplinkDispatcher.parseRouteAction("hub://todos/123"))
        assertEquals(
            DeeplinkTarget.SwitchTab(2, "帮我复盘"),
            DeeplinkDispatcher.parseRouteAction("hub://assistant?prompt=%E5%B8%AE%E6%88%91%E5%A4%8D%E7%9B%98")
        )
        assertEquals(DeeplinkTarget.SwitchTab(3), DeeplinkDispatcher.parseRouteAction("hub://blog"))
        assertEquals(DeeplinkTarget.SwitchTab(3), DeeplinkDispatcher.parseRouteAction("hub://blog/42"))
        assertTrue(DeeplinkDispatcher.parseRouteAction("hub://blog/new") is DeeplinkTarget.NavigateRoute)
        assertEquals(DeeplinkTarget.SwitchTab(4), DeeplinkDispatcher.parseRouteAction("hub://diary"))
        assertEquals(DeeplinkTarget.SwitchTab(4), DeeplinkDispatcher.parseRouteAction("hub://diary/abc"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.Timetable.route), DeeplinkDispatcher.parseRouteAction("hub://timetable"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.Settings.route), DeeplinkDispatcher.parseRouteAction("hub://settings"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.OpsDashboard.route), DeeplinkDispatcher.parseRouteAction("hub://settings/ops"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.AuditLog.route), DeeplinkDispatcher.parseRouteAction("hub://settings/audit"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.ToolPermissions.route), DeeplinkDispatcher.parseRouteAction("hub://settings/tools"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.MemoryManager.route), DeeplinkDispatcher.parseRouteAction("hub://settings/memory"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.Notifications.route), DeeplinkDispatcher.parseRouteAction("hub://notifications"))
        assertEquals(DeeplinkTarget.SwitchTab(1), DeeplinkDispatcher.parseRouteAction("hub://focus"))

        // Legacy notice compatibility
        assertEquals(DeeplinkTarget.SwitchTab(4), DeeplinkDispatcher.parseRouteAction("hub://tab/memos"))
        assertEquals(DeeplinkTarget.NavigateRoute(Screen.Settings.route), DeeplinkDispatcher.parseRouteAction("hub://tab/settings"))
        assertEquals(DeeplinkTarget.OpenExternalUrl("https://example.com"), DeeplinkDispatcher.parseRouteAction("https://example.com"))
    }

    @Test
    fun quickCaptureAction_matchesNew5TabIndices() {
        assertEquals(1, QuickCaptureAction.CREATE_TODO.tabIndex)
        assertEquals(1, QuickCaptureAction.AI_QUICK_TODO.tabIndex)
        assertEquals(1, QuickCaptureAction.VOICE_TODO.tabIndex)
        assertEquals(4, QuickCaptureAction.CREATE_MEMO.tabIndex)
    }
}
