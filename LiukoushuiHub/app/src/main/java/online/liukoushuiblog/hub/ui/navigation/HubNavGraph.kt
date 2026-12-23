package online.liukoushuiblog.hub.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.core.util.DeeplinkDispatcher
import online.liukoushuiblog.hub.ui.assistant.AssistantScreen
import online.liukoushuiblog.hub.ui.assistant.AssistantViewModel
import online.liukoushuiblog.hub.ui.blog.BlogListScreen
import online.liukoushuiblog.hub.ui.blog.BlogViewModel
import online.liukoushuiblog.hub.ui.blog.HaloConsoleScreen
import online.liukoushuiblog.hub.ui.blog.PostDetailScreen
import online.liukoushuiblog.hub.ui.home.HomeScreen
import online.liukoushuiblog.hub.ui.home.HomeViewModel
import online.liukoushuiblog.hub.ui.memos.MemosScreen
import online.liukoushuiblog.hub.ui.memos.MemosViewModel
import online.liukoushuiblog.hub.ui.notice.NoticeAdminScreen
import online.liukoushuiblog.hub.ui.notice.NoticeDialog
import online.liukoushuiblog.hub.ui.notice.NoticeViewModel
import online.liukoushuiblog.hub.ui.ops.OpsDashboardScreen
import online.liukoushuiblog.hub.ui.ops.OpsDashboardViewModel
import online.liukoushuiblog.hub.ui.search.UnifiedSearchScreen
import online.liukoushuiblog.hub.ui.search.UnifiedSearchViewModel
import online.liukoushuiblog.hub.ui.settings.AuditLogScreen
import online.liukoushuiblog.hub.ui.settings.AuditLogViewModel
import online.liukoushuiblog.hub.ui.settings.MemoryManagerScreen
import online.liukoushuiblog.hub.ui.settings.MemoryManagerViewModel
import online.liukoushuiblog.hub.ui.settings.NotificationsScreen
import online.liukoushuiblog.hub.ui.settings.NotificationsViewModel
import online.liukoushuiblog.hub.ui.settings.SettingsScreen
import online.liukoushuiblog.hub.ui.settings.SettingsViewModel
import online.liukoushuiblog.hub.ui.settings.ToolPermissionsScreen
import online.liukoushuiblog.hub.ui.settings.ToolPermissionsViewModel
import online.liukoushuiblog.hub.ui.timetable.TimetableScreen
import online.liukoushuiblog.hub.ui.timetable.TimetableViewModel
import online.liukoushuiblog.hub.ui.todo.TodoDashboardScreen
import online.liukoushuiblog.hub.ui.todo.TodoViewModel
import online.liukoushuiblog.hub.widget.QuickLaunchRequest

@Composable
fun HubApp(
    initialTab: Int? = null,
    quickLaunchRequest: QuickLaunchRequest? = null,
    onQuickLaunchConsumed: () -> Unit = {},
    privacyLockManager: PrivacyLockManager? = null
) {
    val navController = rememberNavController()
    val noticeViewModel: NoticeViewModel = hiltViewModel()
    val activeNotice by noticeViewModel.activeNotice.collectAsState()
    val context = LocalContext.current
    var externalTabSelection by remember(initialTab) { mutableStateOf<Int?>(initialTab) }
    var assistantPrefillPrompt by remember { mutableStateOf<String?>(null) }

    val safePopBackStack: () -> Unit = {
        if (
            navController.previousBackStackEntry != null &&
            navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
        ) {
            navController.popBackStack()
        }
    }

    val switchToMainTab: (Int) -> Unit = { tabIndex ->
        externalTabSelection = tabIndex
        if (navController.currentDestination?.route != "main_pager") {
            navController.popBackStack("main_pager", inclusive = false)
        }
    }

    val openHubRoute: (String) -> Unit = { rawRoute ->
        DeeplinkDispatcher.dispatch(
            context = context,
            navController = navController,
            actionUrl = rawRoute,
            onSelectTab = switchToMainTab,
            onOpenAssistantPrompt = { prompt ->
                assistantPrefillPrompt = prompt
            }
        )
    }

    LaunchedEffect(quickLaunchRequest?.requestSeq) {
        quickLaunchRequest?.let { req ->
            switchToMainTab(req.action.tabIndex)
        }
    }

    // 全局前台恢复与冷启动生命周期监听：自动拉取最新公告
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                noticeViewModel.checkNoticeOnAppForeground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    NavHost(
        navController = navController,
        startDestination = "main_pager"
    ) {
        composable("main_pager") {
            MainTabsPagerScreen(
                externalTabSelection = externalTabSelection,
                onTabSelected = { externalTabSelection = null },
                assistantPrefillPrompt = assistantPrefillPrompt,
                onAssistantPromptConsumed = { assistantPrefillPrompt = null },
                onOpenAssistantWithPrompt = { prompt ->
                    assistantPrefillPrompt = prompt
                    externalTabSelection = 2
                },
                quickLaunchRequest = quickLaunchRequest,
                onQuickLaunchConsumed = onQuickLaunchConsumed,
                privacyLockManager = privacyLockManager,
                onPostClick = { url, title ->
                    navController.navigate(Screen.PostDetail.createRoute(url, title))
                },
                onConsoleClick = { path ->
                    navController.navigate(Screen.HaloConsole.createRoute(path))
                },
                onNavigateToSettings = {
                    navController.navigate(Screen.Settings.route)
                },
                onNavigateToTimetable = {
                    navController.navigate(Screen.Timetable.route)
                },
                onNavigateToNotifications = {
                    navController.navigate(Screen.Notifications.route)
                },
                onNavigateToSearch = {
                    navController.navigate(Screen.UnifiedSearch.route)
                },
                onNavigateRoute = openHubRoute
            )
        }

        composable(Screen.Settings.route) {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            SettingsScreen(
                viewModel = settingsViewModel,
                onBackClick = safePopBackStack,
                onConsoleClick = { navController.navigate(Screen.HaloConsole.createRoute("/admin")) },
                onNavigateToOps = { navController.navigate(Screen.OpsDashboard.route) },
                onNavigateToSearch = { navController.navigate(Screen.UnifiedSearch.route) },
                onNavigateToNotice = { navController.navigate(Screen.NoticeAdmin.route) },
                onNavigateToFeedback = { navController.navigate(Screen.Feedback.route) },
                onNavigateToAuditLog = { navController.navigate(Screen.AuditLog.route) },
                onNavigateToToolPermissions = { navController.navigate(Screen.ToolPermissions.route) },
                onNavigateToMemoryManager = { navController.navigate(Screen.MemoryManager.route) }
            )
        }

        composable(Screen.Timetable.route) {
            val timetableViewModel: TimetableViewModel = hiltViewModel()
            TimetableScreen(
                viewModel = timetableViewModel,
                onBackClick = safePopBackStack
            )
        }

        composable(Screen.Notifications.route) {
            val notificationsViewModel: NotificationsViewModel = hiltViewModel()
            NotificationsScreen(
                viewModel = notificationsViewModel,
                onBackClick = safePopBackStack,
                onOpenRoute = openHubRoute
            )
        }

        composable(Screen.AuditLog.route) {
            val auditViewModel: AuditLogViewModel = hiltViewModel()
            AuditLogScreen(
                viewModel = auditViewModel,
                onBackClick = safePopBackStack
            )
        }

        composable(Screen.ToolPermissions.route) {
            val toolPermViewModel: ToolPermissionsViewModel = hiltViewModel()
            ToolPermissionsScreen(
                viewModel = toolPermViewModel,
                onBackClick = safePopBackStack
            )
        }

        composable(Screen.MemoryManager.route) {
            val memoryViewModel: MemoryManagerViewModel = hiltViewModel()
            MemoryManagerScreen(
                viewModel = memoryViewModel,
                onBackClick = safePopBackStack
            )
        }

        composable(
            route = Screen.PostDetail.route,
            arguments = listOf(
                navArgument("url") { type = NavType.StringType; defaultValue = "" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val url = backStackEntry.arguments?.getString("url").orEmpty()
            val title = backStackEntry.arguments?.getString("title").orEmpty()
            PostDetailScreen(
                url = url,
                title = title,
                onBackClick = safePopBackStack,
                onEditClick = {
                    navController.navigate(Screen.HaloConsole.createRoute("/admin"))
                }
            )
        }

        composable(
            route = Screen.HaloConsole.route,
            arguments = listOf(
                navArgument("initialPath") { type = NavType.StringType; defaultValue = "/admin" }
            )
        ) { backStackEntry ->
            val initialPath = backStackEntry.arguments?.getString("initialPath").orEmpty().ifBlank { "/admin" }
            HaloConsoleScreen(
                initialPath = initialPath,
                onBackClick = safePopBackStack
            )
        }

        composable(Screen.OpsDashboard.route) {
            val opsViewModel: OpsDashboardViewModel = hiltViewModel()
            OpsDashboardScreen(
                viewModel = opsViewModel,
                onBackClick = safePopBackStack
            )
        }

        composable(Screen.UnifiedSearch.route) {
            val searchViewModel: UnifiedSearchViewModel = hiltViewModel()
            UnifiedSearchScreen(
                viewModel = searchViewModel,
                onBackClick = safePopBackStack,
                onNavigateToTab = switchToMainTab,
                onPostClick = { url, title ->
                    val currentBlogBase = online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedBlogBaseUrl() ?: AppConfig.DEFAULT_BLOG_BASE_URL
                    val fullUrl = if (url.isNotBlank()) {
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            url
                        } else {
                            val base = currentBlogBase.removeSuffix("/")
                            val path = if (url.startsWith("/")) url else "/$url"
                            "$base$path"
                        }
                    } else {
                        currentBlogBase
                    }
                    navController.navigate(Screen.PostDetail.createRoute(fullUrl, title))
                }
            )
        }

        composable(Screen.NoticeAdmin.route) {
            NoticeAdminScreen(onBackClick = safePopBackStack)
        }

        composable(Screen.Feedback.route) {
            val feedbackViewModel: online.liukoushuiblog.hub.ui.feedback.FeedbackViewModel = hiltViewModel()
            online.liukoushuiblog.hub.ui.feedback.FeedbackScreen(
                viewModel = feedbackViewModel,
                onBackClick = safePopBackStack
            )
        }
    }

    // 全局通告模态弹窗挂载点（顶层悬浮，支持 Markdown、插图、内部 Tab 导流与外部跳转）
    activeNotice?.let { notice ->
        NoticeDialog(
            notice = notice,
            onActionClick = { action ->
                noticeViewModel.handleAction(
                    context = context,
                    navController = navController,
                    action = action,
                    onSelectTab = switchToMainTab
                )
            },
            onDismissRequest = {
                noticeViewModel.dismissNotice()
            }
        )
    }
}

/**
 * 5 个固定底部一级 Tab 的平滑横向滑动分页器容器：
 * 顺序：0.首页 | 1.Vikunja | 2.AI助手（中央凸起主入口） | 3.VanBlog | 4.日记
 */
@Composable
private fun MainTabsPagerScreen(
    externalTabSelection: Int? = null,
    onTabSelected: () -> Unit = {},
    assistantPrefillPrompt: String? = null,
    onAssistantPromptConsumed: () -> Unit = {},
    onOpenAssistantWithPrompt: (String) -> Unit = {},
    quickLaunchRequest: QuickLaunchRequest? = null,
    onQuickLaunchConsumed: () -> Unit = {},
    privacyLockManager: PrivacyLockManager? = null,
    onPostClick: (url: String, title: String) -> Unit,
    onConsoleClick: (path: String) -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToTimetable: () -> Unit = {},
    onNavigateToNotifications: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateRoute: (String) -> Unit = {}
) {
    val tabs = listOf(Screen.Home, Screen.Todo, Screen.Assistant, Screen.Blog, Screen.Memos)
    val pagerState = rememberPagerState(initialPage = 0) { tabs.size }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(externalTabSelection) {
        externalTabSelection?.let { tabIndex ->
            if (tabIndex in tabs.indices && pagerState.currentPage != tabIndex) {
                pagerState.animateScrollToPage(tabIndex)
            }
            onTabSelected()
        }
    }

    // 若当前不在第一页（首页），按下系统返回键时平滑退回到首页
    BackHandler(enabled = pagerState.currentPage != 0) {
        coroutineScope.launch {
            pagerState.animateScrollToPage(0)
        }
    }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        bottomBar = {
            HubCurvedBottomBar(
                tabs = tabs,
                selectedIndex = pagerState.currentPage,
                onSelectIndex = { index ->
                    if (pagerState.currentPage != index) {
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(index)
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
        ) { page ->
            when (page) {
                0 -> {
                    val homeViewModel: HomeViewModel = hiltViewModel()
                    HomeScreen(
                        viewModel = homeViewModel,
                        onOpenTimetable = onNavigateToTimetable,
                        onOpenNotifications = onNavigateToNotifications,
                        onOpenSettings = onNavigateToSettings,
                        onOpenAssistantWithPrompt = onOpenAssistantWithPrompt,
                        onNavigateRoute = onNavigateRoute
                    )
                }
                1 -> {
                    val todoViewModel: TodoViewModel = hiltViewModel()
                    TodoDashboardScreen(
                        viewModel = todoViewModel,
                        onSearchClick = onNavigateToSearch,
                        onSettingsClick = onNavigateToSettings,
                        onTimetableClick = onNavigateToTimetable,
                        launchActionRequest = quickLaunchRequest,
                        onLaunchActionConsumed = onQuickLaunchConsumed
                    )
                }
                2 -> {
                    val assistantViewModel: AssistantViewModel = hiltViewModel()
                    AssistantScreen(
                        viewModel = assistantViewModel,
                        initialPrompt = assistantPrefillPrompt,
                        onInitialPromptConsumed = onAssistantPromptConsumed,
                        onOpenSettings = onNavigateToSettings,
                        onNavigateRoute = onNavigateRoute
                    )
                }
                3 -> {
                    val blogViewModel: BlogViewModel = hiltViewModel()
                    BlogListScreen(
                        viewModel = blogViewModel,
                        onPostClick = { post ->
                            val rawLink = post.permalink.orEmpty()
                            val currentBlogBase = online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedBlogBaseUrl() ?: AppConfig.DEFAULT_BLOG_BASE_URL
                            val fullUrl = if (rawLink.isNotBlank()) {
                                if (rawLink.startsWith("http://") || rawLink.startsWith("https://")) {
                                    rawLink
                                } else {
                                    val base = currentBlogBase.removeSuffix("/")
                                    val path = if (rawLink.startsWith("/")) rawLink else "/$rawLink"
                                    "$base$path"
                                }
                            } else {
                                currentBlogBase
                            }
                            onPostClick(fullUrl, post.title)
                        },
                        onConsoleClick = onConsoleClick,
                        onSearchClick = onNavigateToSearch,
                        onSettingsClick = onNavigateToSettings
                    )
                }
                4 -> {
                    val lockMode by (privacyLockManager?.lockModeState?.collectAsState()
                        ?: remember { mutableStateOf(PrivacyLockMode.OFF) })
                    val isMemosUnlocked by (privacyLockManager?.isMemosUnlocked?.collectAsState()
                        ?: remember { mutableStateOf(true) })
                    if (privacyLockManager != null && PrivacyLockManager.shouldRequireMemosUnlock(lockMode, isMemosUnlocked)) {
                        MemosPrivacyLockGate(
                            privacyLockManager = privacyLockManager
                        )
                    } else {
                        val memosViewModel: MemosViewModel = hiltViewModel()
                        MemosScreen(
                            viewModel = memosViewModel,
                            onSearchClick = onNavigateToSearch,
                            onConsoleClick = onConsoleClick,
                            onSettingsClick = onNavigateToSettings,
                            launchActionRequest = quickLaunchRequest,
                            onLaunchActionConsumed = onQuickLaunchConsumed
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemosPrivacyLockGate(
    privacyLockManager: PrivacyLockManager
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    var authError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(20.dp)
                    .size(40.dp)
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = "随手日记已锁定",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "请验证指纹、面容或系统锁屏密码以查看私密日记",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!authError.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = authError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = {
                if (activity != null) {
                    privacyLockManager.authenticate(
                        activity = activity,
                        title = "解锁随手日记",
                        subtitle = "验证身份以查看私密日记记录",
                        onSuccess = {
                            authError = null
                            privacyLockManager.unlockMemos()
                        },
                        onError = { err -> authError = err }
                    )
                } else {
                    privacyLockManager.unlockMemos()
                }
            }
        ) {
            Icon(
                imageVector = Icons.Default.Fingerprint,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text("验证解锁")
        }
    }
}
