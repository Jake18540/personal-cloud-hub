package online.liukoushuiblog.hub.core.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

data class WebClipContent(
    val url: String,
    val title: String,
    val bodySnippet: String
)

object WebClipHelper {

    private val URL_REGEX = Regex("""https?://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""", RegexOption.IGNORE_CASE)
    private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SCRIPT_STYLE_REGEX = Regex(
        """<(script|style|noscript|svg|head)[^>]*>.*?</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val MULTI_WHITESPACE_REGEX = Regex("""[ \t\r\n]+""")

    private const val MAX_HTML_BYTES = 256 * 1024
    private const val DEFAULT_TIMEOUT_MS = 5000L

    fun extractFirstHttpUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_REGEX.find(text) ?: return null
        return match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '】', '》', '」', '"', '\'')
            .takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    }

    internal fun decodeBasicHtmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
    }

    fun extractReadablePageContent(html: String, maxSnippetChars: Int = 3500): Pair<String, String> {
        if (html.isBlank()) return "" to ""
        val rawTitle = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()
        val cleanTitle = decodeBasicHtmlEntities(
            MULTI_WHITESPACE_REGEX.replace(HTML_TAG_REGEX.replace(rawTitle, " "), " ").trim()
        )
        val withoutBlocks = SCRIPT_STYLE_REGEX.replace(html, " ")
        val withoutTags = HTML_TAG_REGEX.replace(withoutBlocks, " ")
        val cleanBody = decodeBasicHtmlEntities(
            MULTI_WHITESPACE_REGEX.replace(withoutTags, " ").trim()
        )
        return cleanTitle to cleanBody.take(maxSnippetChars)
    }

    suspend fun fetchWebClip(
        url: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): WebClipContent? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                val parsedUrl = URL(url)
                val protocol = parsedUrl.protocol.lowercase()
                if (protocol != "http" && protocol != "https") return@withContext null

                connection = (parsedUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 4500
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36"
                    )
                }

                val code = connection.responseCode
                if (code !in 200..399) {
                    runCatching { connection.errorStream?.close() }
                    return@withContext null
                }

                val contentType = connection.contentType?.lowercase().orEmpty()
                if (contentType.isNotBlank() &&
                    !contentType.contains("text/html") &&
                    !contentType.contains("application/xhtml") &&
                    !contentType.contains("text/plain")
                ) {
                    return@withContext null
                }

                val charsetName = Regex("""charset=([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
                    .find(contentType)?.groupValues?.getOrNull(1)
                val charset = runCatching {
                    if (!charsetName.isNullOrBlank()) Charset.forName(charsetName) else Charsets.UTF_8
                }.getOrDefault(Charsets.UTF_8)

                val buffer = ByteArray(8192)
                val out = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    var total = 0
                    while (total < MAX_HTML_BYTES) {
                        val read = input.read(buffer, 0, minOf(buffer.size, MAX_HTML_BYTES - total))
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                }
                val html = String(out.toByteArray(), charset)
                val (title, snippet) = extractReadablePageContent(html)
                if (title.isBlank() && snippet.isBlank()) return@withContext null
                WebClipContent(url = url, title = title, bodySnippet = snippet)
            } catch (_: Exception) {
                null
            } finally {
                runCatching { connection?.disconnect() }
            }
        }
    }
}
