package online.liukoushuiblog.hub.ui.blog

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Publish
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.m3.Markdown
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.BlogDashboardStats
import online.liukoushuiblog.hub.data.model.BlogPost
import online.liukoushuiblog.hub.data.model.VanBlogCommentDto

@Composable
fun VanBlogStatsSummaryBar(
    stats: BlogDashboardStats,
    onSelectDrafts: () -> Unit,
    onSelectComments: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatMetricItem(label = "文章", value = stats.totalArticles.toString())
            StatMetricItem(
                label = "字数",
                value = if (stats.totalWordCount >= 1000) {
                    String.format("%.1fk", stats.totalWordCount / 1000f)
                } else {
                    stats.totalWordCount.toString()
                }
            )
            StatMetricItem(label = "浏览", value = stats.totalVisited.toString())
            TextButton(
                onClick = onSelectDrafts,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stats.draftCount.toString(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text("草稿箱", fontSize = 10.sp)
                }
            }
            TextButton(
                onClick = onSelectComments,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stats.waitingCommentCount.toString(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (stats.waitingCommentCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Text("待审评论", fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun StatMetricItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun VanBlogDraftsTabContent(
    drafts: List<BlogPost>,
    isLoading: Boolean,
    hasToken: Boolean,
    onEditDraft: (BlogPost) -> Unit,
    onRequestPublish: (BlogPost) -> Unit,
    onDeleteDraft: (BlogPost) -> Unit,
    onCreateDraft: () -> Unit
) {
    if (!hasToken) {
        Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                text = "请先在「设置 → 服务配置与凭据」填写 博客 Token 后查看或编辑草稿箱。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    if (isLoading && drafts.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (drafts.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("草稿箱暂无草稿", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onCreateDraft) {
                Text("新建一篇草稿")
            }
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(drafts, key = { it.id }) { draft ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = draft.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (draft.category.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = draft.category,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    if (draft.excerpt.isNotBlank()) {
                        Text(
                            text = draft.excerpt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    draft.publishTime?.let { ts ->
                        Text(
                            text = "更新于: ${DateTimeUtils.formatIsoToLocal(ts)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { onDeleteDraft(draft) }) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("删除", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        OutlinedButton(onClick = { onEditDraft(draft) }) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("编辑", fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(onClick = { onRequestPublish(draft) }) {
                            Icon(Icons.Default.Publish, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("发布", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun VanBlogCommentsTabContent(
    state: BlogCommentsUiState,
    hasToken: Boolean,
    onFilterChange: (String) -> Unit,
    onApprove: (Int) -> Unit,
    onSpam: (Int) -> Unit,
    onReply: (Int, String) -> Unit,
    onDelete: (Int) -> Unit
) {
    var replyingComment by remember { mutableStateOf<VanBlogCommentDto?>(null) }
    var replyText by remember { mutableStateOf("") }

    if (!hasToken) {
        Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                text = "请先在「设置 → 服务配置与凭据」填写 博客 Token 后审核或回复评论。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = state.statusFilter == "waiting",
                onClick = { onFilterChange("waiting") },
                label = { Text("待审核 (${state.waitingCount})") }
            )
            FilterChip(
                selected = state.statusFilter == "approved",
                onClick = { onFilterChange("approved") },
                label = { Text("已通过 (${state.approvedCount})") }
            )
            FilterChip(
                selected = state.statusFilter == "spam",
                onClick = { onFilterChange("spam") },
                label = { Text("已拦截 (${state.spamCount})") }
            )
            FilterChip(
                selected = state.statusFilter == "all",
                onClick = { onFilterChange("all") },
                label = { Text("全部") }
            )
        }

        when {
            state.isLoading && state.items.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            !state.errorMessage.isNullOrBlank() && state.items.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(state.errorMessage, color = MaterialTheme.colorScheme.error)
                }
            }
            state.items.isEmpty() -> {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("当前分类下暂无评论", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.items, key = { it.id }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = item.nick.ifBlank { "匿名访客" },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = item.url,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = item.rawComment.ifBlank { item.comment },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (item.status != "approved") {
                                        TextButton(onClick = { onApprove(item.id) }) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("通过", fontSize = 12.sp)
                                        }
                                    }
                                    if (item.status != "spam") {
                                        TextButton(onClick = { onSpam(item.id) }) {
                                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text("拦截", fontSize = 12.sp)
                                        }
                                    }
                                    TextButton(onClick = {
                                        replyText = ""
                                        replyingComment = item
                                    }) {
                                        Icon(Icons.Default.Reply, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text("回复", fontSize = 12.sp)
                                    }
                                    IconButton(onClick = { onDelete(item.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "删除评论", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    replyingComment?.let { target ->
        AlertDialog(
            onDismissRequest = { replyingComment = null },
            title = { Text("回复 ${target.nick.ifBlank { "访客" }}") },
            text = {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = { replyText = it },
                    label = { Text("管理员回复内容") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onReply(target.id, replyText)
                        replyingComment = null
                    },
                    enabled = replyText.isNotBlank()
                ) {
                    Text("发送回复")
                }
            },
            dismissButton = {
                TextButton(onClick = { replyingComment = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VanBlogEditorSheet(
    state: BlogEditorUiState,
    availableCategories: List<String>,
    onUpdate: ((BlogEditorUiState) -> BlogEditorUiState) -> Unit,
    onDismiss: () -> Unit,
    onSaveDraft: () -> Unit,
    onSavePublishedArticle: () -> Unit,
    onRequestPublish: () -> Unit,
    onUploadImageBytes: (bytes: ByteArray, fileName: String, mimeType: String) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var previewMarkdown by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri) ?: "image/jpeg"
        var fileName = "blog_image.jpg"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) fileName = cursor.getString(idx) ?: fileName
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
        if (bytes != null && bytes.isNotEmpty()) {
            onUploadImageBytes(bytes, fileName, mimeType)
        }
    }

    val categoryOptions = remember(availableCategories) {
        (availableCategories + listOf("技术踩坑", "APP", "课程复习", "Course B (Sample)")).distinct()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = when {
                    state.isEditingArticle -> "编辑已发布文章"
                    state.isEditingDraft -> "编辑 博客草稿"
                    else -> "撰写 博客"
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            OutlinedTextField(
                value = state.title,
                onValueChange = { v -> onUpdate { it.copy(title = v) } },
                label = { Text("文章标题 *") },
                singleLine = true,
                enabled = !state.isSaving,
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("分类 *", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categoryOptions.forEach { cat ->
                        FilterChip(
                            selected = state.category == cat,
                            onClick = { onUpdate { it.copy(category = cat) } },
                            label = { Text(cat, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = state.category,
                    onValueChange = { v -> onUpdate { it.copy(category = v) } },
                    label = { Text("自定义或当前分类") },
                    singleLine = true,
                    enabled = !state.isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OutlinedTextField(
                value = state.tagsInput,
                onValueChange = { v -> onUpdate { it.copy(tagsInput = v) } },
                label = { Text("标签（逗号分隔，可选）") },
                singleLine = true,
                enabled = !state.isSaving,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = !previewMarkdown,
                        onClick = { previewMarkdown = false },
                        label = { Text("编辑 Markdown", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = previewMarkdown,
                        onClick = { previewMarkdown = true },
                        label = { Text("实时预览", fontSize = 11.sp) }
                    )
                }
                TextButton(
                    onClick = { imagePicker.launch("image/*") },
                    enabled = !state.isSaving && !state.isUploadingImage
                ) {
                    if (state.isUploadingImage) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("上传插图", fontSize = 12.sp)
                }
            }

            if (previewMarkdown) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 320.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Box(
                        modifier = Modifier
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Markdown(
                            content = state.content.ifBlank { "*暂无正文*" },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                OutlinedTextField(
                    value = state.content,
                    onValueChange = { v -> onUpdate { it.copy(content = v) } },
                    label = { Text("正文内容 * (使用 <!-- more --> 分隔摘要与正文)") },
                    minLines = 8,
                    maxLines = 14,
                    enabled = !state.isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            state.errorMessage?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.isEditingArticle) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !state.isSaving,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = onSavePublishedArticle,
                        enabled = !state.isSaving && state.title.isNotBlank() && state.content.isNotBlank(),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (state.isSaving) "保存中..." else "保存更新")
                    }
                } else {
                    OutlinedButton(
                        onClick = onSaveDraft,
                        enabled = !state.isSaving && state.title.isNotBlank() && state.content.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("保存草稿")
                    }
                    Button(
                        onClick = onRequestPublish,
                        enabled = !state.isSaving && state.title.isNotBlank() && state.content.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Publish, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("公开发布")
                    }
                }
            }
        }
    }
}

@Composable
fun VanBlogPublishConfirmDialog(
    target: BlogPublishConfirmTarget,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val title = when (target) {
        is BlogPublishConfirmTarget.ExistingDraft -> target.title
        is BlogPublishConfirmTarget.NewFromEditor -> target.state.title
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认公开发布文章") },
        text = {
            Text("文章《$title》将在 博客公开发布并对所有访客可见。确认立即发布吗？")
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text("确认发布")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("再检查一下")
            }
        }
    )
}
