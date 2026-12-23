package online.liukoushuiblog.hub.ui.notice

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.mikepenz.markdown.m3.Markdown
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.data.model.NoticeActionDto
import online.liukoushuiblog.hub.data.model.NoticeDto

/**
 * Notice 动态公告发布与运维管理控制中心（原生 Material 3 全功能前端）
 * 彻底消除 WebView 视口偏置与横向滚动问题，提供纯生动效、预设一键填单、实时效果渲染与全生命周期运维。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NoticeAdminScreen(
    onBackClick: () -> Unit,
    viewModel: NoticeAdminViewModel = hiltViewModel()
) {
    if (!online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()) {
        BackHandler { onBackClick() }
        LaunchedEffect(Unit) { onBackClick() }
        return
    }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val title by viewModel.title.collectAsState()
    val content by viewModel.content.collectAsState()
    val type by viewModel.type.collectAsState()
    val frequency by viewModel.frequency.collectAsState()
    val imageUrl by viewModel.imageUrl.collectAsState()
    val actionText by viewModel.actionText.collectAsState()
    val actionUrl by viewModel.actionUrl.collectAsState()
    val minVersionCode by viewModel.minVersionCode.collectAsState()
    val maxVersionCode by viewModel.maxVersionCode.collectAsState()
    val priority by viewModel.priority.collectAsState()

    val onlineConfig by viewModel.onlineConfig.collectAsState()
    val onlineError by viewModel.onlineError.collectAsState()
    val isLoadingOnline by viewModel.isLoadingOnline.collectAsState()
    val isPublishing by viewModel.isPublishing.collectAsState()
    val isClearing by viewModel.isClearing.collectAsState()
    val adminToken by viewModel.adminToken.collectAsState()

    var showTokenDialog by remember { mutableStateOf(false) }
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var showLivePreviewModal by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }

    val activeNotice = onlineConfig?.notices?.firstOrNull()

    BackHandler {
        onBackClick()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "公告发布管理",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "原生控制中心 · 零打包推送",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refreshOnlineStatus() },
                        enabled = !isLoadingOnline
                    ) {
                        if (isLoadingOnline) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新线上状态")
                        }
                    }
                    IconButton(onClick = { showTokenDialog = true }) {
                        Icon(Icons.Default.VpnKey, contentDescription = "管理口令设置")
                    }
                    IconButton(onClick = {
                        val browserIntent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(AppConfig.DEFAULT_NOTICE_BASE_URL)
                        )
                        context.startActivity(browserIntent)
                    }) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "浏览器打开网页控制台")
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
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ================= 1. 当前线上状态卡片 =================
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (activeNotice != null) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    }
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        color = if (activeNotice != null) Color(0xFF10B981) else Color(0xFF94A3B8),
                                        shape = CircleShape
                                    )
                            )
                            Text(
                                text = if (activeNotice != null) "线上生效中" else "当前全网静默 (无活跃公告)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (activeNotice != null) Color(0xFF059669) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (activeNotice != null) {
                            TextButton(
                                onClick = { showClearConfirmDialog = true },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("一键下线", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }

                    if (activeNotice != null) {
                        Text(
                            text = activeNotice.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 22.sp
                        )

                        // 元信息流式排布 (FlowRow，自适应换行，绝不压缩折行)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val typeLabel = when (activeNotice.type) {
                                "DIALOG" -> "模态弹窗"
                                "BOTTOM_SHEET" -> "底部抽屉"
                                "BANNER" -> "顶部横幅"
                                else -> activeNotice.type
                            }
                            NoticeTag(label = "样式", value = typeLabel)

                            val freqLabel = when (activeNotice.frequency) {
                                "ONCE" -> "仅展示一次"
                                "ONCE_PER_DAY" -> "每日首次"
                                "ONCE_PER_VERSION" -> "每版本一次"
                                "ALWAYS" -> "每次打开"
                                else -> activeNotice.frequency
                            }
                            NoticeTag(label = "频次", value = freqLabel)

                            val primaryAction = activeNotice.actions.firstOrNull { it.isPrimary } ?: activeNotice.actions.firstOrNull()
                            if (primaryAction != null && primaryAction.text.isNotBlank()) {
                                NoticeTag(label = "按钮", value = primaryAction.text)
                            }

                            if (primaryAction != null && primaryAction.actionUrl.isNotBlank()) {
                                val urlShort = when {
                                    primaryAction.actionUrl == "hub://tab/memos" -> "随手日记"
                                    primaryAction.actionUrl == "hub://tab/settings" -> "设置页"
                                    primaryAction.actionUrl == "hub://tab/todo" -> "待办清单"
                                    primaryAction.actionUrl.startsWith("http") -> "外部链接"
                                    else -> primaryAction.actionUrl
                                }
                                NoticeTag(label = "跳转", value = urlShort)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    viewModel.loadOnlineNoticeToForm(activeNotice)
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("已载入当前线上公告到下方编辑器")
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("载入到下方编辑器", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        Text(
                            text = "客户端启动时将跳过公告弹窗直接进入主页。在下方编辑内容后点击「发布上线」即可向全网推送新公告。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp
                        )
                    }

                    if (!onlineError.isNullOrBlank()) {
                        Text(
                            text = "线上状态拉取失败：$onlineError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            // ================= 2. 快捷场景预设 (一键填单) =================
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "快捷场景预设",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    viewModel.presets.forEach { preset ->
                        OutlinedCard(
                            onClick = {
                                viewModel.applyPreset(preset)
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar("已加载「${preset.label}」预设")
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.width(170.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (preset.icon.isNotBlank()) {
                                        Text(preset.icon, fontSize = 18.sp)
                                    }
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // ================= 3. 公告内容与触达策略编辑 =================
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "公告内容与发布配置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    // 公告标题
                    OutlinedTextField(
                        value = title,
                        onValueChange = { viewModel.updateTitle(it) },
                        label = { Text("公告标题 *") },
                        placeholder = { Text("例如：版本升级通告") },
                        minLines = 1,
                        maxLines = 2,
                        isError = title.length > NoticeAdminViewModel.TITLE_MAX_LENGTH,
                        supportingText = {
                            Text(
                                text = if (title.length > NoticeAdminViewModel.TITLE_MAX_LENGTH) {
                                    "${title.length} / ${NoticeAdminViewModel.TITLE_MAX_LENGTH} 字（已超出上限，发布前请精简）"
                                } else {
                                    "${title.length} / ${NoticeAdminViewModel.TITLE_MAX_LENGTH} 字"
                                },
                                color = if (title.length > NoticeAdminViewModel.TITLE_MAX_LENGTH) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        },
                        trailingIcon = {
                            if (title.isNotEmpty()) {
                                IconButton(onClick = { viewModel.updateTitle("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "清除标题")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 展示样式选择 (DIALOG, BOTTOM_SHEET, BANNER)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "展示样式",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "DIALOG" to "模态弹窗",
                                "BOTTOM_SHEET" to "底部抽屉",
                                "BANNER" to "顶部横幅"
                            ).forEach { (styleKey, styleLabel) ->
                                val selected = type == styleKey
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.updateType(styleKey) },
                                    label = { Text(styleLabel, fontSize = 13.sp) },
                                    leadingIcon = if (selected) {
                                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                    } else null
                                )
                            }
                        }
                    }

                    // 触达频次 (防打扰策略)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "触达频次 (防打扰控制)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "ONCE" to "仅一次",
                                "ONCE_PER_DAY" to "每日首次",
                                "ONCE_PER_VERSION" to "每版本",
                                "ALWAYS" to "每次打开"
                            ).forEach { (freqKey, freqLabel) ->
                                val selected = frequency == freqKey
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.updateFrequency(freqKey) },
                                    label = { Text(freqLabel, fontSize = 13.sp) },
                                    leadingIcon = if (selected) {
                                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                    } else null
                                )
                            }
                        }
                    }

                    // 公告正文（Markdown 工具栏 + 多行文本输入）
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "公告正文 (支持 Markdown 富文本)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Markdown 快捷语法插入辅助按钮条
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "BOLD" to "**粗体**",
                                "H3" to "### 标题",
                                "LIST" to "• 列表",
                                "LINK" to "链接",
                                "CODE" to "`代码`"
                            ).forEach { (tag, label) ->
                                SuggestionChip(
                                    onClick = { viewModel.appendMarkdown(tag) },
                                    label = { Text(label, fontSize = 11.sp) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = content,
                            onValueChange = { viewModel.updateContent(it) },
                            placeholder = { Text("支持标准 Markdown 语法，如标题、无序列表、链接与粗体强调...") },
                            minLines = 5,
                            maxLines = 14,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // 主按钮文案与跳转动作
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = actionText,
                            onValueChange = { viewModel.updateActionText(it) },
                            label = { Text("主按钮文字") },
                            placeholder = { Text("我知道了") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = actionUrl,
                            onValueChange = { viewModel.updateActionUrl(it) },
                            label = { Text("跳转动作 URL") },
                            placeholder = { Text("hub://tab/settings") },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f)
                        )
                    }

                    // 常用内部深链快捷插入
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "随手日记" to "hub://tab/memos",
                            "设置更新" to "hub://tab/settings",
                            "待办清单" to "hub://tab/todo",
                            "下载主页" to "https://example.com/app"
                        ).forEach { (label, url) ->
                            AssistChip(
                                onClick = {
                                    viewModel.updateActionUrl(url)
                                    if (actionText.isBlank() || actionText == "我知道了") {
                                        viewModel.updateActionText("前往${label}")
                                    }
                                },
                                label = { Text("填入 $label", fontSize = 11.sp) }
                            )
                        }
                    }

                    // 高级策略开关 (折叠卡片)
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAdvancedSettings = !showAdvancedSettings }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "高级定向过滤与配图参数",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Icon(
                            imageVector = if (showAdvancedSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null
                        )
                    }

                    AnimatedVisibility(visible = showAdvancedSettings) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = imageUrl,
                                onValueChange = { viewModel.updateImageUrl(it) },
                                label = { Text("横幅配图直链 (可选)") },
                                placeholder = { Text("https://example.com/upload/banner.png") },
                                singleLine = true,
                                trailingIcon = {
                                    if (imageUrl.isNotBlank()) {
                                        IconButton(onClick = { viewModel.updateImageUrl("") }) {
                                            Icon(Icons.Default.Clear, contentDescription = "清除图片地址")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = minVersionCode,
                                    onValueChange = { viewModel.updateMinVersionCode(it) },
                                    label = { Text("最低生效版本 (Code)") },
                                    placeholder = { Text("38") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = maxVersionCode,
                                    onValueChange = { viewModel.updateMaxVersionCode(it) },
                                    label = { Text("最高生效版本 (Code)") },
                                    placeholder = { Text("不限") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            OutlinedTextField(
                                value = priority,
                                onValueChange = { viewModel.updatePriority(it) },
                                label = { Text("排序优先级 (Priority, 越大越优先)") },
                                placeholder = { Text("100") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // ================= 4. 实时效果模拟渲染卡片 =================
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "客户端实时渲染预览",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FilledTonalButton(
                            onClick = { showLivePreviewModal = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                Icons.Default.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("全屏弹窗体验", fontSize = 12.sp)
                        }
                    }

                    // 模拟卡片容器
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(16.dp)
                            )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (imageUrl.isNotBlank()) {
                                AsyncImage(
                                    model = imageUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(110.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                            }

                            Text(
                                text = title.ifBlank { "（公告标题预览）" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 140.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Markdown(
                                    content = content.ifBlank { "（公告正文预览）" }
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (actionUrl.isNotBlank()) {
                                    TextButton(onClick = {}) {
                                        Text("关闭")
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Button(onClick = {}) {
                                    Text(actionText.ifBlank { "我知道了" })
                                }
                            }
                        }
                    }
                }
            }

            // ================= 5. 一键发布与下线操作栏 =================
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        viewModel.publishNotice(
                            onSuccess = { msg ->
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onError = { err ->
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(err)
                                }
                                if (err.contains("口令") || err.contains("Token") || err.contains("401")) {
                                    showTokenDialog = true
                                }
                            }
                        )
                    },
                    enabled = !isPublishing && !isClearing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    if (isPublishing) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("正在同步发布至 VPS...")
                    } else {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "发布上线",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    }
                }

                if (activeNotice != null) {
                    OutlinedButton(
                        onClick = { showClearConfirmDialog = true },
                        enabled = !isPublishing && !isClearing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        if (isClearing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在下线清空...")
                        } else {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("下线当前线上公告")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // ================= 弹窗 1: 管理口令设置对话框 =================
    if (showTokenDialog) {
        var tokenInput by remember { mutableStateOf(adminToken) }
        var isPasswordVisible by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showTokenDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.VpnKey,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("管理授权令牌设置")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "发布或下线公告需要通过 VPS OpenResty Lua 校验。预设已内置安全口令，如服务端修改了密钥可在此同步更新：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("X-Notice-Token") },
                        singleLine = true,
                        visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                                Icon(
                                    imageVector = if (isPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = null
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        onClick = { tokenInput = "" }
                    ) {
                        Text("清空输入")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveAdminToken(tokenInput) {
                            showTokenDialog = false
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("管理员口令已更新并生效")
                            }
                        }
                    }
                ) {
                    Text("保存生效")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTokenDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // ================= 弹窗 2: 下线清空二次确认对话框 =================
    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            icon = {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("确定要下线所有公告吗？") },
            text = {
                Text("下线后，当前所有线上生效的公告将立即清空。全网客户端启动或切回前台时将不再弹出任何公告内容。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        viewModel.clearOnlineNotices(
                            onSuccess = { msg ->
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            onError = { err ->
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(err)
                                }
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("立即下线清空")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    // ================= 弹窗 3: 真实 NoticeDialog 效果全屏预览 =================
    if (showLivePreviewModal) {
        val previewNotice = NoticeDto(
            id = "preview_local",
            title = title.ifBlank { "预览公告标题" },
            content = content.ifBlank { "预览公告正文内容" },
            type = type,
            frequency = frequency,
            imageUrl = imageUrl.ifBlank { null },
            actions = if (actionUrl.isNotBlank()) {
                listOf(
                    NoticeActionDto(
                        text = actionText.ifBlank { "我知道了" },
                        actionType = if (actionUrl.startsWith("hub://")) "NAVIGATE_PAGE" else "OPEN_URL",
                        actionUrl = actionUrl,
                        isPrimary = true
                    ),
                    NoticeActionDto(
                        text = "关闭",
                        actionType = "DISMISS",
                        actionUrl = "",
                        isPrimary = false
                    )
                )
            } else {
                listOf(
                    NoticeActionDto(
                        text = actionText.ifBlank { "我知道了" },
                        actionType = "DISMISS",
                        actionUrl = "",
                        isPrimary = true
                    )
                )
            }
        )

        NoticeDialog(
            notice = previewNotice,
            onActionClick = { showLivePreviewModal = false },
            onDismissRequest = { showLivePreviewModal = false }
        )
    }
}

@Composable
private fun NoticeTag(label: String, value: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "·",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Text(
                text = value,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
