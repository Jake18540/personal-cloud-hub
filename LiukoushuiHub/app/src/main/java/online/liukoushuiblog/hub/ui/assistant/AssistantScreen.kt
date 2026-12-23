package online.liukoushuiblog.hub.ui.assistant

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import coil3.compose.AsyncImage
import java.io.File
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.core.database.AiMessageEntity
import online.liukoushuiblog.hub.ui.assistant.components.AgentResultCard
import online.liukoushuiblog.hub.ui.assistant.components.AiConfirmActionCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    initialPrompt: String? = null,
    onInitialPromptConsumed: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onNavigateRoute: (String) -> Unit = {}
) {
    val sessions by viewModel.sessions.collectAsState()
    val activeSessionId by viewModel.activeSessionId.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val isSending by viewModel.isSending.collectAsState()
    val selectedModelGroup by viewModel.selectedModelGroup.collectAsState()
    val statusHint by viewModel.statusHint.collectAsState()
    val activeToolTraces by viewModel.activeToolTraces.collectAsState()
    val streamingReply by viewModel.streamingReply.collectAsState()
    val pendingImages by viewModel.pendingImages.collectAsState()
    val isCompressingImage by viewModel.isCompressingImage.collectAsState()

    var inputText by rememberSaveable { mutableStateOf("") }
    var showSessionSheet by rememberSaveable { mutableStateOf(false) }
    var showAiCredentialDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHED_IMAGES)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.attachImages(uris)
        }
    }

    LaunchedEffect(initialPrompt) {
        if (!initialPrompt.isNullOrBlank()) {
            inputText = initialPrompt
            onInitialPromptConsumed()
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    LaunchedEffect(statusHint) {
        statusHint?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusHint()
        }
    }

    val quickChips = listOf(
        "查询本周课表与考试安排",
        "帮我梳理今天待办并安排优先级",
        "查看云中枢运行状态",
        "新建待办：今晚完成实验报告"
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text("AI 助手", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text(
                                text = if (selectedModelGroup == "REASONING") "深度思考模式" else "极速响应模式",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    FilterChip(
                        selected = selectedModelGroup == "REASONING",
                        onClick = {
                            viewModel.toggleModelGroup(
                                if (selectedModelGroup == "REASONING") "FAST" else "REASONING"
                            )
                        },
                        label = {
                            Text(
                                text = if (selectedModelGroup == "REASONING") "深度" else "极速",
                                fontSize = 11.sp
                            )
                        }
                    )
                    IconButton(onClick = { showSessionSheet = true }) {
                        Icon(Icons.Default.History, contentDescription = "历史会话")
                    }
                    IconButton(onClick = { viewModel.createNewSession() }) {
                        Icon(Icons.Default.Add, contentDescription = "新对话")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置与治理")
                    }
                    IconButton(onClick = { showAiCredentialDialog = true }) {
                        Icon(Icons.Default.Key, contentDescription = "填写 AI 凭据")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (messages.isEmpty()) {
                    item(key = "welcome_card") {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "你好，我是 LiuKoushuiHub AI 中枢",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "支持查询课表与待办、检索日记/博客、查看 VPS 运行态；写操作会先生成参数确认卡并写入审计日志（绝不直发博客或触碰密码库/服务器）。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                items(messages, key = { it.id }) { msg ->
                    AssistantMessageRow(
                        message = msg,
                        imageLocalPaths = viewModel.decodeUserImagePaths(msg),
                        decodePayload = viewModel::decodeCardPayload,
                        onConfirm = { edited -> viewModel.confirmCard(msg.id, edited) },
                        onCancel = { viewModel.cancelCard(msg.id) },
                        onMarkVerified = { viewModel.markCardVerified(msg.id) },
                        onOpenResultRoute = onNavigateRoute
                    )
                }

                if (!streamingReply.isNullOrBlank()) {
                    item(key = "assistant_streaming") {
                        AssistantStreamingBubble(streamingReply.orEmpty())
                    }
                }

                if (isSending || activeToolTraces.isNotEmpty()) {
                    item(key = "agent_tool_timeline") {
                        AgentToolTimelineCard(
                            isSending = isSending,
                            traces = activeToolTraces,
                            onOpenRoute = onNavigateRoute
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickChips.forEach { chip ->
                    AssistChip(
                        onClick = { viewModel.sendMessage(chip) },
                        label = { Text(chip, fontSize = 12.sp, maxLines = 1) }
                    )
                }
            }

            if (isCompressingImage || pendingImages.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isCompressingImage) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text("正在压缩图片...", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (pendingImages.isNotEmpty()) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                pendingImages.forEachIndexed { index, img ->
                                    Box(modifier = Modifier.size(56.dp)) {
                                        AsyncImage(
                                            model = File(img.localPath),
                                            contentDescription = "待发送图片预览 $index",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp))
                                        )
                                        IconButton(
                                            onClick = { viewModel.removePendingImage(index) },
                                            modifier = Modifier.align(Alignment.TopEnd).size(20.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "移除图片", modifier = Modifier.size(12.dp))
                                        }
                                    }
                                }
                            }
                            Text(
                                text = "已附加 ${pendingImages.size} 张图片 · ${pendingImages.sumOf { it.sizeBytes } / 1024} KB · 可直接发送或附带提问",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            val canSend = (inputText.isNotBlank() || pendingImages.isNotEmpty()) && !isSending && !isCompressingImage
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = {
                        imagePickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    enabled = !isSending && !isCompressingImage
                ) {
                    Icon(
                        imageVector = Icons.Default.AddPhotoAlternate,
                        contentDescription = "发送图片",
                        tint = if (pendingImages.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            text = if (pendingImages.isNotEmpty()) "输入图片提问（可多图，直接发送）" else "输入指令（查课表 / 建待办 / 发图片）",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = false,
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (canSend) {
                                val text = inputText
                                inputText = ""
                                viewModel.sendMessage(text)
                            }
                        }
                    ),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        if (canSend) {
                            val text = inputText
                            inputText = ""
                            viewModel.sendMessage(text)
                        }
                    },
                    enabled = canSend
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送",
                        tint = if (canSend) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        }
                    )
                }
            }
        }
    }

    if (showSessionSheet) {
        ModalBottomSheet(onDismissRequest = { showSessionSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "历史对话 (${sessions.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                sessions.forEach { session ->
                    val selected = session.id == activeSessionId
                    Surface(
                        onClick = {
                            viewModel.selectSession(session.id)
                            showSessionSheet = false
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.title,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = session.modelGroup,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.deleteSession(session.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除会话",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    if (showAiCredentialDialog) {
        var aiKeyInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAiCredentialDialog = false },
            title = { Text("填写 AI 访问密钥") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "开通后邮件会下发 AI 访问密钥；填入后仅本机安全存储，前台不再显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = aiKeyInput,
                        onValueChange = { aiKeyInput = it },
                        label = { Text("AI 访问密钥") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveAiCredential(aiKeyInput)
                        aiKeyInput = ""
                        showAiCredentialDialog = false
                    },
                    enabled = aiKeyInput.isNotBlank()
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showAiCredentialDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun AssistantMessageRow(
    message: AiMessageEntity,
    imageLocalPaths: List<String> = emptyList(),
    decodePayload: (String?) -> online.liukoushuiblog.hub.core.agent.PendingActionCardPayload?,
    onConfirm: (Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    onMarkVerified: () -> Unit,
    onOpenResultRoute: (String) -> Unit
) {
    val cardPayload = if (message.role == "tool") decodePayload(message.pendingActionCardJson) else null
    if (cardPayload != null) {
        AiConfirmActionCard(
            payload = cardPayload,
            onConfirm = onConfirm,
            onCancel = onCancel,
            onMarkVerified = onMarkVerified,
            onOpenResultRoute = onOpenResultRoute
        )
        return
    }

    val isUser = message.role == "user"
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            border = if (isUser) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            if (isUser) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val existingImages = imageLocalPaths.filter { File(it).exists() }
                    if (existingImages.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            existingImages.take(3).forEachIndexed { index, path ->
                                AsyncImage(
                                    model = File(path),
                                    contentDescription = "已发送图片 ${index + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 160.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            }
                            if (existingImages.size > 3) {
                                Text("共 ${existingImages.size} 张图片", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Text(
                        text = message.content,
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                AssistantMarkdownMessage(
                    content = message.content,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun AssistantStreamingBubble(text: String) {
    Surface(
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.widthIn(max = 310.dp)
    ) {
        if (AssistantMarkdownPolicy.shouldRenderMarkdown(text, streaming = true)) {
            AssistantMarkdownMessage(
                content = text,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        } else {
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun AgentToolTimelineCard(
    isSending: Boolean,
    traces: List<online.liukoushuiblog.hub.core.agent.AgentStepTrace>,
    onOpenRoute: (String) -> Unit = {}
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(
                    text = if (isSending) "Koog Agent 正在思考与调度工具..." else "本轮工具执行轨迹 (${traces.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            traces.forEach { step ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when (step.state) {
                        "RUNNING" -> CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        "FAILED" -> Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                        else -> Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        text = "${step.title} · ${step.summary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (step.state == "DONE" && step.dataJson.isNotBlank() && step.entityType != null) {
                    AgentResultCard(step, onOpenRoute)
                }
            }
        }
    }
}
