package online.liukoushuiblog.hub.ui.todo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ExpandLess
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import online.liukoushuiblog.hub.core.security.HubAccountScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.notification.TodoNotificationHelper
import online.liukoushuiblog.hub.core.util.AutoStartHelper
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.widget.QuickCaptureAction
import online.liukoushuiblog.hub.widget.QuickLaunchRequest
import online.liukoushuiblog.hub.ui.todo.components.AddTodoDialog
import online.liukoushuiblog.hub.ui.todo.components.AiQuickAddSheet
import online.liukoushuiblog.hub.ui.todo.components.DashboardBanners
import online.liukoushuiblog.hub.ui.todo.components.EditTodoDialog
import online.liukoushuiblog.hub.ui.todo.components.KeepAliveGuidanceDialog
import online.liukoushuiblog.hub.ui.todo.components.TodoDateWeatherHeader
import online.liukoushuiblog.hub.ui.todo.components.TodoDetailBottomSheet
import online.liukoushuiblog.hub.ui.todo.components.TodoItemCard
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoDashboardScreen(
    viewModel: TodoViewModel,
    onSearchClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onTimetableClick: () -> Unit = {},
    launchActionRequest: QuickLaunchRequest? = null,
    onLaunchActionConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val todoLoginState by viewModel.todoLoginState.collectAsState()
    if (!todoLoginState.loggedIn) {
        TodoLoginGate(
            state = todoLoginState,
            defaultUsername = HubAccountScope.currentAccount(),
            onSubmit = { username, password, mode -> viewModel.loginTodo(username, password, mode) }
        )
        return
    }
    val selectedTodoIds by viewModel.selectedTodoIds.collectAsState()
    val isSelectionMode = selectedTodoIds.isNotEmpty()
    val weather by viewModel.weatherState.collectAsState()
    val pendingSyncCount by viewModel.pendingSyncCount.collectAsState()
    val deadLetterCount by viewModel.deadLetterCount.collectAsState()
    val aiQuickAddState by viewModel.aiQuickAddState.collectAsState()
    val deferredReminderCount by TodoAlarmScheduler.deferredReminderCountFlow.collectAsState()
    val undeliveredReminderCount by TodoNotificationHelper.undeliveredReminderCountFlow.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var exactAlarmGranted by remember { mutableStateOf(AutoStartHelper.canScheduleExactAlarms(context)) }

    LaunchedEffect(Unit) {
        TodoNotificationHelper.refreshUndeliveredState(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarmGranted = AutoStartHelper.canScheduleExactAlarms(context)
                TodoNotificationHelper.refreshUndeliveredState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isRefreshing = (uiState as? TodoUiState.Success)?.isRefreshing ?: false

    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var addDialogInitialDueDate by rememberSaveable { mutableStateOf("") }
    var quickInputText by rememberSaveable { mutableStateOf("") }
    var showAiQuickAddSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(launchActionRequest?.requestSeq) {
        val action = launchActionRequest?.action ?: return@LaunchedEffect
        when (action) {
            QuickCaptureAction.CREATE_TODO -> {
                addDialogInitialDueDate = ""
                showAddDialog = true
                onLaunchActionConsumed()
            }
            QuickCaptureAction.AI_QUICK_TODO,
            QuickCaptureAction.VOICE_TODO -> {
                showAiQuickAddSheet = true
                onLaunchActionConsumed()
            }
            else -> Unit
        }
    }
    var itemToEdit by remember { mutableStateOf<TodoItem?>(null) }
    var itemToDelete by remember { mutableStateOf<TodoItem?>(null) }
    var detailTodoId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showCompleted by rememberSaveable { mutableStateOf(false) }
    var showKeepAlivePromptDialog by rememberSaveable { mutableStateOf(false) }
    var showClearDeadLetterDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val currentVisibleIds = remember(uiState, showCompleted) {
        val allTodos = (uiState as? TodoUiState.Success)?.todos.orEmpty()
        if (showCompleted) {
            allTodos.map { it.id }
        } else {
            allTodos.filter { !it.done }.map { it.id }
        }
    }
    val allVisibleSelected = currentVisibleIds.isNotEmpty() && currentVisibleIds.all { it in selectedTodoIds }

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            scope.launch {
                snackbarHostState.showSnackbar("未授予通知权限，待办到期将无法弹出系统提醒")
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.errorEvent.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.dismissUndoSnackbarEvent.collect {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        actionIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    navigationIcon = {
                        IconButton(onClick = { viewModel.clearSelection() }) {
                            Icon(Icons.Default.Close, contentDescription = "退出多选")
                        }
                    },
                    title = {
                        Text(
                            text = "已选择 ${selectedTodoIds.size} 项",
                            maxLines = 1
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                if (allVisibleSelected) {
                                    viewModel.clearSelection()
                                } else {
                                    viewModel.selectAll(currentVisibleIds)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text(
                                text = if (allVisibleSelected) "取消全选" else "全选",
                                maxLines = 1
                            )
                        }
                        TextButton(
                            onClick = {
                                val deletedCount = viewModel.deleteSelectedWithUndo()
                                if (deletedCount > 0) {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = "已删除 $deletedCount 项待办",
                                            actionLabel = "撤销",
                                            duration = SnackbarDuration.Indefinite
                                        )
                                        when (result) {
                                            SnackbarResult.ActionPerformed -> viewModel.undoPendingBatchDelete()
                                            SnackbarResult.Dismissed -> viewModel.commitPendingBatchDelete()
                                        }
                                    }
                                }
                            },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "删除 (${selectedTodoIds.size})",
                                maxLines = 1
                            )
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = { Text("待办") },
                    actions = {
                        IconButton(onClick = onTimetableClick) {
                            Icon(
                                imageVector = Icons.Default.CalendarMonth,
                                contentDescription = "前往课表"
                            )
                        }
                        IconButton(onClick = onSearchClick) {
                            Icon(Icons.Default.Search, contentDescription = "全局搜索")
                        }
                        IconButton(
                            onClick = { viewModel.loadTodosFast(isPullRefresh = true) },
                            enabled = !isRefreshing
                        ) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = "刷新")
                            }
                        }
                        IconButton(onClick = onSettingsClick) {
                            Icon(Icons.Default.Settings, contentDescription = "设置与治理")
                        }
                    }
                )
            }
        },
        floatingActionButton = {
            if (!isSelectionMode) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SmallFloatingActionButton(
                        onClick = { showAiQuickAddSheet = true },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = "AI 快建待办")
                    }
                    FloatingActionButton(
                        onClick = {
                            addDialogInitialDueDate = ""
                            showAddDialog = true
                        }
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "新增待办")
                    }
                }
            }
        }
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.loadTodosFast(isPullRefresh = true) },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (val state = uiState) {
                is TodoUiState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                is TodoUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(text = state.message, color = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = { viewModel.loadTodosFast() }) {
                            Text("重试")
                        }
                    }
                }
                is TodoUiState.Success -> {
                    if (state.todos.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                DashboardBanners(
                                    deadLetterCount = deadLetterCount,
                                    exactAlarmGranted = exactAlarmGranted,
                                    pendingSyncCount = pendingSyncCount,
                                    undeliveredReminderCount = undeliveredReminderCount,
                                    deferredReminderCount = deferredReminderCount,
                                    onRetryDeadLetters = { viewModel.retryDeadLetters() },
                                    onClearDeadLetters = { showClearDeadLetterDialog = true },
                                    onAuthorizeExactAlarm = { AutoStartHelper.openExactAlarmSetting(context) },
                                    onOpenNotificationSettings = { AutoStartHelper.openAppNotificationSettings(context) },
                                    onDismissUndeliveredReminders = { TodoNotificationHelper.clearUndeliveredReminders(context) }
                                )
                                TodoDateWeatherHeader(
                                    todayDate = viewModel.todayDate,
                                    weather = weather,
                                    onRefreshWeather = { viewModel.loadWeather(forceRefresh = true) }
                                )
                                QuickNaturalLanguageInputBar(
                                    value = quickInputText,
                                    onValueChange = { quickInputText = it },
                                    onSubmit = {
                                        val raw = quickInputText.trim()
                                        if (raw.isNotEmpty()) {
                                            quickInputText = ""
                                            viewModel.submitQuickNaturalLanguageTask(raw)
                                        }
                                    },
                                    onOpenAdvancedAi = { showAiQuickAddSheet = true },
                                    modifier = Modifier.padding(top = 10.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无待办任务",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        val (activeTodos, completedTodos) = remember(state.todos) {
                            state.todos.partition { !it.done }
                        }

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 120.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            item(key = "header_date_weather") {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    DashboardBanners(
                                        deadLetterCount = deadLetterCount,
                                        exactAlarmGranted = exactAlarmGranted,
                                        pendingSyncCount = pendingSyncCount,
                                        undeliveredReminderCount = undeliveredReminderCount,
                                        deferredReminderCount = deferredReminderCount,
                                        onRetryDeadLetters = { viewModel.retryDeadLetters() },
                                        onClearDeadLetters = { showClearDeadLetterDialog = true },
                                        onAuthorizeExactAlarm = { AutoStartHelper.openExactAlarmSetting(context) },
                                        onOpenNotificationSettings = { AutoStartHelper.openAppNotificationSettings(context) },
                                        onDismissUndeliveredReminders = { TodoNotificationHelper.clearUndeliveredReminders(context) }
                                    )
                                    TodoDateWeatherHeader(
                                        todayDate = viewModel.todayDate,
                                        weather = weather,
                                        onRefreshWeather = { viewModel.loadWeather(forceRefresh = true) },
                                        modifier = Modifier.padding(bottom = 4.dp)
                                    )
                                    QuickNaturalLanguageInputBar(
                                        value = quickInputText,
                                        onValueChange = { quickInputText = it },
                                        onSubmit = {
                                            val raw = quickInputText.trim()
                                            if (raw.isNotEmpty()) {
                                                quickInputText = ""
                                                viewModel.submitQuickNaturalLanguageTask(raw)
                                            }
                                        },
                                        onOpenAdvancedAi = { showAiQuickAddSheet = true },
                                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                                    )
                                }
                            }
                            items(activeTodos, key = { it.id }) { item ->
                                TodoItemCard(
                                    item = item,
                                    onToggle = { viewModel.toggleTodo(item) },
                                    onOpenDetail = { detailTodoId = item.id },
                                    modifier = Modifier.animateItem(),
                                    isSelectionMode = isSelectionMode,
                                    isSelected = item.id in selectedTodoIds,
                                    onLongPress = { viewModel.enterSelectionMode(item.id) },
                                    onToggleSelection = { viewModel.toggleSelection(item.id) }
                                )
                            }

                            if (completedTodos.isNotEmpty()) {
                                item(key = "header_completed_toggle") {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp)
                                            .clickable { showCompleted = !showCompleted },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "已完成 (${completedTodos.size})",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Icon(
                                                imageVector = if (showCompleted) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                contentDescription = if (showCompleted) "折叠已完成" else "展开已完成",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }

                                if (showCompleted) {
                                    items(completedTodos, key = { it.id }) { item ->
                                        TodoItemCard(
                                            item = item,
                                            onToggle = { viewModel.toggleTodo(item) },
                                            onOpenDetail = { detailTodoId = item.id },
                                            isSelectionMode = isSelectionMode,
                                            isSelected = item.id in selectedTodoIds,
                                            onLongPress = { viewModel.enterSelectionMode(item.id) },
                                            onToggleSelection = { viewModel.toggleSelection(item.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val detailTarget = resolveDetailTodo(detailTodoId, uiState)
    if (detailTarget != null) {
        TodoDetailBottomSheet(
            item = detailTarget,
            onDismiss = { detailTodoId = null },
            onToggle = { viewModel.toggleTodo(detailTarget) },
            onEdit = {
                detailTodoId = null
                itemToEdit = detailTarget
            },
            onDelete = {
                detailTodoId = null
                itemToDelete = detailTarget
            },
            onUpdateDescription = { newDesc ->
                viewModel.updateTaskDescription(detailTarget, newDesc)
            },
            onStartFocus = {
                detailTodoId = null
                context.startActivity(
                    online.liukoushuiblog.hub.core.notification.TodoFocusActivity.createIntent(
                        context = context,
                        todoId = detailTarget.id,
                        todoTitle = detailTarget.title
                    )
                )
            }
        )
    }

    itemToEdit?.let { target ->
        EditTodoDialog(
            task = target,
            onDismiss = { itemToEdit = null },
            onConfirm = { title, desc, priority, dueDate, isUrgent, repeatAfter, repeatMode, onDone ->
                checkReminderPrerequisites(context, dueDate, isUrgent, scope, snackbarHostState)
                viewModel.updateTask(
                    task = target,
                    title = title,
                    description = desc,
                    priority = priority,
                    dueDate = dueDate,
                    isUrgent = isUrgent,
                    repeatAfter = repeatAfter,
                    repeatMode = repeatMode
                ) { success ->
                    onDone(success)
                    if (success) {
                        itemToEdit = null
                    }
                }
            }
        )
    }

    itemToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { itemToDelete = null },
            title = { Text("确认删除待办") },
            text = { Text("确定要删除「${target.title}」吗？") },
            confirmButton = {
                Button(
                    onClick = {
                        itemToDelete = null
                        viewModel.deleteTask(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToDelete = null }) {
                    Text("取消")
                }
            }
        )
    }

    if (showAddDialog) {
        AddTodoDialog(
            initialDueDate = addDialogInitialDueDate,
            onDismiss = {
                showAddDialog = false
                addDialogInitialDueDate = ""
            },
            onConfirm = { title, desc, priority, dueDate, isUrgent, repeatAfter, repeatMode, onDone ->
                checkReminderPrerequisites(context, dueDate, isUrgent, scope, snackbarHostState)
                viewModel.addNewTask(
                    title = title,
                    description = desc,
                    priority = priority,
                    dueDate = dueDate,
                    isUrgent = isUrgent,
                    repeatAfter = repeatAfter,
                    repeatMode = repeatMode
                ) { success ->
                    onDone(success)
                    if (success) {
                        showAddDialog = false
                        addDialogInitialDueDate = ""
                    }
                }
            }
        )
    }

    if (showAiQuickAddSheet) {
        AiQuickAddSheet(
            state = aiQuickAddState,
            onSubmitHandsFree = { input, splitComplex ->
                viewModel.submitQuickNaturalLanguageTask(input, splitComplex = splitComplex)
                showAiQuickAddSheet = false
                viewModel.clearAiQuickAdd()
            },
            onAnalyze = { input, splitComplex ->
                viewModel.analyzeNaturalLanguage(input, splitComplex)
            },
            onUpdateDraft = { index, updated ->
                viewModel.updateAiDraft(index, updated)
            },
            onRemoveDraft = { index ->
                viewModel.removeAiDraft(index)
            },
            onUpdateFallbackText = { viewModel.updateFallbackText(it) },
            onConfirmFallbackText = { viewModel.confirmFallbackText() },
            onDismissFallbackText = { viewModel.dismissFallbackText() },
            onCommitAll = {
                val hasUrgentDraft = aiQuickAddState.drafts.any { it.isUrgent }
                val hasDueDateDraft = aiQuickAddState.drafts.any { !it.dueDate.isNullOrBlank() }
                checkReminderPrerequisites(
                    context = context,
                    dueDate = if (hasDueDateDraft) "preset" else null,
                    isUrgent = hasUrgentDraft,
                    scope = scope,
                    snackbarHostState = snackbarHostState
                )
                viewModel.commitAiDrafts { createdCount, failedCount ->
                    if (failedCount == 0) {
                        showAiQuickAddSheet = false
                        scope.launch {
                            snackbarHostState.showSnackbar("已创建 $createdCount 项待办")
                        }
                    }
                }
            },
            onDismiss = {
                showAiQuickAddSheet = false
                viewModel.clearAiQuickAdd()
            }
        )
    }

    if (showKeepAlivePromptDialog) {
        KeepAliveGuidanceDialog(
            onDismiss = {
                AutoStartHelper.setPromptedAutoStart(context, true)
                showKeepAlivePromptDialog = false
            },
            onConfirm = {
                AutoStartHelper.requestNextMissingPermission(context)
                showKeepAlivePromptDialog = false
            }
        )
    }

    if (showClearDeadLetterDialog) {
        AlertDialog(
            onDismissRequest = { showClearDeadLetterDialog = false },
            title = { Text("确认清除失败记录？", fontWeight = FontWeight.Bold) },
            text = {
                Text("当前共有 $deadLetterCount 项未同步的离线修改/创建操作。清除后这些修改将永久从本地丢弃，不再同步至云端，且不可恢复。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDeadLetterDialog = false
                        viewModel.clearDeadLetters()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认丢弃并清除", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDeadLetterDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun QuickNaturalLanguageInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenAdvancedAi: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = {
                Text(
                    text = "一句话速记待办（明天/!高/#标签）",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            leadingIcon = {
                IconButton(onClick = onOpenAdvancedAi) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "打开复杂目标拆解抽屉",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            trailingIcon = {
                IconButton(
                    onClick = onSubmit,
                    enabled = value.isNotBlank()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "立即添加",
                        tint = if (value.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun checkReminderPrerequisites(
    context: Context,
    dueDate: String?,
    isUrgent: Boolean,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState
) {
    if (!dueDate.isNullOrBlank() && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
        scope.launch {
            snackbarHostState.showSnackbar("提示：系统通知未开启，待办到期可能无法收到提醒")
        }
    }
    if (isUrgent && !AutoStartHelper.isIgnoringBatteryOptimizations(context)) {
        AutoStartHelper.requestIgnoreBatteryOptimizations(context)
    }
}

/**
 * 按任务 ID 从当前界面列表状态实时派生详情对象，避免持有过期快照引发二次翻转反向问题 (W3)
 */
internal fun resolveDetailTodo(detailTodoId: Long?, uiState: TodoUiState): TodoItem? {
    if (detailTodoId == null || uiState !is TodoUiState.Success) return null
    return uiState.todos.firstOrNull { it.id == detailTodoId }
}

/**
 * 弹窗提交单次防重入闸门，在 UI 层阻塞同帧/弱网连点并允许失败回调显式复位 (W2)
 */
internal class TodoDialogSubmitGate {
    var submitting by mutableStateOf(false)
        private set

    fun tryBegin(title: String): Boolean {
        if (submitting || title.isBlank()) return false
        submitting = true
        return true
    }

    fun finish() {
        submitting = false
    }
}

internal fun computeUpcomingSundayDateStr(now: LocalDateTime = LocalDateTime.now()): String {
    val today = now.toLocalDate()
    val cutoff = LocalTime.of(20, 0)
    val targetSunday = if (today.dayOfWeek == DayOfWeek.SUNDAY && !now.toLocalTime().isBefore(cutoff)) {
        today.with(TemporalAdjusters.next(DayOfWeek.SUNDAY))
    } else {
        today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
    }
    return targetSunday.toString()
}

internal fun resolveDialogDueDateSubmission(rawDueDate: String): Pair<String?, String?> =
    when (val parsed = DateTimeUtils.parseDeadlineInput(rawDueDate)) {
        DateTimeUtils.DeadlineParseResult.Empty -> null to null
        is DateTimeUtils.DeadlineParseResult.Valid -> parsed.utcIso to null
        is DateTimeUtils.DeadlineParseResult.Invalid -> null to parsed.reason
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoLoginGate(
    state: TodoLoginUiState,
    defaultUsername: String,
    onSubmit: (String, String, String) -> Unit
) {
    var username by rememberSaveable { mutableStateOf(defaultUsername) }
    var password by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(if (state.isAdmin) "main" else "private") }
    Scaffold(
        topBar = { TopAppBar(title = { Text("待办") }) }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("待办账号登录", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "登录后仅在本机保存待办凭据，权限限定在待办相关操作。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("账号") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (mode != "main") {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == "private",
                    onClick = { mode = "private" },
                    label = { Text("私有数据库") }
                )
                FilterChip(
                    selected = mode == "main",
                    onClick = { mode = "main" },
                    label = { Text(if (state.isAdmin) "主数据库（管理员默认）" else "主数据库（与主账号共用）") }
                )
            }
            Text(
                if (mode == "main") {
                    "主数据库与主账号共用同一套待办（同一令牌、同等操作能力），无需密码。"
                } else {
                    "私有数据库首次登录会自动创建待办账号。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = { onSubmit(username, password, mode) },
                enabled = !state.busy && username.isNotBlank() &&
                    (password.isNotBlank() || mode == "main"),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(
                        when {
                            mode == "main" -> "使用主数据库"
                            mode == "private" -> "登录 / 创建待办账号"
                            else -> "登录"
                        }
                    )
                }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
