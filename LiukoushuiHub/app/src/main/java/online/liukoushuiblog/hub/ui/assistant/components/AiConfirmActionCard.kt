package online.liukoushuiblog.hub.ui.assistant.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.core.agent.ConfirmCardStatus
import online.liukoushuiblog.hub.core.agent.PendingActionCardPayload

/**
 * Agent 写操作确认卡组件（对应 03-ai.webp & ui-spec.md）：
 * 支持 PENDING 状态内联参数微调、EXECUTING 防重禁用、NEEDS_VERIFICATION 冷启动自愈提示与 EXECUTED 结果跳转。
 */
@Composable
fun AiConfirmActionCard(
    payload: PendingActionCardPayload,
    onConfirm: (editedParams: Map<String, String>) -> Unit,
    onCancel: () -> Unit,
    onMarkVerified: () -> Unit = {},
    onOpenResultRoute: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var editedValues by remember(payload.clientSyncKey, payload.params) {
        mutableStateOf(payload.params)
    }

    val badgeColor = when (payload.status) {
        ConfirmCardStatus.PENDING -> MaterialTheme.colorScheme.primary
        ConfirmCardStatus.EXECUTING -> MaterialTheme.colorScheme.tertiary
        ConfirmCardStatus.EXECUTED -> Color(0xFF16A34A)
        ConfirmCardStatus.CANCELLED -> MaterialTheme.colorScheme.outline
        ConfirmCardStatus.FAILED -> MaterialTheme.colorScheme.error
        ConfirmCardStatus.NEEDS_VERIFICATION -> Color(0xFFD97706)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (payload.status) {
                            ConfirmCardStatus.EXECUTED -> Icons.Default.CheckCircle
                            ConfirmCardStatus.CANCELLED -> Icons.Default.Cancel
                            ConfirmCardStatus.FAILED -> Icons.Default.ErrorOutline
                            ConfirmCardStatus.NEEDS_VERIFICATION -> Icons.Default.Warning
                            else -> Icons.Default.AutoAwesome
                        },
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = payload.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = payload.status.label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            if (payload.summary.isNotBlank()) {
                Text(
                    text = payload.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (payload.params.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                val isEditable = payload.status == ConfirmCardStatus.PENDING ||
                    payload.status == ConfirmCardStatus.FAILED ||
                    payload.status == ConfirmCardStatus.NEEDS_VERIFICATION
                payload.params.forEach { (key, rawVal) ->
                    val currentVal = editedValues[key] ?: rawVal
                    if (isEditable && key in payload.editableKeys) {
                        OutlinedTextField(
                            value = currentVal,
                            onValueChange = { next -> editedValues = editedValues + (key to next) },
                            label = { Text(formatParamLabel(key), fontSize = 11.sp) },
                            singleLine = key != "description" && key != "text",
                            maxLines = if (key == "description" || key == "text") 4 else 1,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (currentVal.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatParamLabel(key),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = currentVal,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            payload.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = badgeColor.copy(alpha = 0.1f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = badgeColor,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            when (payload.status) {
                ConfirmCardStatus.PENDING, ConfirmCardStatus.FAILED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("取消")
                        }
                        Button(
                            onClick = { onConfirm(editedValues) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (payload.status == ConfirmCardStatus.FAILED) "重试执行" else "确认执行")
                        }
                    }
                }
                ConfirmCardStatus.EXECUTING -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在安全写入并同步队列...", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                ConfirmCardStatus.NEEDS_VERIFICATION -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onMarkVerified,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("核对已生效", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onConfirm(editedValues) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("重新执行", fontSize = 12.sp)
                        }
                    }
                }
                ConfirmCardStatus.EXECUTED -> {
                    payload.resultRoute?.takeIf { it.isNotBlank() }?.let { route ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { onOpenResultRoute(route) }) {
                                Text("查看结果", fontSize = 12.sp)
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
                ConfirmCardStatus.CANCELLED -> Unit
            }
        }
    }
}

private fun formatParamLabel(key: String): String = when (key) {
    "title" -> "标题"
    "due" -> "截止时间"
    "priority" -> "优先级 (0-3)"
    "description" -> "备注"
    "text" -> "正文"
    "tags" -> "标签"
    "category" -> "分类"
    "action" -> "审核动作"
    "key" -> "设置项"
    "value" -> "目标值"
    else -> key
}
