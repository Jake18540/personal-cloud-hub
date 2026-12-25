package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.model.stripSyncTag
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class MemoArchiveFilter(
    val year: Int? = null,
    val tag: String? = null
)

data class MemoArchiveExportResult(
    val exportedMemoCount: Int,
    val exportedAssetCount: Int,
    val skippedAssetCount: Int
)

object MemosArchiveExporter {

    private val INVALID_PATH_CHARS_REGEX = Regex("""[\\/:*?"<>|\s]+""")
    private val MARKDOWN_IMAGE_REGEX = Regex("""!\[.*?\]\(([^\s)]+)\)""")

    fun extractMemoDate(memo: MemoDto): LocalDate? {
        val candidates = listOfNotNull(
            memo.createTime?.takeIf { it.isNotBlank() },
            memo.updateTime?.takeIf { it.isNotBlank() }
        )
        for (raw in candidates) {
            val trimmed = raw.trim()
            runCatching {
                return Instant.parse(trimmed).atZone(ZoneId.systemDefault()).toLocalDate()
            }
            runCatching {
                return OffsetDateTime.parse(trimmed).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()
            }
            runCatching {
                return LocalDateTime.parse(trimmed.take(19).replace(" ", "T")).toLocalDate()
            }
            Regex("""^(\d{4}-\d{2}-\d{2})""").find(trimmed)?.groupValues?.getOrNull(1)?.let { dateStr ->
                runCatching { return LocalDate.parse(dateStr) }
            }
        }
        return null
    }

    fun extractAvailableYears(memos: List<MemoDto>): List<Int> {
        return memos.mapNotNull { extractMemoDate(it)?.year }
            .distinct()
            .sortedDescending()
    }

    fun filterMemosForArchive(
        memos: List<MemoDto>,
        filter: MemoArchiveFilter
    ): List<MemoDto> {
        val targetTag = filter.tag?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() }
        return memos.filter { memo ->
            val yearOk = filter.year == null || extractMemoDate(memo)?.year == filter.year
            val tagOk = targetTag == null || memo.tags.any {
                it.removePrefix("#").equals(targetTag, ignoreCase = true)
            }
            yearOk && tagOk
        }
    }

    fun resolveAttachmentSources(memo: MemoDto, memosBaseUrl: String): List<Pair<String, String>> {
        val base = memosBaseUrl.trimEnd('/')
        val results = mutableListOf<Pair<String, String>>()
        val seenUrls = linkedSetOf<String>()

        memo.attachments.forEachIndexed { idx, att ->
            val url = when {
                !att.externalLink.isNullOrBlank() -> att.externalLink.trim()
                !att.name.isNullOrBlank() && !att.filename.isNullOrBlank() -> {
                    val namePart = att.name.removePrefix("/")
                    val encodedFilename = URLEncoder.encode(att.filename, "UTF-8").replace("+", "%20")
                    if (namePart.startsWith("attachments/")) {
                        "$base/file/$namePart/$encodedFilename"
                    } else {
                        "$base/file/attachments/$namePart/$encodedFilename"
                    }
                }
                else -> null
            }
            if (!url.isNullOrBlank() && seenUrls.add(url)) {
                val rawName = att.filename?.takeIf { it.isNotBlank() }
                    ?: url.substringBefore("?").substringBefore("#").substringAfterLast("/").takeIf { it.isNotBlank() }
                    ?: "attachment_${idx + 1}.jpg"
                results += rawName to url
            }
        }

        MARKDOWN_IMAGE_REGEX.findAll(memo.content).forEach { match ->
            val raw = match.groupValues[1].trim()
            val resolved = when {
                raw.startsWith("file://") || raw.startsWith("http://") || raw.startsWith("https://") -> raw
                raw.startsWith("/") && base.isNotBlank() -> "$base$raw"
                raw.isNotBlank() && base.isNotBlank() -> "$base/$raw"
                else -> null
            }
            if (!resolved.isNullOrBlank() && seenUrls.add(resolved)) {
                val rawName = resolved.substringBefore("?").substringBefore("#")
                    .substringAfterLast("/").takeIf { it.isNotBlank() } ?: "image.jpg"
                results += rawName to resolved
            }
        }

        return results
    }

    internal fun sanitizeSegment(raw: String, fallback: String): String {
        val cleaned = INVALID_PATH_CHARS_REGEX.replace(raw.trim(), "_").trim('_')
        return cleaned.ifBlank { fallback }
    }

    internal fun allocateUniqueName(desiredName: String, usedNames: MutableSet<String>): String {
        val safe = sanitizeSegment(desiredName, "file")
        if (usedNames.add(safe)) return safe
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var seq = 2
        while (true) {
            val candidate = "${stem}_${seq}$ext"
            if (usedNames.add(candidate)) return candidate
            seq++
        }
    }

    fun formatMemoMarkdown(
        memo: MemoDto,
        exportedAssetNames: List<String>,
        relativeAssetPrefix: String = "../../assets/"
    ): String {
        val cleanContent = stripSyncTag(memo.content).trim()
        val dateStr = extractMemoDate(memo)?.toString() ?: "未知日期"
        val displayTime = memo.createTime?.ifBlank { null }
            ?: memo.updateTime?.ifBlank { null }
            ?: dateStr
        val tagsLine = memo.tags.map { "#${it.removePrefix("#")}" }.joinToString(" ")
        val author = memo.creatorName?.takeIf { it.isNotBlank() }
            ?: memo.creator?.takeIf { it.isNotBlank() }
            ?: "本地日记"

        return buildString {
            append("---\n")
            append("id: ").append(memo.name).append('\n')
            append("date: ").append(displayTime).append('\n')
            append("author: ").append(author).append('\n')
            append("visibility: ").append(memo.visibility).append('\n')
            if (tagsLine.isNotBlank()) {
                append("tags: ").append(tagsLine).append('\n')
            }
            append("---\n\n")
            if (cleanContent.isNotBlank()) {
                append(cleanContent).append("\n\n")
            }
            if (exportedAssetNames.isNotEmpty()) {
                append("### 附件原图\n\n")
                exportedAssetNames.forEach { assetName ->
                    append("![").append(assetName).append("](").append(relativeAssetPrefix).append(assetName).append(")\n")
                }
            }
        }
    }

    suspend fun defaultLoadImageBytes(sourceUrl: String, authToken: String?): ByteArray? =
        withContext(Dispatchers.IO) {
            if (sourceUrl.startsWith("file://")) {
                val file = File(sourceUrl.removePrefix("file://"))
                return@withContext if (file.exists() && file.isFile) runCatching { file.readBytes() }.getOrNull() else null
            }
            if (!sourceUrl.startsWith("http://") && !sourceUrl.startsWith("https://")) {
                return@withContext null
            }
            var conn: HttpURLConnection? = null
            try {
                val allowedOrigin = runCatching {
                    val baseUrl = online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedMemosBaseUrl()
                    if (!baseUrl.isNullOrBlank()) java.net.URI(baseUrl) else null
                }.getOrNull()
                val targetUri = runCatching { java.net.URI(sourceUrl) }.getOrNull()
                val sendAuth = !authToken.isNullOrBlank() && allowedOrigin != null && targetUri != null &&
                        targetUri.scheme.equals(allowedOrigin.scheme, ignoreCase = true) &&
                        targetUri.host.equals(allowedOrigin.host, ignoreCase = true) &&
                        ((if (targetUri.port == -1) if (targetUri.scheme.equals("https", true)) 443 else 80 else targetUri.port) ==
                                (if (allowedOrigin.port == -1) if (allowedOrigin.scheme.equals("https", true)) 443 else 80 else allowedOrigin.port))
                conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 8000
                    instanceFollowRedirects = !sendAuth
                    if (sendAuth) {
                        setRequestProperty("Authorization", "Bearer $authToken")
                    }
                }
                if (conn.responseCode !in 200..299) return@withContext null
                val out = ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    var total = 0
                    val maxBytes = 20 * 1024 * 1024
                    while (total < maxBytes) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        total += read
                    }
                }
                out.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

    suspend fun exportMemosZip(
        memos: List<MemoDto>,
        filter: MemoArchiveFilter,
        memosBaseUrl: String,
        authToken: String?,
        outputStream: OutputStream,
        imageLoader: suspend (String, String?) -> ByteArray? = ::defaultLoadImageBytes
    ): MemoArchiveExportResult = withContext(Dispatchers.IO) {
        val filtered = filterMemosForArchive(memos, filter)
        val usedMemoPaths = linkedSetOf<String>()
        val usedAssetNames = linkedSetOf<String>()
        val indexRows = mutableListOf<String>()
        var exportedAssets = 0
        var skippedAssets = 0

        ZipOutputStream(BufferedOutputStream(outputStream)).use { zip ->
            for ((index, memo) in filtered.withIndex()) {
                val date = extractMemoDate(memo)
                val monthFolder = date?.format(DateTimeFormatter.ofPattern("yyyy-MM")) ?: "unknown-date"
                val datePrefix = date?.toString() ?: "undated"
                val shortId = sanitizeSegment(memo.name.substringAfterLast('/'), "memo_${index + 1}").take(32)

                val exportedAssetNames = mutableListOf<String>()
                for ((rawFileName, srcUrl) in resolveAttachmentSources(memo, memosBaseUrl)) {
                    val bytes = imageLoader(srcUrl, authToken)
                    if (bytes != null && bytes.isNotEmpty()) {
                        val uniqueAsset = allocateUniqueName(rawFileName, usedAssetNames)
                        val assetEntryPath = "assets/$uniqueAsset"
                        zip.putNextEntry(ZipEntry(assetEntryPath))
                        zip.write(bytes)
                        zip.closeEntry()
                        exportedAssetNames += uniqueAsset
                        exportedAssets++
                    } else {
                        skippedAssets++
                    }
                }

                val desiredFile = "${datePrefix}_${shortId}.md"
                val baseFolderPrefix = "memos/$monthFolder/"
                var uniqueMdFile = sanitizeSegment(desiredFile, "memo_${index + 1}.md")
                var fullMdPath = "$baseFolderPrefix$uniqueMdFile"
                if (!usedMemoPaths.add(fullMdPath)) {
                    val stem = uniqueMdFile.removeSuffix(".md")
                    var suffix = 2
                    while (true) {
                        uniqueMdFile = "${stem}_${suffix}.md"
                        fullMdPath = "$baseFolderPrefix$uniqueMdFile"
                        if (usedMemoPaths.add(fullMdPath)) break
                        suffix++
                    }
                }

                val markdown = formatMemoMarkdown(memo, exportedAssetNames)
                zip.putNextEntry(ZipEntry(fullMdPath))
                zip.write(markdown.toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                val preview = stripSyncTag(memo.content).trim().lineSequence().firstOrNull().orEmpty().take(50)
                indexRows += "- [$datePrefix]($fullMdPath) ${if (preview.isNotBlank()) "— $preview" else ""}"
            }

            val exportedAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            val filterDesc = buildList {
                filter.year?.let { add("年份: $it") }
                filter.tag?.takeIf { it.isNotBlank() }?.let { add("标签: #$it") }
            }.joinToString(" | ").ifBlank { "全部日记" }

            val indexMarkdown = buildString {
                append("# LiuKoushui 随手日记离线归档包\n\n")
                append("- 导出时间：$exportedAt\n")
                append("- 筛选条件：$filterDesc\n")
                append("- 收录日记：${filtered.size} 篇\n")
                append("- 收录原图：$exportedAssets 张（跳过不可达：$skippedAssets）\n\n")
                append("## 目录索引\n\n")
                if (indexRows.isEmpty()) {
                    append("（当前筛选条件下暂无日记记录）\n")
                } else {
                    indexRows.forEach { append(it).append('\n') }
                }
            }
            zip.putNextEntry(ZipEntry("INDEX.md"))
            zip.write(indexMarkdown.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.finish()
        }

        MemoArchiveExportResult(
            exportedMemoCount = filtered.size,
            exportedAssetCount = exportedAssets,
            skippedAssetCount = skippedAssets
        )
    }
}
