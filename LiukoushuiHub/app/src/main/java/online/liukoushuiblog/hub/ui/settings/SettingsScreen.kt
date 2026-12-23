package online.liukoushuiblog.hub.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import online.liukoushuiblog.hub.core.util.autofill
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.datastore.AppThemeMode
import online.liukoushuiblog.hub.core.notification.LiveUpdateCapabilityStatus
import online.liukoushuiblog.hub.core.notification.LiveUpdateCapsuleAdapter
import online.liukoushuiblog.hub.core.notification.TodoNotificationHelper
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubServiceKind
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.core.security.ServiceConnectionState
import online.liukoushuiblog.hub.core.util.AutoStartHelper
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBackClick: () -> Unit = {},
    onConsoleClick: () -> Unit = {},
    onNavigateToOps: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateToNotice: () -> Unit = {},
    onNavigateToFeedback: () -> Unit = {},
    onNavigateToAuditLog: () -> Unit = {},
    onNavigateToToolPermissions: () -> Unit = {},
    onNavigateToMemoryManager: () -> Unit = {},
) {
    val brandConfig by viewModel.brandConfig.collectAsState()

    val context = LocalContext.current
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val updateInfo by viewModel.updateInfo.collectAsState()
    val isLatestVersion by viewModel.isLatestVersion.collectAsState()
    val isDownloading by viewModel.isDownloading.collectAsState()
    val downloadProgress by viewModel.downloadProgress.collectAsState()
    val downloadProgressText by viewModel.downloadProgressText.collectAsState()
    val downloadedApkFile by viewModel.downloadedApkFile.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()

    val haloPat by viewModel.haloPat.collectAsState()
    val vikunjaToken by viewModel.vikunjaToken.collectAsState()
    val blogBaseUrl by viewModel.blogBaseUrl.collectAsState()
    val todoBaseUrl by viewModel.todoBaseUrl.collectAsState()
    val memosBaseUrl by viewModel.memosBaseUrl.collectAsState()
    val aiBaseUrl by viewModel.aiBaseUrl.collectAsState()
    val blogUrlError by viewModel.blogUrlError.collectAsState()
    val todoUrlError by viewModel.todoUrlError.collectAsState()
    val memosUrlError by viewModel.memosUrlError.collectAsState()
    val aiUrlError by viewModel.aiUrlError.collectAsState()
    val deepSeekApiKey by viewModel.deepSeekApiKey.collectAsState()
    val deepSeekModel by viewModel.deepSeekModel.collectAsState()
    val connectivity by viewModel.connectivityStatus.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val dynamicColorEnabled by viewModel.dynamicColorEnabled.collectAsState()
    val privacyLockMode by viewModel.privacyLockMode.collectAsState()
    val relockDelaySeconds by viewModel.relockDelaySeconds.collectAsState()
    val secureScreenEnabled by viewModel.secureScreenEnabled.collectAsState()
    val pendingSyncCount by viewModel.pendingSyncCount.collectAsState()
    val deadLetterCount by viewModel.deadLetterCount.collectAsState()
    val serviceStatuses by viewModel.serviceStatuses.collectAsState()
    val hostActivity = context as? FragmentActivity

    var showChangeMasterPasswordDialog by remember { mutableStateOf(false) }
    var showLogoutConfirmDialog by remember { mutableStateOf(false) }
    var brandNameInput by remember(brandConfig.appName) { mutableStateOf(brandConfig.appName) }
    var brandColorInput by remember(brandConfig.color) { mutableStateOf(brandConfig.color) }
    var brandIconInput by remember(brandConfig.iconPath) { mutableStateOf(brandConfig.iconPath) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationEnabled by remember { mutableStateOf(AutoStartHelper.areNotificationsEnabled(context)) }
    var batteryOptimizedIgnored by remember { mutableStateOf(AutoStartHelper.isIgnoringBatteryOptimizations(context)) }
    var exactAlarmAllowed by remember { mutableStateOf(AutoStartHelper.canScheduleExactAlarms(context)) }
    var overlayAllowed by remember { mutableStateOf(AutoStartHelper.canDrawOverlays(context)) }
    var autoStartGranted by remember { mutableStateOf(AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)) }
    var autoStartGuided by remember { mutableStateOf(AutoStartHelper.hasGuidedAutoStart(context)) }
    var dndAllowed by remember { mutableStateOf(AutoStartHelper.isNotificationPolicyAccessGranted(context)) }
    val computeChannelBypassDnd: () -> Boolean = {
        val chId = TodoNotificationHelper.getUrgentAlertsChannelId(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.getNotificationChannel(chId)?.canBypassDnd() == true
        } else {
            AutoStartHelper.isNotificationPolicyAccessGranted(context)
        }
    }
    var urgentChannelBypassesDnd by remember { mutableStateOf(computeChannelBypassDnd()) }
    var liveUpdateCapability by remember { mutableStateOf(LiveUpdateCapsuleAdapter.getCapabilityStatus(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationEnabled = AutoStartHelper.areNotificationsEnabled(context)
                batteryOptimizedIgnored = AutoStartHelper.isIgnoringBatteryOptimizations(context)
                exactAlarmAllowed = AutoStartHelper.canScheduleExactAlarms(context)
                overlayAllowed = AutoStartHelper.canDrawOverlays(context)
                autoStartGranted = AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)
                autoStartGuided = AutoStartHelper.hasGuidedAutoStart(context)
                val newDnd = AutoStartHelper.isNotificationPolicyAccessGranted(context)
                dndAllowed = newDnd
                if (newDnd && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (nm?.getNotificationChannel(TodoNotificationHelper.CHANNEL_ID_URGENT_ALERTS_DND) == null) {
                        TodoNotificationHelper.createUrgentNotificationChannel(context)
                    }
                }
                urgentChannelBypassesDnd = computeChannelBypassDnd()
                liveUpdateCapability = LiveUpdateCapsuleAdapter.getCapabilityStatus(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置与关于") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    if (online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) {
                        IconButton(onClick = onNavigateToNotice) {
                            Icon(
                                imageVector = Icons.Default.Campaign,
                                contentDescription = "公告发布面板"
                            )
                        }
                    }
                    IconButton(onClick = onNavigateToSearch) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "全局搜索"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. 在线版本与更新卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null)
                            Text(
                                text = "版本与更新",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        SuggestionChip(
                            onClick = {},
                            label = { Text("v${BuildConfig.VERSION_NAME}") }
                        )
                    }

                    Text(
                        text = "双源更新机制：默认直连官方网站，遇网络故障时自动切换备用通道。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Button(
                        onClick = { viewModel.checkUpdate() },
                        enabled = !isCheckingUpdate,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在检查最新版本...")
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("检查新版本")
                        }
                    }
                }
            }

            // 1.5 AI 助手与安全治理卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "AI 助手与安全治理",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onNavigateToAuditLog)
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("AI 操作审计日志", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("查看所有静默/乐观/确认卡调用记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onNavigateToToolPermissions)
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("Agent 工具权限开关", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("独立控制 16 个受控工具启用状态与查看禁区", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onNavigateToMemoryManager)
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("长期记忆与偏好管理", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("维护注入给 AI 的个人背景事实与写作习惯", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // 2. 云中枢运维与节点探活看板卡片（friend 空白专属版无服务器状态页）
            if (brandConfig.ops) {
            Card(
                onClick = onNavigateToOps,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Dns,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "云中枢运维看板",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "实时监控 VPS 硬件负载、容器状态与 SSL 证书有效期。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                        contentDescription = "查看详情",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            }

            // 2.5 外观与主题设置卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Palette,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("外观与主题", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            val selected = themeMode == mode
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.setThemeMode(mode) },
                                label = { Text(mode.label, fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Material You 动态取色", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "根据系统壁纸自动生成专属界面色彩（Android 12+）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = dynamicColorEnabled,
                                onCheckedChange = { viewModel.setDynamicColor(it) }
                            )
                        }
                    }
                }
            }

            // 2.5b 首页显示（D16：仅应用内，桌面图标与名称不动）
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("首页显示（仅应用内）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("只改首页头部软件名 / 主题色 / 图标，立即生效；桌面图标与名称固定不变。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = brandNameInput,
                        onValueChange = { brandNameInput = it },
                        label = { Text("首页软件名（默认 LiuKoushuiHub）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = brandColorInput,
                        onValueChange = { brandColorInput = it },
                        label = { Text("主题色（如 #4F6BFF）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = brandIconInput,
                        onValueChange = { brandIconInput = it },
                        label = { Text("首页图标路径（可填 /api/hub-accounts/icons/...）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            viewModel.updateBrandDisplay(brandNameInput, brandColorInput, brandIconInput)
                            Toast.makeText(context, "已保存首页显示（仅应用内生效）", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("保存首页显示") }
                }
            }

            // 2.6 隐私与安全锁配置卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fingerprint,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text("隐私与安全锁", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }

                    Text(
                        text = privacyLockMode.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PrivacyLockMode.entries.forEach { mode ->
                            FilterChip(
                                selected = privacyLockMode == mode,
                                onClick = {
                                    if (privacyLockMode != mode) {
                                        viewModel.updatePrivacyLockModeWithAuth(mode, hostActivity) { msg ->
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                label = { Text(mode.label, fontSize = 11.5.sp) }
                            )
                        }
                    }

                    if (privacyLockMode != PrivacyLockMode.OFF) {
                        Text(
                            text = "切后台自动重锁延时",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                0 to "立即锁定",
                                60 to "1 分钟",
                                300 to "5 分钟"
                            ).forEach { (sec, title) ->
                                FilterChip(
                                    selected = relockDelaySeconds == sec,
                                    onClick = { viewModel.setRelockDelaySeconds(sec) },
                                    label = { Text(title, fontSize = 12.sp) }
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("隐私防窥屏 (FLAG_SECURE)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "禁止系统截屏并在最近任务列表隐藏预览画面",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = secureScreenEnabled,
                            onCheckedChange = { viewModel.setSecureScreenEnabled(it) }
                        )
                    }
                }
            }

            // 3. 云端服务状态与连通性诊断卡片
            if (brandConfig.ops) Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "服务状态与诊断",
                            style = MaterialTheme.typography.titleMedium
                        )
                        OutlinedButton(
                            onClick = { viewModel.testConnectivity() },
                            enabled = !connectivity.isTesting,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            if (connectivity.isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("测试中", style = MaterialTheme.typography.labelSmall)
                            } else {
                                Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("连通性诊断", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    // VanBlog服务状态
                    ServiceStatusRow(
                        name = "博客",
                        url = blogBaseUrl,
                        result = connectivity.halo,
                        defaultStatus = "未诊断"
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // Vikunja服务状态
                    ServiceStatusRow(
                        name = "待办",
                        url = todoBaseUrl,
                        result = connectivity.vikunja,
                        defaultStatus = "未诊断"
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 日记服务状态
                    ServiceStatusRow(
                        name = "日记",
                        url = memosBaseUrl,
                        result = connectivity.memos,
                        defaultStatus = "未诊断"
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // AI 服务状态
                    ServiceStatusRow(
                        name = "AI 服务",
                        url = aiBaseUrl,
                        result = connectivity.ai,
                        defaultStatus = "未诊断"
                    )
                }
            }

            // 4. 后台保活与通知强提醒设置卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "后台运行与强提醒设置",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "保障紧急待办在息屏或后台休眠时准时亮屏唤醒与振铃提醒。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // 1. 系统通知开关
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("系统通知权限", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (notificationEnabled) "已开启 · 允许弹出悬浮通知与全屏强提醒" else "未开启 · 无法收到任何待办提醒通知",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (notificationEnabled) Color(0xFF16A34A) else MaterialTheme.colorScheme.error
                            )
                        }
                        if (!notificationEnabled) {
                            FilledTonalButton(
                                onClick = { AutoStartHelper.openNotificationSetting(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("去开启", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 2. 电池优化白名单
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("电池优化白名单 (防休眠杀进程)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (batteryOptimizedIgnored) "已加入白名单 · 系统待机时不会阻断闹钟唤醒" else "未加入 · 手机息屏休眠时可能延迟提醒",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (batteryOptimizedIgnored) Color(0xFF16A34A) else Color(0xFFD97706)
                            )
                        }
                        if (!batteryOptimizedIgnored) {
                            FilledTonalButton(
                                onClick = { AutoStartHelper.requestIgnoreBatteryOptimizations(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("申请加入", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 3. 应用外悬浮弹窗权限 (在其他应用上层显示)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("应用外悬浮弹窗 (在其他应用上层显示)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (overlayAllowed) "已开启 · 位于桌面或其他应用时可直接弹出强提醒" else "未开启 · 处于应用外时无法直接弹窗，仅通知栏响铃",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (overlayAllowed) Color(0xFF16A34A) else Color(0xFFDC2626)
                            )
                        }
                        if (!overlayAllowed) {
                            FilledTonalButton(
                                onClick = { AutoStartHelper.openOverlaySetting(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("去开启", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 4. 厂商自启动与后台保护 (针对小米/红米直达后台弹出界面)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (AutoStartHelper.isXiaomi()) "小米【后台弹出界面】与自启动" else "厂商自启动与后台保护",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when {
                                    autoStartGranted -> "已就绪/已配置 · 适配: ${AutoStartHelper.getDeviceManufacturerLabel()}"
                                    autoStartGuided -> "已跳转系统详情页（未确认授权）· 适配: ${AutoStartHelper.getDeviceManufacturerLabel()}"
                                    AutoStartHelper.isXiaomi() -> "MIUI/HyperOS关键：开启【后台弹出界面】与【显示悬浮窗】"
                                    else -> "适配: ${AutoStartHelper.getDeviceManufacturerLabel()}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (autoStartGranted) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                if (AutoStartHelper.isXiaomi()) {
                                    AutoStartHelper.openMiuiPermissionEditor(context)
                                } else {
                                    AutoStartHelper.openAutoStartSetting(context)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(if (autoStartGranted) "重新配置" else "一键前往配置", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    // 4. 精确闹钟权限 (Android 12+)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("精确闹钟权限 (SCHEDULE_EXACT_ALARM)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (exactAlarmAllowed) "已授权 · 精准在到期秒级唤醒并响铃" else "未授权 · 到期提醒可能产生数分钟漂移",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (exactAlarmAllowed) Color(0xFF16A34A) else Color(0xFFD97706)
                                )
                            }
                            if (!exactAlarmAllowed) {
                                FilledTonalButton(
                                    onClick = { AutoStartHelper.openExactAlarmSetting(context) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text("去授权", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 5. 勿扰穿透权限 (免打扰模式访问)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("免打扰访问权限 (ACCESS_NOTIFICATION_POLICY)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (dndAllowed && urgentChannelBypassesDnd) {
                                    "已授权且强提醒渠道已生效 · 开启免打扰模式时仍能响铃并弹出紧急提醒"
                                } else if (dndAllowed) {
                                    "已授权 · 免打扰穿透配置就绪"
                                } else {
                                    "未授权 · 开启免打扰时紧急提醒可能被静音"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (dndAllowed && urgentChannelBypassesDnd) Color(0xFF16A34A) else Color(0xFFD97706)
                            )
                        }
                        if (!dndAllowed) {
                            FilledTonalButton(
                                onClick = { AutoStartHelper.openNotificationPolicyAccessSetting(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("去授权", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                    // 6. 原生实时胶囊通知 (Android 16 Live Updates 兼容状态)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("系统实时胶囊通知 (Live Updates)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            val (statusDesc, statusColor) = when (liveUpdateCapability) {
                                LiveUpdateCapabilityStatus.READY ->
                                    "已就绪 (Android 16+) · 番茄专注倒计时将以系统顶部实时胶囊常驻显示" to Color(0xFF16A34A)
                                LiveUpdateCapabilityStatus.PERMISSION_REQUIRED ->
                                    "未开启推广实时通知权限 · 当前已自动降级为倒计时进度条，点击去授权可开启状态栏胶囊" to Color(0xFFD97706)
                                LiveUpdateCapabilityStatus.FALLBACK_LEGACY_OS ->
                                    "Android ${Build.VERSION.RELEASE} 兼容模式 · 已启用原生倒计时进度条（原生胶囊需 Android 16+）" to MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                text = statusDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = statusColor
                            )
                        }
                        if (liveUpdateCapability == LiveUpdateCapabilityStatus.PERMISSION_REQUIRED) {
                            FilledTonalButton(
                                onClick = { LiveUpdateCapsuleAdapter.openPromotionSettings(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("去开启", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            // 5. 账号安全（2026-12-18 用户：原「服务配置与凭据」界面不外露 —— 凭据列表整卡下线，只留账号安全操作）
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("账号安全", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = {
                                viewModel.verifyCredentialsGateWithBiometric(
                                    activity = hostActivity,
                                    onGranted = { showChangeMasterPasswordDialog = true },
                                    onDenied = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("修改主密码")
                        }
                        TextButton(
                            onClick = { viewModel.lockHubSession(clearRemembered = false) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("立即锁定中枢")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showLogoutConfirmDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("退出当前账号")
                        }
                    }
                }
            }

            if (showLogoutConfirmDialog) {
                AlertDialog(
                    onDismissRequest = { showLogoutConfirmDialog = false },
                    title = { Text("退出当前账号") },
                    text = {
                        Text("确认退出「${online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()}」？将清除本机记住的登录态并返回统一登录页。")
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showLogoutConfirmDialog = false
                                viewModel.lockHubSession(clearRemembered = true)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) { Text("确认退出") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLogoutConfirmDialog = false }) { Text("取消") }
                    }
                )
            }

            // 4. VanBlog后台管理快捷入口
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Dashboard, contentDescription = null)
                        Text("博客管理后台", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "内置 Markdown 文章编辑器、草稿箱管理、评论审核、访问统计与图床上传等完整后台功能。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onConsoleClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("进入博客管理后台")
                    }
                }
            }

            // 5. 架构与性能特点说明
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.Info, contentDescription = "架构说明")
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("系统特性说明", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "• 待办首屏与桌面小组件直连 OpenResty 极速读接口（0.02s 毫秒响应）。\n• 日记原生瀑布流卡片，支持 Room 离线双向持久化、标签提取与随手速记。\n• 待办事项勾选完成、新增或删除直接通过已内置的 API 密钥双向同步至待办 云端。\n• 文章阅读内嵌极速原生渲染，自动剔除冗余 Web 顶栏留白。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 5. 数据与同步状态摘要卡片
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudSync,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "数据与同步",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            val syncSummary = buildString {
                                append("离线缓存同步队列：$pendingSyncCount 个待同步任务")
                                if (deadLetterCount > 0) {
                                    append(" · 异常滞留 $deadLetterCount 条")
                                }
                            }
                            Text(
                                text = syncSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (deadLetterCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 6. 问题反馈卡片
            Card(
                onClick = onNavigateToFeedback,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            Icons.Default.Feedback,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text("问题反馈", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "提交 Bug、体验问题或功能建议",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForwardIos,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // 7. 关于应用
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "LiuKoushui",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "版本 ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · 个人云服务原生客户端",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
    }

    // 弹窗 1：发现新版本弹窗 (含 F-12 权限提示修复)
    val currentUpdate = updateInfo
    if (currentUpdate != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissUpdateDialog() },
            title = {
                Text("发现新版本 v${currentUpdate.versionName}")
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val sourceLabel = if (currentUpdate.isFromFallback) {
                        "下载通道: GitHub Releases (备用通道)"
                    } else {
                        "下载通道: 官方网站直连 (主通道)"
                    }
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (currentUpdate.changelog.isNotBlank()) {
                        Text(
                            text = "更新说明：\n\n${currentUpdate.changelog}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    if (isDownloading) {
                        Spacer(modifier = Modifier.height(4.dp))
                        if (downloadProgress < 0) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { (downloadProgress / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Text(
                            text = downloadProgressText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (downloadedApkFile != null) {
                        Text(
                            text = "安装包已下载完成，请点击下方「立即安装」继续更新。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (downloadProgressText.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = downloadProgressText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    } else if (downloadProgressText.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = downloadProgressText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (downloadedApkFile != null) {
                    Button(onClick = { viewModel.installDownloadedApk(context) }) {
                        Text("立即安装")
                    }
                } else if (isDownloading) {
                    Button(onClick = {}, enabled = false) {
                        Text("下载中...")
                    }
                } else {
                    Button(onClick = { viewModel.startDownload(context) }) {
                        Text("立即下载升级")
                    }
                }
            },
            dismissButton = {
                if (isDownloading) {
                    TextButton(onClick = { viewModel.cancelDownload() }) {
                        Text("取消下载")
                    }
                } else {
                    TextButton(onClick = { viewModel.dismissUpdateDialog() }) {
                        Text("稍后提醒")
                    }
                }
            }
        )
    }

    // 弹窗 2：已经是最新版本弹窗
    if (isLatestVersion) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissLatestVersionNotice() },
            title = { Text("检查更新") },
            text = { Text("当前已是最新版本 (v${BuildConfig.VERSION_NAME})") },
            confirmButton = {
                Button(onClick = { viewModel.dismissLatestVersionNotice() }) {
                    Text("知道了")
                }
            }
        )
    }

    // 弹窗 3：错误提示弹窗
    val err = errorMessage
    if (err != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissError() },
            title = { Text("检查更新提示") },
            text = { Text(err) },
            confirmButton = {
                Button(onClick = { viewModel.dismissError() }) {
                    Text("知道了")
                }
            }
        )
    }
    if (showChangeMasterPasswordDialog) {
        ChangeMasterPasswordDialog(
            onDismiss = { showChangeMasterPasswordDialog = false },
            onConfirm = { oldPw, newPw, confirmPw ->
                viewModel.changeMasterPassword(oldPw, newPw, confirmPw) { ok, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (ok) showChangeMasterPasswordDialog = false
                }
            }
        )
    }
}

@Composable
private fun ChangeMasterPasswordDialog(
    onDismiss: () -> Unit,
    onConfirm: (oldPw: String, newPw: String, confirmPw: String) -> Unit
) {
    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改主密码（自动重加密保留 Token）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = oldPw, onValueChange = { oldPw = it }, label = { Text("当前主密码") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = newPw, onValueChange = { newPw = it }, label = { Text("新主密码（至少 8 位）") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = confirmPw, onValueChange = { confirmPw = it }, label = { Text("确认新主密码") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(oldPw, newPw, confirmPw) }) { Text("确认修改") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ServiceStatusRow(
    name: String,
    url: String,
    result: ServicePingResult,
    defaultStatus: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        when {
            result.isChecking -> {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            result.isSuccess == true -> {
                SuggestionChip(
                    onClick = {},
                    label = { Text(result.message) },
                    icon = {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            result.isSuccess == false -> {
                SuggestionChip(
                    onClick = {},
                    label = { Text(result.message, color = MaterialTheme.colorScheme.error) },
                    icon = {
                        Icon(
                            Icons.Default.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            else -> {
                val labelText = result.message.ifBlank { defaultStatus }
                SuggestionChip(
                    onClick = {},
                    label = { Text(labelText) },
                    icon = {
                        Icon(
                            Icons.Default.NetworkCheck,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun BuiltInConfigItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    endpoint: String,
    statusText: String,
    statusColor: Color = Color(0xFF16A34A)
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp).padding(top = 2.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(endpoint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(statusText, style = MaterialTheme.typography.labelSmall, color = statusColor)
        }
    }
}
