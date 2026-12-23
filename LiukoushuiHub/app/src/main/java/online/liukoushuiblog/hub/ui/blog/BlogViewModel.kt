package online.liukoushuiblog.hub.ui.blog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.model.BlogDashboardStats
import online.liukoushuiblog.hub.data.model.BlogPost
import online.liukoushuiblog.hub.data.model.VanBlogCommentDto
import online.liukoushuiblog.hub.data.model.VanBlogFormatter
import online.liukoushuiblog.hub.data.repository.BlogRepository
import javax.inject.Inject

enum class BlogSubTab(val label: String) {
    ARTICLES("文章"),
    DRAFTS("草稿箱"),
    COMMENTS("评论审核")
}

sealed interface BlogUiState {
    data object Loading : BlogUiState
    data class Success(
        val posts: List<BlogPost>,
        val isRefreshing: Boolean = false,
        val isLoadingMore: Boolean = false,
        val hasMore: Boolean = false,
        val selectedCategory: String = "全部"
    ) : BlogUiState
    data class Error(val message: String) : BlogUiState
}

data class BlogCommentsUiState(
    val statusFilter: String = "waiting",
    val items: List<VanBlogCommentDto> = emptyList(),
    val waitingCount: Int = 0,
    val approvedCount: Int = 0,
    val spamCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class BlogEditorUiState(
    val articleId: Int? = null,
    val draftId: Int? = null,
    val title: String = "",
    val content: String = "",
    val category: String = VanBlogFormatter.DEFAULT_CATEGORY,
    val tagsInput: String = "",
    val pathname: String = "",
    val isSaving: Boolean = false,
    val isUploadingImage: Boolean = false,
    val errorMessage: String? = null
) {
    val isEditingArticle: Boolean get() = articleId != null
    val isEditingDraft: Boolean get() = draftId != null
}

sealed interface BlogPublishConfirmTarget {
    data class ExistingDraft(val draftId: Int, val title: String) : BlogPublishConfirmTarget
    data class NewFromEditor(val state: BlogEditorUiState) : BlogPublishConfirmTarget
}

@HiltViewModel
class BlogViewModel @Inject constructor(
    private val repository: BlogRepository,
    private val tokenManager: TokenManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<BlogUiState>(BlogUiState.Loading)
    val uiState: StateFlow<BlogUiState> = _uiState.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _errorEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val errorEvent: SharedFlow<String> = _errorEvent.asSharedFlow()

    private val _selectedTab = MutableStateFlow(BlogSubTab.ARTICLES)
    val selectedTab: StateFlow<BlogSubTab> = _selectedTab.asStateFlow()

    private val _selectedCategory = MutableStateFlow("全部")
    val selectedCategory: StateFlow<String> = _selectedCategory.asStateFlow()

    private val _dashboardStats = MutableStateFlow(BlogDashboardStats())
    val dashboardStats: StateFlow<BlogDashboardStats> = _dashboardStats.asStateFlow()

    private val _drafts = MutableStateFlow<List<BlogPost>>(emptyList())
    val drafts: StateFlow<List<BlogPost>> = _drafts.asStateFlow()

    private val _isDraftsLoading = MutableStateFlow(false)
    val isDraftsLoading: StateFlow<Boolean> = _isDraftsLoading.asStateFlow()

    private val _commentsState = MutableStateFlow(BlogCommentsUiState())
    val commentsState: StateFlow<BlogCommentsUiState> = _commentsState.asStateFlow()

    private val _editorState = MutableStateFlow<BlogEditorUiState?>(null)
    val editorState: StateFlow<BlogEditorUiState?> = _editorState.asStateFlow()

    private val _pendingPublishConfirm = MutableStateFlow<BlogPublishConfirmTarget?>(null)
    val pendingPublishConfirm: StateFlow<BlogPublishConfirmTarget?> = _pendingPublishConfirm.asStateFlow()

    private var currentPage = 1

    companion object {
        private const val PAGE_SIZE = 15
    }

    init {
        // 1. 立即监听本地 Room 数据库：有本地缓存则 0 毫秒即刻呈现，已在 Success 时允许空快照同步清理旧缓存
        viewModelScope.launch {
            repository.localPostsFlow.collect { localList ->
                if (_selectedCategory.value != "全部") return@collect
                val current = _uiState.value
                if (localList.isNotEmpty() || current is BlogUiState.Success) {
                    val prevSuccess = current as? BlogUiState.Success
                    if (prevSuccess != null && currentPage > 1 && prevSuccess.posts.size > localList.size && localList.isNotEmpty()) {
                        return@collect
                    }
                    _uiState.value = BlogUiState.Success(
                        posts = localList,
                        isRefreshing = prevSuccess?.isRefreshing ?: false,
                        isLoadingMore = prevSuccess?.isLoadingMore ?: false,
                        hasMore = prevSuccess?.hasMore ?: (localList.size >= PAGE_SIZE),
                        selectedCategory = _selectedCategory.value
                    )
                }
            }
        }
        // 2. 静默拉取 VanBlog 最新文章与统计摘要
        loadPosts(isPullRefresh = false)
        refreshStats()
    }

    fun hasVanBlogToken(): Boolean = !tokenManager?.getCachedVanBlogToken().isNullOrBlank()

    /** B8：博客板块填入邮件下发的博客访问凭据 → 存本机保险库并刷新。 */
    fun saveBlogCredential(token: String) {
        val clean = token.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            tokenManager?.saveVanBlogToken(clean)
            refreshAll()
        }
    }

    private var loadPostsJob: Job? = null
    private var loadMoreJob: Job? = null
    private var refreshEpoch: Long = 0L

    fun selectTab(tab: BlogSubTab) {
        _selectedTab.value = tab
        when (tab) {
            BlogSubTab.ARTICLES -> if (_uiState.value !is BlogUiState.Success) loadPosts(isPullRefresh = false)
            BlogSubTab.DRAFTS -> loadDrafts()
            BlogSubTab.COMMENTS -> loadComments(_commentsState.value.statusFilter)
        }
    }

    fun selectCategory(category: String) {
        if (_selectedCategory.value == category) return
        _selectedCategory.value = category
        loadPosts(isPullRefresh = false)
    }

    fun refreshAll() {
        loadPosts(isPullRefresh = true)
        refreshStats()
        if (_selectedTab.value == BlogSubTab.DRAFTS || hasVanBlogToken()) loadDrafts()
        if (_selectedTab.value == BlogSubTab.COMMENTS || hasVanBlogToken()) loadComments(_commentsState.value.statusFilter)
    }

    fun refreshStats() {
        viewModelScope.launch {
            repository.getDashboardStats().onSuccess { stats ->
                _dashboardStats.value = stats
            }
        }
    }

    fun loadPosts(isPullRefresh: Boolean = false) {
        if (isPullRefresh && _isRefreshing.value) return
        loadMoreJob?.cancel()
        loadMoreJob = null
        loadPostsJob?.cancel()
        val epoch = ++refreshEpoch
        val categoryParam = _selectedCategory.value.takeIf { it.isNotBlank() && it != "全部" }
        if (isPullRefresh) {
            _isRefreshing.value = true
            val current = _uiState.value
            if (current is BlogUiState.Success) {
                _uiState.value = current.copy(isRefreshing = true, isLoadingMore = false)
            }
        } else {
            _isRefreshing.value = false
            if (_uiState.value !is BlogUiState.Success || categoryParam != null) {
                _uiState.value = BlogUiState.Loading
            }
        }
        loadPostsJob = viewModelScope.launch {
            try {
                repository.getPostsPage(page = 1, size = PAGE_SIZE, category = categoryParam)
                    .onSuccess { pageResult ->
                        if (epoch != refreshEpoch) return@onSuccess
                        currentPage = 1
                        _uiState.value = BlogUiState.Success(
                            posts = pageResult.posts,
                            isRefreshing = false,
                            isLoadingMore = false,
                            hasMore = pageResult.hasMore,
                            selectedCategory = _selectedCategory.value
                        )
                    }
                    .onFailure { error ->
                        if (epoch != refreshEpoch) return@onFailure
                        val current = _uiState.value
                        if (current is BlogUiState.Success) {
                            _uiState.value = current.copy(isRefreshing = false)
                        } else {
                            _uiState.value = BlogUiState.Error(error.localizedMessage ?: "加载博客文章失败")
                        }
                        _errorEvent.emit("博客刷新失败: ${error.localizedMessage ?: "网络不可用"}")
                    }
            } finally {
                if (epoch == refreshEpoch) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun loadMorePosts() {
        val current = _uiState.value as? BlogUiState.Success ?: return
        if (current.isRefreshing || current.isLoadingMore || !current.hasMore) return

        val epoch = refreshEpoch
        val nextPage = currentPage + 1
        val categoryParam = _selectedCategory.value.takeIf { it.isNotBlank() && it != "全部" }
        _uiState.value = current.copy(isLoadingMore = true)
        loadMoreJob = viewModelScope.launch {
            repository.getPostsPage(page = nextPage, size = PAGE_SIZE, category = categoryParam)
                .onSuccess { pageResult ->
                    if (epoch != refreshEpoch) return@onSuccess
                    currentPage = nextPage
                    val latest = (_uiState.value as? BlogUiState.Success) ?: current
                    val merged = (latest.posts + pageResult.posts).distinctBy { it.id }
                    _uiState.value = latest.copy(
                        posts = merged,
                        isLoadingMore = false,
                        hasMore = pageResult.hasMore
                    )
                }
                .onFailure { error ->
                    if (epoch != refreshEpoch) return@onFailure
                    val latest = _uiState.value as? BlogUiState.Success
                    if (latest != null) {
                        _uiState.value = latest.copy(isLoadingMore = false)
                    }
                    _errorEvent.emit("加载更多文章失败: ${error.localizedMessage ?: "网络不可用"}")
                }
        }
    }

    fun loadDrafts() {
        viewModelScope.launch {
            _isDraftsLoading.value = true
            repository.getDrafts()
                .onSuccess { list ->
                    _drafts.value = list
                }
                .onFailure { err ->
                    _errorEvent.emit("读取草稿箱失败: ${err.localizedMessage ?: "请检查博客凭据"}")
                }
            _isDraftsLoading.value = false
        }
    }

    fun loadComments(statusFilter: String = _commentsState.value.statusFilter) {
        viewModelScope.launch {
            _commentsState.update { it.copy(statusFilter = statusFilter, isLoading = true, errorMessage = null) }
            val queryStatus = statusFilter.takeIf { it != "all" }
            repository.getComments(status = queryStatus)
                .onSuccess { res ->
                    _commentsState.update {
                        it.copy(
                            items = res.items,
                            waitingCount = res.waitingCount,
                            approvedCount = res.approvedCount,
                            spamCount = res.spamCount,
                            isLoading = false
                        )
                    }
                }
                .onFailure { err ->
                    _commentsState.update {
                        it.copy(isLoading = false, errorMessage = err.localizedMessage ?: "获取评论失败")
                    }
                }
        }
    }

    fun openNewEditor() {
        val defaultCat = _dashboardStats.value.categories.firstOrNull() ?: VanBlogFormatter.DEFAULT_CATEGORY
        _editorState.value = BlogEditorUiState(category = defaultCat)
    }

    fun openEditArticle(post: BlogPost) {
        val numericId = post.id.toIntOrNull()
        if (numericId == null) {
            viewModelScope.launch { _errorEvent.emit("无法识别文章 ID") }
            return
        }
        val initialContent = post.content
        _editorState.value = BlogEditorUiState(
            articleId = numericId,
            title = post.title,
            content = initialContent,
            category = post.category.ifBlank { VanBlogFormatter.DEFAULT_CATEGORY },
            tagsInput = post.tags.joinToString(", "),
            pathname = post.pathname.orEmpty()
        )
        if (initialContent.isBlank()) {
            viewModelScope.launch {
                repository.getArticleDetail(post.id).onSuccess { detail ->
                    _editorState.update { cur ->
                        if (cur?.articleId == numericId) {
                            cur.copy(
                                title = detail.title,
                                content = detail.content,
                                category = detail.category.ifBlank { cur.category },
                                tagsInput = detail.tags.joinToString(", "),
                                pathname = detail.pathname.orEmpty()
                            )
                        } else cur
                    }
                }
            }
        }
    }

    fun openEditDraft(draft: BlogPost) {
        val numericId = draft.id.removePrefix("draft:").toIntOrNull() ?: return
        _editorState.value = BlogEditorUiState(
            draftId = numericId,
            title = draft.title,
            content = draft.content,
            category = draft.category.ifBlank { VanBlogFormatter.DEFAULT_CATEGORY },
            tagsInput = draft.tags.joinToString(", ")
        )
        if (draft.content.isBlank()) {
            viewModelScope.launch {
                repository.getDraftDetail(numericId).onSuccess { detail ->
                    _editorState.update { cur ->
                        if (cur?.draftId == numericId) {
                            cur.copy(
                                title = detail.title,
                                content = detail.content,
                                category = detail.category.ifBlank { cur.category },
                                tagsInput = detail.tags.joinToString(", ")
                            )
                        } else cur
                    }
                }
            }
        }
    }

    fun updateEditor(transform: (BlogEditorUiState) -> BlogEditorUiState) {
        _editorState.update { cur -> cur?.let(transform) }
    }

    fun closeEditor() {
        _editorState.value = null
    }

    private fun parseTags(tagsInput: String): List<String> =
        tagsInput.split(",", "，", " ").map { it.trim() }.filter { it.isNotBlank() }.distinct()

    fun saveEditorAsDraft() {
        val editor = _editorState.value ?: return
        if (editor.isSaving) return
        viewModelScope.launch {
            _editorState.update { it?.copy(isSaving = true, errorMessage = null) }
            val result = if (editor.draftId != null) {
                repository.updateDraft(
                    id = editor.draftId,
                    title = editor.title,
                    markdownContent = editor.content,
                    category = editor.category,
                    tags = parseTags(editor.tagsInput)
                )
            } else {
                repository.createPostDraft(
                    title = editor.title,
                    markdownContent = editor.content,
                    category = editor.category,
                    tags = parseTags(editor.tagsInput)
                )
            }
            result.onSuccess {
                _editorState.value = null
                _selectedTab.value = BlogSubTab.DRAFTS
                loadDrafts()
                refreshStats()
                _errorEvent.emit("草稿已保存至 博客草稿箱")
            }.onFailure { err ->
                _editorState.update {
                    it?.copy(isSaving = false, errorMessage = err.localizedMessage ?: "保存草稿失败")
                }
            }
        }
    }

    fun savePublishedArticleEdits() {
        val editor = _editorState.value ?: return
        val articleId = editor.articleId ?: return
        if (editor.isSaving) return
        viewModelScope.launch {
            _editorState.update { it?.copy(isSaving = true, errorMessage = null) }
            repository.updateArticle(
                id = articleId,
                title = editor.title,
                markdownContent = editor.content,
                category = editor.category,
                tags = parseTags(editor.tagsInput),
                pathname = editor.pathname
            ).onSuccess {
                _editorState.value = null
                loadPosts(isPullRefresh = true)
                refreshStats()
                _errorEvent.emit("文章更新已同步至博客")
            }.onFailure { err ->
                _editorState.update {
                    it?.copy(isSaving = false, errorMessage = err.localizedMessage ?: "更新文章失败")
                }
            }
        }
    }

    fun requestPublishFromEditor() {
        val editor = _editorState.value ?: return
        if (editor.title.isBlank() || editor.content.isBlank()) {
            _editorState.update { it?.copy(errorMessage = "标题和正文不能为空") }
            return
        }
        _pendingPublishConfirm.value = BlogPublishConfirmTarget.NewFromEditor(editor)
    }

    fun requestPublishDraft(draft: BlogPost) {
        val draftId = draft.id.removePrefix("draft:").toIntOrNull() ?: return
        _pendingPublishConfirm.value = BlogPublishConfirmTarget.ExistingDraft(draftId, draft.title)
    }

    fun dismissPublishConfirm() {
        _pendingPublishConfirm.value = null
    }

    fun confirmPublishNow() {
        val target = _pendingPublishConfirm.value ?: return
        _pendingPublishConfirm.value = null
        viewModelScope.launch {
            when (target) {
                is BlogPublishConfirmTarget.ExistingDraft -> {
                    repository.publishDraft(id = target.draftId)
                        .onSuccess {
                            _selectedTab.value = BlogSubTab.ARTICLES
                            loadDrafts()
                            loadPosts(isPullRefresh = true)
                            refreshStats()
                            _errorEvent.emit("草稿「${target.title}」已公开发布")
                        }
                        .onFailure { err ->
                            _errorEvent.emit("发布失败: ${err.localizedMessage ?: "请检查正文格式或 Token"}")
                        }
                }
                is BlogPublishConfirmTarget.NewFromEditor -> {
                    val e = target.state
                    _editorState.update { it?.copy(isSaving = true, errorMessage = null) }
                    val res = if (e.draftId != null) {
                        repository.updateDraft(
                            id = e.draftId,
                            title = e.title,
                            markdownContent = e.content,
                            category = e.category,
                            tags = parseTags(e.tagsInput)
                        ).fold(
                            onSuccess = { repository.publishDraft(e.draftId, pathname = e.pathname) },
                            onFailure = { Result.failure(it) }
                        )
                    } else {
                        repository.createAndPublishArticle(
                            title = e.title,
                            markdownContent = e.content,
                            category = e.category,
                            tags = parseTags(e.tagsInput),
                            pathname = e.pathname
                        )
                    }
                    res.onSuccess {
                        _editorState.value = null
                        _selectedTab.value = BlogSubTab.ARTICLES
                        loadDrafts()
                        loadPosts(isPullRefresh = true)
                        refreshStats()
                        _errorEvent.emit("文章「${e.title}」已公开发布")
                    }.onFailure { err ->
                        _editorState.update {
                            it?.copy(isSaving = false, errorMessage = err.localizedMessage ?: "发布文章失败")
                        }
                    }
                }
            }
        }
    }

    fun deleteDraft(draft: BlogPost) {
        val draftId = draft.id.removePrefix("draft:").toIntOrNull() ?: return
        viewModelScope.launch {
            repository.deleteDraft(draftId)
                .onSuccess {
                    loadDrafts()
                    refreshStats()
                    _errorEvent.emit("已删除草稿「${draft.title}」")
                }
                .onFailure { err ->
                    _errorEvent.emit("删除草稿失败: ${err.localizedMessage ?: "网络异常"}")
                }
        }
    }

    fun uploadEditorImage(bytes: ByteArray, fileName: String, mimeType: String) {
        viewModelScope.launch {
            _editorState.update { it?.copy(isUploadingImage = true, errorMessage = null) }
            repository.uploadImage(bytes, fileName, mimeType)
                .onSuccess { imageUrl ->
                    _editorState.update { cur ->
                        cur?.copy(
                            content = if (cur.content.isBlank()) "![图片]($imageUrl)" else "${cur.content.trimEnd()}\n\n![图片]($imageUrl)",
                            isUploadingImage = false
                        )
                    }
                }
                .onFailure { err ->
                    _editorState.update {
                        it?.copy(isUploadingImage = false, errorMessage = "上传插图失败: ${err.localizedMessage ?: "检查 Token"}")
                    }
                }
        }
    }

    fun updateCommentStatus(commentId: Int, status: String) {
        viewModelScope.launch {
            repository.updateCommentStatus(commentId, status)
                .onSuccess {
                    loadComments()
                    refreshStats()
                    _errorEvent.emit(if (status == "approved") "评论已审核通过" else "评论已移入拦截列表")
                }
                .onFailure { err ->
                    _errorEvent.emit("审核操作失败: ${err.localizedMessage ?: "网络异常"}")
                }
        }
    }

    fun replyComment(commentId: Int, replyText: String) {
        viewModelScope.launch {
            repository.replyComment(commentId, replyText)
                .onSuccess {
                    loadComments()
                    _errorEvent.emit("管理员回复已发送")
                }
                .onFailure { err ->
                    _errorEvent.emit("回复失败: ${err.localizedMessage ?: "网络异常"}")
                }
        }
    }

    fun deleteComment(commentId: Int) {
        viewModelScope.launch {
            repository.deleteComment(commentId)
                .onSuccess {
                    loadComments()
                    refreshStats()
                    _errorEvent.emit("已删除评论")
                }
                .onFailure { err ->
                    _errorEvent.emit("删除评论失败: ${err.localizedMessage ?: "网络异常"}")
                }
        }
    }
}
