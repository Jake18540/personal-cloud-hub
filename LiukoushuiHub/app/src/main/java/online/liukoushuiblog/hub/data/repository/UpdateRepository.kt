package online.liukoushuiblog.hub.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.AppUpdateInfo
import online.liukoushuiblog.hub.data.model.GitHubReleaseDto
import online.liukoushuiblog.hub.data.model.VersionHistoryItem
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    companion object {
        const val PRIMARY_UPDATE_URL = "https://example.com/app/version.json"
        const val GITHUB_RELEASES_URL = "https://api.github.com/repos/your-org/LiuKoushuiHub/releases?per_page=15"
        const val APK_UPDATES_SUBDIR = "apk_updates"
        const val DOWNLOAD_CONNECT_TIMEOUT_SECONDS = 30L
        const val DOWNLOAD_READ_TIMEOUT_SECONDS = 60L
        const val DOWNLOAD_CALL_TIMEOUT_MINUTES = 10L

        internal fun resolveApkDownloadDir(context: Context): File =
            File(context.cacheDir, APK_UPDATES_SUBDIR)

        internal fun isAllowedUpdateEndpointUrl(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://127.0.0.1:", ignoreCase = true) ||
                trimmed.startsWith("http://localhost:", ignoreCase = true)
        }

        internal fun buildDownloadClient(baseClient: OkHttpClient): OkHttpClient =
            baseClient.newBuilder()
                .connectTimeout(DOWNLOAD_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(DOWNLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(DOWNLOAD_CALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                .build()

        /**
         * 严格比对语义化版本号（兼容 1.5.0-demo 等预发布后缀：同数字版本下正式版高于带后缀的预发布版）
         */
        internal fun isSemanticVersionNewer(remoteVersion: String, currentVersion: String): Boolean =
            AppUpdateInfo.compareVersionNames(remoteVersion, currentVersion) > 0

        internal fun resolveGitHubFallbackMetadata(
            releases: List<GitHubReleaseDto>,
            currentVersionName: String,
            currentVersionCode: Int
        ): Pair<Int, List<VersionHistoryItem>> {
            val codeRegex = Regex("""\(code\s*(\d+)\)""")
            val parsed = releases.map { rel ->
                val vName = rel.tagName.removePrefix("v").trim()
                val explicitCode = codeRegex.find(rel.name ?: "")?.groupValues?.get(1)?.toIntOrNull()
                    ?: codeRegex.find(rel.body ?: "")?.groupValues?.get(1)?.toIntOrNull()
                Triple(rel, vName, explicitCode)
            }
            val newerWithoutCode = parsed
                .filter { (_, vName, explicitCode) -> explicitCode == null && isSemanticVersionNewer(vName, currentVersionName) }
                .sortedWith { a, b -> AppUpdateInfo.compareVersionNames(a.second, b.second) }

            val syntheticCodes = mutableMapOf<String, Int>()
            newerWithoutCode.forEachIndexed { idx, (_, vName, _) ->
                syntheticCodes[vName] = currentVersionCode + idx + 1
            }

            val historyList = parsed.map { (rel, vName, explicitCode) ->
                val relCode = explicitCode
                    ?: syntheticCodes[vName]
                    ?: minOf(currentVersionCode, 0)
                VersionHistoryItem(
                    versionCode = relCode,
                    versionName = vName,
                    changelog = rel.body ?: rel.name ?: "",
                    publishTime = DateTimeUtils.formatIsoToLocal(rel.publishedAt, includeTime = false)
                )
            }.sortedWith { a, b ->
                val codeCmp = b.versionCode.compareTo(a.versionCode)
                if (codeCmp != 0) codeCmp else AppUpdateInfo.compareVersionNames(b.versionName, a.versionName)
            }

            val topHistoryCode = historyList.firstOrNull()?.versionCode ?: currentVersionCode
            return topHistoryCode to historyList
        }
    }

    private val fastClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 安全双源检查更新（#11 HTTPS-Only 收敛）：
     * 1. 优先请求个人 VPS 网站主域名（HTTPS + SHA-256 校验）
     * 2. 若不可达，自动回退至 GitHub Releases HTTPS 备用源
     */
    suspend fun checkForUpdate(): Result<AppUpdateInfo> = withContext(Dispatchers.IO) {
        // 尝试主源：个人网站 HTTPS 域名
        val primaryResult = checkFromWebsite(PRIMARY_UPDATE_URL)
        if (primaryResult.isSuccess) {
            return@withContext primaryResult
        }

        // 尝试备用源：GitHub Releases HTTPS
        val fallbackResult = checkFromGitHub()
        if (fallbackResult.isSuccess) {
            return@withContext fallbackResult
        }

        // 双源皆失败，返回错误原因
        Result.failure(
            primaryResult.exceptionOrNull() ?: fallbackResult.exceptionOrNull()
            ?: IOException("检查更新失败：HTTPS 主源与 GitHub 备用源均不可达")
        )
    }

    private fun checkFromWebsite(url: String): Result<AppUpdateInfo> {
        return try {
            if (!isAllowedUpdateEndpointUrl(url)) {
                return Result.failure(SecurityException("拒绝不安全的非 HTTPS 更新源: $url"))
            }
            val request = Request.Builder()
                .url(url)
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            fastClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(IOException("网站源 HTTP ${response.code}"))
                }
                val bodyStr = response.body?.string()
                    ?: return Result.failure(IOException("网站源返回空内容"))
                val info = json.decodeFromString<AppUpdateInfo>(bodyStr)
                val rawUrl = info.downloadUrl.trim()
                val sanitizedUrl = if (rawUrl.startsWith("http://", ignoreCase = true) &&
                    rawUrl.substringAfter("://").substringBefore("/").equals("example.com", ignoreCase = true)
                ) {
                    "https://" + rawUrl.substringAfter("://")
                } else {
                    rawUrl
                }
                if (!isAllowedUpdateEndpointUrl(sanitizedUrl)) {
                    return Result.failure(SecurityException("拒绝不安全的非 HTTPS 下载地址: $sanitizedUrl"))
                }
                Result.success(info.copy(downloadUrl = sanitizedUrl, isFromFallback = false))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun checkFromGitHub(): Result<AppUpdateInfo> {
        return try {
            val request = Request.Builder()
                .url(GITHUB_RELEASES_URL)
                .header("User-Agent", "LiuKoushui-Android-App")
                .header("Accept", "application/vnd.github.v3+json")
                .get()
                .build()

            fastClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(IOException("GitHub 源 HTTP ${response.code}"))
                }
                val bodyStr = response.body?.string()
                    ?: return Result.failure(IOException("GitHub 源返回空内容"))
                val releases = json.decodeFromString<List<GitHubReleaseDto>>(bodyStr)
                val release = releases.firstOrNull()
                    ?: return Result.failure(IOException("GitHub Release 列表为空"))

                val apkAsset = release.assets.firstOrNull { it.name.endsWith(".apk") }
                    ?: return Result.failure(IOException("GitHub Release 未找到 APK 安装包文件"))

                // 解析版本名称（例如 tag_name = "v1.3.10" -> "1.3.10"），按语义序确定唯一 versionCode 与本地发布日期 (Issue 104 / 105)
                val (finalVersionCode, historyList) = resolveGitHubFallbackMetadata(
                    releases = releases,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    currentVersionCode = BuildConfig.VERSION_CODE
                )
                val latestHistory = historyList.firstOrNull()
                val versionName = latestHistory?.versionName ?: release.tagName.removePrefix("v").trim()

                val info = AppUpdateInfo(
                    versionCode = finalVersionCode,
                    versionName = versionName,
                    changelog = latestHistory?.changelog?.takeIf { it.isNotBlank() } ?: release.body ?: release.name ?: "发现新版本",
                    downloadUrl = apkAsset.browserDownloadUrl,
                    fileSize = apkAsset.size,
                    publishTime = DateTimeUtils.formatIsoToLocal(release.publishedAt, includeTime = false),
                    sha256 = "", // GitHub Releases 资产默认暂不带 sha256 字段
                    isFromFallback = true,
                    history = historyList
                )
                Result.success(info)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 下载 APK 并实时回调进度 (0 ~ 100)，并在安装前严格校验 SHA-256 哈希完整性
     */
    internal fun cleanupStaleDownloads(keepFile: File? = null) {
        try {
            val dir = resolveApkDownloadDir(context)
            if (!dir.exists()) return
            val keepPath = keepFile?.absolutePath
            dir.listFiles()?.forEach { candidate ->
                if (candidate.isFile &&
                    (candidate.name.endsWith(".apk") || candidate.name.endsWith(".part")) &&
                    candidate.absolutePath != keepPath
                ) {
                    candidate.delete()
                }
            }
        } catch (_: Exception) {}
    }

    suspend fun downloadApk(
        downloadUrl: String,
        expectedSha256: String? = null,
        expectedFileSizeBytes: Long = 0L,
        onProgress: (progress: Int, currentBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        coroutineScope {
            try {
            if (!isAllowedUpdateEndpointUrl(downloadUrl)) {
                return@coroutineScope Result.failure(SecurityException("拒绝非 HTTPS 下载链接: $downloadUrl"))
            }
            val destinationDir = resolveApkDownloadDir(context)
            if (!destinationDir.exists()) destinationDir.mkdirs()

            val fileName = downloadUrl.substringAfterLast("/").takeIf { it.endsWith(".apk") } ?: "LiuKoushui_update.apk"
            val apkFile = File(destinationDir, fileName)
            cleanupStaleDownloads()
            val partFile = File(destinationDir, "$fileName.part")
            if (partFile.exists()) partFile.delete()
            if (apkFile.exists()) apkFile.delete()

            val downloadClient = buildDownloadClient(okHttpClient)

            val request = Request.Builder()
                .url(downloadUrl)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .get()
                .build()

            val call = downloadClient.newCall(request)
            var transferFinished = false
            val cancelWatcher = launch(start = CoroutineStart.ATOMIC) {
                try {
                    awaitCancellation()
                } finally {
                    if (!transferFinished) {
                        call.cancel()
                    }
                }
            }

            var succeeded = false
            var totalBytes = -1L
            var currentBytes = 0L
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        return@coroutineScope Result.failure(IOException("下载失败 HTTP ${response.code}"))
                    }
                    val body = response.body ?: return@coroutineScope Result.failure(IOException("响应体为空"))
                    totalBytes = body.contentLength()

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(8 * 1024)
                            var bytesRead: Int
                            var lastProgress = -1
                            var lastUnknownReportedBytes = -1L

                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                ensureActive()
                                output.write(buffer, 0, bytesRead)
                                currentBytes += bytesRead

                                if (totalBytes > 0) {
                                    val progress = ((currentBytes * 100) / totalBytes).toInt()
                                    if (progress != lastProgress) {
                                        lastProgress = progress
                                        onProgress(progress, currentBytes, totalBytes)
                                    }
                                } else if (lastUnknownReportedBytes < 0 || currentBytes - lastUnknownReportedBytes >= 131_072L) {
                                    // 未知长度（chunked / 无 Content-Length）：按每 128KB 回调已下载字节，避免界面死锁在 0%
                                    lastUnknownReportedBytes = currentBytes
                                    onProgress(-1, currentBytes, -1L)
                                }
                            }
                            output.flush()
                        }
                    }
                }

                ensureActive()

                // 完整性长度对账（问题175）：防止 chunked 静默截断或短写产生残缺包
                if (totalBytes > 0L && currentBytes != totalBytes) {
                    return@coroutineScope Result.failure(
                        IOException("安装包下载不完整：期望 $totalBytes 字节，实际接收 $currentBytes 字节")
                    )
                }
                if (expectedFileSizeBytes > 0L && currentBytes != expectedFileSizeBytes) {
                    return@coroutineScope Result.failure(
                        IOException("安装包大小校验失败：期望 $expectedFileSizeBytes 字节，实际接收 $currentBytes 字节")
                    )
                }

                // 魔数头校验（问题175）：即使备用通道未附带 sha256，也拦截 HTML 报错页/损坏非 ZIP 产物
                if (!hasValidApkZipHeader(partFile)) {
                    return@coroutineScope Result.failure(
                        IOException("安装包格式异常（非有效 APK/ZIP 文件头），已自动清理")
                    )
                }

                // SEC-03 完整性防篡改校验
                if (!expectedSha256.isNullOrBlank()) {
                    val actualSha256 = calculateSha256(partFile)
                    if (!actualSha256.equals(expectedSha256.trim(), ignoreCase = true)) {
                        return@coroutineScope Result.failure(
                            SecurityException("APK 完整性校验失败！SHA-256 哈希不匹配，安装包可能损坏或被篡改。")
                        )
                    }
                }

                if (!partFile.renameTo(apkFile)) {
                    partFile.copyTo(apkFile, overwrite = true)
                    partFile.delete()
                }
                succeeded = true
                Result.success(apkFile)
            } finally {
                transferFinished = true
                cancelWatcher.cancel()
                if (!succeeded) {
                    if (partFile.exists()) partFile.delete()
                    if (apkFile.exists()) apkFile.delete()
                }
            }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Result.failure(e)
            }
        }
    }

    private fun hasValidApkZipHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            file.inputStream().use { fis ->
                val header = ByteArray(4)
                fis.read(header) == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
