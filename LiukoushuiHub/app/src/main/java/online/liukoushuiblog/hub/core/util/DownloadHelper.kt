package online.liukoushuiblog.hub.core.util

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast

object DownloadHelper {

    private val DOWNLOADABLE_EXTENSIONS = setOf(
        "apk", "pdf", "zip", "rar", "7z", "tar", "gz", "bz2", "xz",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "txt", "csv", "epub", "mobi",
        "mp3", "mp4", "wav", "flac", "aac", "avi", "mkv",
        "exe", "dmg", "iso", "bin"
    )

    /**
     * 判断 URL 是否指向直接可下载的文件（如 .apk, .pdf, .zip 等）
     */
    fun isDownloadableUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleanUrl = url.substringBefore("?").substringBefore("#")
        val ext = cleanUrl.substringAfterLast('.', "").lowercase()
        return ext in DOWNLOADABLE_EXTENSIONS
    }

    /**
     * 调用系统 DownloadManager 启动后台下载任务
     */
    fun download(
        context: Context,
        url: String,
        userAgent: String? = null,
        contentDisposition: String? = null,
        mimetype: String? = null,
        authToken: String? = null
    ) {
        if (url.isBlank()) return

        if (url.startsWith("file://")) {
            Toast.makeText(context, "图片已保存在本机存储中", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            // 解析文件名
            val guessedFileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
            val sanitizedFileName = resolveDownloadFileName(guessedFileName, url)

            val request = DownloadManager.Request(Uri.parse(url)).apply {
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                val token = authToken ?: online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedMemosToken()
                val memosOrigin = online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedMemosBaseUrl()
                    ?.let { runCatching { java.net.URI(it) }.getOrNull() }
                val targetUri = runCatching { java.net.URI(url) }.getOrNull()
                val isSameMemosOrigin = memosOrigin != null && targetUri != null &&
                        targetUri.scheme.equals(memosOrigin.scheme, ignoreCase = true) &&
                        targetUri.host.equals(memosOrigin.host, ignoreCase = true) &&
                        ((if (targetUri.port == -1) if (targetUri.scheme.equals("https", true)) 443 else 80 else targetUri.port) ==
                                (if (memosOrigin.port == -1) if (memosOrigin.scheme.equals("https", true)) 443 else 80 else memosOrigin.port))
                if (!token.isNullOrBlank() && isSameMemosOrigin && (url.contains("/file/attachments/") || url.contains("/api/v1/"))) {
                    addRequestHeader("Authorization", "Bearer $token")
                }

                setTitle(sanitizedFileName)
                setDescription("LiuKoushui 博客附件下载")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, sanitizedFileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)

                // 解析 MIME 类型，确保系统通知点击后能关联对应应用（如 PDF 阅读器或 APK 安装器）
                val finalMime = if (!mimetype.isNullOrBlank() && mimetype != "application/octet-stream") {
                    mimetype
                } else {
                    val ext = sanitizedFileName.substringAfterLast('.', "").lowercase()
                    if (ext.isNotBlank()) {
                        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                    } else {
                        "application/octet-stream"
                    }
                }
                setMimeType(finalMime)
            }

            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (dm != null) {
                dm.enqueue(request)
                Toast.makeText(context, "正在下载: $sanitizedFileName\n可在通知栏查看进度", Toast.LENGTH_LONG).show()
            } else {
                fallbackOpenBrowser(context, url)
            }
        } catch (e: Exception) {
            fallbackOpenBrowser(context, url)
        }
    }

    internal fun resolveDownloadFileName(guessedName: String?, url: String): String {
        var fileName = guessedName.orEmpty().trim()
        if (fileName.isBlank() || fileName == "downloadfile") {
            val cleanUrl = url.substringBefore("?").substringBefore("#")
            val guessed = cleanUrl.substringAfterLast("/", "")
            fileName = if (guessed.isNotBlank()) guessed else "download_${System.currentTimeMillis()}"
        }
        // 不再额外调用 URLDecoder.decode，避免将合法 '+' 误解码为空格或触发二次解码异常
        return fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
    }

    private fun fallbackOpenBrowser(context: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Toast.makeText(context, "正在调用外部浏览器下载...", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "下载失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
