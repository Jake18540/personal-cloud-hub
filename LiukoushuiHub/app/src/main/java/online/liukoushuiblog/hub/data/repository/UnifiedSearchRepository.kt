package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.displayDescription
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.model.SearchResultItem
import online.liukoushuiblog.hub.data.model.SearchResultType
import online.liukoushuiblog.hub.data.model.UnifiedSearchResults
import online.liukoushuiblog.hub.data.model.stripSyncTag
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 跨模块本地多源全局聚合检索仓库
 * 穿透本地 Room 数据库中的 日记、Vikunja与 Halo VanBlog
 */
@Singleton
class UnifiedSearchRepository @Inject constructor(
    private val memoDao: MemoDao,
    private val todoDao: TodoDao,
    private val blogPostDao: BlogPostDao,
    private val tokenManager: TokenManager
) {

    companion object {
        fun escapeSqlLike(raw: String): String =
            raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")

        internal fun tokenizeQuery(rawQuery: String): List<String> =
            rawQuery.trim()
                .split(Regex("""\s+"""))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()

        internal fun matchesAllTokens(searchableText: String, tokens: List<String>): Boolean {
            if (tokens.isEmpty()) return false
            return tokens.all { token -> searchableText.contains(token, ignoreCase = true) }
        }

        internal fun scoreSearchItem(
            title: String,
            body: String,
            fullQuery: String,
            tokens: List<String>
        ): Int {
            var score = 0
            val cleanQuery = fullQuery.trim()
            if (cleanQuery.isNotBlank()) {
                if (title.equals(cleanQuery, ignoreCase = true)) score += 120
                else if (title.contains(cleanQuery, ignoreCase = true)) score += 60
            }
            if (tokens.isNotEmpty() && title.startsWith(tokens.first(), ignoreCase = true)) {
                score += 15
            }
            if (tokens.isNotEmpty() && tokens.all { title.contains(it, ignoreCase = true) }) {
                score += 40
            }
            for (token in tokens) {
                if (title.contains(token, ignoreCase = true)) score += 25
                if (body.contains(token, ignoreCase = true)) score += 10
            }
            return score
        }
    }

    private data class ScoredSearchItem(
        val item: SearchResultItem,
        val score: Int
    )

    suspend fun searchAll(rawQuery: String): UnifiedSearchResults = coroutineScope {
        val query = rawQuery.trim()
        val tokens = tokenizeQuery(query)
        if (tokens.isEmpty()) {
            return@coroutineScope UnifiedSearchResults()
        }
        val primaryEscapedLike = escapeSqlLike(tokens.first())
        // E25：统一搜索跳过未登录板块并标注（板块 token 为空 = 该板块未登录）
        val memosLoggedIn = tokenManager.getCachedMemosToken().isNotBlank()
        val todosLoggedIn = tokenManager.getCachedVikunjaToken().isNotBlank()
        val blogLoggedIn = tokenManager.getCachedVanBlogToken().isNotBlank()
        val skippedModules = buildList {
            if (!memosLoggedIn) add("便签")
            if (!todosLoggedIn) add("待办")
            if (!blogLoggedIn) add("博客")
        }

        val memosDeferred = async {
            if (!memosLoggedIn) return@async emptyList<SearchResultItem>()
            val entities = memoDao.searchMemos(primaryEscapedLike)
            entities.mapNotNull { memo ->
                val cleanContent = stripSyncTag(memo.content)
                val datePart = memo.createTime?.take(10).orEmpty()
                val searchable = "$cleanContent $datePart"
                if (!matchesAllTokens(searchable, tokens)) return@mapNotNull null

                val lines = cleanContent.trim().lines().filter { it.isNotBlank() }
                val rawTitle = lines.firstOrNull()?.replace(Regex("^[#*\\-\\s\\[\\]]+"), "")?.trim() ?: "便签记录"
                val displayTitle = if (rawTitle.length > 35) rawTitle.take(35) + "..." else rawTitle
                val item = SearchResultItem(
                    id = memo.name,
                    type = SearchResultType.MEMO,
                    title = displayTitle,
                    snippet = cleanContent,
                    dateOrExtra = datePart.ifBlank { null }
                )
                ScoredSearchItem(
                    item = item,
                    score = scoreSearchItem(displayTitle, searchable, query, tokens)
                )
            }
                .sortedWith(
                    compareByDescending<ScoredSearchItem> { it.score }
                        .thenByDescending { it.item.dateOrExtra.orEmpty() }
                )
                .map { it.item }
        }

        val todosDeferred = async {
            if (!todosLoggedIn) return@async emptyList<SearchResultItem>()
            val entities = todoDao.searchTodos(primaryEscapedLike)
            entities.mapNotNull { todo ->
                val cleanDesc = todo.displayDescription
                val datePart = todo.dueDate.orEmpty()
                val searchable = "${todo.title} $cleanDesc $datePart"
                if (!matchesAllTokens(searchable, tokens)) return@mapNotNull null

                val statusText = if (todo.done) "已完成" else "待办中"
                val priorityText = when (todo.priority) {
                    3 -> "【高优】"
                    2 -> "【中优】"
                    1 -> "【低优】"
                    else -> ""
                }
                val displayTitle = "$priorityText${todo.title}"
                val item = SearchResultItem(
                    id = todo.id.toString(),
                    type = SearchResultType.TODO,
                    title = displayTitle,
                    snippet = if (cleanDesc.isNotBlank()) cleanDesc else "状态: $statusText",
                    dateOrExtra = todo.dueDate ?: statusText
                )
                ScoredSearchItem(
                    item = item,
                    score = scoreSearchItem(todo.title, "$cleanDesc $datePart", query, tokens)
                )
            }
                .sortedWith(
                    compareByDescending<ScoredSearchItem> { it.score }
                        .thenByDescending { it.item.dateOrExtra.orEmpty() }
                )
                .map { it.item }
        }

        val postsDeferred = async {
            if (!blogLoggedIn) return@async emptyList<SearchResultItem>()
            val entities = blogPostDao.searchPosts(primaryEscapedLike)
            val currentBlogBase = tokenManager.getCachedBlogBaseUrl().ifBlank { AppConfig.DEFAULT_BLOG_BASE_URL }
            entities.mapNotNull { post ->
                val dateDisplay = if (!post.publishTime.isNullOrBlank()) {
                    post.publishTime.take(10)
                } else {
                    "博客文章"
                }
                val searchable = "${post.title} ${post.excerpt} $dateDisplay"
                if (!matchesAllTokens(searchable, tokens)) return@mapNotNull null

                val rawLink = post.permalink.orEmpty()
                val fullUrl = if (rawLink.isNotBlank()) {
                    if (rawLink.startsWith("http://") || rawLink.startsWith("https://")) {
                        rawLink
                    } else {
                        val base = currentBlogBase.removeSuffix("/")
                        val path = if (rawLink.startsWith("/")) rawLink else "/$rawLink"
                        "$base$path"
                    }
                } else {
                    currentBlogBase
                }
                val item = SearchResultItem(
                    id = post.id,
                    type = SearchResultType.BLOG,
                    title = post.title,
                    snippet = post.excerpt.ifBlank { "博客文章" },
                    dateOrExtra = dateDisplay,
                    actionUrl = fullUrl
                )
                ScoredSearchItem(
                    item = item,
                    score = scoreSearchItem(post.title, "${post.excerpt} $dateDisplay", query, tokens)
                )
            }
                .sortedWith(
                    compareByDescending<ScoredSearchItem> { it.score }
                        .thenByDescending { it.item.dateOrExtra.orEmpty() }
                )
                .map { it.item }
        }

        UnifiedSearchResults(
            query = query,
            memos = memosDeferred.await(),
            todos = todosDeferred.await(),
            posts = postsDeferred.await(),
            skippedModules = skippedModules
        )
    }

    suspend fun buildSemanticCandidates(
        rawQuery: String,
        limit: Int = 28
    ): List<Pair<SemanticSearchCandidate, SearchResultItem>> = coroutineScope {
        val currentBlogBase = tokenManager.getCachedBlogBaseUrl().ifBlank { AppConfig.DEFAULT_BLOG_BASE_URL }
        val memosDeferred = async { runCatching { memoDao.getAllMemos().first() }.getOrDefault(emptyList()) }
        val todosDeferred = async { runCatching { todoDao.getAllTodos() }.getOrDefault(emptyList()) }
        val postsDeferred = async { runCatching { blogPostDao.getAllPosts() }.getOrDefault(emptyList()) }

        val memos = memosDeferred.await()
        val todos = todosDeferred.await()
        val posts = postsDeferred.await()

        val bigrams = buildQueryBigrams(rawQuery)
        val combined = buildList {
            memos.forEachIndexed { idx, memo ->
                val cleanContent = stripSyncTag(memo.content).trim()
                if (cleanContent.isBlank()) return@forEachIndexed
                val datePart = memo.createTime?.take(10).orEmpty()
                val title = cleanContent.lines().firstOrNull { it.isNotBlank() }
                    ?.replace(Regex("^[#*\\-\\s\\[\\]]+"), "")?.trim()?.take(35).orEmpty().ifBlank { "随手日记" }
                val key = "memo:${memo.name}"
                val candidate = SemanticSearchCandidate(
                    key = key,
                    typeLabel = "日记",
                    title = title,
                    snippet = cleanContent,
                    dateStr = datePart
                )
                val item = SearchResultItem(
                    id = memo.name,
                    type = SearchResultType.MEMO,
                    title = title,
                    snippet = cleanContent,
                    dateOrExtra = datePart.ifBlank { null }
                )
                val overlap = scoreSemanticOverlap("$title $cleanContent $datePart", bigrams)
                add(Triple(candidate, item, overlap * 100 - idx))
            }

            todos.forEachIndexed { idx, todo ->
                val cleanDesc = todo.displayDescription
                val datePart = todo.dueDate.orEmpty()
                val key = "todo:${todo.id}"
                val candidate = SemanticSearchCandidate(
                    key = key,
                    typeLabel = if (todo.done) "已完成待办" else "待办",
                    title = todo.title,
                    snippet = cleanDesc.ifBlank { if (todo.done) "已完成" else "待办中" },
                    dateStr = datePart
                )
                val item = SearchResultItem(
                    id = todo.id.toString(),
                    type = SearchResultType.TODO,
                    title = todo.title,
                    snippet = cleanDesc.ifBlank { if (todo.done) "状态: 已完成" else "状态: 待办中" },
                    dateOrExtra = datePart.ifBlank { if (todo.done) "已完成" else "待办中" }
                )
                val overlap = scoreSemanticOverlap("${todo.title} $cleanDesc $datePart", bigrams)
                add(Triple(candidate, item, overlap * 100 - idx))
            }

            posts.forEachIndexed { idx, post ->
                val dateDisplay = post.publishTime?.take(10).orEmpty()
                val rawLink = post.permalink.orEmpty()
                val fullUrl = when {
                    rawLink.startsWith("http://") || rawLink.startsWith("https://") -> rawLink
                    rawLink.isNotBlank() -> "${currentBlogBase.removeSuffix("/")}/${rawLink.trimStart('/')}"
                    else -> currentBlogBase
                }
                val key = "blog:${post.id}"
                val candidate = SemanticSearchCandidate(
                    key = key,
                    typeLabel = "博客",
                    title = post.title,
                    snippet = post.excerpt.ifBlank { post.title },
                    dateStr = dateDisplay
                )
                val item = SearchResultItem(
                    id = post.id,
                    type = SearchResultType.BLOG,
                    title = post.title,
                    snippet = post.excerpt.ifBlank { "博客文章" },
                    dateOrExtra = dateDisplay.ifBlank { "博客文章" },
                    actionUrl = fullUrl
                )
                val overlap = scoreSemanticOverlap("${post.title} ${post.excerpt} $dateDisplay", bigrams)
                add(Triple(candidate, item, overlap * 100 - idx))
            }
        }

        combined
            .sortedWith(
                compareByDescending<Triple<SemanticSearchCandidate, SearchResultItem, Int>> { it.third }
                    .thenByDescending { it.first.dateStr }
            )
            .take(limit)
            .map { it.first to it.second }
    }

    internal fun buildQueryBigrams(rawQuery: String): Set<String> {
        val clean = rawQuery.lowercase().replace(Regex("""[\s，。？！、,.?!]+"""), "")
        if (clean.isBlank()) return emptySet()
        val set = linkedSetOf<String>()
        rawQuery.trim().split(Regex("""\s+""")).filter { it.length >= 2 }.forEach { set += it.lowercase() }
        for (i in 0 until clean.length - 1) {
            set += clean.substring(i, i + 2)
        }
        return set
    }

    internal fun scoreSemanticOverlap(text: String, bigrams: Set<String>): Int {
        if (bigrams.isEmpty() || text.isBlank()) return 0
        val lower = text.lowercase()
        return bigrams.count { lower.contains(it) }
    }
}
