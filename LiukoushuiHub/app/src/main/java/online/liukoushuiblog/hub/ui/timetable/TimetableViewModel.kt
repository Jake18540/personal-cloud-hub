package online.liukoushuiblog.hub.ui.timetable

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.CourseEntity
import online.liukoushuiblog.hub.ui.home.TimetableSeedData
import online.liukoushuiblog.hub.core.util.TimetableImportParser
import online.liukoushuiblog.hub.core.util.ImportedCourse
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject

data class TimetableUiState(
    val selectedWeek: Int = TimetableSeedData.currentSemesterWeek(),
    val currentSemesterWeek: Int = TimetableSeedData.currentSemesterWeek(),
    val todayWeekday: Int = LocalDate.now().dayOfWeek.value,
    val courses: List<CourseEntity> = emptyList(),
    val exams: List<CourseEntity> = emptyList()
) {
    val visibleCourses: List<CourseEntity>
        get() = courses.filter { course ->
            TimetableSeedData.isCourseActiveInWeek(course, selectedWeek)
        }

    companion object {
        fun isSeedCourse(id: String): Boolean = TimetableSeedData.isSeedCourse(id)
    }
}

@HiltViewModel
class TimetableViewModel @Inject constructor(
    private val courseDao: CourseDao
) : ViewModel() {

    private val selectedWeekFlow = MutableStateFlow(TimetableSeedData.currentSemesterWeek())

    init {
        viewModelScope.launch {
            TimetableSeedData.ensureSeedCourses(courseDao)
        }
    }

    val uiState: StateFlow<TimetableUiState> = combine(
        courseDao.getAllFlow(),
        selectedWeekFlow
    ) { allItems, week ->
        val today = LocalDate.now()
        val isMain = online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()
        val visibleItems = if (isMain) allItems else allItems.filterNot { TimetableSeedData.isSeedCourse(it.id) }
        TimetableUiState(
            selectedWeek = week,
            currentSemesterWeek = TimetableSeedData.currentSemesterWeek(today),
            todayWeekday = today.dayOfWeek.value,
            courses = visibleItems.filter { it.kind == "COURSE" },
            exams = visibleItems.filter { it.kind == "EXAM" }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TimetableUiState()
    )

    fun selectWeek(week: Int) {
        selectedWeekFlow.value = week.coerceIn(1, 20)
    }

    /** E24：每次打开课表（或跨周返回）都重新定位到当前教学周。 */
    fun selectCurrentWeek() {
        selectedWeekFlow.value = TimetableSeedData.currentSemesterWeek()
    }

    fun addCustomCourse(
        name: String,
        teacher: String,
        room: String,
        weekday: Int,
        startTime: String,
        endTime: String,
        startWeek: Int,
        endWeek: Int,
        parity: String = "ALL"
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        viewModelScope.launch {
            courseDao.upsertAll(
                listOf(
                    CourseEntity(
                        id = "custom_${UUID.randomUUID().toString().take(8)}",
                        name = cleanName,
                        teacher = teacher.trim().ifBlank { "任课教师" },
                        room = room.trim().ifBlank { "教室待定" },
                        weekday = weekday.coerceIn(1, 7),
                        startTime = startTime.trim().ifBlank { "08:30" },
                        endTime = endTime.trim().ifBlank { "10:05" },
                        startWeek = startWeek.coerceIn(1, 20),
                        endWeek = endWeek.coerceIn(startWeek.coerceIn(1, 20), 20),
                        parity = parity,
                        kind = "COURSE"
                    )
                )
            )
        }
    }

    /** 2.3.4 课表导入：JSON / CSV / 分享文本批量写入本地 Room（custom_ 前缀，按账号库隔离）。 */
    fun importCoursesFromText(text: String): Int {
        val parsed = TimetableImportParser.parseShareText(text)
        if (parsed.isEmpty()) return 0
        viewModelScope.launch {
            courseDao.upsertAll(parsed.map { c -> c.toCourseEntity() })
        }
        return parsed.size
    }

    private fun ImportedCourse.toCourseEntity() = CourseEntity(
        id = "custom_${UUID.randomUUID().toString().take(8)}",
        name = name.trim(),
        teacher = teacher.trim().ifBlank { "任课教师" },
        room = room.trim().ifBlank { "教室待定" },
        weekday = weekday.coerceIn(1, 7),
        startTime = startTime.trim().ifBlank { "08:30" },
        endTime = endTime.trim().ifBlank { "10:05" },
        startWeek = startWeek.coerceIn(1, 20),
        endWeek = endWeek.coerceIn(startWeek.coerceIn(1, 20), 20),
        kind = "COURSE"
    )

    fun deleteCourse(id: String) {
        if (TimetableUiState.isSeedCourse(id)) return
        viewModelScope.launch {
            val remaining = courseDao.getAll().filterNot { it.id == id }
            courseDao.clearAll()
            if (remaining.isNotEmpty()) {
                courseDao.upsertAll(remaining)
            }
        }
    }
}
