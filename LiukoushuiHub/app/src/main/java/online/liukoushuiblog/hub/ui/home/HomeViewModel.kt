package online.liukoushuiblog.hub.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.liukoushuiblog.hub.core.agent.AiModelRouter
import online.liukoushuiblog.hub.core.agent.ModelTier
import online.liukoushuiblog.hub.core.database.CourseDao
import online.liukoushuiblog.hub.core.database.HubNotificationDao
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.core.datastore.BrandConfigStore
import online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

data class HomeUiState(
    val greeting: String = "你好，LiuKoushui",
    val dateHeader: String = "",
    val activeTodoCount: Int = 0,
    val timelineItems: List<HomeTimelineItem> = emptyList(),
    val tomorrowPreviewCount: Int = 0,
    val weeklyBars: List<WeeklyBarStat> = emptyList(),
    val weeklyCompletedTotal: Int = 0,
    val unreadNotifications: Int = 0,
    val aiSuggestion: String? = null,
    val aiSuggestionPrompt: String = "帮我梳理今天待办并安排优先级"
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val todoDao: TodoDao,
    private val courseDao: CourseDao,
    notificationDao: HubNotificationDao,
    private val aiModelRouter: AiModelRouter,
    private val uiPreferenceStore: UiPreferenceStore,
    private val brandConfigStore: BrandConfigStore,
    private val hubAccountsClient: online.liukoushuiblog.hub.core.security.HubAccountsClient
) : ViewModel() {
    val brandConfig = brandConfigStore.config
    private val _pendingApplyCount = MutableStateFlow(0)

    private val refreshedAt = MutableStateFlow(System.currentTimeMillis())
    private val cachedAiSuggestion = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    TimetableSeedData.ensureSeedCourses(courseDao)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
                try {
                    loadOrGenerateDailySuggestion()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
                refreshPendingApplicationsCount()
            }
        }
    }

    private suspend fun refreshPendingApplicationsCount() {
        if (!online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) {
            _pendingApplyCount.value = 0
            return
        }
        try {
            val apps = hubAccountsClient.listAdminApplications("pending")
            if (apps.ok) _pendingApplyCount.value = apps.applications.size
        } catch (_: Throwable) {
        }
    }

    private suspend fun loadOrGenerateDailySuggestion() {
        val todayKey = LocalDate.now().toString()
        val existing = uiPreferenceStore.getCachedDailySuggestion(todayKey)
        if (!existing.isNullOrBlank()) {
            cachedAiSuggestion.value = existing
            return
        }
        if (!aiModelRouter.isConfigured()) return

        val openTodos = todoDao.getAllTodos().filter { !it.done }
        if (openTodos.isEmpty()) return

        val summaryInput = openTodos.take(6).joinToString("；") { t ->
            "${t.title}(p=${t.priority}${if (t.isUrgent) ",强提醒" else ""}${t.dueDate?.let { ",截止=${it.take(10)}" } ?: ""})"
        }
        val generated = aiModelRouter.generateQuickText(
            systemPrompt = "你是个人时间管理助手。根据用户未完成待办生成一句简短中文行动建议（20到45字），不编造信息，不用Markdown。",
            userPrompt = "未完成待办：$summaryInput",
            tier = ModelTier.FAST
        )
        if (!generated.isNullOrBlank()) {
            val clean = generated.take(72)
            uiPreferenceStore.saveDailySuggestion(todayKey, clean)
            cachedAiSuggestion.value = clean
        }
    }

    val uiState: StateFlow<HomeUiState> = combine(
        todoDao.getAllTodosFlow(),
        courseDao.getAllFlow(),
        notificationDao.getUnreadCountFlow(),
        cachedAiSuggestion,
        refreshedAt
    ) { todos, courses, unreadCount, dailyAiText, _ ->
        val today = LocalDate.now()
        val nowTime = LocalTime.now()
        val hour = nowTime.hour
        val period = when {
            hour < 6 -> "夜深了"
            hour < 12 -> "早上好"
            hour < 14 -> "中午好"
            hour < 18 -> "下午好"
            else -> "晚上好"
        }
        val activeTodos = todos.filter { !it.done }
        val isMainAcct = online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()
        val scopedCourses = if (isMainAcct) courses else courses.filterNot { TimetableSeedData.isSeedCourse(it.id) }
        val timeline = TimelineAggregator.buildTodayTimeline(scopedCourses, todos, today, nowTime)
        val tomorrowCount = TimelineAggregator.countTomorrowItems(scopedCourses, todos, today)
        val weeklyBars = TimelineAggregator.buildWeeklyBars(todos, today)
        val weeklyDone = weeklyBars.sumOf { it.completedCount }
        val urgentCount = activeTodos.count { it.isUrgent || it.priority >= 3 }
        val fallbackSuggestion = when {
            urgentCount > 0 -> "当前有 $urgentCount 项高优或强提醒待办，建议优先拆解最紧急的一项。"
            activeTodos.isNotEmpty() -> "今日还有 ${activeTodos.size} 项未完成待办，可让 AI 助手帮你排期。"
            else -> null
        }
        val suggestion = if (activeTodos.isEmpty()) null else (dailyAiText ?: fallbackSuggestion)

        val weekdayZh = when (today.dayOfWeek.value) {
            1 -> "周一"
            2 -> "周二"
            3 -> "周三"
            4 -> "周四"
            5 -> "周五"
            6 -> "周六"
            else -> "周日"
        }
        val currentWeek = TimetableSeedData.currentSemesterWeek(today)
        val currentAcc = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        val classPart = if (online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) " · CS-101" else ""
        val dateText = "${today.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))} $weekdayZh · 第${currentWeek}周$classPart · ${activeTodos.size} 项待办"

        HomeUiState(
            greeting = "$period · $currentAcc",
            dateHeader = dateText,
            activeTodoCount = activeTodos.size,
            timelineItems = timeline,
            tomorrowPreviewCount = tomorrowCount,
            weeklyBars = weeklyBars,
            weeklyCompletedTotal = weeklyDone,
            unreadNotifications = unreadCount,
            aiSuggestion = suggestion,
            aiSuggestionPrompt = if (urgentCount > 0) "帮我查看高优待办并安排今天先后顺序" else "帮我回顾本周待办进度"
        )
    }.combine(_pendingApplyCount) { state, pendingApps ->
        state.copy(unreadNotifications = state.unreadNotifications + pendingApps)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeUiState())

    fun refresh() {
        refreshedAt.value = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            refreshPendingApplicationsCount()
        }
    }
}
