package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import online.liukoushuiblog.hub.core.common.AppConfig

@Serializable
data class HaloPostListResponse(
    val items: List<HaloPostItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val size: Int = 10
)

@Serializable
data class HaloPostItem(
    val metadata: PostMetadata? = null,
    val spec: PostSpec,
    val status: PostStatus? = null
) {
    @Serializable
    data class PostMetadata(
        val name: String = "",
        val creationTimestamp: String? = null
    )

    @Serializable
    data class PostSpec(
        val title: String,
        val slug: String = "",
        val cover: String? = null,
        val publishTime: String? = null,
        val pinned: Boolean = false
    )

    @Serializable
    data class PostStatus(
        val excerpt: String? = null,
        val permalink: String? = null,
        val commentsCount: Long = 0
    )
}

data class BlogPost(
    val id: String,
    val title: String,
    val excerpt: String,
    val coverUrl: String?,
    val permalink: String?,
    val publishTime: String?,
    val category: String = "",
    val tags: List<String> = emptyList(),
    val viewer: Int = 0,
    val visited: Int = 0,
    val top: Int = 0,
    val pathname: String? = null,
    val content: String = "",
    val isDraft: Boolean = false
)

fun HaloPostItem.toDomain(): BlogPost {
    val rawCover = spec.cover?.trim()
    val formattedCover = if (!rawCover.isNullOrBlank()) {
        if (rawCover.startsWith("http://") || rawCover.startsWith("https://")) {
            rawCover
        } else {
            val blogBase = online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedBlogBaseUrl() ?: AppConfig.DEFAULT_BLOG_BASE_URL
            val base = blogBase.removeSuffix("/")
            val path = if (rawCover.startsWith("/")) rawCover else "/$rawCover"
            "$base$path"
        }
    } else {
        null
    }

    return BlogPost(
        id = metadata?.name ?: spec.slug,
        title = spec.title,
        excerpt = status?.excerpt.orEmpty(),
        coverUrl = formattedCover,
        permalink = status?.permalink,
        publishTime = spec.publishTime ?: metadata?.creationTimestamp
    )
}

@Serializable
data class HaloPostDraftRequest(
    val post: HaloDraftPostPayload,
    val content: HaloDraftContentPayload
)

@Serializable
data class HaloDraftPostPayload(
    val apiVersion: String = "content.halo.run/v1alpha1",
    val kind: String = "Post",
    val metadata: HaloDraftMetadata,
    val spec: HaloDraftSpec
)

@Serializable
data class HaloDraftMetadata(
    val name: String,
    val annotations: Map<String, String> = mapOf("content.halo.run/preferred-editor" to "default")
)

@Serializable
data class HaloDraftExcerpt(
    val autoGenerate: Boolean = false,
    val raw: String = ""
)

@Serializable
data class HaloDraftSpec(
    val title: String,
    val slug: String,
    val allowComment: Boolean = true,
    val deleted: Boolean = false,
    val pinned: Boolean = false,
    val priority: Int = 0,
    val publish: Boolean = false,
    val visible: String = "PUBLIC",
    val excerpt: HaloDraftExcerpt = HaloDraftExcerpt()
)

@Serializable
data class HaloDraftContentPayload(
    val raw: String,
    val content: String,
    val rawType: String = "HTML"
)

internal object HaloDraftFormatter {

    fun sanitizeSlug(rawSlug: String, fallbackSuffix: String = "draft"): String {
        val cleaned = rawSlug.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-')
        return if (cleaned.length >= 3) {
            cleaned.take(64).trimEnd('-')
        } else {
            "memo-${fallbackSuffix.lowercase().replace(Regex("[^a-z0-9-]"), "").take(16).ifBlank { "draft" }}"
        }
    }

    /**
     * 将 AI 生成的 Markdown 文本安全转换为 Halo 默认 TipTap 编辑器兼容的语义化 HTML
     */
    fun markdownToBasicHtml(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").lines()
        val out = StringBuilder()
        var inCodeBlock = false
        var listTag: String? = null

        fun closeList() {
            listTag?.let {
                out.append("</").append(it).append(">\n")
                listTag = null
            }
        }

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                closeList()
                if (!inCodeBlock) {
                    out.append("<pre><code>")
                    inCodeBlock = true
                } else {
                    out.append("</code></pre>\n")
                    inCodeBlock = false
                }
                continue
            }
            if (inCodeBlock) {
                out.append(escapeHtml(rawLine)).append("\n")
                continue
            }

            if (trimmed.isBlank()) {
                closeList()
                continue
            }

            when {
                trimmed.startsWith("### ") -> {
                    closeList()
                    out.append("<h3>").append(formatInline(trimmed.removePrefix("### ").trim())).append("</h3>\n")
                }
                trimmed.startsWith("## ") -> {
                    closeList()
                    out.append("<h2>").append(formatInline(trimmed.removePrefix("## ").trim())).append("</h2>\n")
                }
                trimmed.startsWith("# ") -> {
                    closeList()
                    out.append("<h1>").append(formatInline(trimmed.removePrefix("# ").trim())).append("</h1>\n")
                }
                trimmed.startsWith("> ") -> {
                    closeList()
                    out.append("<blockquote><p>").append(formatInline(trimmed.removePrefix("> ").trim())).append("</p></blockquote>\n")
                }
                trimmed == "---" || trimmed == "***" -> {
                    closeList()
                    out.append("<hr />\n")
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    if (listTag != "ul") {
                        closeList()
                        listTag = "ul"
                        out.append("<ul>\n")
                    }
                    out.append("<li>").append(formatInline(trimmed.drop(2).trim())).append("</li>\n")
                }
                Regex("^\\d+\\.\\s+.*").matches(trimmed) -> {
                    if (listTag != "ol") {
                        closeList()
                        listTag = "ol"
                        out.append("<ol>\n")
                    }
                    val body = trimmed.replaceFirst(Regex("^\\d+\\.\\s+"), "")
                    out.append("<li>").append(formatInline(body)).append("</li>\n")
                }
                else -> {
                    closeList()
                    out.append("<p>").append(formatInline(trimmed)).append("</p>\n")
                }
            }
        }
        closeList()
        if (inCodeBlock) {
            out.append("</code></pre>\n")
        }
        return out.toString().trim().ifBlank { "<p></p>" }
    }

    private fun formatInline(text: String): String {
        var escaped = escapeHtml(text)
        escaped = escaped.replace(Regex("\\*\\*(.+?)\\*\\*")) { "<strong>${it.groupValues[1]}</strong>" }
        escaped = escaped.replace(Regex("`([^`]+?)`")) { "<code>${it.groupValues[1]}</code>" }
        return escaped
    }

    private fun escapeHtml(input: String): String =
        input.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}
