package online.liukoushuiblog.hub.ui.blog

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.util.DownloadHelper
import kotlin.math.abs

/**
 * 原生全屏沉浸式图片查看器
 * 1. 彻底解决网页内置图片查看器被顶部 TopAppBar 遮挡问题
 * 2. 完美支持左右横向滑动 (HorizontalPager) 与上下垂直滑动切换多张图片
 * 3. 支持双指捏合缩放 (Pinch-to-zoom)、双击放大/还原 (Double-tap zoom)
 * 4. 放大状态下自由平移 (Pan)，1x 状态下完全放行滑动手势
 * 5. 屏幕两侧提供显式上一张/下一张切换箭头按钮与底部多图指示器
 * 6. 内置高清原图保存与下载功能，无缝接入系统 DownloadManager
 */
@Composable
fun FullScreenImageViewer(
    initialImageUrl: String,
    allImages: List<String> = listOf(initialImageUrl),
    initialIndex: Int = 0,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val imageList = remember(allImages, initialImageUrl) {
        if (allImages.isNotEmpty()) allImages else listOf(initialImageUrl)
    }
    val safeInitialIndex = remember(initialIndex, imageList) {
        initialIndex.coerceIn(0, (imageList.size - 1).coerceAtLeast(0))
    }
    val pagerState = rememberPagerState(initialPage = safeInitialIndex) { imageList.size }

    // 同步外部 initialIndex 变更
    LaunchedEffect(safeInitialIndex) {
        if (pagerState.currentPage != safeInitialIndex && safeInitialIndex in 0 until imageList.size) {
            pagerState.scrollToPage(safeInitialIndex)
        }
    }

    // 控制顶部与底部操作栏的显隐（单击图片切换）
    var controlsVisible by remember { mutableStateOf(true) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        BackHandler {
            onDismiss()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0A0A0C))
        ) {
            // 当前展示图片的缩放状态（用于判断是否允许翻页）
            var currentScale by remember { mutableFloatStateOf(1f) }

            // 多图横向平滑翻页（当 scale <= 1.05f 时允许手势翻页）
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = currentScale <= 1.05f
            ) { page ->
                val imageUrl = imageList[page]
                ZoomableImageItem(
                    imageUrl = imageUrl,
                    isCurrentPage = pagerState.currentPage == page,
                    onScaleChanged = { scale ->
                        if (pagerState.currentPage == page) {
                            currentScale = scale
                        }
                    },
                    onSingleTap = {
                        controlsVisible = !controlsVisible
                    },
                    onVerticalSwipe = { direction ->
                        coroutineScope.launch {
                            if (direction < 0) {
                                // 向上滑动：切换至下一张
                                if (pagerState.currentPage < imageList.size - 1) {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                }
                            } else if (direction > 0) {
                                // 向下滑动：切换至上一张，第一张时向下滑动退出查看
                                if (pagerState.currentPage > 0) {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                } else {
                                    onDismiss()
                                }
                            }
                        }
                    }
                )
            }

            // 侧边导航箭头（多图时常驻，方便单手精准点按切换）
            if (controlsVisible && imageList.size > 1 && currentScale <= 1.05f) {
                // 上一张按钮（左侧）
                if (pagerState.currentPage > 0) {
                    IconButton(
                        onClick = {
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(pagerState.currentPage - 1)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 12.dp)
                            .size(44.dp)
                            .background(Color(0x66000000), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "上一张",
                            tint = Color.White
                        )
                    }
                }

                // 下一张按钮（右侧）
                if (pagerState.currentPage < imageList.size - 1) {
                    IconButton(
                        onClick = {
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(pagerState.currentPage + 1)
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 12.dp)
                            .size(44.dp)
                            .background(Color(0x66000000), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "下一张",
                            tint = Color.White
                        )
                    }
                }
            }

            // 顶部悬浮控制栏
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // 关闭按钮
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(44.dp)
                            .background(Color(0x66000000), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭全屏",
                            tint = Color.White
                        )
                    }

                    // 多图张数指示器
                    if (imageList.size > 1) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0x66000000),
                            modifier = Modifier.padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = "${pagerState.currentPage + 1} / ${imageList.size}",
                                color = Color.White,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(44.dp))
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 分享图片
                        IconButton(
                            onClick = {
                                val currentUrl = imageList.getOrNull(pagerState.currentPage) ?: initialImageUrl
                                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(android.content.Intent.EXTRA_TEXT, currentUrl)
                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(android.content.Intent.createChooser(shareIntent, "分享图片"))
                            },
                            modifier = Modifier
                                .size(44.dp)
                                .background(Color(0x66000000), CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "分享",
                                tint = Color.White
                            )
                        }

                        // 下载 / 保存原图按钮
                        IconButton(
                            onClick = {
                                val currentUrl = imageList.getOrNull(pagerState.currentPage) ?: initialImageUrl
                                DownloadHelper.download(context, currentUrl)
                            },
                            modifier = Modifier
                                .size(44.dp)
                                .background(Color(0x66000000), CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "保存原图",
                                tint = Color.White
                            )
                        }
                    }
                }
            }

            // 底部指示器与手势提示栏（随控制栏淡入淡出）
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 多图圆点指示器（点击圆点可直达指定图片）
                    if (imageList.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .background(Color(0x55000000), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            repeat(imageList.size) { index ->
                                val isSelected = pagerState.currentPage == index
                                Box(
                                    modifier = Modifier
                                        .size(if (isSelected) 8.dp else 5.dp)
                                        .background(
                                            if (isSelected) Color.White else Color(0x66FFFFFF),
                                            CircleShape
                                        )
                                        .clickable {
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(index)
                                            }
                                        }
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0x55000000)
                    ) {
                        Text(
                            text = if (imageList.size > 1) "左右或上下滑动切换图片 · 双击放大" else "双击放大 · 双指自由缩放",
                            color = Color(0xCCFFFFFF),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 支持手势无级缩放、双击缩放与自由拖拽平移的图片单元
 * 关键优化：在 1x 比例下，绝不消费横向手势，完全放行让外层 HorizontalPager 能够自由滑动翻页；
 * 同时监听垂直滑动事件，并在手指抬起时触发上下切图或下滑退出。
 */
@Composable
private fun ZoomableImageItem(
    imageUrl: String,
    isCurrentPage: Boolean,
    onScaleChanged: (Float) -> Unit,
    onSingleTap: () -> Unit,
    onVerticalSwipe: (direction: Int) -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var isLoading by remember { mutableStateOf(true) }
    var isError by remember { mutableStateOf(false) }

    LaunchedEffect(scale) {
        onScaleChanged(scale)
    }

    // 离开当前页面时自动重置缩放比例与位移
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            scale = 1f
            offset = Offset.Zero
            onScaleChanged(1f)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(isCurrentPage) {
                if (!isCurrentPage) return@pointerInput
                detectZoomAndPan(
                    getScale = { scale },
                    onZoom = { zoomFactor ->
                        val newScale = (scale * zoomFactor).coerceIn(1f, 5f)
                        scale = newScale
                        if (newScale > 1f) {
                            val maxOffsetX = (size.width * (newScale - 1)) / 2f
                            val maxOffsetY = (size.height * (newScale - 1)) / 2f
                            offset = Offset(
                                x = offset.x.coerceIn(-maxOffsetX, maxOffsetX),
                                y = offset.y.coerceIn(-maxOffsetY, maxOffsetY)
                            )
                        } else {
                            offset = Offset.Zero
                        }
                    },
                    onPan = { panDelta ->
                        if (scale > 1f) {
                            val maxOffsetX = (size.width * (scale - 1)) / 2f
                            val maxOffsetY = (size.height * (scale - 1)) / 2f
                            offset = Offset(
                                x = (offset.x + panDelta.x).coerceIn(-maxOffsetX, maxOffsetX),
                                y = (offset.y + panDelta.y).coerceIn(-maxOffsetY, maxOffsetY)
                            )
                        }
                    },
                    onVerticalSwipe = { direction ->
                        if (scale <= 1.05f) {
                            onVerticalSwipe(direction)
                        }
                    }
                )
            }
            .pointerInput(isCurrentPage) {
                if (!isCurrentPage) return@pointerInput
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            val centerX = size.width / 2f
                            val centerY = size.height / 2f
                            val maxOffsetX = (size.width * 1.5f) / 2f
                            val maxOffsetY = (size.height * 1.5f) / 2f
                            offset = Offset(
                                x = ((centerX - tapOffset.x) * 1.5f).coerceIn(-maxOffsetX, maxOffsetX),
                                y = ((centerY - tapOffset.y) * 1.5f).coerceIn(-maxOffsetY, maxOffsetY)
                            )
                        }
                    },
                    onTap = {
                        onSingleTap()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = imageUrl,
            contentDescription = "全屏查看图片",
            contentScale = ContentScale.Fit,
            onState = { state ->
                isLoading = state is AsyncImagePainter.State.Loading
                isError = state is AsyncImagePainter.State.Error
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                )
        )

        if (isLoading) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(36.dp)
            )
        } else if (isError) {
            Text(
                text = "图片加载失败",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 14.sp
            )
        }
    }
}

/**
 * 专为图片查看器设计的复合手势检测器：
 * - 双指捏合：缩放图片并消费手势，防止触发外层翻页
 * - 单指在放大状态下：自由平移图片，消费手势
 * - 单指在 1x 状态下：
 *   - 水平位移优先：绝不消费事件，完整交由外层 HorizontalPager 处理左右滑动切图
 *   - 垂直位移优先：累加位移并在手指抬起后触发垂直切图
 */
private suspend fun PointerInputScope.detectZoomAndPan(
    getScale: () -> Float,
    onZoom: (zoomFactor: Float) -> Unit,
    onPan: (panDelta: Offset) -> Unit,
    onVerticalSwipe: (direction: Int) -> Unit
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var isZooming = false
        var isVertical = false
        var isHorizontal = false
        var totalX = 0f
        var totalY = 0f
        val touchSlop = viewConfiguration.touchSlop

        do {
            val event = awaitPointerEvent()
            val currentScale = getScale()
            val pointerCount = event.changes.size

            if (pointerCount >= 2) {
                isZooming = true
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()

                onZoom(zoom)
                if (currentScale > 1f) {
                    onPan(pan)
                }
                event.changes.forEach { it.consume() }
            } else if (pointerCount == 1 && !isZooming) {
                val change = event.changes[0]
                if (currentScale > 1.05f) {
                    // 放大状态下，单指平移
                    val pan = change.position - change.previousPosition
                    onPan(pan)
                    change.consume()
                } else {
                    // 1x 比例下，区分横向与纵向滑动手势
                    val delta = change.position - change.previousPosition
                    totalX += delta.x
                    totalY += delta.y

                    if (!isHorizontal && !isVertical) {
                        val absX = abs(totalX)
                        val absY = abs(totalY)
                        if (absX > touchSlop && absX >= absY) {
                            isHorizontal = true
                        } else if (absY > touchSlop && absY > absX) {
                            isVertical = true
                        }
                    }

                    if (isHorizontal) {
                        // 横向手势：绝不消费，外层 HorizontalPager 捕获并执行左右平滑滑动
                    } else if (isVertical) {
                        // 纵向手势：消费事件以防止横向抖动，并准备在松手时触发切图
                        change.consume()
                    }
                }
            }
        } while (event.changes.any { it.pressed })

        // 手势释放，根据纵向位移判断是否触发翻页
        if (isVertical && getScale() <= 1.05f) {
            val swipeThreshold = touchSlop * 2.2f
            if (totalY < -swipeThreshold) {
                onVerticalSwipe(-1) // 向上滑：下一张
            } else if (totalY > swipeThreshold) {
                onVerticalSwipe(1)  // 向下滑：上一张（或在第一张退出）
            }
        }
    }
}
