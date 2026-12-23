package online.liukoushuiblog.hub.ui.memos.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import java.net.URLEncoder
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import online.liukoushuiblog.hub.data.model.MemoDto
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 判定当前便签是否为系统/用户问题反馈
 */
internal fun isFeedbackMemo(memo: MemoDto): Boolean {
    return memo.tags.contains("反馈") ||
        memo.content.contains("#反馈") ||
        memo.content.contains("<!-- feedback:v1")
}

private data class ParsedFeedbackMeta(
    val title: String,
    val description: String,
    val type: String?,
    val severity: String?,
    val device: String?,
    val android: String?,
    val version: String?,
    val repro: String?,
    val contact: String?
)

private fun parseFeedbackMemo(content: String): ParsedFeedbackMeta {
    val jsonBlock = Regex("""<!--\s*feedback:v1\s*([\s\S]*?)\s*-->""").find(content)?.groups?.get(1)?.value
    val jsonType = jsonBlock?.let { Regex(""""type"\s*:\s*"([^"]+)"""").find(it)?.groups?.get(1)?.value }
    val jsonSeverity = jsonBlock?.let { Regex(""""severity"\s*:\s*"([^"]+)"""").find(it)?.groups?.get(1)?.value }
    val jsonDevice = jsonBlock?.let { Regex(""""device"\s*:\s*"([^"]+)"""").find(it)?.groups?.get(1)?.value }
    val jsonAndroid = jsonBlock?.let { Regex(""""android"\s*:\s*"([^"]+)"""").find(it)?.groups?.get(1)?.value }
    val jsonVersion = jsonBlock?.let { Regex(""""version"\s*:\s*"([^"]+)"""").find(it)?.groups?.get(1)?.value }

    val mdType = Regex("""\*\*类型\*\*：\s*([^\s｜|]+)""").find(content)?.groups?.get(1)?.value
    val mdSeverity = Regex("""\*\*级别\*\*：\s*([^\s｜|]+)""").find(content)?.groups?.get(1)?.value
    val mdDevice = Regex("""\*\*机型\*\*：\s*([^\n｜|]+)""").find(content)?.groups?.get(1)?.value?.trim()
    val mdAndroid = Regex("""\*\*系统\*\*：\s*Android\s*([^\n｜|]+)""").find(content)?.groups?.get(1)?.value?.trim()
    val mdVersion = Regex("""\*\*版本\*\*：\s*([^\n｜|]+)""").find(content)?.groups?.get(1)?.value?.trim()

    val title = Regex("""##\s*标题\s*\n\s*(.*?)(?:\n|$)""").find(content)?.groups?.get(1)?.value?.trim()
        ?: Regex("""【反馈】\s*(.*?)(?:\n|$)""").find(content)?.groups?.get(1)?.value?.trim()
        ?: Regex("""##\s+(.*?)(?:\n|$)""").find(content)?.groups?.get(1)?.value?.trim()
        ?: "用户反馈"

    val descMatch = Regex("""##\s*描述\s*\n\s*([\s\S]*?)(?=\n##|\n<!--|$)""").find(content)?.groups?.get(1)?.value?.trim()
    val description = if (!descMatch.isNullOrBlank()) {
        descMatch
    } else {
        content
            .replace(Regex("""<!--[\s\S]*?-->"""), "")
            .replace(Regex("""#[^\s]+"""), "")
            .replace(Regex("""【反馈】[^\n]*"""), "")
            .replace(Regex("""##[^\n]*"""), "")
            .replace(Regex("""\*\*类型\*\*：[^\n]*"""), "")
            .replace(Regex("""\*\*版本\*\*：[^\n]*"""), "")
            .replace(Regex("""\*\*入口\*\*：[^\n]*"""), "")
            .trim()
    }

    val reproMatch = Regex("""##\s*复现步骤\s*\n\s*([\s\S]*?)(?=\n##|\n<!--|$)""").find(content)?.groups?.get(1)?.value?.trim()
    val repro = if (reproMatch.isNullOrBlank() || reproMatch == "（无）" || reproMatch == "(无)") null else reproMatch

    val contactMatch = Regex("""##\s*联系方式\s*\n\s*([\s\S]*?)(?=\n##|\n<!--|$)""").find(content)?.groups?.get(1)?.value?.trim()
    val contact = if (contactMatch.isNullOrBlank() || contactMatch == "（未填写）" || contactMatch == "(未填写)") null else contactMatch

    return ParsedFeedbackMeta(
        title = title.ifBlank { "用户反馈" },
        description = description.ifBlank { "无具体描述" },
        type = jsonType ?: mdType ?: "other",
        severity = jsonSeverity ?: mdSeverity ?: "medium",
        device = jsonDevice ?: mdDevice,
        android = jsonAndroid ?: mdAndroid,
        version = jsonVersion ?: mdVersion,
        repro = repro,
        contact = contact
    )
}

/**
 * 反馈便签微提醒卡片（轻量微卡片，替代大段系统/设备元数据与冗长正文）
 */
@Composable
internal fun FeedbackMicroCard(
    memo: MemoDto,
    onDelete: () -> Unit,
    onConvertToTodo: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onTagClick: (String) -> Unit
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    val meta = remember(memo.content) { parseFeedbackMemo(memo.content) }
    val formattedTime = remember(memo.createTime) { formatDateTime(memo.createTime).ifBlank { "刚刚" } }

    val typeLabel = when (meta.type) {
        "bug" -> "问题"
        "feature" -> "需求"
        "ui" -> "体验"
        "performance" -> "性能"
        else -> "反馈"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.5.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Feedback,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                    ) {
                        Text(
                            text = "反馈微提醒 · $typeLabel",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = formattedTime,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "操作",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("复制内容") },
                            onClick = {
                                showMenu = false
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("反馈内容", "${meta.title}\n${meta.description}"))
                                Toast.makeText(context, "已复制反馈简讯", Toast.LENGTH_SHORT).show()
                            },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) }
                        )
                        DropdownMenuItem(
                            text = { Text("转为待办任务") },
                            onClick = {
                                showMenu = false
                                onConvertToTodo()
                            },
                            leadingIcon = { Icon(Icons.Default.TaskAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        )
                        DropdownMenuItem(
                            text = { Text("删除提醒", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                showMenu = false
                                onDelete()
                            },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(3.dp))

            Text(
                text = meta.title,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = meta.description,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 2.dp)
            )

            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
                if (!meta.repro.isNullOrBlank()) {
                    Text(
                        text = "复现：${meta.repro}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!meta.contact.isNullOrBlank()) {
                    Text(
                        text = "联系：${meta.contact}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val diagInfo = listOfNotNull(
                    meta.device?.let { "机型: $it" },
                    meta.android?.let { "系统: Android $it" },
                    meta.version?.let { "版本: v$it" }
                ).joinToString(" ｜ ")
                if (diagInfo.isNotBlank()) {
                    Text(
                        text = diagInfo,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { expanded = !expanded },
                    color = Color.Transparent,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (expanded) "收起" else "诊断详情",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

/**
 * 单条小日记卡片组件（支持小型日记结构化头部：日期、天气徽章、多图网格与正文）
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun DiaryMemoCard(
    memo: MemoDto,
    memosBaseUrl: String,
    currentUserId: String? = null,
    currentUsername: String? = null,
    currentUserRole: String = "USER",
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConvertToTodo: () -> Unit,
    onTagClick: (String) -> Unit,
    onImageClick: (String, List<String>, Int) -> Unit
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }

    val isLocal = memo.name.startsWith("memos/local_")
    val isAuthor = when {
        isLocal -> true
        !currentUserId.isNullOrBlank() && memo.creator == currentUserId -> true
        !currentUsername.isNullOrBlank() && (
            memo.creator == currentUsername ||
                memo.creator?.substringAfter("users/")?.equals(currentUsername, ignoreCase = true) == true ||
                memo.creatorName?.equals(currentUsername, ignoreCase = true) == true
            ) -> true
        else -> false
    }
    val isAdmin = currentUserRole.equals("ADMIN", ignoreCase = true)
    val canEdit = isAuthor
    val canDelete = isAuthor || isAdmin

    val displayContent = memo.displayContent
    val diaryHeaderRegex = Regex("^📅\\s*([^·\\n]+)(?:\\s*·\\s*([^\\n]+))?")
    val matchResult = diaryHeaderRegex.find(displayContent.trim())

    val isDiaryFormat = matchResult != null
    val diaryDate = matchResult?.groups?.get(1)?.value?.trim().orEmpty()
    val diaryWeather = matchResult?.groups?.get(2)?.value?.trim().orEmpty()
    val diaryBody = if (isDiaryFormat) {
        displayContent.trim().substringAfter("\n", "").trim()
    } else {
        displayContent
    }

    val images = remember(memo, memosBaseUrl) { extractMemoImages(memo, memosBaseUrl) }

    val (finalBody, footerTags) = remember(diaryBody, memo.tags) {
        val stripped = diaryBody
            .replace(Regex("""<!--[\s\S]*?-->"""), "")
            .replace(Regex("""!\[.*?\]\([^\)]+\)"""), "")
            .trim()
        splitBodyAndFooterTags(stripped, memo.tags)
    }

    val topMetaLine = remember(isDiaryFormat, diaryDate, diaryWeather, memo.createTime) {
        if (isDiaryFormat && diaryDate.isNotBlank()) {
            formatCompactCardMetaLine(
                diaryDate = diaryDate,
                timeStr = formatTimeOnly(memo.createTime),
                diaryWeather = diaryWeather
            )
        } else {
            formatDateTime(memo.createTime).ifBlank { "刚刚" }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = { if (isSelectionMode) onToggleSelect() },
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(14.dp),
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            // 顶部单行紧凑元信息栏：独占全宽展示完整时间与城市天气 + 右侧操作按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = topMetaLine,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (isSelectionMode) {
                    IconButton(onClick = onToggleSelect, modifier = Modifier.size(24.dp)) {
                        Icon(
                            imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = if (isSelected) "取消选中" else "选中",
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    CardActionMenu(
                        showMenu = showMenu,
                        onShowMenuChange = { showMenu = it },
                        onCopy = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val toastMsg = if (isDiaryFormat) "已复制日记内容" else "已复制内容"
                            clipboard.setPrimaryClip(ClipData.newPlainText("日记内容", memo.displayContent))
                            Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
                        },
                        onEdit = onEdit,
                        onDelete = onDelete,
                        onConvertToTodo = onConvertToTodo,
                        canEdit = canEdit,
                        canDelete = canDelete
                    )
                }
            }

            if (finalBody.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                HighlightTagsText(
                    content = finalBody,
                    onTagClick = onTagClick
                )
            }

            if (images.isNotEmpty()) {
                MemoPhotoGrid(
                    images = images,
                    onImageClick = onImageClick
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    footerTags.take(4).forEach { tag ->
                        Surface(
                            onClick = { onTagClick(tag) },
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        ) {
                            Text(
                                text = "#$tag",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (images.isNotEmpty()) {
                        Text(
                            text = "${images.size} 张图",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AuthorBadge(
                        isAuthor = isAuthor,
                        creatorName = memo.creatorName ?: memo.creator?.substringAfter("users/")
                    )
                    VisibilityBadge(visibility = memo.visibility)
                }
            }
        }
    }
}

/**
 * 响应式日记多图九宫格展示组件：
 * 1张图：宽幅大图呈现
 * 2或4张图：2列精简网格
 * 3或5+张图：3列经典九宫格排版
 */
@Composable
private fun MemoPhotoGrid(
    images: List<String>,
    onImageClick: (String, List<String>, Int) -> Unit
) {
    if (images.size == 1) {
        val url = images[0]
        Card(
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { onImageClick(url, images, 0) }
        ) {
            AsyncImage(
                model = url,
                contentDescription = "日记配图",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 240.dp)
            )
        }
        return
    }

    val columns = if (images.size == 2 || images.size == 4) 2 else 3
    val chunked = images.chunked(columns)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        chunked.forEachIndexed { rowIndex, rowImages ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowImages.forEachIndexed { colIndex, url ->
                    val index = rowIndex * columns + colIndex
                    Card(
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onImageClick(url, images, index) }
                    ) {
                        AsyncImage(
                            model = url,
                            contentDescription = "日记配图",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                if (columns == 3) {
                    repeat(3 - rowImages.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * 提取便签的所有图片下载与访问链接（支持外部图床、Memos 内置附件与 Markdown 图片）
 */
internal fun extractMemoImages(memo: MemoDto, memosBaseUrl: String): List<String> {
    val base = memosBaseUrl.trimEnd('/')
    val attachmentUrls = memo.attachments.mapNotNull { att ->
        if (!att.externalLink.isNullOrBlank()) {
            att.externalLink
        } else if (!att.name.isNullOrBlank() && !att.filename.isNullOrBlank()) {
            val namePart = att.name.removePrefix("/")
            val encodedFilename = Uri.encode(att.filename)
                ?: URLEncoder.encode(att.filename, "UTF-8").replace("+", "%20")
            if (namePart.startsWith("attachments/")) {
                "$base/file/$namePart/$encodedFilename"
            } else {
                "$base/file/attachments/$namePart/$encodedFilename"
            }
        } else {
            null
        }
    }

    val markdownImageUrls = Regex("""!\[.*?\]\(([^\s\)]+)\)""")
        .findAll(memo.content)
        .mapNotNull { match ->
            val raw = match.groupValues[1].trim()
            when {
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                raw.startsWith("/") -> "$base$raw"
                raw.isNotBlank() -> "$base/$raw"
                else -> null
            }
        }
        .toList()

    return (attachmentUrls + markdownImageUrls).distinct()
}

@Composable
private fun AuthorBadge(
    isAuthor: Boolean,
    creatorName: String?,
    modifier: Modifier = Modifier
) {
    if (isAuthor) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
            modifier = modifier
        ) {
            Text(
                text = "我的便签",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    } else {
        val displayName = creatorName?.ifBlank { null } ?: "成员"
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
            modifier = modifier
        ) {
            Text(
                text = displayName,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = 96.dp)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun VisibilityBadge(visibility: String) {
    val (visText, visColor) = when (visibility.uppercase()) {
        "PUBLIC" -> "公开" to MaterialTheme.colorScheme.primary
        "PROTECTED" -> "成员" to MaterialTheme.colorScheme.tertiary
        else -> "私密" to MaterialTheme.colorScheme.outline
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = visColor.copy(alpha = 0.12f)
    ) {
        Text(
            text = visText,
            color = visColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun CardActionMenu(
    showMenu: Boolean,
    onShowMenuChange: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConvertToTodo: () -> Unit,
    canEdit: Boolean = true,
    canDelete: Boolean = true
) {
    Box {
        IconButton(
            onClick = { onShowMenuChange(true) },
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "更多操作",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { onShowMenuChange(false) }
        ) {
            DropdownMenuItem(
                text = { Text("转为待办") },
                leadingIcon = { Icon(Icons.Default.TaskAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                onClick = {
                    onShowMenuChange(false)
                    onConvertToTodo()
                }
            )
            DropdownMenuItem(
                text = { Text("复制全文") },
                leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                onClick = {
                    onShowMenuChange(false)
                    onCopy()
                }
            )
            if (canEdit) {
                DropdownMenuItem(
                    text = { Text("编辑日记") },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    onClick = {
                        onShowMenuChange(false)
                        onEdit()
                    }
                )
            }
            if (canDelete) {
                DropdownMenuItem(
                    text = { Text("删除日记", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = {
                        onShowMenuChange(false)
                        onDelete()
                    }
                )
            }
        }
    }
}

/**
 * 顶部天气概览条
 */
@Composable
internal fun WeatherOverviewBanner(
    todayDate: String,
    currentWeather: String,
    isFetching: Boolean,
    hasLocationPermission: Boolean,
    onRequestPermission: () -> Unit,
    onRefreshWeather: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = todayDate,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "·",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = currentWeather,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!hasLocationPermission) {
                    FilledTonalButton(
                        onClick = onRequestPermission,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MyLocation,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("按定位", fontSize = 11.sp)
                    }
                } else {
                    IconButton(
                        onClick = onRefreshWeather,
                        modifier = Modifier.size(28.dp)
                    ) {
                        if (isFetching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "刷新定位天气",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 针对 #标签 进行高亮并支持点击筛选的文本呈现组件
 */
@Composable
private fun HighlightTagsText(
    content: String,
    onTagClick: (String) -> Unit
) {
    val tagRegex = Regex("#([\\w\\u4e00-\\u9fa5]+)")
    val primaryColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurface

    val annotatedString = remember(content, primaryColor, textColor) {
        buildAnnotatedString {
            var lastIndex = 0
            tagRegex.findAll(content).forEach { match ->
                append(content.substring(lastIndex, match.range.first))
                val tagName = match.groupValues[1]
                pushLink(
                    LinkAnnotation.Clickable(
                        tag = "TAG",
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = primaryColor,
                                fontWeight = FontWeight.Bold
                            )
                        ),
                        linkInteractionListener = { onTagClick(tagName) }
                    )
                )
                append(match.value)
                pop()
                lastIndex = match.range.last + 1
            }
            if (lastIndex < content.length) {
                append(content.substring(lastIndex))
            }
        }
    }

    Text(
        text = annotatedString,
        style = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 15.sp,
            lineHeight = 22.sp
        ),
        color = textColor
    )
}

private fun formatIsoTimestamp(isoString: String?, pattern: String, fallback: (String) -> String): String {
    if (isoString.isNullOrBlank()) return ""
    val formatter = DateTimeFormatter.ofPattern(pattern)
    return try {
        Instant.parse(isoString).atZone(ZoneId.systemDefault()).format(formatter)
    } catch (_: Exception) {
        try {
            LocalDateTime.parse(isoString.replace(" ", "T")).format(formatter)
        } catch (_: Exception) {
            fallback(isoString)
        }
    }
}

private fun formatTimeOnly(isoString: String?): String =
    formatIsoTimestamp(isoString, "HH:mm") { raw ->
        val timePart = raw.substringAfter("T", "").take(5)
        if (timePart.contains(":")) timePart else raw.takeLast(5)
    }

private fun formatDateTime(isoString: String?): String =
    formatIsoTimestamp(isoString, "yyyy-MM-dd HH:mm") { raw ->
        raw.take(16).replace("T", " ")
    }
