package online.liukoushuiblog.hub.ui.share

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.rag.LocalRagEngine
import online.liukoushuiblog.hub.core.util.ImageCompressor
import online.liukoushuiblog.hub.core.util.WebClipHelper
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.MemosRepository
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.ui.theme.LiukoushuiHubTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * 系统级分享直达与快捷收集 Activity
 * 响应来自微信、浏览器、知乎等第三方 App 的 ACTION_SEND Intent，
 * 提供半透明 BottomSheet，支持一键存为 日记或转化为 Vikunja任务。
 */
@AndroidEntryPoint
class ShareTargetActivity : ComponentActivity() {

    @Inject
    lateinit var memosRepository: MemosRepository

    @Inject
    lateinit var todoRepository: TodoRepository

    @Inject
    lateinit var tokenManager: TokenManager

    @Inject
    lateinit var deepSeekAiRepository: DeepSeekAiRepository

    @Inject
    lateinit var localRagEngine: LocalRagEngine

    @Inject
    lateinit var hubAccountVault: online.liukoushuiblog.hub.core.security.HubAccountVault

    @Inject
    lateinit var privacyLockManager: online.liukoushuiblog.hub.core.security.PrivacyLockManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 安全守卫：保险库未解锁时禁止通过外部 Share Intent 绕过鉴权写入日记/待办
        if (hubAccountVault.authPhase.value != online.liukoushuiblog.hub.core.security.HubAuthPhase.UNLOCKED) {
            Toast.makeText(this, "请先打开应用并解锁账号后再分享收集", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        // 解析传入数据
        val receivedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""

        val imageUri: Uri? = if (intent.type?.startsWith("image/") == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        } else {
            null
        }

        setContent {
            LiukoushuiHubTheme {
                ShareTargetBottomSheet(
                    initialText = receivedText,
                    imageUri = imageUri,
                    onDismiss = { finish() },
                    onAiClipWeb = { currentText, onResult ->
                        clipWebUrlToMemo(currentText, onResult)
                    },
                    onAiExtractTodo = { currentText, onResult ->
                        extractTodoWithAi(currentText, imageUri, onResult)
                    },
                    onSaveMemo = { content, visibility, onComplete ->
                        saveMemo(content, visibility, imageUri, onComplete)
                    },
                    onSaveTodo = { title, description, priority, dueDate, onComplete ->
                        saveTodo(title, description, priority, dueDate, onComplete)
                    }
                )
            }
        }
    }

    private fun clipWebUrlToMemo(
        currentText: String,
        onResult: (Result<String>) -> Unit
    ) {
        val url = WebClipHelper.extractFirstHttpUrl(currentText)
        if (url == null) {
            onResult(Result.failure(IllegalArgumentException("未检测到可剪藏的网页链接")))
            return
        }
        lifecycleScope.launch {
            try {
                val clip = WebClipHelper.fetchWebClip(url, timeoutMs = 5000L)
                val summaryRes = deepSeekAiRepository.summarizeWebClipForMemo(
                    url = url,
                    clipContent = clip,
                    originalShareText = currentText
                )
                val finalMarkdown = summaryRes.getOrElse {
                    val title = clip?.title?.ifBlank { null } ?: "网页剪藏"
                    val snippet = clip?.bodySnippet?.take(280).orEmpty()
                    buildString {
                        append("📌 **").append(title).append("**\n\n")
                        if (snippet.isNotBlank()) append(snippet).append("\n\n")
                        append("🔗 ").append(url).append("\n#剪藏")
                    }
                }
                onResult(Result.success(finalMarkdown))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(Result.failure(e))
            }
        }
    }

    private fun extractTodoWithAi(
        currentText: String,
        imageUri: Uri?,
        onResult: (Result<online.liukoushuiblog.hub.data.model.AiTodoExtractionResult>) -> Unit
    ) {
        lifecycleScope.launch {
            try {
                val res = if (imageUri != null) {
                    val compressed = ImageCompressor.compressImage(this@ShareTargetActivity, imageUri).getOrThrow()
                    deepSeekAiRepository.analyzeImageToTodo(
                        textHint = currentText,
                        base64Image = compressed.base64Content,
                        mimeType = compressed.mimeType
                    )
                } else {
                    deepSeekAiRepository.analyzeMemoToTodo(currentText)
                }
                onResult(res)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(Result.failure(e))
            }
        }
    }

    private fun saveMemo(
        content: String,
        visibility: String,
        imageUri: Uri?,
        onComplete: (Boolean) -> Unit
    ) {
        lifecycleScope.launch {
            var completedSuccess = false
            try {
                withTimeout(30_000L) {
                    val attachments = mutableListOf<MemoAttachmentDto>()
                    if (imageUri != null) {
                        val compressResult = ImageCompressor.compressImage(this@ShareTargetActivity, imageUri)
                        if (compressResult.isFailure) {
                            val err = compressResult.exceptionOrNull()?.localizedMessage ?: "图片处理失败"
                            Toast.makeText(this@ShareTargetActivity, err, Toast.LENGTH_LONG).show()
                            return@withTimeout
                        }
                        val compressed = compressResult.getOrThrow()
                        val attResult = memosRepository.uploadOrStageAttachment(
                            localImagesDir = File(filesDir, "local_memos_images"),
                            filename = compressed.filename,
                            mimeType = compressed.mimeType,
                            base64Content = compressed.base64Content,
                            rawBytes = compressed.bytes
                        )
                        if (attResult.isFailure) {
                            Toast.makeText(
                                this@ShareTargetActivity,
                                "图片暂存与上传失败: ${attResult.exceptionOrNull()?.localizedMessage}",
                                Toast.LENGTH_LONG
                            ).show()
                            return@withTimeout
                        }
                        attachments.add(attResult.getOrThrow())
                    }

                    memosRepository.createMemo(
                        content = content,
                        visibility = visibility,
                        attachments = attachments
                    ).fold(
                        onSuccess = { created ->
                            completedSuccess = true
                            onComplete(true)
                            runCatching {
                                localRagEngine.indexSingleText(
                                    sourceType = "memo",
                                    sourceId = created.name,
                                    title = content.lineSequence().firstOrNull()?.take(40) ?: "系统分享剪藏",
                                    content = content
                                )
                            }
                            val msg = if (created.name.startsWith("memos/local_") && tokenManager.getCachedMemosToken().isNotBlank()) {
                                "图片与便签已暂存离线队列，联网自动同步"
                            } else {
                                "已存入 日记"
                            }
                            Toast.makeText(this@ShareTargetActivity, msg, Toast.LENGTH_SHORT).show()
                            finish()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@ShareTargetActivity, "保存失败: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                    )
                }
            } catch (_: TimeoutCancellationException) {
                Toast.makeText(this@ShareTargetActivity, "保存超时，请重试", Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@ShareTargetActivity, "保存异常: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            } finally {
                if (!completedSuccess) {
                    onComplete(false)
                }
            }
        }
    }

    private fun saveTodo(
        title: String,
        description: String,
        priority: Int,
        dueDate: String?,
        onComplete: (Boolean) -> Unit
    ) {
        lifecycleScope.launch {
            var completedSuccess = false
            try {
                withTimeout(30_000L) {
                    todoRepository.createTask(
                        title = title,
                        description = description,
                        priority = priority,
                        dueDate = dueDate
                    ).fold(
                        onSuccess = { created ->
                            completedSuccess = true
                            onComplete(true)
                            runCatching {
                                localRagEngine.indexSingleText(
                                    sourceType = "todo",
                                    sourceId = created.id.toString(),
                                    title = title,
                                    content = "$title $description".trim()
                                )
                            }
                            Toast.makeText(this@ShareTargetActivity, "已成功创建 待办", Toast.LENGTH_SHORT).show()
                            finish()
                        },
                        onFailure = { e ->
                            Toast.makeText(this@ShareTargetActivity, "创建待办失败: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                    )
                }
            } catch (_: TimeoutCancellationException) {
                Toast.makeText(this@ShareTargetActivity, "创建待办超时，请重试", Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(this@ShareTargetActivity, "创建待办异常: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            } finally {
                if (!completedSuccess) {
                    onComplete(false)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareTargetBottomSheet(
    initialText: String,
    imageUri: Uri?,
    onDismiss: () -> Unit,
    onAiClipWeb: (currentText: String, onResult: (Result<String>) -> Unit) -> Unit,
    onAiExtractTodo: (currentText: String, onResult: (Result<online.liukoushuiblog.hub.data.model.AiTodoExtractionResult>) -> Unit) -> Unit,
    onSaveMemo: (content: String, visibility: String, onComplete: (Boolean) -> Unit) -> Unit,
    onSaveTodo: (title: String, description: String, priority: Int, dueDate: String?, onComplete: (Boolean) -> Unit) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // 默认模式：如果有图片分享，优先 Memos；否则默认 Memos
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    // Memos 状态
    var memoContent by rememberSaveable { mutableStateOf(initialText) }
    var memoVisibility by rememberSaveable { mutableStateOf("PRIVATE") }
    var isAiClipping by remember { mutableStateOf(false) }

    // Todo 状态
    val defaultTitle = remember(initialText) {
        val firstLine = initialText.trim().lines().firstOrNull()
            ?.let { online.liukoushuiblog.hub.data.repository.MemoToTaskUseCase.cleanHeadlineTitle(it) }
            .orEmpty()
        if (firstLine.length > 40) firstLine.take(40) + "..." else firstLine
    }
    var todoTitle by rememberSaveable { mutableStateOf(defaultTitle.ifBlank { "外部分享待办" }) }
    var todoDescription by rememberSaveable { mutableStateOf(initialText) }
    var todoPriority by rememberSaveable { mutableIntStateOf(0) }
    var todoDueDate by rememberSaveable { mutableStateOf<String?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }
    var isAiExtractingTodo by remember { mutableStateOf(false) }
    val detectedUrl = remember(memoContent) { WebClipHelper.extractFirstHttpUrl(memoContent) }

    var isSubmitting by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // 头部导航与关闭按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "快速收集",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "关闭",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 模式选择分段器 (Memos vs Vikunja)
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth()
            ) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                ) {
                    Text("存为日记", fontSize = 13.sp)
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = {
                        Icon(
                            imageVector = Icons.Default.TaskAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                ) {
                    Text("建为待办", fontSize = 13.sp)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (selectedTab == 0) {
                // ==================== 日记模式 ====================
                if (detectedUrl != null) {
                    OutlinedButton(
                        onClick = {
                            isAiClipping = true
                            onAiClipWeb(memoContent) { res ->
                                isAiClipping = false
                                res.onSuccess { summary ->
                                    memoContent = summary
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        "剪藏摘要失败，已保留原链接: ${err.localizedMessage ?: ""}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        enabled = !isAiClipping && !isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        if (isAiClipping) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在抓取网页并提炼 AI 剪藏摘要...", fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("✨ AI 网页剪藏至日记", fontSize = 13.sp)
                        }
                    }
                }

                OutlinedTextField(
                    value = memoContent,
                    onValueChange = { memoContent = it },
                    label = { Text("便签正文 (支持 Markdown)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 快捷标签胶囊
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("加标签:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val quickTags = listOf("灵感", "待办", "链接", "备忘")
                    quickTags.forEach { tag ->
                        SuggestionChip(
                            onClick = {
                                val tagText = "#$tag "
                                if (!memoContent.contains(tagText)) {
                                    memoContent = if (memoContent.isBlank()) tagText else "$memoContent\n$tagText"
                                }
                            },
                            label = { Text("#$tag", fontSize = 11.sp) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 权限设置
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("权限:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val visOptions = listOf("PRIVATE" to "私密", "PROTECTED" to "成员", "PUBLIC" to "公开")
                    visOptions.forEach { (key, label) ->
                        FilterChip(
                            selected = memoVisibility == key,
                            onClick = { memoVisibility = key },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }

                // 若有图片附件预览
                if (imageUri != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("图片附件:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(4.dp))
                    AsyncImage(
                        model = imageUri,
                        contentDescription = "分享图片",
                        modifier = Modifier
                            .size(80.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Crop
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = {
                        if (memoContent.isNotBlank() || imageUri != null) {
                            isSubmitting = true
                            onSaveMemo(memoContent.trim(), memoVisibility) { success ->
                                if (!success) isSubmitting = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSubmitting && (memoContent.isNotBlank() || imageUri != null)
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("立即保存到日记")
                }

            } else {
                // ==================== Vikunja模式 ====================
                if (imageUri != null || todoDescription.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            isAiExtractingTodo = true
                            onAiExtractTodo(todoDescription.ifBlank { todoTitle }) { res ->
                                isAiExtractingTodo = false
                                res.onSuccess { extracted ->
                                    if (extracted.title.isNotBlank()) todoTitle = extracted.title
                                    if (extracted.description.isNotBlank()) todoDescription = extracted.description
                                    todoPriority = extracted.priority.coerceIn(0, 3)
                                    extracted.dueDate?.takeIf { it.isNotBlank() }?.let { todoDueDate = it }
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        "AI 提炼失败: ${err.localizedMessage ?: "请手动微调"}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        enabled = !isAiExtractingTodo && !isSubmitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                    ) {
                        if (isAiExtractingTodo) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (imageUri != null) "正在识别截图内容提炼待办..." else "正在 AI 提炼待办...", fontSize = 12.sp)
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (imageUri != null) "✨ AI 识图提炼待办" else "✨ AI 智能提炼待办字段", fontSize = 13.sp)
                        }
                    }
                }

                OutlinedTextField(
                    value = todoTitle,
                    onValueChange = { todoTitle = it },
                    label = { Text("待办任务标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = todoDescription,
                    onValueChange = { todoDescription = it },
                    label = { Text("任务详情 / 链接 (可选)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 160.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 优先级选择
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("优先级:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val priorities = listOf(
                        0 to "普通",
                        1 to "低优",
                        2 to "中优",
                        3 to "高优"
                    )
                    priorities.forEach { (p, label) ->
                        FilterChip(
                            selected = todoPriority == p,
                            onClick = { todoPriority = p },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 截止日期 (可选)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "截止日期: ${todoDueDate ?: "未设置"}",
                        fontSize = 12.sp,
                        color = if (todoDueDate != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        if (todoDueDate != null) {
                            TextButton(onClick = { todoDueDate = null }) {
                                Text("清除", fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = { showDatePicker = true }) {
                            Text(if (todoDueDate == null) "设置日期" else "修改", fontSize = 12.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = {
                        if (todoTitle.isNotBlank()) {
                            isSubmitting = true
                            onSaveTodo(todoTitle.trim(), todoDescription.trim(), todoPriority, todoDueDate) { success ->
                                if (!success) isSubmitting = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSubmitting && todoTitle.isNotBlank()
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("立即创建待办")
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).apply {
                                timeZone = java.util.TimeZone.getTimeZone("UTC")
                            }
                            todoDueDate = formatter.format(Date(millis))
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("取消")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}
