package online.liukoushuiblog.hub.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableImportParserTest {
    @Test
    fun parseCsv_skipsHeaderAndMapsWeekday() {
        val csv = "name,teacher,room,weekday,startTime,endTime,startWeek,endWeek\n高等数学,张老师,12-101,周一,08:30,10:05,1,16\n"
        val list = TimetableImportParser.parseCsv(csv)
        assertEquals(1, list.size)
        assertEquals("高等数学", list[0].name)
        assertEquals(1, list[0].weekday)
        assertEquals("12-101", list[0].room)
    }

    @Test
    fun parseJson_readsFields() {
        val js = """[{"name":"电路","teacher":"李老师","room":"12-102","weekday":3,"startTime":"10:25","endTime":"12:00","startWeek":2,"endWeek":18}]"""
        val list = TimetableImportParser.parseShareText(js)
        assertEquals(1, list.size)
        assertEquals(3, list[0].weekday)
        assertEquals(18, list[0].endWeek)
    }

    @Test
    fun invalidRows_areIgnored() {
        assertTrue(TimetableImportParser.parseCsv("bad,row").isEmpty())
        assertTrue(TimetableImportParser.parseJson("not json").isEmpty())
    }
}
