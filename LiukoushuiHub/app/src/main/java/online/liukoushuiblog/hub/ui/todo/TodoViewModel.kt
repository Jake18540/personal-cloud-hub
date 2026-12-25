package online.liukoushuiblog.hub.ui.todo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.security.HubAccountScope
import online.liukoushuiblog.hub.core.security.HubAccountsClient
import online.liukoushuiblog.hub.data.model.AiParsedTodoItem
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.model.TodoParseStatus
import online.liukoushuiblog.hub.data.model.sortedForDisplay
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.LocalTodoParseOutcome
import online.liukoushuiblog.hub.data.repository.LocalTodoParser
import online.liukoushuiblog.hub.data.repository.TodoParseStreamEvent
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.data.repository.WeatherProvider
import online.liukoushuiblog.hub.data.repository.WeatherRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

sealed interface TodoUiState {
    data object Loading : TodoUiState
    data class Success(val todos: List<TodoItem>, val isRefreshing: Boolean = false) : TodoUiState
    data class Error(val message: String) : TodoUiState
}

data class AiQuickAddUiState(
    val isAnalyzing: Boolean = false,
    val isSubmitting: Boolean = false,
    val drafts: List<AiParsedTodoItem> = emptyList(),
    val errorMessage: String? = null,
    /** E23：解析失败时保留的原文，用于弹确认卡让用户手动修改后确认，不静默丢弃。 */
    val fallbackText: String? = null
)

data class TodoLoginUiState(
    val loggedIn: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val isAdmin: Boolean = false,
    val createdAccount: Boolean = false
)

@HiltViewModel
class TodoViewModel internal constructor(
    private val repository: TodoRepository,
    private val weatherRepository: WeatherProvider,
    private val deepSeekAiRepository: DeepSeekAiRepository? = null,
    private val appScope: CoroutineScope = DEFAULT_APP_SCOPE,
    private val tokenManager: TokenManager? = null,
    private val hubAccountsClient: HubAccountsClient? = null
) : ViewModel() {

    @Inject
    constructor(
        repository: TodoRepository,
        weatherRepository: WeatherRepository,
        deepSeekAiRepository: DeepSeekAiRepository,
        tokenManager: TokenManager,
        hubAccountsClient: HubAccountsClient
    ) : this(
        repository, weatherRepository as WeatherProvider, deepSeekAiRepository,
        DEFAULT_APP_SCOPE, tokenManager, hubAccountsClient
    )

    private val _uiState = MutableStateFlow<TodoUiState>(TodoUiState.Loading)
    val uiState: StateFlow<TodoUiState> = _uiState.asStateFlow()

    private val _errorEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val errorEvent: SharedFlow<String> = _errorEvent.asSharedFlow()

    private val _dismissUndoSnackbarEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val dismissUndoSnackbarEvent: SharedFlow<Unit> = _dismissUndoSnackbarEvent.asSharedFlow()

    private val _aiQuickAddState = MutableStateFlow(AiQuickAddUiState())
    val aiQuickAddState: StateFlow<AiQuickAddUiState> = _aiQuickAddState.asStateFlow()

    private val _todoLoginState = MutableStateFlow(
        TodoLoginUiState(
            loggedIn = tokenManager?.getCachedVikunjaToken()?.isNotBlank() ?: true,
            isAdmin = HubAccountScope.isMainAccount()
        )
    )
    val todoLoginState: StateFlow<TodoLoginUiState> = _todoLoginState.asStateFlow()

    private val optimisticIdCounter = AtomicLong(9_000_000_000_000L)
    private val submissionSeqCounter = AtomicLong(0L)
    private val _optimisticTasks = MutableStateFlow<List<TodoItem>>(emptyList())
    private val _parseStatuses = MutableStateFlow<Map<Long, TodoParseStatus>>(emptyMap())
    private val _submissionOrders = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val _isRefreshing = MutableStateFlow(false)
    private val _selectedTodoIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedTodoIds: StateFlow<Set<Long>> = _selectedTodoIds.asStateFlow()
    private val _pendingUndoDeleteIds = MutableStateFlow<Set<Long>>(emptySet())
    private val batchDeleteLock = Any()
    @Volatile
    private var pendingBatchDeleteItems: List<TodoItem> = emptyList()
    private var pendingBatchDeleteJob: Job? = null
    private val promotedIdAlias = ConcurrentHashMap<Long, Long>()
    private val statusClearJobs = ConcurrentHashMap<Long, Job>()
    private var aiSheetAnalyzeJob: Job? = null

    val todayDate: String = weatherRepository.getFormattedTodayDate()
    private val _weatherState = MutableStateFlow("")
    val weatherState: StateFlow<String> = _weatherState.asStateFlow()

    val localTodos = repository.localTodosFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val pendingSyncCount: StateFlow<Int> = repository.pendingSyncCountFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = 0
    )

    val deadLetterCount: StateFlow<Int> = repository.deadLetterCountFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = 0
    )

    fun retryDeadLetters() {
        viewModelScope.launch {
            repository.retryDeadLetters()
        }
    }

    fun clearDeadLetters() {
        viewModelScope.launch {
            repository.clearDeadLetters()
        }
    }

    init {
        viewModelScope.launch {
            val statusAndOrderFlow = combine(
                _parseStatuses,
                _submissionOrders,
                _isRefreshing,
                _pendingUndoDeleteIds
            ) { statuses, orders, refreshing, pendingDeleteIds ->
                OverlayStatus(statuses, orders, refreshing, pendingDeleteIds)
            }
            combine(
                repository.localTodosFlow,
                _optimisticTasks,
                statusAndOrderFlow
            ) { localList, optimisticList, overlay ->
                MergeSnapshot(
                    localList = localList,
                    optimisticList = optimisticList,
                    statuses = overlay.statuses,
                    orders = overlay.orders,
                    refreshing = overlay.refreshing,
                    pendingDeleteIds = overlay.pendingDeleteIds
                )
            }.collect { snap ->
                val current = _uiState.value
                val merged = mergeTodosWithOptimisticAndStatus(
                    localTodos = snap.localList,
                    optimisticTodos = snap.optimisticList,
                    parseStatuses = snap.statuses,
                    submissionOrders = snap.orders
                ).filterNot { it.id in snap.pendingDeleteIds }
                if (merged.isNotEmpty() || current is TodoUiState.Success) {
                    _uiState.value = TodoUiState.Success(merged, isRefreshing = snap.refreshing)
                }
            }
        }
        refreshTodos(isPullRefresh = false)
        loadWeather(forceRefresh = false)
        tokenManager?.let { tm ->
            viewModelScope.launch {
                tm.vikunjaTokenFlow.collect { tok ->
                    _todoLoginState.update { it.copy(loggedIn = tok.isNotBlank()) }
                }
            }
        }
        // 2026-12-18 用户反馈：管理员默认主数据库不应再被拦在登录门 → 进入待办页自动用主库令牌（免密）
        if (_todoLoginState.value.isAdmin && !_todoLoginState.value.loggedIn) {
            loginTodo(HubAccountScope.currentAccount(), "", "main")
        }
    }

    /** B6：待办板块内登录。成功后 tk_ 收窄凭据存本地，并刷新列表。 */
    fun loginTodo(username: String, password: String, mode: String) {
        val client = hubAccountsClient
        val tm = tokenManager
        val cleanUser = username.trim()
        if (client == null || tm == null) {
            _todoLoginState.update { it.copy(error = "当前环境不支持待办页内登录") }
            return
        }
        val needsPassword = mode != "main"
        if (cleanUser.isBlank() || (needsPassword && password.isBlank())) {
            _todoLoginState.update { it.copy(error = if (needsPassword) "请输入账号和密码" else "请输入账号") }
            return
        }
        viewModelScope.launch {
            _todoLoginState.update { it.copy(busy = true, error = null) }
            val res = client.todoLogin(cleanUser, password, mode)
            if (res.ok && res.token.isNotBlank()) {
                tm.saveTokens(haloPat = null, vikunjaToken = res.token)
                if (res.projectId > 0) tm.saveTodoProjectId(res.projectId)
                _todoLoginState.update {
                    it.copy(busy = false, loggedIn = true, error = null, createdAccount = res.created)
                }
                refreshTodos(isPullRefresh = true)
            } else {
                _todoLoginState.update { it.copy(busy = false, error = todoLoginErrorMessage(res.error)) }
            }
        }
    }

    private fun todoLoginErrorMessage(code: String?): String = when (code) {
        "main_db_not_ready" -> "主账号尚未在待办板块登录过，请主账号先登录一次主数据库"
        "main_db_forbidden" -> "主账号未开放主数据库访问权限，请使用私有数据库"
        "username_mismatch" -> "只能登录自己的待办账号"
        "login_failed" -> "账号或密码不正确；私有数据库可重试并自动创建待办账号"
        "token_create_failed" -> "待办凭据签发失败，请稍后重试"
        else -> "登录失败：${code ?: "网络异常"}"
    }

    private data class OverlayStatus(
        val statuses: Map<Long, TodoParseStatus>,
        val orders: Map<Long, Long>,
        val refreshing: Boolean,
        val pendingDeleteIds: Set<Long>
    )

    private data class MergeSnapshot(
        val localList: List<TodoItem>,
        val optimisticList: List<TodoItem>,
        val statuses: Map<Long, TodoParseStatus>,
        val orders: Map<Long, Long>,
        val refreshing: Boolean,
        val pendingDeleteIds: Set<Long>
    )

    fun loadWeather(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val weather = weatherRepository.fetchCurrentWeather(forceRefresh = forceRefresh)
            _weatherState.value = weather
        }
    }

    private var refreshJob: kotlinx.coroutines.Job? = null

    fun refreshTodos(isPullRefresh: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (isPullRefresh) {
                _isRefreshing.value = true
                if (!repository.hasVikunjaCredentials()) {
                    _errorEvent.emit("未配置 待办凭据，当前仅展示本地待办，多端无法同步")
                }
            } else if (_uiState.value !is TodoUiState.Success) {
                _uiState.value = TodoUiState.Loading
            }

            repository.fetchAllTasksFromVikunja()
                .onSuccess { fullList ->
                    _isRefreshing.value = false
                    // 2026-12-18 用户反馈：私有库登录后新增待办，不重启不显示（原逻辑仅 !is Success 才赋值，
                    // 状态已是 Success(空) → 新列表被丢弃）。成功就必须以最新列表刷新 UI。
                    val merged = mergeTodosWithOptimisticAndStatus(
                        localTodos = fullList,
                        optimisticTodos = _optimisticTasks.value,
                        parseStatuses = _parseStatuses.value,
                        submissionOrders = _submissionOrders.value
                    )
                    _uiState.value = TodoUiState.Success(merged, isRefreshing = false)
                }
                .onFailure { error ->
                    _isRefreshing.value = false
                    val current = _uiState.value
                    if (current !is TodoUiState.Success) {
                        _uiState.value = TodoUiState.Error(error.localizedMessage ?: "加载待办失败")
                    }
                    _errorEvent.emit("待办同步异常: ${error.localizedMessage ?: "网络不可用"}")
                }
        }
    }

    fun loadTodosFast(isPullRefresh: Boolean = false) {
        if (isPullRefresh) {
            loadWeather(forceRefresh = true)
        }
        refreshTodos(isPullRefresh)
    }

    fun toggleTodo(item: TodoItem) {
        viewModelScope.launch {
            repository.toggleTaskDone(item)
                .onFailure { error ->
                    _errorEvent.emit("更新状态失败，请重试: ${error.localizedMessage ?: "本地写入异常"}")
                }
        }
    }

    fun addNewTask(
        title: String,
        description: String = "",
        priority: Int = 0,
        dueDate: String? = null,
        isUrgent: Boolean = false,
        repeatAfter: Long = 0L,
        repeatMode: Int = 0,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            repository.createTask(
                title = title,
                description = description,
                priority = priority,
                dueDate = dueDate,
                isUrgent = isUrgent,
                repeatAfter = repeatAfter,
                repeatMode = repeatMode
            )
                .onSuccess {
                    onResult?.invoke(true)
                    refreshTodos(isPullRefresh = false)
                }
                .onFailure { error ->
                    onResult?.invoke(false)
                    _errorEvent.emit("创建待办失败: ${error.localizedMessage ?: "网络中断"}")
                }
        }
    }

    fun updateTask(
        task: TodoItem,
        title: String,
        description: String = "",
        priority: Int = 0,
        dueDate: String? = null,
        isUrgent: Boolean = false,
        repeatAfter: Long = task.repeatAfter,
        repeatMode: Int = task.repeatMode,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            repository.updateTask(
                task = task,
                title = title,
                description = description,
                priority = priority,
                dueDate = dueDate,
                isUrgent = isUrgent,
                repeatAfter = repeatAfter,
                repeatMode = repeatMode
            )
                .onSuccess {
                    onResult?.invoke(true)
                }
                .onFailure { error ->
                    onResult?.invoke(false)
                    _errorEvent.emit("修改待办失败，未能写入本地: ${error.localizedMessage ?: "请检查输入并重试"}")
                }
        }
    }

    fun updateTaskDescription(task: TodoItem, newDescription: String) {
        updateTask(
            task = task,
            title = task.title,
            description = newDescription,
            priority = task.priority,
            dueDate = task.dueDate,
            isUrgent = task.isUrgent,
            repeatAfter = task.repeatAfter,
            repeatMode = task.repeatMode
        )
    }

    fun deleteTask(item: TodoItem) {
        viewModelScope.launch {
            repository.deleteTask(item)
                .onFailure { error ->
                    _errorEvent.emit("删除任务失败，请重试: ${error.localizedMessage ?: "本地操作异常"}")
                }
        }
    }

    fun deleteTask(id: Long) {
        val current = (_uiState.value as? TodoUiState.Success)?.todos?.find { it.id == id }
        if (current != null) {
            deleteTask(current)
        } else {
            viewModelScope.launch {
                val dummy = TodoItem(id = id, title = "")
                repository.deleteTask(dummy)
            }
        }
    }

    fun enterSelectionMode(todoId: Long) {
        _selectedTodoIds.update { it + todoId }
    }

    fun toggleSelection(todoId: Long) {
        _selectedTodoIds.update { current ->
            if (todoId in current) current - todoId else current + todoId
        }
    }

    fun selectAll(visibleIds: Collection<Long>) {
        _selectedTodoIds.value = visibleIds.toSet()
    }

    fun clearSelection() {
        _selectedTodoIds.value = emptySet()
    }

    /**
     * 长按多选批量删除（0ms 乐观隐身 + 可撤销窗口）：
     * 若已有前一批尚未落盘的待撤销删除，则先将其提交至仓储再开启本轮可撤销缓冲。
     */
    fun deleteSelectedWithUndo(): Int {
        val selectedIds = _selectedTodoIds.value
        if (selectedIds.isEmpty()) return 0
        val targets = (_uiState.value as? TodoUiState.Success)?.todos
            .orEmpty()
            .filter { it.id in selectedIds }
        _selectedTodoIds.value = emptySet()
        if (targets.isEmpty()) return 0

        val previousPending: List<TodoItem>
        synchronized(batchDeleteLock) {
            pendingBatchDeleteJob?.cancel()
            pendingBatchDeleteJob = null
            previousPending = pendingBatchDeleteItems
            pendingBatchDeleteItems = targets
        }

        val newPendingIds = targets.map { it.id }.toSet()
        val prevIds = previousPending.map { it.id }.toSet()
        _pendingUndoDeleteIds.update { (it + prevIds) + newPendingIds }

        if (previousPending.isNotEmpty()) {
            val capturedAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            appScope.launch {
                if (online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount() != capturedAccount) {
                    _pendingUndoDeleteIds.update { it - prevIds }
                    return@launch
                }
                repository.deleteTasksBatch(previousPending)
                _pendingUndoDeleteIds.update { it - prevIds }
            }
        }

        pendingBatchDeleteJob = viewModelScope.launch {
            delay(BATCH_DELETE_UNDO_WINDOW_MS)
            commitPendingBatchDelete()
            _dismissUndoSnackbarEvent.tryEmit(Unit)
        }
        return targets.size
    }

    fun undoPendingBatchDelete() {
        val restoredIds: Set<Long>
        synchronized(batchDeleteLock) {
            pendingBatchDeleteJob?.cancel()
            pendingBatchDeleteJob = null
            restoredIds = pendingBatchDeleteItems.map { it.id }.toSet()
            pendingBatchDeleteItems = emptyList()
        }
        _pendingUndoDeleteIds.update { it - restoredIds }
    }

    fun commitPendingBatchDelete() {
        val toCommit: List<TodoItem>
        synchronized(batchDeleteLock) {
            pendingBatchDeleteJob?.cancel()
            pendingBatchDeleteJob = null
            toCommit = pendingBatchDeleteItems
            pendingBatchDeleteItems = emptyList()
        }
        if (toCommit.isEmpty()) {
            _pendingUndoDeleteIds.value = emptySet()
            return
        }
        val committedIds = toCommit.map { it.id }.toSet()
        // 问题113：远端删除段在 TodoRepository 内使用 NonCancellable；此处保持 viewModelScope 以兼容测试调度。
        viewModelScope.launch {
            repository.deleteTasksBatch(toCommit)
            _pendingUndoDeleteIds.update { it - committedIds }
        }
    }

    override fun onCleared() {
        val toCommit: List<TodoItem>
        synchronized(batchDeleteLock) {
            pendingBatchDeleteJob?.cancel()
            pendingBatchDeleteJob = null
            toCommit = pendingBatchDeleteItems
            pendingBatchDeleteItems = emptyList()
        }
        if (toCommit.isNotEmpty()) {
            val committedIds = toCommit.map { it.id }.toSet()
            val capturedAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            appScope.launch {
                if (online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount() != capturedAccount) {
                    _pendingUndoDeleteIds.update { it - committedIds }
                    return@launch
                }
                repository.deleteTasksBatch(toCommit)
                _pendingUndoDeleteIds.update { it - committedIds }
            }
        }
        super.onCleared()
    }

    /**
     * 第 0 毫秒乐观上屏的自然语言快录入口：
     * 1. 先走客户端 LocalTodoParser（<5ms 直接结构化入库并展示）
     * 2. 未命中则立即插入原始文本（parseStatus = PARSING）不阻塞连续输入，后台并发 AI 流式解析
     * 3. 通过 trackedId + promotedIdAlias 精准追踪回填，多条拆分逐条流式上屏，>5s 超时或异常自动静默降级保留原文
     */
    fun submitQuickNaturalLanguageTask(rawInput: String, splitComplex: Boolean = false) {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return

        val optimisticId = -optimisticIdCounter.incrementAndGet()
        val order = submissionSeqCounter.incrementAndGet()

        val localOutcome = LocalTodoParser.parse(trimmed, splitComplex = splitComplex)
        if (localOutcome is LocalTodoParseOutcome.Hit && localOutcome.items.isNotEmpty()) {
            val item = localOutcome.items.first()
            val normalizedDue = DateTimeUtils.buildLocalDeadlineIso(item.dueDate)
            val placeholder = TodoItem(
                id = optimisticId,
                title = item.title,
                description = item.description,
                priority = item.priority,
                dueDate = normalizedDue,
                isUrgent = item.isUrgent,
                repeatAfter = item.repeatAfter,
                repeatMode = item.repeatMode,
                parseStatus = TodoParseStatus.SYNCED
            )
            addOptimisticPlaceholder(placeholder, TodoParseStatus.SYNCED, order)

            viewModelScope.launch {
                val res = repository.createTask(
                    title = item.title,
                    description = item.description,
                    priority = item.priority,
                    dueDate = normalizedDue,
                    isUrgent = item.isUrgent,
                    repeatAfter = item.repeatAfter,
                    repeatMode = item.repeatMode,
                    onLocalPersisted = { local ->
                        promotePlaceholderToPersisted(optimisticId, local.id, TodoParseStatus.SYNCED)
                        scheduleParseStatusClear(local.id, 2200L)
                    },
                    onPromoted = { oldId, synced ->
                        promotedIdAlias[oldId] = synced.id
                        transferParseTracking(oldId, synced.id)
                    }
                )
                if (res.isFailure) {
                    removeOptimisticPlaceholder(optimisticId)
                    _errorEvent.emit("创建待办失败，请重试")
                }
            }
            return
        }

        // 未命中本地规则：0ms 插入原始输入并标记 PARSING，立即释放输入框供连续提交
        val placeholder = TodoItem(
            id = optimisticId,
            title = trimmed,
            parseStatus = TodoParseStatus.PARSING
        )
        addOptimisticPlaceholder(placeholder, TodoParseStatus.PARSING, order)

        val aiRepo = deepSeekAiRepository
        if (aiRepo == null) {
            viewModelScope.launch {
                repository.createTask(
                    title = trimmed,
                    onLocalPersisted = { local ->
                        promotePlaceholderToPersisted(optimisticId, local.id, TodoParseStatus.FALLBACK)
                        scheduleParseStatusClear(local.id, 3000L)
                    },
                    onPromoted = { oldId, synced ->
                        promotedIdAlias[oldId] = synced.id
                        transferParseTracking(oldId, synced.id)
                    }
                )
            }
            return
        }

        viewModelScope.launch {
            val trackedId = AtomicLong(optimisticId)
            val persistedReady = CompletableDeferred<Long>()

            val persistJob = launch {
                val res = repository.createTask(
                    title = trimmed,
                    onLocalPersisted = { local ->
                        trackedId.set(local.id)
                        promotePlaceholderToPersisted(optimisticId, local.id, TodoParseStatus.PARSING)
                        persistedReady.complete(local.id)
                    },
                    onPromoted = { oldId, synced ->
                        promotedIdAlias[oldId] = synced.id
                        trackedId.set(synced.id)
                        transferParseTracking(oldId, synced.id)
                    }
                )
                if (res.isFailure && !persistedReady.isCompleted) {
                    persistedReady.completeExceptionally(
                        res.exceptionOrNull() ?: IllegalStateException("本地落库失败")
                    )
                }
            }

            var appliedCount = 0
            aiRepo.parseNaturalLanguageTasksStream(
                input = trimmed,
                splitComplex = splitComplex,
                timeoutMs = DeepSeekAiRepository.FAST_TODO_TIMEOUT_MS
            ).collect { event ->
                when (event) {
                    is TodoParseStreamEvent.ItemReady -> {
                        val baseLocalId = runCatching { persistedReady.await() }.getOrNull() ?: return@collect
                        val resolvedId = resolveLatestTrackedId(trackedId.get().takeIf { it != optimisticId } ?: baseLocalId)
                        if (appliedCount == 0) {
                            val latest = repository.getLocalTodoById(resolvedId)
                            if (latest != null && latest.title == trimmed) {
                                val item = event.item
                                val normalizedDue = DateTimeUtils.buildLocalDeadlineIso(item.dueDate)
                                val mergedDesc = mergeParsedDescription(latest.description, item.description)
                                val updateRes = repository.updateTask(
                                    task = latest,
                                    title = item.title,
                                    description = mergedDesc,
                                    priority = item.priority,
                                    dueDate = normalizedDue,
                                    isUrgent = item.isUrgent,
                                    repeatAfter = item.repeatAfter,
                                    repeatMode = item.repeatMode
                                )
                                val finalId = resolveLatestTrackedId(updateRes.getOrNull()?.id ?: resolvedId)
                                setParseStatus(finalId, TodoParseStatus.SYNCED)
                                scheduleParseStatusClear(finalId, 2500L)
                            } else {
                                clearParseTracking(resolvedId)
                            }
                        } else {
                            // 多任务渐进式流式上屏（第 2~N 条Vikunja随流到达立刻插入）
                            val item = event.item
                            val normalizedDue = DateTimeUtils.buildLocalDeadlineIso(item.dueDate)
                            val extraOrder = submissionSeqCounter.incrementAndGet()
                            val extraOptimisticId = -optimisticIdCounter.incrementAndGet()
                            addOptimisticPlaceholder(
                                TodoItem(
                                    id = extraOptimisticId,
                                    title = item.title,
                                    description = item.description,
                                    priority = item.priority,
                                    dueDate = normalizedDue,
                                    isUrgent = item.isUrgent,
                                    repeatAfter = item.repeatAfter,
                                    repeatMode = item.repeatMode,
                                    parseStatus = TodoParseStatus.SYNCED
                                ),
                                TodoParseStatus.SYNCED,
                                extraOrder
                            )
                            repository.createTask(
                                title = item.title,
                                description = item.description,
                                priority = item.priority,
                                dueDate = normalizedDue,
                                isUrgent = item.isUrgent,
                                repeatAfter = item.repeatAfter,
                                repeatMode = item.repeatMode,
                                onLocalPersisted = { local ->
                                    promotePlaceholderToPersisted(extraOptimisticId, local.id, TodoParseStatus.SYNCED)
                                    scheduleParseStatusClear(local.id, 2500L)
                                },
                                onPromoted = { oldId, synced ->
                                    promotedIdAlias[oldId] = synced.id
                                    transferParseTracking(oldId, synced.id)
                                }
                            )
                        }
                        appliedCount++
                    }
                    is TodoParseStreamEvent.Completed -> {
                        if (appliedCount == 0) {
                            val baseLocalId = runCatching { persistedReady.await() }.getOrNull()
                            if (baseLocalId != null) {
                                val resolvedId = resolveLatestTrackedId(trackedId.get().takeIf { it != optimisticId } ?: baseLocalId)
                                setParseStatus(resolvedId, TodoParseStatus.FALLBACK)
                                scheduleParseStatusClear(resolvedId, 3000L)
                            } else {
                                removeOptimisticPlaceholder(optimisticId)
                            }
                        }
                    }
                    is TodoParseStreamEvent.Failed -> {
                        if (appliedCount == 0) {
                            val baseLocalId = runCatching { persistedReady.await() }.getOrNull()
                            if (baseLocalId != null) {
                                val resolvedId = resolveLatestTrackedId(trackedId.get().takeIf { it != optimisticId } ?: baseLocalId)
                                setParseStatus(resolvedId, TodoParseStatus.FALLBACK)
                                scheduleParseStatusClear(resolvedId, 3000L)
                            } else {
                                removeOptimisticPlaceholder(optimisticId)
                                _errorEvent.emit("创建待办失败，请重试")
                            }
                        }
                    }
                }
            }
            persistJob.join()
        }
    }

    fun analyzeNaturalLanguage(input: String, splitComplex: Boolean) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return
        val aiRepo = deepSeekAiRepository
        if (aiRepo == null) {
            _aiQuickAddState.update { it.copy(errorMessage = "AI 服务未初始化") }
            return
        }
        aiSheetAnalyzeJob?.cancel()
        aiSheetAnalyzeJob = viewModelScope.launch {
            _aiQuickAddState.update {
                it.copy(isAnalyzing = true, drafts = emptyList(), errorMessage = null)
            }
            aiRepo.parseNaturalLanguageTasksStream(
                input = trimmed,
                splitComplex = splitComplex,
                timeoutMs = DeepSeekAiRepository.FAST_TODO_TIMEOUT_MS
            ).collect { event ->
                when (event) {
                    is TodoParseStreamEvent.ItemReady -> {
                        _aiQuickAddState.update { state ->
                            state.copy(drafts = state.drafts + event.item, errorMessage = null)
                        }
                    }
                    is TodoParseStreamEvent.Completed -> {
                        _aiQuickAddState.update { state ->
                            if (state.drafts.isEmpty()) {
                                state.copy(
                                    isAnalyzing = false,
                                    drafts = listOf(AiParsedTodoItem(title = trimmed)),
                                    errorMessage = "未能拆解更多字段，已保留原始文本草稿",
                                    fallbackText = trimmed
                                )
                            } else {
                                state.copy(isAnalyzing = false, errorMessage = null)
                            }
                        }
                    }
                    is TodoParseStreamEvent.Failed -> {
                        _aiQuickAddState.update { state ->
                            if (state.drafts.isNotEmpty()) {
                                state.copy(isAnalyzing = false, errorMessage = null)
                            } else {
                                state.copy(
                                    isAnalyzing = false,
                                    drafts = listOf(AiParsedTodoItem(title = trimmed)),
                                    errorMessage = "AI 响应超时或服务异常，已为您保留原文草稿可直接入库",
                                    fallbackText = trimmed
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun addOptimisticPlaceholder(
        item: TodoItem,
        status: TodoParseStatus,
        order: Long
    ) {
        _submissionOrders.update { it + (item.id to order) }
        _parseStatuses.update { it + (item.id to status) }
        _optimisticTasks.update { list -> list + item }
    }

    private fun promotePlaceholderToPersisted(
        placeholderId: Long,
        persistedId: Long,
        status: TodoParseStatus
    ) {
        statusClearJobs.remove(placeholderId)?.cancel()
        _optimisticTasks.update { list -> list.filterNot { it.id == placeholderId } }
        val existingOrder = _submissionOrders.value[placeholderId]
        _submissionOrders.update { orders ->
            val mutable = orders.toMutableMap()
            mutable.remove(placeholderId)
            if (existingOrder != null) {
                mutable[persistedId] = existingOrder
            }
            mutable
        }
        _parseStatuses.update { statuses ->
            val mutable = statuses.toMutableMap()
            mutable.remove(placeholderId)
            mutable[persistedId] = status
            mutable
        }
    }

    private fun transferParseTracking(oldId: Long, newId: Long) {
        val prevJob = statusClearJobs.remove(oldId)
        val status = _parseStatuses.value[oldId]
        val order = _submissionOrders.value[oldId]
        if (order != null) {
            _submissionOrders.update { orders ->
                val mutable = orders.toMutableMap()
                mutable.remove(oldId)
                mutable[newId] = order
                mutable
            }
        }
        if (status != null) {
            _parseStatuses.update { statuses ->
                val mutable = statuses.toMutableMap()
                mutable.remove(oldId)
                mutable[newId] = status
                mutable
            }
            if (prevJob != null && status != TodoParseStatus.PARSING) {
                prevJob.cancel()
                scheduleParseStatusClear(newId, 2500L)
            }
        }
    }

    private fun setParseStatus(id: Long, status: TodoParseStatus) {
        _parseStatuses.update { it + (id to status) }
    }

    private fun clearParseTracking(id: Long) {
        statusClearJobs.remove(id)?.cancel()
        _parseStatuses.update { it - id }
        _submissionOrders.update { it - id }
    }

    private fun removeOptimisticPlaceholder(placeholderId: Long) {
        _optimisticTasks.update { list -> list.filterNot { it.id == placeholderId } }
        clearParseTracking(placeholderId)
    }

    private fun scheduleParseStatusClear(id: Long, delayMs: Long) {
        statusClearJobs.remove(id)?.cancel()
        val job = viewModelScope.launch {
            delay(delayMs)
            val resolvedId = resolveLatestTrackedId(id)
            _parseStatuses.update { it - id - resolvedId }
            _submissionOrders.update { it - id - resolvedId }
            statusClearJobs.remove(id)
        }
        statusClearJobs[id] = job
    }

    private fun resolveLatestTrackedId(id: Long): Long {
        var current = id
        repeat(4) {
            current = promotedIdAlias[current] ?: return current
        }
        return current
    }

    private fun mergeParsedDescription(existingDesc: String, parsedDesc: String): String {
        val cleanParsed = parsedDesc.trim()
        val cleanExisting = existingDesc.trim()
        return when {
            cleanParsed.isBlank() -> cleanExisting
            cleanExisting.isBlank() -> cleanParsed
            cleanExisting.contains(cleanParsed) -> cleanExisting
            else -> "$cleanParsed\n$cleanExisting"
        }
    }

    companion object {
        internal const val BATCH_DELETE_UNDO_WINDOW_MS = 5000L
        private val DEFAULT_APP_SCOPE: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun mergeTodosWithOptimisticAndStatus(
            localTodos: List<TodoItem>,
            optimisticTodos: List<TodoItem>,
            parseStatuses: Map<Long, TodoParseStatus>,
            submissionOrders: Map<Long, Long>
        ): List<TodoItem> {
            val localIds = localTodos.map { it.id }.toSet()
            val merged = buildList {
                localTodos.forEach { item ->
                    val status = parseStatuses[item.id] ?: item.parseStatus
                    add(item.copy(parseStatus = status))
                }
                optimisticTodos.forEach { placeholder ->
                    if (placeholder.id !in localIds) {
                        val status = parseStatuses[placeholder.id] ?: placeholder.parseStatus
                        add(placeholder.copy(parseStatus = status))
                    }
                }
            }
            val (parsingTop, regular) = merged.partition {
                !it.done && it.parseStatus == TodoParseStatus.PARSING
            }
            val sortedParsing = parsingTop.sortedByDescending { submissionOrders[it.id] ?: it.id }
            return sortedParsing + regular.sortedForDisplay()
        }
    }

    fun updateAiDraft(index: Int, updated: AiParsedTodoItem) {
        _aiQuickAddState.update { state ->
            if (index !in state.drafts.indices) return@update state
            val mutable = state.drafts.toMutableList()
            mutable[index] = updated
            state.copy(drafts = mutable)
        }
    }

    fun removeAiDraft(index: Int) {
        _aiQuickAddState.update { state ->
            if (index !in state.drafts.indices) return@update state
            val mutable = state.drafts.toMutableList()
            mutable.removeAt(index)
            state.copy(drafts = mutable)
        }
    }

    fun clearAiQuickAdd() {
        aiSheetAnalyzeJob?.cancel()
        aiSheetAnalyzeJob = null
        _aiQuickAddState.value = AiQuickAddUiState()
    }

    /** E23：解析失败确认卡上修改原文。 */
    fun updateFallbackText(text: String) {
        _aiQuickAddState.update { state ->
            if (state.fallbackText == null) state
            else state.copy(fallbackText = text, drafts = listOf(AiParsedTodoItem(title = text)))
        }
    }

    /** E23：用户确认使用原文（或修改后的文本）作为Vikunja草稿，关闭确认卡。 */
    fun confirmFallbackText() {
        _aiQuickAddState.update { state ->
            val text = state.fallbackText?.trim().orEmpty()
            if (text.isBlank()) state
            else state.copy(
                fallbackText = null,
                errorMessage = null,
                drafts = listOf(AiParsedTodoItem(title = text))
            )
        }
    }

    /** E23：放弃解析失败后的兜底草稿（用户明确取消才丢弃）。 */
    fun dismissFallbackText() {
        _aiQuickAddState.update { state ->
            state.copy(fallbackText = null, drafts = emptyList(), errorMessage = null)
        }
    }

    fun commitAiDrafts(onComplete: (createdCount: Int, failedCount: Int) -> Unit) {
        val snapshot = _aiQuickAddState.value
        if (snapshot.isSubmitting || snapshot.drafts.isEmpty()) return
        val itemsToCreate = snapshot.drafts.filter { it.title.isNotBlank() }
        if (itemsToCreate.isEmpty()) return

        viewModelScope.launch {
            _aiQuickAddState.update { it.copy(isSubmitting = true, errorMessage = null) }
            var createdCount = 0
            val failedDrafts = mutableListOf<AiParsedTodoItem>()
            for (draft in itemsToCreate) {
                val res = repository.createTask(
                    title = draft.title.trim(),
                    description = draft.description.trim(),
                    priority = draft.priority.coerceIn(0, 3),
                    dueDate = draft.dueDate,
                    isUrgent = draft.isUrgent,
                    repeatAfter = draft.repeatAfter,
                    repeatMode = draft.repeatMode
                )
                if (res.isSuccess) {
                    createdCount++
                } else {
                    failedDrafts.add(draft)
                }
            }
            val failedCount = failedDrafts.size
            _aiQuickAddState.update { state ->
                if (failedCount == 0) {
                    AiQuickAddUiState()
                } else {
                    // 移除已成功入库的草稿，仅保留失败条目防止二次点击重复建单 (Issue 101)
                    state.copy(
                        drafts = failedDrafts,
                        isSubmitting = false,
                        errorMessage = "已创建 $createdCount 项（已从列表移除），另有 $failedCount 项失败（请检查截止日期后重试）"
                    )
                }
            }
            onComplete(createdCount, failedCount)
        }
    }
}
