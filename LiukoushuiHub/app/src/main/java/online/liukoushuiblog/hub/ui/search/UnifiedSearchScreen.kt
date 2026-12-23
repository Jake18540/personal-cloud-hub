package online.liukoushuiblog.hub.ui.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import online.liukoushuiblog.hub.data.model.SearchResultItem
import online.liukoushuiblog.hub.data.model.SearchResultType
import online.liukoushuiblog.hub.data.repository.UnifiedSearchRepository

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UnifiedSearchScreen(
    viewModel: UnifiedSearchViewModel,
    onBackClick: () -> Unit,
    onNavigateToTab: (tabIndex: Int) -> Unit,
    onPostClick: (url: String, title: String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }

    var selectedFilterIndex by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) } // 0: 全部, 1: 便签, 2: Vikunja, 3: VanBlog

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Scaffold(
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }

                    OutlinedTextField(
                        value = uiState.query,
                        onValueChange = { viewModel.onQueryChange(it) },
                        placeholder = {
                            Text(
                                text = if (uiState.searchMode == SearchMode.SEMANTIC) {
                                    "向 AI 提问日记/待办/博客..."
                                } else {
                                    "搜索便签、待办、博客..."
                                },
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { viewModel.commitSearchToHistory(uiState.query) }
                        ),
                        leadingIcon = {
                            Icon(
                                imageVector = if (uiState.searchMode == SearchMode.SEMANTIC) Icons.Default.AutoAwesome else Icons.Default.Search,
                                contentDescription = null,
                                tint = if (uiState.searchMode == SearchMode.SEMANTIC) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (uiState.searchMode == SearchMode.SEMANTIC && uiState.query.isNotBlank()) {
                                    IconButton(onClick = { viewModel.commitSearchToHistory(uiState.query) }) {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = "发起 AI 语义检索",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (uiState.query.isNotBlank()) {
                                    IconButton(onClick = { viewModel.clearQuery() }) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "清空",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SegmentedButton(
                    selected = uiState.searchMode == SearchMode.KEYWORD,
                    onClick = { viewModel.setSearchMode(SearchMode.KEYWORD) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) {
                    Text("关键词精准匹配", fontSize = 12.sp)
                }
                SegmentedButton(
                    selected = uiState.searchMode == SearchMode.SEMANTIC,
                    onClick = { viewModel.setSearchMode(SearchMode.SEMANTIC) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) {
                    Text("✨ AI 语义检索", fontSize = 12.sp)
                }
            }

            if (uiState.searchMode == SearchMode.SEMANTIC && !uiState.semanticAnswer.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "AI 语义溯源回答",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = uiState.semanticAnswer.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            if (uiState.searchMode == SearchMode.SEMANTIC && !uiState.semanticError.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = uiState.semanticError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            val results = uiState.results

            // 快捷分类筛选 Chips
            if (uiState.query.isNotBlank()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val filterChips = listOf(
                        "全部 (${results.totalCount})",
                        "便签 (${results.memos.size})",
                        "待办 (${results.todos.size})",
                        "博客 (${results.posts.size})"
                    )
                    items(filterChips.indices.toList()) { index ->
                        FilterChip(
                            selected = selectedFilterIndex == index,
                            onClick = { selectedFilterIndex = index },
                            label = { Text(filterChips[index], fontSize = 12.sp) }
                        )
                    }
                }
            }

            if (results.skippedModules.isNotEmpty()) {
                Text(
                    text = "未登录板块已跳过：${results.skippedModules.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            val hasFilteredResults = when (selectedFilterIndex) {
                1 -> results.memos.isNotEmpty()
                2 -> results.todos.isNotEmpty()
                3 -> results.posts.isNotEmpty()
                else -> !results.isEmpty
            }

            if (uiState.query.isBlank()) {
                // 空搜索状态：展示最近搜索历史（支持单条删除与清空） + 快捷搜索建议 + AI 语义提问引导卡片
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp)
                ) {
                    if (uiState.searchHistory.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "最近搜索",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = { viewModel.clearSearchHistory() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("清空", fontSize = 12.sp)
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.searchHistory.forEach { historyWord ->
                                InputChip(
                                    selected = false,
                                    onClick = { viewModel.onQueryChange(historyWord) },
                                    label = { Text(historyWord, fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.History,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "删除此条搜索历史",
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable { viewModel.removeHistoryItem(historyWord) }
                                        )
                                    }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(20.dp))
                    }

                    Text(
                        text = "快捷搜索建议",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val suggestions = listOf("灵感", "待办", "日记", "作业", "SSL", "Docker", "服务器")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        suggestions.forEach { kw ->
                            SuggestionChip(
                                onClick = { viewModel.commitSearchToHistory(kw) },
                                label = { Text("#$kw", fontSize = 12.sp) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    val aiExamplePrompts = listOf(
                        "总结本周Course B (Sample)实验的进度",
                        "上个月记过哪家推荐的餐厅？",
                        "查找所有关于 Docker 和服务器部署的便签"
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "💡 试试这样问 AI：",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            aiExamplePrompts.forEach { prompt ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            viewModel.setSearchMode(SearchMode.SEMANTIC)
                                            viewModel.commitSearchToHistory(prompt)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "• “$prompt”",
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (uiState.isSearching) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            } else if (results.isEmpty && !(uiState.searchMode == SearchMode.SEMANTIC && !uiState.semanticAnswer.isNullOrBlank())) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.SearchOff,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "未找到与 \"${uiState.query}\" 相关的本地记录",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            } else if (!hasFilteredResults) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.SearchOff,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "当前分类下未找到与 \"${uiState.query}\" 相关的记录",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        FilledTonalButton(onClick = { selectedFilterIndex = 0 }) {
                            Text("查看全部 (${results.totalCount})")
                        }
                    }
                }
            } else {
                // 搜索结果展示列表
                val highlightTokens = remember(uiState.query) {
                    UnifiedSearchRepository.tokenizeQuery(uiState.query)
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Memos 分组
                    if ((selectedFilterIndex == 0 || selectedFilterIndex == 1) && results.memos.isNotEmpty()) {
                        item {
                            SearchResultSectionHeader("日记 (${results.memos.size})")
                        }
                        items(results.memos, key = { "memo_${it.id}" }) { item ->
                            SearchResultCard(
                                item = item,
                                highlightTokens = highlightTokens,
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("便签内容", item.snippet))
                                    Toast.makeText(context, "已复制便签全文，点击底栏可前往浏览", Toast.LENGTH_SHORT).show()
                                    onNavigateToTab(4)
                                }
                            )
                        }
                    }

                    // Vikunja Todo 分组
                    if ((selectedFilterIndex == 0 || selectedFilterIndex == 2) && results.todos.isNotEmpty()) {
                        item {
                            SearchResultSectionHeader("待办 (${results.todos.size})")
                        }
                        items(results.todos, key = { "todo_${it.id}" }) { item ->
                            SearchResultCard(
                                item = item,
                                highlightTokens = highlightTokens,
                                onClick = {
                                    onNavigateToTab(1)
                                }
                            )
                        }
                    }

                    // Blog 分组
                    if ((selectedFilterIndex == 0 || selectedFilterIndex == 3) && results.posts.isNotEmpty()) {
                        item {
                            SearchResultSectionHeader("博客文章 (${results.posts.size})")
                        }
                        items(results.posts, key = { "blog_${it.id}" }) { item ->
                            SearchResultCard(
                                item = item,
                                highlightTokens = highlightTokens,
                                onClick = {
                                    val url = item.actionUrl ?: item.dateOrExtra ?: ""
                                    if (url.isNotBlank()) {
                                        onPostClick(url, item.title)
                                    } else {
                                        onNavigateToTab(3)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun SearchResultCard(
    item: SearchResultItem,
    highlightTokens: List<String>,
    onClick: () -> Unit
) {
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightedTitle = remember(item.title, highlightTokens, highlightBg, highlightFg) {
        buildHighlightedAnnotatedText(item.title, highlightTokens, highlightBg, highlightFg)
    }
    val highlightedSnippet = remember(item.snippet, highlightTokens, highlightBg, highlightFg) {
        buildHighlightedAnnotatedText(item.snippet, highlightTokens, highlightBg, highlightFg)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = highlightedTitle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (!item.dateOrExtra.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = item.dateOrExtra,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = highlightedSnippet,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                lineHeight = 16.sp
            )
        }
    }
}

/**
 * 纯函数关键词高亮区间计算器：支持大小写不敏感多词区间收集与重叠/相邻区间合并，供 UI 与单元测试共用。
 */
internal fun computeHighlightRanges(text: String, tokens: List<String>): List<IntRange> {
    val validTokens = tokens.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    if (text.isEmpty() || validTokens.isEmpty()) return emptyList()

    val ranges = mutableListOf<IntRange>()
    for (token in validTokens) {
        var searchFrom = 0
        while (searchFrom < text.length) {
            val found = text.indexOf(token, startIndex = searchFrom, ignoreCase = true)
            if (found < 0) break
            ranges.add(found until (found + token.length))
            searchFrom = found + token.length.coerceAtLeast(1)
        }
    }
    if (ranges.isEmpty()) return emptyList()

    val sorted = ranges.sortedWith(compareBy<IntRange> { it.first }.thenByDescending { it.last })
    val merged = mutableListOf<IntRange>()
    for (r in sorted) {
        if (merged.isEmpty() || r.first > merged.last().last + 1) {
            merged.add(r)
        } else {
            val prev = merged.removeAt(merged.lastIndex)
            merged.add(prev.first..maxOf(prev.last, r.last))
        }
    }
    return merged
}

/**
 * 纯函数关键词高亮器：支持大小写不敏感多词区间合并高亮，供 UI 与单元测试共用。
 */
internal fun buildHighlightedAnnotatedText(
    text: String,
    tokens: List<String>,
    highlightBackground: Color,
    highlightTextColor: Color
): AnnotatedString {
    val merged = computeHighlightRanges(text, tokens)
    if (merged.isEmpty()) {
        return AnnotatedString(text)
    }

    return buildAnnotatedString {
        var cursor = 0
        for (range in merged) {
            if (range.first > cursor) {
                append(text.substring(cursor, range.first))
            }
            withStyle(
                SpanStyle(
                    background = highlightBackground,
                    color = highlightTextColor,
                    fontWeight = FontWeight.Bold
                )
            ) {
                append(text.substring(range.first, range.last + 1))
            }
            cursor = range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}
