package online.liukoushuiblog.hub.ui.memos

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import online.liukoushuiblog.hub.data.repository.MemoArchiveFilter
import online.liukoushuiblog.hub.data.repository.MemosArchiveExporter
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.widget.QuickCaptureAction
import online.liukoushuiblog.hub.widget.QuickLaunchRequest
import online.liukoushuiblog.hub.ui.blog.FullScreenImageViewer
import online.liukoushuiblog.hub.ui.memos.components.AccountInfoBottomSheet
import online.liukoushuiblog.hub.ui.memos.components.AiBlogDraftSheet
import online.liukoushuiblog.hub.ui.memos.components.AiReviewSheet
import online.liukoushuiblog.hub.ui.memos.components.ConvertToTodoDialog
import online.liukoushuiblog.hub.ui.memos.components.CreateDiaryBottomSheet
import online.liukoushuiblog.hub.ui.memos.components.DiaryMemoCard
import online.liukoushuiblog.hub.ui.memos.components.EditMemoDialog
import online.liukoushuiblog.hub.ui.memos.components.FeedbackMicroCard
import online.liukoushuiblog.hub.ui.memos.components.LocalModeBanner
import online.liukoushuiblog.hub.ui.memos.components.MemoHeatmapSheet
import online.liukoushuiblog.hub.ui.memos.components.MemoOnThisDayCard
import online.liukoushuiblog.hub.ui.memos.components.MemoPhotoGalleryView
import online.liukoushuiblog.hub.ui.memos.components.MemosAuthDialog
import online.liukoushuiblog.hub.ui.memos.components.SessionExpiredBanner
import online.liukoushuiblog.hub.ui.memos.components.formatCompactDateHeader
import online.liukoushuiblog.hub.ui.memos.components.formatCompactWeather
import online.liukoushuiblog.hub.ui.memos.components.isFeedbackMemo
import online.liukoushuiblog.hub.ui.memos.components.resolveMemoHeaderExpandedState
import online.liukoushuiblog.hub.ui.memos.components.resolveOnThisDayOrRandom

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemosScreen(
    viewModel: MemosViewModel,
    onSearchClick: () -> Unit = {},
    onConsoleClick: (String) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    launchActionRequest: QuickLaunchRequest? = null,
    onLaunchActionConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val uiState by viewModel.uiState.collectAsState()
    val aiReviewState by viewModel.aiReviewState.collectAsState()
    val aiBlogDraftState by viewModel.aiBlogDraftState.collectAsState()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val scrollThresholdPx = remember(density) {
        with(density) { 100.dp.roundToPx() }
    }
    val showScrollToTop by remember(scrollThresholdPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > scrollThresholdPx
        }
    }
    val fabBottomPadding by animateDpAsState(
        targetValue = if (showScrollToTop || uiState.selectedDate != null) 148.dp else 96.dp,
        label = "fabBottomPadding"
    )
    val collapseMinOffsetPx = remember(density) { with(density) { 20.dp.roundToPx() } }
    val hysteresisPx = remember(density) { with(density) { 8.dp.roundToPx() } }
    var isHeaderControlsExpanded by rememberSaveable { mutableStateOf(true) }
    var isMemoryDismissed by rememberSaveable { mutableStateOf(false) }

    var showCreateSheet by remember { mutableStateOf(false) }
    var showAuthDialog by remember { mutableStateOf(false) }
    var showAccountSheet by remember { mutableStateOf(false) }
    var showHeatmapSheet by rememberSaveable { mutableStateOf(false) }
    var showAiReviewSheet by rememberSaveable { mutableStateOf(false) }
    var showBlogDraftSheet by rememberSaveable { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var pendingExportFilter by remember { mutableStateOf(MemoArchiveFilter()) }
    var isExportingArchive by remember { mutableStateOf(false) }
    var showTopMenu by remember { mutableStateOf(false) }

    val archiveExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            isExportingArchive = true
            viewModel.exportArchiveToUri(context, uri, pendingExportFilter) { res ->
                isExportingArchive = false
                res.onSuccess { summary ->
                    val skippedHint = if (summary.skippedAssetCount > 0) "（跳过 ${summary.skippedAssetCount} 张不可达图）" else ""
                    Toast.makeText(
                        context,
                        "归档导出完成：${summary.exportedMemoCount} 篇日记，${summary.exportedAssetCount} 张原图$skippedHint",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "归档导出失败: ${err.localizedMessage ?: "未知错误"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    var isGalleryView by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(launchActionRequest?.requestSeq) {
        if (launchActionRequest?.action == QuickCaptureAction.CREATE_MEMO) {
            isGalleryView = false
            showCreateSheet = true
            onLaunchActionConsumed()
        }
    }
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedMemoNames by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet()) }
    var memorySeed by rememberSaveable { mutableIntStateOf(0) }

    var activeViewerImage by remember { mutableStateOf<String?>(null) }
    var activeViewerImages by remember { mutableStateOf<List<String>>(emptyList()) }
    var activeViewerIndex by remember { mutableIntStateOf(0) }
    var memoToDelete by remember { mutableStateOf<String?>(null) }
    var memoToEdit by remember { mutableStateOf<MemoDto?>(null) }
    var memoToConvert by remember { mutableStateOf<MemoDto?>(null) }

    val memoryHighlight = remember(uiState.allDiaryMemos, memorySeed) {
        resolveOnThisDayOrRandom(uiState.allDiaryMemos, randomIndexSeed = memorySeed)
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            viewModel.onLocationPermissionGranted()
            Toast.makeText(context, "已获取手机端定位，正在识别当地天气与气温...", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "未获取定位权限，将根据网络 IP 识别天气", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { error ->
            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            viewModel.clearError()
        }
    }

    val topMemoId = uiState.memos.firstOrNull()?.name
    LaunchedEffect(topMemoId) {
        if (topMemoId != null && listState.firstVisibleItemIndex <= 1 && uiState.selectedDate == null) {
            listState.animateScrollToItem(0)
        }
    }

    LaunchedEffect(listState, collapseMinOffsetPx, hysteresisPx) {
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        var accumulatedDelta = 0
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collect { (index, offset) ->
            val stepDelta = when {
                index == lastIndex -> offset - lastOffset
                index > lastIndex -> hysteresisPx + 1
                else -> -(hysteresisPx + 1)
            }
            if ((stepDelta > 0 && accumulatedDelta < 0) || (stepDelta < 0 && accumulatedDelta > 0)) {
                accumulatedDelta = 0
            }
            accumulatedDelta += stepDelta
            lastIndex = index
            lastOffset = offset

            val nextExpanded = resolveMemoHeaderExpandedState(
                currentExpanded = isHeaderControlsExpanded,
                firstVisibleItemIndex = index,
                firstVisibleItemScrollOffsetPx = offset,
                accumulatedDeltaPx = accumulatedDelta,
                collapseMinOffsetPx = collapseMinOffsetPx,
                hysteresisPx = hysteresisPx
            )
            if (nextExpanded != isHeaderControlsExpanded) {
                isHeaderControlsExpanded = nextExpanded
                accumulatedDelta = 0
            }
        }
    }

    Scaffold(
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                isSelectionMode = false
                                selectedMemoNames = emptySet()
                            }
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "退出多选")
                        }
                    },
                    title = {
                        Text(
                            text = "已选 ${selectedMemoNames.size} 篇",
                            fontWeight = FontWeight.Bold
                        )
                    },
                    actions = {
                        if (selectedMemoNames.isNotEmpty()) {
                            TextButton(onClick = { selectedMemoNames = emptySet() }) {
                                Text("清空")
                            }
                        }
                    }
                )
            } else {
                // 全宽紧缩顶栏：第一行标题+动作按钮（42dp），第二行全宽单行展示完整日期与天气（~20dp）
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 42.dp)
                                .padding(start = 16.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "随手日记",
                                fontSize = 19.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = onSearchClick,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "全局搜索",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onSettingsClick,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "设置与治理",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                if (uiState.isCloudLoggedIn) {
                                    Surface(
                                        onClick = { showAccountSheet = true },
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.padding(end = 2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.CloudDone,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = uiState.currentUsername ?: "已登录",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 90.dp)
                                            )
                                        }
                                    }
                                } else {
                                    Surface(
                                        onClick = { showAuthDialog = true },
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f),
                                        modifier = Modifier.padding(end = 2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.CloudQueue,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "登录/注册",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                        }
                                    }
                                }
                                Box {
                                    IconButton(
                                        onClick = { showTopMenu = true },
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = "更多功能",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showTopMenu,
                                        onDismissRequest = { showTopMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("日历热力图") },
                                            leadingIcon = { Icon(Icons.Default.CalendarMonth, contentDescription = null) },
                                            onClick = {
                                                showTopMenu = false
                                                showHeatmapSheet = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("AI 周报 / 月报复盘") },
                                            leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                            onClick = {
                                                showTopMenu = false
                                                showAiReviewSheet = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("多选日记生成博客草稿") },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Article, contentDescription = null) },
                                            onClick = {
                                                showTopMenu = false
                                                isGalleryView = false
                                                isSelectionMode = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("导出离线归档包 (.zip)") },
                                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                            onClick = {
                                                showTopMenu = false
                                                showExportDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("刷新日记") },
                                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                                            onClick = {
                                                showTopMenu = false
                                                viewModel.refresh()
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        val headerMetaText = remember(uiState.todayDate, uiState.currentWeather) {
                            listOf(
                                formatCompactDateHeader(uiState.todayDate),
                                formatCompactWeather(uiState.currentWeather)
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                        }
                        if (headerMetaText.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = headerMetaText,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable(enabled = !uiState.isFetchingWeather) {
                                            if (!uiState.hasLocationPermission) {
                                                locationPermissionLauncher.launch(
                                                    arrayOf(
                                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                                    )
                                                )
                                            } else {
                                                viewModel.loadRealtimeWeather()
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (uiState.isFetchingWeather) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(11.dp),
                                            strokeWidth = 1.5.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (uiState.hasLocationPermission) {
                                                Icons.Default.Refresh
                                            } else {
                                                Icons.Default.MyLocation
                                            },
                                            contentDescription = if (uiState.hasLocationPermission) "刷新天气" else "获取定位天气",
                                            modifier = Modifier.size(13.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (isSelectionMode) {
                ExtendedFloatingActionButton(
                    onClick = {
                        val selectedMemos = uiState.allDiaryMemos.filter { it.name in selectedMemoNames }
                        if (selectedMemos.isEmpty()) {
                            Toast.makeText(context, "请先选择至少 1 条日记", Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.generateBlogDraftFromMemos(selectedMemos)
                            showBlogDraftSheet = true
                        }
                    },
                    icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                    text = { Text("生成博客草稿 (${selectedMemoNames.size})") }
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AnimatedVisibility(
                        visible = showScrollToTop && !isGalleryView,
                        enter = fadeIn() + scaleIn(),
                        exit = fadeOut() + scaleOut()
                    ) {
                        SmallFloatingActionButton(
                            onClick = {
                                coroutineScope.launch {
                                    if (listState.firstVisibleItemIndex > 30) {
                                        listState.scrollToItem(0)
                                    } else {
                                        listState.animateScrollToItem(0)
                                    }
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowUp,
                                contentDescription = "回到顶部"
                            )
                        }
                    }
                    ExtendedFloatingActionButton(
                        onClick = { showCreateSheet = true },
                        icon = { Icon(Icons.Default.Edit, contentDescription = "写日记") },
                        text = { Text("写日记") }
                    )
                }
            }
        }
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = uiState.isLoading,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (uiState.isSessionExpired) {
                    SessionExpiredBanner(onLoginClick = { showAuthDialog = true })
                } else if (!uiState.isCloudLoggedIn) {
                    LocalModeBanner(onLoginClick = { showAuthDialog = true })
                }

                // 折叠联动头部控制区：单行视图工具条（32dp） + 瘦身标签栏（30dp）
                AnimatedVisibility(
                    visible = isHeaderControlsExpanded || isGalleryView || uiState.selectedDate != null,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // 第 2 步：超紧凑分段视图控制 + 热力图 / AI 复盘快捷开关（总高 ~32dp）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    CompactSegmentButton(
                                        label = "时间流",
                                        icon = Icons.AutoMirrored.Filled.MenuBook,
                                        selected = !isGalleryView,
                                        onClick = { isGalleryView = false }
                                    )
                                    CompactSegmentButton(
                                        label = "照片墙",
                                        icon = Icons.Default.PhotoLibrary,
                                        selected = isGalleryView,
                                        onClick = {
                                            isGalleryView = true
                                            isSelectionMode = false
                                            selectedMemoNames = emptySet()
                                        }
                                    )
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val hasActiveDate = uiState.selectedDate != null
                                Surface(
                                    onClick = { showHeatmapSheet = true },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (hasActiveDate) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CalendarMonth,
                                            contentDescription = "日历热力图",
                                            modifier = Modifier.size(13.dp),
                                            tint = if (hasActiveDate) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = uiState.selectedDate?.toString()?.substring(5) ?: "热力图",
                                            fontSize = 12.sp,
                                            fontWeight = if (hasActiveDate) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (hasActiveDate) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                        if (hasActiveDate) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "清除日期",
                                                modifier = Modifier
                                                    .size(13.dp)
                                                    .clickable { viewModel.selectDate(null) },
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }

                                Surface(
                                    onClick = { showAiReviewSheet = true },
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "AI 复盘",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }

                                // 2026-12-18 用户要求：日记页「不显示公开内容」开关
                                Surface(
                                    onClick = { viewModel.toggleHidePublicContent() },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (uiState.hidePublicContent) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = if (uiState.hidePublicContent) "已隐藏公开" else "隐藏公开",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (uiState.hidePublicContent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        // 无边框瘦身标签筛选单行（高度 ~28dp，浅底填充，py=4dp px=10dp）
                        if (!isGalleryView && uiState.allTags.isNotEmpty()) {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                item {
                                    CompactTagPill(
                                        label = "全部 (${uiState.memos.size})",
                                        selected = uiState.selectedTag == null,
                                        onClick = { viewModel.selectTag(null) }
                                    )
                                }
                                items(uiState.allTags) { tag ->
                                    CompactTagPill(
                                        label = "#$tag",
                                        selected = uiState.selectedTag == tag,
                                        onClick = { viewModel.selectTag(tag) }
                                    )
                                }
                            }
                        }
                    }
                }

                if (isGalleryView) {
                    MemoPhotoGalleryView(
                        memos = uiState.allDiaryMemos,
                        memosBaseUrl = uiState.memosBaseUrl,
                        bottomPadding = fabBottomPadding,
                        onImageClick = { url, allImages, index ->
                            activeViewerImage = url
                            activeViewerImages = allImages
                            activeViewerIndex = index
                        },
                        onJumpToMemoDate = { date ->
                            viewModel.selectTag(null)
                            viewModel.selectDate(date)
                            isGalleryView = false
                        },
                        onQuickAddPhoto = { showCreateSheet = true }
                    )
                } else if (uiState.memos.isEmpty() && !uiState.isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = when {
                                    uiState.selectedDate != null -> "${uiState.selectedDate} 暂无日记记录"
                                    uiState.selectedTag != null -> "该标签下暂无小日记"
                                    else -> "写下今天的第一篇小日记"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            if (uiState.selectedDate != null || uiState.selectedTag != null) {
                                TextButton(onClick = { viewModel.clearFilters() }) {
                                    Text("清除筛选条件")
                                }
                            } else {
                                Text(
                                    text = "系统将按手机实时定位自动生成当天日期与天气，记录每一天美好瞬间",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = fabBottomPadding),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (memoryHighlight != null &&
                            !isMemoryDismissed &&
                            uiState.selectedDate == null &&
                            uiState.selectedTag == null &&
                            !isSelectionMode
                        ) {
                            item(key = "memo_memory_highlight") {
                                MemoOnThisDayCard(
                                    highlight = memoryHighlight,
                                    onViewDate = { targetDate -> viewModel.selectDate(targetDate) },
                                    onShuffleNext = { memorySeed += 1 },
                                    onDismiss = { isMemoryDismissed = true }
                                )
                            }
                        }

                        items(
                            items = uiState.memos,
                            key = { it.name }
                        ) { memo ->
                            if (isFeedbackMemo(memo)) {
                                FeedbackMicroCard(
                                    memo = memo,
                                    onDelete = { memoToDelete = memo.name },
                                    onConvertToTodo = { memoToConvert = memo },
                                    onTagClick = { tag -> viewModel.selectTag(tag) }
                                )
                            } else {
                                val selected = memo.name in selectedMemoNames
                                DiaryMemoCard(
                                    memo = memo,
                                    memosBaseUrl = uiState.memosBaseUrl,
                                    currentUserId = uiState.currentUserId,
                                    currentUsername = uiState.currentUsername,
                                    currentUserRole = uiState.currentUserRole,
                                    isSelectionMode = isSelectionMode,
                                    isSelected = selected,
                                    onToggleSelect = {
                                        selectedMemoNames = if (selected) {
                                            selectedMemoNames - memo.name
                                        } else {
                                            if (selectedMemoNames.size >= 10) {
                                                Toast.makeText(context, "单次最多选取 10 条日记", Toast.LENGTH_SHORT).show()
                                                selectedMemoNames
                                            } else {
                                                selectedMemoNames + memo.name
                                            }
                                        }
                                    },
                                    onLongClick = {
                                        if (!isSelectionMode) {
                                            isSelectionMode = true
                                            selectedMemoNames = setOf(memo.name)
                                        }
                                    },
                                    onEdit = { memoToEdit = memo },
                                    onDelete = { memoToDelete = memo.name },
                                    onConvertToTodo = { memoToConvert = memo },
                                    onTagClick = { tag -> viewModel.selectTag(tag) },
                                    onImageClick = { url, allImages, index ->
                                        activeViewerImage = url
                                        activeViewerImages = allImages
                                        activeViewerIndex = index
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHeatmapSheet) {
        MemoHeatmapSheet(
            memos = uiState.allDiaryMemos,
            selectedDate = uiState.selectedDate,
            onSelectDate = { date ->
                isGalleryView = false
                viewModel.selectDate(date)
            },
            onDismiss = { showHeatmapSheet = false }
        )
    }

    if (showAiReviewSheet) {
        AiReviewSheet(
            state = aiReviewState,
            onGenerate = { periodDays ->
                viewModel.generatePeriodicReview(periodDays)
            },
            onSaveToMemo = { markdown, periodDays ->
                viewModel.saveReviewAsMemo(markdown, periodDays) {
                    showAiReviewSheet = false
                    viewModel.clearReviewState()
                    Toast.makeText(context, "复盘报告已存为日记", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = {
                showAiReviewSheet = false
            }
        )
    }

    if (showBlogDraftSheet) {
        AiBlogDraftSheet(
            state = aiBlogDraftState,
            selectedCount = selectedMemoNames.size,
            onUpdateDraft = { updated -> viewModel.updateBlogDraft(updated) },
            onPushDraft = {
                viewModel.pushBlogDraftToHalo {
                    Toast.makeText(context, "草稿已推送到 博客草稿箱", Toast.LENGTH_SHORT).show()
                }
            },
            onOpenHaloConsole = {
                showBlogDraftSheet = false
                isSelectionMode = false
                selectedMemoNames = emptySet()
                viewModel.clearBlogDraftState()
                onConsoleClick("/admin")
            },
            onDismiss = {
                val pushed = aiBlogDraftState.pushedPostTitle != null
                showBlogDraftSheet = false
                viewModel.clearBlogDraftState()
                if (pushed) {
                    isSelectionMode = false
                    selectedMemoNames = emptySet()
                }
            }
        )
    }

    memoToConvert?.let { target ->
        ConvertToTodoDialog(
            memo = target,
            viewModel = viewModel,
            onDismiss = { memoToConvert = null },
            onConfirm = { title, priority, dueDate, draftDescription ->
                viewModel.convertMemoToTodo(
                    memo = target,
                    title = title,
                    priority = priority,
                    dueDate = dueDate,
                    draftDescription = draftDescription,
                    onSuccess = {
                        memoToConvert = null
                        Toast.makeText(context, "已成功派生为 待办任务", Toast.LENGTH_SHORT).show()
                    },
                    onError = { error ->
                        Toast.makeText(context, "派生待办失败: $error", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        )
    }

    memoToEdit?.let { target ->
        val (draftContent, draftVisibility) = viewModel.getEditDraft(target)
        EditMemoDialog(
            memo = target,
            initialContent = draftContent,
            initialVisibility = draftVisibility,
            onDismiss = { memoToEdit = null },
            onConfirm = { newContent, newVisibility ->
                viewModel.updateMemo(
                    memo = target,
                    newContent = newContent,
                    newVisibility = newVisibility,
                    onSuccess = { memoToEdit = null },
                    onFailure = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                )
            }
        )
    }

    memoToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { memoToDelete = null },
            title = { Text("确认删除日记") },
            text = { Text("确定要删除这条日记便签吗？此操作无法撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        memoToDelete = null
                        viewModel.deleteMemo(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { memoToDelete = null }) {
                    Text("取消")
                }
            }
        )
    }

    activeViewerImage?.let { initialImage ->
        FullScreenImageViewer(
            initialImageUrl = initialImage,
            allImages = activeViewerImages,
            initialIndex = activeViewerIndex,
            onDismiss = { activeViewerImage = null }
        )
    }

    if (showCreateSheet) {
        CreateDiaryBottomSheet(
            todayDate = uiState.todayDate,
            initialWeather = uiState.currentWeather,
            isFetchingWeather = uiState.isFetchingWeather,
            hasLocationPermission = uiState.hasLocationPermission,
            allDiaryMemos = uiState.allDiaryMemos,
            isCloudLoggedIn = uiState.isCloudLoggedIn,
            onRequireLogin = {
                showCreateSheet = false
                showAuthDialog = true
            },
            isUploading = uiState.isUploadingImage || uiState.uploadProgressText != null,
            uploadProgressText = uiState.uploadProgressText,
            onRequestLocationPermission = {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            },
            onRefreshWeather = { viewModel.loadRealtimeWeather() },
            onDismiss = { showCreateSheet = false },
            onSubmit = { content, selectedUris, includeDateWeather, weather, visibility ->
                viewModel.createDiary(
                    context = context,
                    thought = content,
                    imageUris = selectedUris,
                    includeDateAndWeather = includeDateWeather,
                    customWeather = weather,
                    visibility = visibility
                ) {
                    showCreateSheet = false
                    Toast.makeText(context, "小日记已保存！", Toast.LENGTH_SHORT).show()
                    coroutineScope.launch {
                        listState.scrollToItem(0)
                    }
                }
            }
        )
    }

    if (showAuthDialog) {
        MemosAuthDialog(
            onDismiss = { showAuthDialog = false },
            onLogin = { u, p ->
                viewModel.login(
                    username = u,
                    password = p,
                    onSuccess = {
                        showAuthDialog = false
                        Toast.makeText(context, "登录成功！已加载独立云端日记", Toast.LENGTH_SHORT).show()
                    },
                    onError = { err ->
                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    }
                )
            },
            onRegister = { u, p ->
                viewModel.register(
                    username = u,
                    password = p,
                    onSuccess = {
                        showAuthDialog = false
                        Toast.makeText(context, "注册成功！已开启独立专属云端空间", Toast.LENGTH_SHORT).show()
                    },
                    onError = { err ->
                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                    }
                )
            },
            isLoading = uiState.isLoading
        )
    }

    if (showAccountSheet) {
        AccountInfoBottomSheet(
            username = uiState.currentUsername,
            baseUrl = uiState.memosBaseUrl,
            onDismiss = { showAccountSheet = false },
            onSwitchAccount = {
                showAccountSheet = false
                showAuthDialog = true
            },
            onLogout = {
                showAccountSheet = false
                viewModel.logout {
                    Toast.makeText(context, "已退出登录，当前切换至本地私密模式", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    if (showExportDialog) {
        ExportMemosArchiveDialog(
            allMemos = uiState.allDiaryMemos,
            allTags = uiState.allTags,
            isExporting = isExportingArchive,
            onDismiss = { if (!isExportingArchive) showExportDialog = false },
            onConfirmExport = { filter ->
                pendingExportFilter = filter
                showExportDialog = false
                val suffixParts = buildList {
                    filter.year?.let { add(it.toString()) }
                    filter.tag?.let { add(it) }
                }.joinToString("_").ifBlank { "all" }
                val todayStr = java.time.LocalDate.now().toString()
                archiveExportLauncher.launch("LiuKoushui_日记_${suffixParts}_$todayStr.zip")
            }
        )
    }

    if (isExportingArchive) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在打包离线归档") },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Text("正在生成 Markdown 与原始配图 ZIP 压缩包...", style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {}
        )
    }
}

@Composable
private fun ExportMemosArchiveDialog(
    allMemos: List<MemoDto>,
    allTags: List<String>,
    isExporting: Boolean,
    onDismiss: () -> Unit,
    onConfirmExport: (MemoArchiveFilter) -> Unit
) {
    val years = remember(allMemos) { MemosArchiveExporter.extractAvailableYears(allMemos) }
    var selectedYear by remember { mutableStateOf<Int?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    val previewCount = remember(allMemos, selectedYear, selectedTag) {
        MemosArchiveExporter.filterMemosForArchive(
            allMemos,
            MemoArchiveFilter(year = selectedYear, tag = selectedTag)
        ).size
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出日记离线归档包 (.zip)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "导出内容包含标准化 Markdown 文档、本地/云端原始配图（assets/）与目录索引 INDEX.md，完全脱离 App 可直接阅读。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (years.isNotEmpty()) {
                    Text("按年份筛选：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = selectedYear == null,
                                onClick = { selectedYear = null },
                                label = { Text("全部年份", fontSize = 12.sp) }
                            )
                        }
                        items(years) { year ->
                            FilterChip(
                                selected = selectedYear == year,
                                onClick = { selectedYear = year },
                                label = { Text("${year}年", fontSize = 12.sp) }
                            )
                        }
                    }
                }

                if (allTags.isNotEmpty()) {
                    Text("按标签筛选：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = selectedTag == null,
                                onClick = { selectedTag = null },
                                label = { Text("全部标签", fontSize = 12.sp) }
                            )
                        }
                        items(allTags) { tag ->
                            FilterChip(
                                selected = selectedTag == tag,
                                onClick = { selectedTag = tag },
                                label = { Text("#$tag", fontSize = 12.sp) }
                            )
                        }
                    }
                }

                Text(
                    text = "预计导出：$previewCount 篇日记",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmExport(MemoArchiveFilter(year = selectedYear, tag = selectedTag)) },
                enabled = !isExporting && previewCount > 0
            ) {
                Text("选择保存位置并导出")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isExporting) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun CompactSegmentButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        shadowElevation = if (selected) 1.dp else 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CompactTagPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
        }
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
