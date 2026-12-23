package online.liukoushuiblog.hub.ui.todo.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.core.util.TodoChecklistParser
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.model.TodoParseStatus
import online.liukoushuiblog.hub.data.model.displayDescription

@Composable
internal fun TodoPriorityBadge(
    priority: Int,
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 2.dp,
    fontSize: TextUnit = 10.sp
) {
    val (label, containerColor, textColor) = when (priority) {
        3 -> Triple("高优", Color(0xFFFEE2E2), Color(0xFFEF4444))
        2 -> Triple("中优", Color(0xFFFEF3C7), Color(0xFFD97706))
        else -> Triple("低优", Color(0xFFCFFAFE), Color(0xFF06B6D4))
    }
    Box(
        modifier = Modifier
            .background(containerColor, RoundedCornerShape(4.dp))
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        Text(
            text = label,
            fontSize = fontSize,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
    }
}

@Composable
internal fun TodoUrgentBadge(
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 2.dp,
    dotSize: Dp = 5.dp,
    fontSize: TextUnit = 10.sp
) {
    Surface(
        color = Color(0xFFDC2626).copy(alpha = 0.1f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .background(Color(0xFFDC2626), CircleShape)
            )
            Text(
                text = "强提醒",
                fontSize = fontSize,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFDC2626)
            )
        }
    }
}

@Composable
internal fun TodoRecurrenceBadge(
    label: String,
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 2.dp,
    fontSize: TextUnit = 10.sp
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Repeat,
                contentDescription = null,
                modifier = Modifier.size(11.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = label,
                fontSize = fontSize,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TodoItemCard(
    item: TodoItem,
    onToggle: () -> Unit,
    onOpenDetail: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongPress: () -> Unit = {},
    onToggleSelection: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val cardShape = RoundedCornerShape(12.dp)
    val borderColor by animateColorAsState(
        targetValue = when {
            isSelected -> MaterialTheme.colorScheme.primary
            item.parseStatus == TodoParseStatus.PARSING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            item.parseStatus == TodoParseStatus.SYNCED -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 320),
        label = "todoCardParseBorder"
    )
    val priorityStripeColor = when {
        item.done || item.priority <= 0 -> Color.Transparent
        item.priority >= 3 -> Color(0xFFEF4444)
        item.priority == 2 -> Color(0xFFF59E0B)
        else -> Color(0xFF14B8A6)
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .combinedClickable(
                onClick = {
                    if (isSelectionMode) {
                        onToggleSelection()
                    } else {
                        onOpenDetail()
                    }
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isSelectionMode) {
                        onToggleSelection()
                    } else {
                        onLongPress()
                    }
                }
            ),
        colors = if (isSelected) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
            )
        } else {
            CardDefaults.cardColors()
        },
        elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 3.dp else 2.dp),
        border = when {
            isSelected -> BorderStroke(1.6.dp, borderColor)
            borderColor != Color.Transparent -> BorderStroke(1.2.dp, borderColor)
            else -> null
        },
        shape = cardShape
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (priorityStripeColor != Color.Transparent) {
                        val barWidth = 3.dp.toPx()
                        val vInset = 6.dp.toPx()
                        drawRoundRect(
                            color = priorityStripeColor,
                            topLeft = Offset(0f, vInset),
                            size = Size(barWidth, (size.height - vInset * 2f).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .padding(start = 6.dp, end = 10.dp)
                        .size(28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选中" else "未选中",
                        tint = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        },
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                Checkbox(
                    checked = item.done,
                    onCheckedChange = { onToggle() }
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 2.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    color = if (item.done) Color.Gray else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val previewDesc = item.displayDescription
                val checklistSummary = remember(previewDesc) { TodoChecklistParser.parse(previewDesc) }
                val nonChecklistPreview = remember(checklistSummary) {
                    checklistSummary.proseLines.joinToString(" ").trim()
                }
                if (nonChecklistPreview.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = nonChecklistPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val formattedDueDate = DateTimeUtils.formatTodoDueDate(item.dueDate)
                if (formattedDueDate.isNotBlank() || item.isRecurring || checklistSummary.hasChecklist) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (formattedDueDate.isNotBlank()) {
                            Text(
                                text = "截止: $formattedDueDate",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (checklistSummary.hasChecklist) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (checklistSummary.completedCount == checklistSummary.totalCount) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = "☑ ${checklistSummary.completedCount}/${checklistSummary.totalCount}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (checklistSummary.completedCount == checklistSummary.totalCount) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                        if (item.isRecurring) {
                            TodoRecurrenceBadge(label = item.recurrenceLabel)
                        }
                    }
                }
            }

            if (item.priority > 0 || item.isUrgent || item.parseStatus != TodoParseStatus.NONE) {
                Spacer(modifier = Modifier.width(6.dp))
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (item.parseStatus != TodoParseStatus.NONE) {
                        TodoParseStatusBadge(status = item.parseStatus)
                    }
                    if (item.priority > 0) {
                        TodoPriorityBadge(priority = item.priority)
                    }
                    if (item.isUrgent) {
                        TodoUrgentBadge()
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoParseStatusBadge(status: TodoParseStatus) {
    when (status) {
        TodoParseStatus.PARSING -> {
            val transition = rememberInfiniteTransition(label = "todoParsingPulse")
            val pulseAlpha by transition.animateFloat(
                initialValue = 0.55f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 650),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "pulseAlpha"
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f),
                modifier = Modifier.alpha(pulseAlpha)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.6.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "解析中",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        TodoParseStatus.SYNCED -> {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(10.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "已填充",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
        TodoParseStatus.FALLBACK -> {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = "已存原文",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        TodoParseStatus.NONE -> Unit
    }
}
