package online.liukoushuiblog.hub.ui.memos.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import online.liukoushuiblog.hub.data.model.MemoDto
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 时间线私人照片墙：按年月聚合全部日记图片，支持点击大图浏览及快速定位回原日记日期。
 */
@Composable
internal fun MemoPhotoGalleryView(
    memos: List<MemoDto>,
    memosBaseUrl: String,
    bottomPadding: androidx.compose.ui.unit.Dp,
    onImageClick: (url: String, allImages: List<String>, index: Int) -> Unit,
    onJumpToMemoDate: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onQuickAddPhoto: (() -> Unit)? = null
) {
    val sections = remember(memos, memosBaseUrl) {
        buildMemoPhotoGallery(memos, memosBaseUrl)
    }

    if (sections.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "暂无日记配图",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "在写日记时附带照片，这里将自动按时间归档为私人照片墙",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        sections.forEachIndexed { sectionIndex, (yearMonth, photos) ->
            val isLastSection = sectionIndex == sections.lastIndex
            item(key = "gallery_header_$yearMonth") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = yearMonth.format(DateTimeFormatter.ofPattern("yyyy年M月")),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${photos.size} 张照片",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val rows = photos.chunked(3)
            val appendStandaloneAddRow = isLastSection && onQuickAddPhoto != null && photos.size % 3 == 0
            items(
                items = rows.indices.toList(),
                key = { rowIdx -> "gallery_row_${yearMonth}_$rowIdx" }
            ) { rowIdx ->
                val rowItems = rows[rowIdx]
                val showTrailingAddCard = isLastSection &&
                    onQuickAddPhoto != null &&
                    rowIdx == rows.lastIndex &&
                    rowItems.size < 3
                val remainingSlots = 3 - rowItems.size - if (showTrailingAddCard) 1 else 0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowItems.forEach { photo ->
                        Card(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onImageClick(photo.url, photo.memoImages, photo.indexInMemo)
                                }
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AsyncImage(
                                    model = photo.url,
                                    contentDescription = "日记照片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                photo.memoDate?.let { memoDate ->
                                    Surface(
                                        color = Color(0x88000000),
                                        shape = RoundedCornerShape(topStart = 6.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .clickable { onJumpToMemoDate(memoDate) }
                                    ) {
                                        Text(
                                            text = "${memoDate.monthValue}/${memoDate.dayOfMonth}",
                                            fontSize = 10.sp,
                                            color = Color.White,
                                            modifier = Modifier
                                                .background(Color.Transparent)
                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (showTrailingAddCard && onQuickAddPhoto != null) {
                        GalleryQuickAddSlot(
                            modifier = Modifier.weight(1f),
                            onClick = onQuickAddPhoto
                        )
                    }
                    repeat(remainingSlots.coerceAtLeast(0)) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
            if (appendStandaloneAddRow && onQuickAddPhoto != null) {
                item(key = "gallery_add_row_$yearMonth") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        GalleryQuickAddSlot(
                            modifier = Modifier.weight(1f),
                            onClick = onQuickAddPhoto
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryQuickAddSlot(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val strokeColor = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .drawBehind {
                val stroke = Stroke(
                    width = 1.4.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                )
                val radius = 10.dp.toPx()
                drawRoundRect(
                    color = strokeColor,
                    cornerRadius = CornerRadius(radius, radius),
                    style = stroke
                )
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = "快速发图文日记",
            modifier = Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
