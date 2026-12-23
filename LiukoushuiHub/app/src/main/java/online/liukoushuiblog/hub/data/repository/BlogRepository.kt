package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import online.liukoushuiblog.hub.data.api.BlogAndPublicApiService
import online.liukoushuiblog.hub.data.model.BlogDashboardStats
import online.liukoushuiblog.hub.data.model.BlogPost
import online.liukoushuiblog.hub.data.model.VanBlogApiResponse
import online.liukoushuiblog.hub.data.model.VanBlogCommentDto
import online.liukoushuiblog.hub.data.model.VanBlogCommentReplyRequest
import online.liukoushuiblog.hub.data.model.VanBlogCommentUpdateRequest
import online.liukoushuiblog.hub.data.model.VanBlogCreateArticleRequest
import online.liukoushuiblog.hub.data.model.VanBlogCreateDraftRequest
import online.liukoushuiblog.hub.data.model.VanBlogFormatter
import online.liukoushuiblog.hub.data.model.VanBlogPublishDraftRequest
import online.liukoushuiblog.hub.data.model.VanBlogUpdateArticleRequest
import online.liukoushuiblog.hub.data.model.VanBlogUpdateDraftRequest
import online.liukoushuiblog.hub.data.model.toDomain
import javax.inject.Inject
import javax.inject.Singleton

data class BlogPostsPage(
    val posts: List<BlogPost>,
    val total: Int,
    val hasMore: Boolean
)

data class BlogCommentsResult(
    val total: Int,
    val waitingCount: Int,
    val approvedCount: Int,
    val spamCount: Int,
    val items: List<VanBlogCommentDto>
)

@Singleton
class BlogRepository @Inject constructor(
    private val apiService: BlogAndPublicApiService,
    private val blogPostDao: BlogPostDao
) {

    // 本地 Room 数据库流 (离线优先，0毫秒呈现)
    val localPostsFlow: Flow<List<BlogPost>> = blogPostDao.getAllPostsFlow().map { entities ->
        entities.map { it.toDomain() }
    }

    private fun <T> unwrap(response: VanBlogApiResponse<T>, action: String): T {
        if (response.statusCode !in 200..299 || response.data == null) {
            throw IllegalStateException(response.message?.takeIf { it.isNotBlank() } ?: "$action 失败 (HTTP ${response.statusCode})")
        }
        return response.data
    }

    suspend fun getPostsPage(
        page: Int = 1,
        size: Int = 15,
        category: String? = null
    ): Result<BlogPostsPage> = runCatchingCancellable {
        val response = apiService.getVanBlogPublicArticles(
            page = page,
            pageSize = size,
            category = category?.takeIf { it.isNotBlank() && it != "全部" }
        )
        val payload = unwrap(response, "获取博客文章列表")
        val posts = payload.articles.map { it.toDomain() }
        if (page == 1 && category.isNullOrBlank()) {
            blogPostDao.replaceAll(posts.mapIndexed { index, post -> post.toEntity(index) })
        }
        val hasMore = if (payload.total > 0) {
            page * size < payload.total && posts.isNotEmpty()
        } else {
            posts.size >= size
        }
        BlogPostsPage(
            posts = posts,
            total = payload.total,
            hasMore = hasMore
        )
    }

    suspend fun getPosts(page: Int = 1, size: Int = 15): Result<List<BlogPost>> =
        getPostsPage(page, size).map { it.posts }

    suspend fun getArticleDetail(idOrPathname: String): Result<BlogPost> = runCatchingCancellable {
        val response = apiService.getVanBlogPublicArticleDetail(idOrPathname.trim())
        unwrap(response, "获取文章详情").toDomain()
    }

    suspend fun getDrafts(page: Int = 1, size: Int = 30): Result<List<BlogPost>> = runCatchingCancellable {
        val response = apiService.getVanBlogDrafts(page = page, pageSize = size)
        unwrap(response, "获取草稿箱").drafts.map { it.toDomain() }
    }

    suspend fun getDraftDetail(id: Int): Result<BlogPost> = runCatchingCancellable {
        val response = apiService.getVanBlogDraftDetail(id)
        unwrap(response, "获取草稿详情").toDomain()
    }

    /**
     * 将 AI 整理或手写VanBlog内容推送至 VanBlog草稿箱（强制仅存草稿，不公开发布）。
     */
    suspend fun createPostDraft(
        title: String,
        slug: String = "",
        excerpt: String = "",
        markdownContent: String,
        category: String = VanBlogFormatter.DEFAULT_CATEGORY,
        tags: List<String> = emptyList()
    ): Result<BlogPost> = runCatchingCancellable {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotBlank()) { "博客草稿标题不能为空" }
        val cleanMarkdown = markdownContent.trim()
        require(cleanMarkdown.isNotBlank()) { "博客草稿正文不能为空" }

        val safeCategory = category.trim().ifBlank { VanBlogFormatter.DEFAULT_CATEGORY }
        val formattedBody = VanBlogFormatter.buildDraftMarkdown(excerpt, cleanMarkdown)
        val cleanTags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()

        val response = apiService.createVanBlogDraft(
            VanBlogCreateDraftRequest(
                title = cleanTitle,
                content = formattedBody,
                tags = cleanTags,
                category = safeCategory
            )
        )
        unwrap(response, "保存 博客草稿").toDomain()
    }

    suspend fun updateDraft(
        id: Int,
        title: String,
        excerpt: String = "",
        markdownContent: String,
        category: String,
        tags: List<String>
    ): Result<BlogPost> = runCatchingCancellable {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotBlank()) { "草稿标题不能为空" }
        val formattedBody = VanBlogFormatter.buildDraftMarkdown(excerpt, markdownContent.trim())
        val safeCategory = category.trim().ifBlank { VanBlogFormatter.DEFAULT_CATEGORY }
        val response = apiService.updateVanBlogDraft(
            id = id,
            request = VanBlogUpdateDraftRequest(
                title = cleanTitle,
                content = formattedBody,
                tags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                category = safeCategory
            )
        )
        unwrap(response, "更新 博客草稿").toDomain()
    }

    /**
     * 仅在用户点击确认发布弹窗后显式调用：将草稿正式发布为公开文章。
     */
    suspend fun publishDraft(
        id: Int,
        pathname: String? = null,
        hidden: Boolean = false
    ): Result<BlogPost> = runCatchingCancellable {
        val cleanPathname = pathname?.trim()?.takeIf { it.isNotBlank() }
        val response = apiService.publishVanBlogDraft(
            id = id,
            request = VanBlogPublishDraftRequest(
                hidden = hidden,
                pathname = cleanPathname
            )
        )
        unwrap(response, "发布博客草稿").toDomain()
    }

    suspend fun deleteDraft(id: Int): Result<Unit> = runCatchingCancellable {
        val response = apiService.deleteVanBlogDraft(id)
        if (response.statusCode !in 200..299) {
            throw IllegalStateException(response.message ?: "删除草稿失败")
        }
    }

    suspend fun createAndPublishArticle(
        title: String,
        markdownContent: String,
        category: String,
        tags: List<String>,
        pathname: String? = null,
        hidden: Boolean = false
    ): Result<BlogPost> = runCatchingCancellable {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotBlank()) { "文章标题不能为空" }
        val cleanBody = markdownContent.trim()
        require(cleanBody.isNotBlank()) { "文章正文不能为空" }
        val response = apiService.createVanBlogArticle(
            VanBlogCreateArticleRequest(
                title = cleanTitle,
                content = cleanBody,
                tags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                category = category.trim().ifBlank { VanBlogFormatter.DEFAULT_CATEGORY },
                hidden = hidden,
                pathname = pathname?.trim()?.takeIf { it.isNotBlank() }
            )
        )
        unwrap(response, "发布博客文章").toDomain()
    }

    suspend fun updateArticle(
        id: Int,
        title: String,
        markdownContent: String,
        category: String,
        tags: List<String>,
        pathname: String? = null,
        hidden: Boolean? = null
    ): Result<BlogPost> = runCatchingCancellable {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotBlank()) { "文章标题不能为空" }
        val cleanBody = markdownContent.trim()
        require(cleanBody.isNotBlank()) { "文章正文不能为空" }
        val response = apiService.updateVanBlogArticle(
            id = id,
            request = VanBlogUpdateArticleRequest(
                title = cleanTitle,
                content = cleanBody,
                tags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                category = category.trim().ifBlank { VanBlogFormatter.DEFAULT_CATEGORY },
                hidden = hidden,
                pathname = pathname?.trim()?.takeIf { it.isNotBlank() }
            )
        )
        unwrap(response, "更新博客文章").toDomain()
    }

    suspend fun deleteArticle(id: Int): Result<Unit> = runCatchingCancellable {
        val response = apiService.deleteVanBlogArticle(id)
        if (response.statusCode !in 200..299) {
            throw IllegalStateException(response.message ?: "删除文章失败")
        }
    }

    suspend fun getDashboardStats(): Result<BlogDashboardStats> = runCatchingCancellable {
        coroutineScope {
            val metaDeferred = async { runCatchingCancellable { apiService.getVanBlogPublicMeta() }.getOrNull()?.data }
            val analysisDeferred = async { runCatchingCancellable { apiService.getVanBlogAnalysis(tab = "overview") }.getOrNull()?.data }
            val draftsDeferred = async { runCatchingCancellable { apiService.getVanBlogDrafts(page = 1, pageSize = 1) }.getOrNull()?.data }
            val commentsDeferred = async { runCatchingCancellable { apiService.getVanBlogAdminComments(page = 1, pageSize = 1) }.getOrNull()?.data }

            val meta = metaDeferred.await()
            val analysis = analysisDeferred.await()
            val drafts = draftsDeferred.await()
            val comments = commentsDeferred.await()

            BlogDashboardStats(
                totalArticles = meta?.totalArticles ?: analysis?.total?.articleNum ?: 0,
                totalWordCount = meta?.totalWordCount ?: meta?.meta?.totalWordCount ?: analysis?.total?.wordCount ?: 0,
                totalViewer = analysis?.viewer?.now?.viewer ?: 0,
                totalVisited = analysis?.viewer?.now?.visited ?: 0,
                waitingCommentCount = comments?.stats?.waiting ?: 0,
                approvedCommentCount = comments?.stats?.approved ?: 0,
                draftCount = drafts?.total ?: 0,
                categories = meta?.meta?.categories.orEmpty()
            )
        }
    }

    suspend fun getComments(status: String? = null, page: Int = 1, pageSize: Int = 20): Result<BlogCommentsResult> =
        runCatchingCancellable {
            val response = apiService.getVanBlogAdminComments(page = page, pageSize = pageSize, status = status)
            val data = unwrap(response, "获取评论审核列表")
            BlogCommentsResult(
                total = data.total,
                waitingCount = data.stats?.waiting ?: 0,
                approvedCount = data.stats?.approved ?: 0,
                spamCount = data.stats?.spam ?: 0,
                items = data.data
            )
        }

    suspend fun updateCommentStatus(id: Int, status: String): Result<VanBlogCommentDto> = runCatchingCancellable {
        val response = apiService.updateVanBlogComment(id, VanBlogCommentUpdateRequest(status = status))
        unwrap(response, "更新评论状态")
    }

    suspend fun replyComment(id: Int, replyText: String): Result<VanBlogCommentDto> = runCatchingCancellable {
        val clean = replyText.trim()
        require(clean.isNotBlank()) { "回复内容不能为空" }
        val response = apiService.replyVanBlogComment(id, VanBlogCommentReplyRequest(comment = clean))
        unwrap(response, "回复评论")
    }

    suspend fun deleteComment(id: Int): Result<Unit> = runCatchingCancellable {
        val response = apiService.deleteVanBlogComment(id)
        if (response.statusCode !in 200..299) {
            throw IllegalStateException(response.message ?: "删除评论失败")
        }
    }

    suspend fun uploadImage(bytes: ByteArray, fileName: String, mimeType: String = "image/jpeg"): Result<String> =
        runCatchingCancellable {
            val body = bytes.toRequestBody(mimeType.toMediaTypeOrNull())
            val part = MultipartBody.Part.createFormData("file", fileName.ifBlank { "upload.jpg" }, body)
            val response = apiService.uploadVanBlogImage(part)
            val data = unwrap(response, "上传博客插图")
            VanBlogFormatter.resolveCoverUrl(data.src) ?: data.src
        }
}
