package online.liukoushuiblog.hub.ui.blog

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.BlogPost

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlogListScreen(
    viewModel: BlogViewModel,
    onPostClick: (BlogPost) -> Unit = {},
    onConsoleClick: (String) -> Unit = {},
    onSearchClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val isRefreshingState by viewModel.isRefreshing.collectAsState()
    val isRefreshing = isRefreshingState || (uiState as? BlogUiState.Success)?.isRefreshing == true
    val selectedTab by viewModel.selectedTab.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val dashboardStats by viewModel.dashboardStats.collectAsState()
    val drafts by viewModel.drafts.collectAsState()
    val isDraftsLoading by viewModel.isDraftsLoading.collectAsState()
    val commentsState by viewModel.commentsState.collectAsState()
    val editorState by viewModel.editorState.collectAsState()
    val pendingPublishConfirm by viewModel.pendingPublishConfirm.collectAsState()
    val hasToken = remember(selectedTab, dashboardStats) { viewModel.hasVanBlogToken() }
    var showBlogCredentialDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.errorEvent.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (hasToken && selectedTab != BlogSubTab.COMMENTS) {
                FloatingActionButton(
                    onClick = { viewModel.openNewEditor() },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Default.Add, contentDescription = "写博客")
                }
            }
        },
        topBar = {
            TopAppBar(
                title = { Text("博客") },
                actions = {
                    IconButton(onClick = onSearchClick) {
                        Icon(Icons.Default.Search, contentDescription = "全局搜索")
                    }
                    FilledTonalButton(
                        onClick = { onConsoleClick("/admin") },
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Dashboard,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("后台", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    IconButton(
                        onClick = { viewModel.refreshAll() },
                        enabled = !isRefreshing
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                    }
                    IconButton(onClick = { showBlogCredentialDialog = true }) {
                        Icon(Icons.Default.Key, contentDescription = "填写博客凭据")
                    }
                    IconButton(onClick = onSettingsClick) {
                        Icon(Icons.Default.Settings, contentDescription = "设置与治理")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(
                selectedTabIndex = selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                BlogSubTab.entries.forEach { tab ->
                    val label = when (tab) {
                        BlogSubTab.ARTICLES -> "文章 (${dashboardStats.totalArticles})"
                        BlogSubTab.DRAFTS -> "草稿箱 (${drafts.size.coerceAtLeast(dashboardStats.draftCount)})"
                        BlogSubTab.COMMENTS -> {
                            val waiting = commentsState.waitingCount.coerceAtLeast(dashboardStats.waitingCommentCount)
                            if (waiting > 0) "评论审核 ($waiting)" else "评论审核"
                        }
                    }
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(label, fontSize = 13.sp, maxLines = 1) }
                    )
                }
            }

            when (selectedTab) {
                BlogSubTab.DRAFTS -> {
                    VanBlogDraftsTabContent(
                        drafts = drafts,
                        isLoading = isDraftsLoading,
                        hasToken = hasToken,
                        onEditDraft = { viewModel.openEditDraft(it) },
                        onRequestPublish = { viewModel.requestPublishDraft(it) },
                        onDeleteDraft = { viewModel.deleteDraft(it) },
                        onCreateDraft = { viewModel.openNewEditor() }
                    )
                }
                BlogSubTab.COMMENTS -> {
                    VanBlogCommentsTabContent(
                        state = commentsState,
                        hasToken = hasToken,
                        onFilterChange = { viewModel.loadComments(it) },
                        onApprove = { viewModel.updateCommentStatus(it, "approved") },
                        onSpam = { viewModel.updateCommentStatus(it, "spam") },
                        onReply = { id, text -> viewModel.replyComment(id, text) },
                        onDelete = { viewModel.deleteComment(it) }
                    )
                }
                BlogSubTab.ARTICLES -> {
                    if (dashboardStats.categories.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = selectedCategory == "全部",
                                onClick = { viewModel.selectCategory("全部") },
                                label = { Text("全部", fontSize = 12.sp) }
                            )
                            dashboardStats.categories.forEach { cat ->
                                FilterChip(
                                    selected = selectedCategory == cat,
                                    onClick = { viewModel.selectCategory(cat) },
                                    label = { Text(cat, fontSize = 12.sp) }
                                )
                            }
                        }
                    }

                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = { viewModel.refreshAll() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        when (val state = uiState) {
                            is BlogUiState.Loading -> {
                                BlogListSkeleton()
                            }
                            is BlogUiState.Error -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(text = state.message, color = MaterialTheme.colorScheme.error)
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Button(onClick = { viewModel.loadPosts() }) {
                                        Text("重试")
                                    }
                                }
                            }
                            is BlogUiState.Success -> {
                                if (state.posts.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(rememberScrollState()),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "暂无文章发布",
                                            modifier = Modifier.align(Alignment.Center)
                                        )
                                    }
                                } else {
                                    val listState = rememberLazyListState()
                                    var autoTriggeredAtCount by remember { mutableIntStateOf(-1) }
                                    if (!state.isLoadingMore && autoTriggeredAtCount != -1 && state.posts.size != autoTriggeredAtCount) {
                                        autoTriggeredAtCount = -1
                                    }
                                    val latestState by rememberUpdatedState(state)
                                    val shouldLoadMore = remember(listState) {
                                        derivedStateOf {
                                            val s = latestState
                                            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                                            s.hasMore && !s.isLoadingMore && !s.isRefreshing &&
                                                lastVisible >= (s.posts.size - 2) &&
                                                autoTriggeredAtCount != s.posts.size
                                        }
                                    }
                                    LaunchedEffect(shouldLoadMore.value) {
                                        if (shouldLoadMore.value) {
                                            autoTriggeredAtCount = latestState.posts.size
                                            viewModel.loadMorePosts()
                                        }
                                    }

                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 84.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        items(state.posts, key = { it.id }) { post ->
                                            BlogPostCard(
                                                post = post,
                                                canEdit = hasToken && post.id.toIntOrNull() != null,
                                                onClick = { onPostClick(post) },
                                                onEditClick = { viewModel.openEditArticle(post) }
                                            )
                                        }
                                        if (state.isLoadingMore) {
                                            item(key = "__loading_more__") {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 12.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                                }
                                            }
                                        } else if (state.hasMore) {
                                            item(key = "__load_more_btn__") {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 8.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    TextButton(onClick = { viewModel.loadMorePosts() }) {
                                                        Text("加载更多文章")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editorState?.let { currentEditor ->
        VanBlogEditorSheet(
            state = currentEditor,
            availableCategories = dashboardStats.categories,
            onUpdate = { viewModel.updateEditor(it) },
            onDismiss = { viewModel.closeEditor() },
            onSaveDraft = { viewModel.saveEditorAsDraft() },
            onSavePublishedArticle = { viewModel.savePublishedArticleEdits() },
            onRequestPublish = { viewModel.requestPublishFromEditor() },
            onUploadImageBytes = { bytes, name, mime -> viewModel.uploadEditorImage(bytes, name, mime) }
        )
    }

    pendingPublishConfirm?.let { target ->
        VanBlogPublishConfirmDialog(
            target = target,
            onConfirm = { viewModel.confirmPublishNow() },
            onDismiss = { viewModel.dismissPublishConfirm() }
        )
    }

    if (showBlogCredentialDialog) {
        var blogTokenInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBlogCredentialDialog = false },
            title = { Text("填写博客访问凭据") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "开通邮件里会下发博客访问凭据；填入后仅本机安全存储，前台不再显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = blogTokenInput,
                        onValueChange = { blogTokenInput = it },
                        label = { Text("博客访问凭据") },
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
                        viewModel.saveBlogCredential(blogTokenInput)
                        blogTokenInput = ""
                        showBlogCredentialDialog = false
                    },
                    enabled = blogTokenInput.isNotBlank()
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showBlogCredentialDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun BlogPostCard(
    post: BlogPost,
    canEdit: Boolean = false,
    onClick: () -> Unit,
    onEditClick: () -> Unit = {}
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!post.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = post.coverUrl,
                    contentDescription = post.title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    contentScale = ContentScale.Crop
                )
            }
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = post.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (canEdit) {
                        IconButton(
                            onClick = onEditClick,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "编辑文章",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                if (post.category.isNotBlank() || post.tags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (post.category.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = post.category,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                        post.tags.take(3).forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = "#$tag",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                if (post.excerpt.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = post.excerpt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val formattedTime = formatPublishTime(post.publishTime)
                if (!formattedTime.isNullOrBlank() || post.visited > 0) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (!formattedTime.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DateRange,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    text = "发布于: $formattedTime",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                        if (post.visited > 0) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Visibility,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    text = "${post.visited}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun shimmerBrush(): Brush {
    val shimmerColors = listOf(
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    )
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1000f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmerTranslate"
    )
    return Brush.linearGradient(
        colors = shimmerColors,
        start = Offset.Zero,
        end = Offset(x = translateAnim, y = translateAnim)
    )
}

@Composable
fun BlogListSkeleton() {
    val brush = shimmerBrush()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(3) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                            .background(brush)
                    )
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.85f)
                                .height(22.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(brush)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(14.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(brush)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.6f)
                                .height(14.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(brush)
                        )
                        Box(
                            modifier = Modifier
                                .width(110.dp)
                                .height(12.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(brush)
                        )
                    }
                }
            }
        }
    }
}

private fun formatPublishTime(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    return DateTimeUtils.formatIsoToLocal(raw)
}
