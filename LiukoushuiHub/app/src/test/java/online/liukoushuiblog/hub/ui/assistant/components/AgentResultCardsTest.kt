package online.liukoushuiblog.hub.ui.assistant.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentResultCardsTest {

    @Test
    fun parseSchedule_readsCurrentWeekCoursesAndExams() {
        val raw = """{"currentWeek":16,"courses":[{"name":"电力电子技术","teacher":"李珊珊","room":"12-C203","weekday":1,"time":"08:30-10:05","weeks":"1-4, 6-17周"}],"exams":[{"name":"Course B (Sample)（期末考试）","date":"2027-01-15","time":"10:20"}]}"""
        val payload = AgentResultCardParser.parseSchedule(raw)
        assertNotNull(payload)
        assertEquals(16, payload!!.currentWeek)
        assertEquals("电力电子技术", payload.courses.first().name)
        assertEquals("08:30-10:05", payload.courses.first().time)
        assertEquals(1, payload.exams.size)
        assertEquals("2027-01-15", payload.exams.first().date)
    }

    @Test
    fun parseTodos_readsPriorityAndDue() {
        val raw = """[{"id":55,"title":"提交实验报告","done":false,"priority":3,"due":"2026-12-18T18:00:00"},{"id":56,"title":"复习电力系统","done":true,"priority":2,"due":""}]"""
        val items = AgentResultCardParser.parseTodos(raw)
        assertNotNull(items)
        assertEquals(2, items!!.size)
        assertEquals(3, items.first().priority)
        assertTrue(items.last().done)
    }

    @Test
    fun parseBlogs_readsTitleAndExcerpt() {
        val raw = """[{"id":"post-1","title":"Kotlin 2.3 升级踩坑","excerpt":"KSP2 迁移记录","permalink":"/post/kotlin"}]"""
        val posts = AgentResultCardParser.parseBlogs(raw)
        assertNotNull(posts)
        assertEquals("Kotlin 2.3 升级踩坑", posts!!.first().title)
        assertEquals("/post/kotlin", posts.first().permalink)
    }

    @Test
    fun malformedJson_returnsNullInsteadOfCrashing() {
        assertEquals(null, AgentResultCardParser.parseSchedule("not json"))
        assertEquals(null, AgentResultCardParser.parseTodos("{}"))
        assertEquals(null, AgentResultCardParser.parseBlogs("{"))
    }
}
