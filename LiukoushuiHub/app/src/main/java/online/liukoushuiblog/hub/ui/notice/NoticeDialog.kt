package online.liukoushuiblog.hub.ui.notice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import com.mikepenz.markdown.m3.Markdown
import kotlinx.coroutines.delay
import online.liukoushuiblog.hub.data.model.NoticeActionDto
import online.liukoushuiblog.hub.data.model.NoticeDto

enum class NoticePresentationType {
    DIALOG,
    BOTTOM_SHEET,
    BANNER
}

internal fun resolveNoticePresentationType(rawType: String?): NoticePresentationType =
    when (rawType?.trim()?.uppercase()) {
        "BOTTOM_SHEET" -> NoticePresentationType.BOTTOM_SHEET
        "BANNER" -> NoticePresentationType.BANNER
        else -> NoticePresentationType.DIALOG
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticeDialog(
    notice: NoticeDto,
    onActionClick: (NoticeActionDto) -> Unit,
    onDismissRequest: () -> Unit
) {
    when (resolveNoticePresentationType(notice.type)) {
        NoticePresentationType.DIALOG -> {
            Dialog(
                onDismissRequest = onDismissRequest,
                properties = DialogProperties(
                    dismissOnBackPress = true,
                    dismissOnClickOutside = true,
                    usePlatformDefaultWidth = false
                )
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .heightIn(max = 580.dp)
                        .padding(vertical = 24.dp)
                ) {
                    NoticeBodyContent(
                        notice = notice,
                        imageHeight = 130.dp,
                        onActionClick = onActionClick,
                        onDismissRequest = onDismissRequest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    )
                }
            }
        }

        NoticePresentationType.BOTTOM_SHEET -> {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismissRequest,
                sheetState = sheetState,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                NoticeBodyContent(
                    notice = notice,
                    imageHeight = 130.dp,
                    onActionClick = onActionClick,
                    onDismissRequest = onDismissRequest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
                )
            }
        }

        NoticePresentationType.BANNER -> {
            // 非模态顶部横幅：不拦截外部触摸，并支持自动淡出关闭
            LaunchedEffect(notice.id, notice.type) {
                delay(8_000L)
                onDismissRequest()
            }

            Popup(
                alignment = Alignment.TopCenter,
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false
                )
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    ),
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = notice.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onDismissRequest,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "关闭横幅",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        if (notice.content.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Markdown(
                                    content = formatNoticeMarkdown(notice.content),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        if (notice.actions.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            NoticeActionsRow(
                                actions = notice.actions,
                                onActionClick = onActionClick,
                                onDismissRequest = onDismissRequest
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeBodyContent(
    notice: NoticeDto,
    imageHeight: Dp,
    onActionClick: (NoticeActionDto) -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        if (!notice.imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = notice.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(imageHeight)
                    .clip(RoundedCornerShape(16.dp))
            )
            Spacer(modifier = Modifier.height(14.dp))
        }

        Text(
            text = notice.title,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = 24.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(12.dp))

        val formattedContent = remember(notice.content) {
            formatNoticeMarkdown(notice.content)
        }

        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
        ) {
            Markdown(
                content = formattedContent,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        NoticeActionsRow(
            actions = notice.actions,
            onActionClick = onActionClick,
            onDismissRequest = onDismissRequest
        )
    }
}

@Composable
private fun NoticeActionsRow(
    actions: List<NoticeActionDto>,
    onActionClick: (NoticeActionDto) -> Unit,
    onDismissRequest: () -> Unit
) {
    if (actions.isEmpty()) {
        Button(
            onClick = onDismissRequest,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("我知道了", fontWeight = FontWeight.Bold)
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions.forEach { action ->
                if (action.isPrimary) {
                    Button(
                        onClick = { onActionClick(action) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(action.text, fontWeight = FontWeight.Bold)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onActionClick(action) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(action.text)
                    }
                }
            }
        }
    }
}

private fun formatNoticeMarkdown(rawContent: String): String {
    var text = rawContent
    val urlRegex = Regex("""https?://\S+""")
    val urls = mutableListOf<String>()
    text = urlRegex.replace(text) { matchResult ->
        urls.add(matchResult.value)
        "__URL_PLACEHOLDER_${urls.size - 1}__"
    }
    text = text.replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace("\r\n", "\n")
        .replace(Regex("""/n(?![a-zA-Z0-9_])"""), "\n")
    urls.forEachIndexed { index, url ->
        text = text.replace("__URL_PLACEHOLDER_${index}__", url)
    }
    return text
}
