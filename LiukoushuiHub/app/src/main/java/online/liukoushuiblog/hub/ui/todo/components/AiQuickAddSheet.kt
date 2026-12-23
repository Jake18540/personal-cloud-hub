package online.liukoushuiblog.hub.ui.todo.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.data.model.AiParsedTodoItem
import online.liukoushuiblog.hub.data.model.TodoRecurrenceUtils
import online.liukoushuiblog.hub.ui.todo.AiQuickAddUiState

/**
 * AI 自然语言一句话快建 & 复杂任务拆解抽屉
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AiQuickAddSheet(
    state: AiQuickAddUiState,
    onSubmitHandsFree: (input: String, splitComplex: Boolean) -> Unit,
    onAnalyze: (input: String, splitComplex: Boolean) -> Unit,
    onUpdateDraft: (index: Int, updated: AiParsedTodoItem) -> Unit,
    onRemoveDraft: (index: Int) -> Unit,
    onUpdateFallbackText: (String) -> Unit = {},
    onConfirmFallbackText: () -> Unit = {},
    onDismissFallbackText: () -> Unit = {},
    onCommitAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    var splitComplex by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val submitHandsFree = {
        val text = inputText.trim()
        if (text.isNotBlank()) {
            onSubmitHandsFree(text, splitComplex)
            inputText = ""
            splitComplex = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!state.isSubmitting) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    text = "AI 一句话快建待办",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                label = { Text("输入自然语言待办或想拆解的目标") },
                placeholder = { Text("例如：明天早9点强提醒交电费，每月一次") },
                minLines = 2,
                maxLines = 4,
                enabled = !state.isAnalyzing && !state.isSubmitting,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "明天9点强提醒交电费，高优",
                    "每周五下午5点整理周报",
                    "准备期末答辩"
                ).forEach { sample ->
                    Surface(
                        onClick = {
                            if (!state.isAnalyzing && !state.isSubmitting) {
                                inputText = sample
                                if (sample == "准备期末答辩") splitComplex = true
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = "💡 $sample",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = splitComplex,
                    onClick = { if (!state.isSubmitting) splitComplex = !splitComplex },
                    shape = RoundedCornerShape(50),
                    label = { Text("⚡ 自动拆解", fontSize = 12.sp) }
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { onAnalyze(inputText, splitComplex) },
                        enabled = inputText.isNotBlank() && !state.isAnalyzing && !state.isSubmitting,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        if (state.isAnalyzing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("预览中...", fontSize = 13.sp)
                        } else {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("预览", fontSize = 13.sp)
                        }
                    }

                    Button(
                        onClick = submitHandsFree,
                        enabled = inputText.isNotBlank() && !state.isSubmitting,
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text("立即生成", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.errorMessage,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // E23：解析失败确认卡 —— 保留原文、可手改后确认，绝不静默丢
            state.fallbackText?.let { fallback ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "AI 解析失败，已保留原文（可手动修改后确认）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        OutlinedTextField(
                            value = fallback,
                            onValueChange = onUpdateFallbackText,
                            label = { Text("原文/待办内容") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onConfirmFallbackText, enabled = fallback.isNotBlank()) {
                                Text("确认原文并生成草稿")
                            }
                            OutlinedButton(onClick = onDismissFallbackText) { Text("放弃") }
                        }
                    }
                }
            }

            if (state.drafts.isNotEmpty()) {
                val previewHeader = if (state.isAnalyzing) {
                    "流式解析中，已识别 ${state.drafts.size} 项..."
                } else {
                    "解析预览 (${state.drafts.size} 项，可微调后批量入库)"
                }
                Text(
                    text = previewHeader,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.drafts.forEachIndexed { index, draft ->
                        AiDraftPreviewCard(
                            draft = draft,
                            enabled = !state.isSubmitting,
                            onUpdate = { updated -> onUpdateDraft(index, updated) },
                            onRemove = { onRemoveDraft(index) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Button(
                    onClick = onCommitAll,
                    enabled = state.drafts.any { it.title.isNotBlank() } && !state.isAnalyzing && !state.isSubmitting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在创建...")
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.PlaylistAddCheck,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("全部加入待办 (${state.drafts.count { it.title.isNotBlank() }} 项)")
                    }
                }
            }
        }
    }
}

@Composable
private fun AiDraftPreviewCard(
    draft: AiParsedTodoItem,
    enabled: Boolean,
    onUpdate: (AiParsedTodoItem) -> Unit,
    onRemove: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draft.title,
                    onValueChange = { onUpdate(draft.copy(title = it)) },
                    label = { Text("任务标题") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRemove, enabled = enabled) {
                    Icon(Icons.Default.Close, contentDescription = "移除此项")
                }
            }

            if (draft.description.isNotBlank()) {
                Text(
                    text = draft.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = draft.isUrgent,
                    onClick = { if (enabled) onUpdate(draft.copy(isUrgent = !draft.isUrgent)) },
                    label = { Text(if (draft.isUrgent) "强提醒已开" else "强提醒", fontSize = 11.sp) }
                )
                FilterChip(
                    selected = draft.priority > 0,
                    onClick = {
                        if (enabled) {
                            val nextPrio = (draft.priority + 1) % 4
                            onUpdate(draft.copy(priority = nextPrio))
                        }
                    },
                    label = {
                        val prioText = when (draft.priority) {
                            3 -> "高优"
                            2 -> "中优"
                            1 -> "低优"
                            else -> "普通"
                        }
                        Text("优先级: $prioText", fontSize = 11.sp)
                    }
                )
                if (!draft.dueDate.isNullOrBlank()) {
                    SuggestionChip(
                        onClick = {},
                        label = { Text("截止: ${draft.dueDate}", fontSize = 11.sp) }
                    )
                }
                val recLabel = TodoRecurrenceUtils.formatLabel(draft.repeatAfter, draft.repeatMode)
                if (recLabel.isNotBlank()) {
                    TodoRecurrenceBadge(label = recLabel)
                }
            }
        }
    }
}
