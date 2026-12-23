package online.liukoushuiblog.hub.core.util

import online.liukoushuiblog.hub.ui.todo.resolveDialogDueDateSubmission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class DateTimeUtilsTest {

    private lateinit var originalTimeZone: TimeZone

    @Before
    fun setUp() {
        originalTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun `offsetless ISO datetime with T preserves hour and minute instead of falling back to 23_59_59 (W3)`() {
        val result1 = DateTimeUtils.buildLocalDeadlineIso("2026-11-04T18:30:00")
        assertEquals("2026-11-04T10:30:00Z", result1)

        val result2 = DateTimeUtils.buildLocalDeadlineIso("2026-11-04T18:30:00.000")
        assertEquals("2026-11-04T10:30:00Z", result2)

        val expectedMillis = Instant.parse("2026-11-04T10:30:00Z").toEpochMilli()
        assertEquals(expectedMillis, DateTimeUtils.parseIsoToEpochMillis("2026-11-04T18:30:00"))
    }

    @Test
    fun `double-space date and time preserves parsed hour and minute (W3)`() {
        val result = DateTimeUtils.buildLocalDeadlineIso("2026-11-04  18:30")
        assertEquals("2026-11-04T10:30:00Z", result)
    }

    @Test
    fun `invalid time component returns Invalid result and blocks dialog submission without clearing reminder (W3)`() {
        val parsed = DateTimeUtils.parseDeadlineInput("2026-11-04 25:99")
        assertTrue(parsed is DateTimeUtils.DeadlineParseResult.Invalid)
        assertNull(DateTimeUtils.buildLocalDeadlineIso("2026-11-04 25:99"))
        assertNull(DateTimeUtils.parseIsoToEpochMillis("2026-11-04 25:99"))

        val (submittedIso, errorMsg) = resolveDialogDueDateSubmission("2026-11-04 25:99")
        assertNull(submittedIso)
        assertNotNull(errorMsg)
    }

    @Test
    fun `baseline date-time and date-only inputs continue normalizing accurately (W3)`() {
        assertEquals(
            "2026-11-04T10:30:00Z",
            DateTimeUtils.buildLocalDeadlineIso("2026-11-04 18:30")
        )
        assertEquals(
            "2026-11-04T15:59:59Z",
            DateTimeUtils.buildLocalDeadlineIso("2026-11-04")
        )
        assertEquals(
            DateTimeUtils.DeadlineParseResult.Empty,
            DateTimeUtils.parseDeadlineInput("   ")
        )
    }
}
