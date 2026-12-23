package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.Serializable
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager

@Serializable
data class VanBlogApiResponse<T>(
    val statusCode: Int = 200,
    val data: T? = null,
    val message: String? = null
)

@Serializable
data class VanBlogArticleDto(
    val id: Int = 0,
    val title: String = "",
    val content: String = "",
    val tags: List<String> = emptyList(),
    val category: String = "",
    val updatedAt: String? = null,
    val createdAt: String? = null,
    val top: Int = 0,
    val viewer: Int = 0,
    val visited: Int = 0,
    val private: Boolean = false,
    val hidden: Boolean = false,
    val author: String? = null,
    val pathname: String? = null,
    val cover: String? = null
)

@Serializable
data class VanBlogArticleListData(
    val articles: List<VanBlogArticleDto> = emptyList(),
    val total: Int = 0
)

@Serializable
data class VanBlogDraftDto(
    val id: Int = 0,
    val title: String = "",
    val content: String = "",
    val tags: List<String> = emptyList(),
    val category: String = "",
    val author: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null
)

@Serializable
data class VanBlogDraftListData(
    val drafts: List<VanBlogDraftDto> = emptyList(),
    val total: Int = 0
)

@Serializable
data class VanBlogCreateDraftRequest(
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val category: String,
    val author: String? = null
)

@Serializable
data class VanBlogUpdateDraftRequest(
    val title: String? = null,
    val content: String? = null,
    val tags: List<String>? = null,
    val category: String? = null,
    val author: String? = null
)

@Serializable
data class VanBlogPublishDraftRequest(
    val hidden: Boolean = false,
    val pathname: String? = null,
    val private: Boolean = false,
    val password: String? = null,
    val copyright: String? = null
)

@Serializable
data class VanBlogCreateArticleRequest(
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val category: String,
    val hidden: Boolean = false,
    val top: Int = 0,
    val author: String? = null,
    val pathname: String? = null,
    val cover: String? = null
)

@Serializable
data class VanBlogUpdateArticleRequest(
    val title: String? = null,
    val content: String? = null,
    val tags: List<String>? = null,
    val category: String? = null,
    val hidden: Boolean? = null,
    val top: Int? = null,
    val author: String? = null,
    val pathname: String? = null,
    val cover: String? = null
)

@Serializable
data class VanBlogPublicMetaData(
    val version: String = "",
    val totalArticles: Int = 0,
    val totalWordCount: Int = 0,
    val meta: VanBlogSiteMetaInfo? = null
)

@Serializable
data class VanBlogSiteMetaInfo(
    val categories: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val totalWordCount: Int = 0,
    val siteInfo: VanBlogSiteInfo? = null
)

@Serializable
data class VanBlogSiteInfo(
    val siteName: String = "",
    val siteDesc: String = "",
    val author: String = "",
    val baseUrl: String = ""
)

@Serializable
data class VanBlogOverviewData(
    val total: VanBlogOverviewTotal? = null,
    val viewer: VanBlogOverviewViewer? = null
)

@Serializable
data class VanBlogOverviewTotal(
    val wordCount: Int = 0,
    val articleNum: Int = 0
)

@Serializable
data class VanBlogOverviewViewer(
    val now: VanBlogViewerCounter? = null,
    val add: VanBlogViewerCounter? = null
)

@Serializable
data class VanBlogViewerCounter(
    val viewer: Int = 0,
    val visited: Int = 0
)

@Serializable
data class VanBlogAdminCommentListData(
    val total: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 20,
    val stats: VanBlogCommentStats? = null,
    val data: List<VanBlogCommentDto> = emptyList()
)

@Serializable
data class VanBlogCommentStats(
    val total: Int = 0,
    val approved: Int = 0,
    val waiting: Int = 0,
    val spam: Int = 0
)

@Serializable
data class VanBlogCommentDto(
    val id: Int = 0,
    val nick: String = "",
    val mail: String = "",
    val link: String = "",
    val rawComment: String = "",
    val comment: String = "",
    val url: String = "",
    val status: String = "waiting",
    val sticky: Boolean = false,
    val createdAt: String? = null,
    val pid: Int? = null,
    val rid: Int? = null
)

@Serializable
data class VanBlogCommentUpdateRequest(
    val status: String? = null,
    val sticky: Boolean? = null
)

@Serializable
data class VanBlogCommentReplyRequest(
    val comment: String
)

@Serializable
data class VanBlogSearchData(
    val total: Int = 0,
    val data: List<VanBlogArticleDto> = emptyList()
)

@Serializable
data class VanBlogImageUploadResult(
    val src: String = "",
    val isNew: Boolean = true
)

data class BlogDashboardStats(
    val totalArticles: Int = 0,
    val totalWordCount: Int = 0,
    val totalViewer: Int = 0,
    val totalVisited: Int = 0,
    val waitingCommentCount: Int = 0,
    val approvedCommentCount: Int = 0,
    val draftCount: Int = 0,
    val categories: List<String> = emptyList()
)

object VanBlogFormatter {
    const val MORE_MARKER = "<!-- more -->"
    const val DEFAULT_CATEGORY = "技术踩坑"

    fun resolveCoverUrl(rawCover: String?): String? {
        val trimmed = rawCover?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val base = (TokenManager.instance?.getCachedBlogBaseUrl() ?: AppConfig.DEFAULT_BLOG_BASE_URL).removeSuffix("/")
        val path = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "$base$path"
    }

    fun extractExcerpt(markdown: String, maxLength: Int = 140): String {
        if (markdown.isBlank()) return ""
        val beforeMore = markdown.substringBefore(MORE_MARKER).trim()
        val source = beforeMore.ifBlank { markdown }
        val cleaned = source
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), " ")
            .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
            .replace(Regex("#{1,6}\\s+"), "")
            .replace(Regex("[*>_`~-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length <= maxLength) cleaned else "${cleaned.take(maxLength)}..."
    }

    /**
     * VanBlog 发布草稿接口严格校验 `<!-- more -->` 分割标记；未手动写入时自动补齐。
     */
    fun buildDraftMarkdown(excerpt: String, markdownContent: String): String {
        val body = markdownContent.trim()
        if (body.contains(MORE_MARKER)) return body
        val cleanExcerpt = excerpt.trim()
        if (cleanExcerpt.isNotBlank()) {
            return "$cleanExcerpt\n\n$MORE_MARKER\n\n$body"
        }
        val firstBreak = body.indexOf("\n\n")
        return if (firstBreak in 12..260) {
            val head = body.substring(0, firstBreak).trim()
            val tail = body.substring(firstBreak + 2).trim()
            if (tail.isNotBlank()) "$head\n\n$MORE_MARKER\n\n$tail" else "$body\n\n$MORE_MARKER"
        } else {
            "$MORE_MARKER\n\n$body"
        }
    }
}

fun VanBlogArticleDto.toDomain(): BlogPost {
    val safePath = if (!pathname.isNullOrBlank()) "/post/$pathname" else "/post/$id"
    return BlogPost(
        id = id.toString(),
        title = title,
        excerpt = VanBlogFormatter.extractExcerpt(content),
        coverUrl = VanBlogFormatter.resolveCoverUrl(cover),
        permalink = safePath,
        publishTime = createdAt ?: updatedAt,
        category = category,
        tags = tags,
        viewer = viewer,
        visited = visited,
        top = top,
        pathname = pathname,
        content = content,
        isDraft = false
    )
}

fun VanBlogDraftDto.toDomain(): BlogPost = BlogPost(
    id = "draft:$id",
    title = title,
    excerpt = VanBlogFormatter.extractExcerpt(content),
    coverUrl = null,
    permalink = null,
    publishTime = updatedAt ?: createdAt,
    category = category,
    tags = tags,
    content = content,
    isDraft = true
)
