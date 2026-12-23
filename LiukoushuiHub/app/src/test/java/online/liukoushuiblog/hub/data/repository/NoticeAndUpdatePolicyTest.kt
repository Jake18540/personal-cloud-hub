package online.liukoushuiblog.hub.data.repository

import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import online.liukoushuiblog.hub.core.util.DownloadHelper
import online.liukoushuiblog.hub.data.model.AppUpdateInfo
import online.liukoushuiblog.hub.data.model.GitHubReleaseDto
import online.liukoushuiblog.hub.ui.settings.SettingsViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory

class NoticeAndUpdatePolicyTest {

    @Test
    fun `invalid startTime or endTime fails closed instead of showing notice indefinitely (N3 Issue 120)`() {
        val now = Instant.parse("2026-11-18T12:00:00Z")
        assertFalse(NoticeRepository.isNoticeWithinTimeWindow("not-a-timestamp", null, now))
        assertFalse(NoticeRepository.isNoticeWithinTimeWindow(null, "invalid-end", now))
        assertFalse(NoticeRepository.isNoticeWithinTimeWindow("bad", "also-bad", now))
    }

    @Test
    fun `iso and local time strings are parsed and checked accurately (N3 Issue 120)`() {
        val zone = ZoneId.systemDefault()
        val noonUtc = Instant.parse("2026-11-18T12:00:00Z")

        assertTrue(
            NoticeRepository.isNoticeWithinTimeWindow(
                "2026-11-18T11:00:00Z",
                "2026-11-18T13:00:00Z",
                noonUtc
            )
        )
        assertFalse(
            NoticeRepository.isNoticeWithinTimeWindow(
                "2026-11-18T13:00:00Z",
                "2026-11-18T15:00:00Z",
                noonUtc
            )
        )

        val localStart = LocalDateTime.of(2026, 11, 18, 10, 0).atZone(zone).toInstant()
        val localNowInside = localStart.plusSeconds(1800)
        val localNowBefore = localStart.minusSeconds(1800)
        assertTrue(NoticeRepository.isNoticeWithinTimeWindow("2026-11-18 10:00:00", null, localNowInside))
        assertFalse(NoticeRepository.isNoticeWithinTimeWindow("2026-11-18T10:00:00", null, localNowBefore))
    }

    @Test
    fun `unknown total download size formats MB progress instead of stuck 0 percent (N2 Issue 119)`() {
        val text = SettingsViewModel.formatDownloadProgressText(
            progress = -1,
            currentBytes = 2L * 1024L * 1024L,
            totalBytes = -1L
        )
        assertTrue("Expected MB download progress text, got: $text", text.contains("2.0 MB"))
        assertFalse("Unknown length text must not show 0%", text.contains("0%"))

        val knownText = SettingsViewModel.formatDownloadProgressText(
            progress = 50,
            currentBytes = 5L * 1024L * 1024L,
            totalBytes = 10L * 1024L * 1024L
        )
        assertEquals("已下载 50% (5.0 MB / 10.0 MB)", knownText)
    }

    @Test
    fun `download client enforces callTimeout upper bound alongside connect and read timeouts (W2)`() {
        val client = UpdateRepository.buildDownloadClient(OkHttpClient())
        assertEquals(
            TimeUnit.MINUTES.toMillis(UpdateRepository.DOWNLOAD_CALL_TIMEOUT_MINUTES).toInt(),
            client.callTimeoutMillis
        )
        assertEquals(
            TimeUnit.SECONDS.toMillis(UpdateRepository.DOWNLOAD_CONNECT_TIMEOUT_SECONDS).toInt(),
            client.connectTimeoutMillis
        )
        assertEquals(
            TimeUnit.SECONDS.toMillis(UpdateRepository.DOWNLOAD_READ_TIMEOUT_SECONDS).toInt(),
            client.readTimeoutMillis
        )
        assertTrue(client.callTimeoutMillis > 0)
    }

    @Test
    fun `cancelling download coroutine aborts in-flight HTTP stream immediately and cleans part files (W2)`() = runBlocking {
        val tempDir = createTempDirectory("apk_cancel_test").toFile()
        val fakeContext = object : ContextWrapper(null) {
            override fun getExternalFilesDir(type: String?): File = tempDir
            override fun getCacheDir(): File = tempDir
        }
        val repo = UpdateRepository(
            context = fakeContext,
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true }
        )

        val server = ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val firstChunkSent = CompletableDeferred<Unit>()
        val progressSeen = CompletableDeferred<Unit>()
        val releaseServer = CompletableDeferred<Unit>()

        val serverThread = Thread {
            try {
                server.accept().use { sock ->
                    val out = sock.getOutputStream()
                    val totalSize = 512 * 1024
                    val headers = ("HTTP/1.1 200 OK\r\n" +
                        "Content-Length: $totalSize\r\n" +
                        "Content-Type: application/vnd.android.package-archive\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII)
                    out.write(headers)
                    out.write(ByteArray(16 * 1024) { 0x5A })
                    out.flush()
                    firstChunkSent.complete(Unit)
                    // 阻塞不继续发包，模拟慢源/卡死等待取消中断
                    val start = System.currentTimeMillis()
                    while (!releaseServer.isCompleted && System.currentTimeMillis() - start < 10_000) {
                        Thread.sleep(50)
                    }
                }
            } catch (_: Exception) {
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        try {
            val job = launch(Dispatchers.IO) {
                repo.downloadApk("http://127.0.0.1:${server.localPort}/LiuKoushui-test.apk") { _, currentBytes, _ ->
                    if (currentBytes > 0) {
                        progressSeen.complete(Unit)
                    }
                }
            }

            withTimeout(5_000) {
                firstChunkSent.await()
                progressSeen.await()
            }

            // 主动取消应立即终止阻塞 I/O（远小于 60s readTimeout）且不遗留 .part 或 .apk 残片
            withTimeout(5_000) {
                job.cancelAndJoin()
            }
            assertTrue(job.isCancelled)
            val leftovers = UpdateRepository.resolveApkDownloadDir(fakeContext).listFiles()?.map { it.name }.orEmpty()
            assertTrue("取消下载后不得遗留 .part 或安装包文件: $leftovers", leftovers.isEmpty())
        } finally {
            releaseServer.complete(Unit)
            server.close()
            serverThread.join(1_000)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `downloadApk rejects size mismatch and invalid ZIP header when fallback channel omits sha256 (Issue 175)`() = runBlocking {
        val tempDir = createTempDirectory("apk_integrity_test").toFile()
        val fakeContext = object : ContextWrapper(null) {
            override fun getExternalFilesDir(type: String?): File = tempDir
            override fun getCacheDir(): File = tempDir
        }
        val repo = UpdateRepository(
            context = fakeContext,
            okHttpClient = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build(),
            json = Json { ignoreUnknownKeys = true }
        )

        val validZipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64) { 0x11 }
        val badHtmlBytes = "<html>502 Bad Gateway</html>".toByteArray(StandardCharsets.UTF_8)

        fun startFixedBodyServer(payload: ByteArray): Pair<ServerSocket, Thread> {
            val ss = ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
            val t = Thread {
                try {
                    ss.accept().use { sock ->
                        val out = sock.getOutputStream()
                        val hdr = ("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII)
                        out.write(hdr)
                        out.write(payload)
                        out.flush()
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            return ss to t
        }

        // 1. 非 ZIP/APK 魔数头的伪包体（即使 sha256 为空也必须拦截并清理残留）
        val (s1, t1) = startFixedBodyServer(badHtmlBytes)
        try {
            val res = repo.downloadApk(
                downloadUrl = "http://127.0.0.1:${s1.localPort}/LiuKoushui-bad.apk",
                expectedSha256 = "",
                expectedFileSizeBytes = badHtmlBytes.size.toLong()
            ) { _, _, _ -> }
            assertTrue("非 APK/ZIP 头响应必须失败", res.isFailure)
            assertTrue("失败后不得遗留坏包", UpdateRepository.resolveApkDownloadDir(fakeContext).listFiles().orEmpty().isEmpty())
        } finally {
            s1.close(); t1.join(1_000)
        }

        // 2. ZIP 头合法但实际字节数与期望 fileSize 不符（模拟被截断/短写）
        val (s2, t2) = startFixedBodyServer(validZipBytes)
        try {
            val res = repo.downloadApk(
                downloadUrl = "http://127.0.0.1:${s2.localPort}/LiuKoushui-short.apk",
                expectedSha256 = "",
                expectedFileSizeBytes = 1000L
            ) { _, _, _ -> }
            assertTrue("大小与预期不符时必须失败", res.isFailure)
            assertTrue("失败后不得遗留残片", UpdateRepository.resolveApkDownloadDir(fakeContext).listFiles().orEmpty().isEmpty())
        } finally {
            s2.close(); t2.join(1_000)
        }

        // 3. 备用通道 sha256 为空但 ZIP 头与 fileSize 全部匹配时正常成功
        val (s3, t3) = startFixedBodyServer(validZipBytes)
        try {
            val res = repo.downloadApk(
                downloadUrl = "http://127.0.0.1:${s3.localPort}/LiuKoushui-ok.apk",
                expectedSha256 = "",
                expectedFileSizeBytes = validZipBytes.size.toLong()
            ) { _, _, _ -> }
            assertTrue("ZIP 头与大小匹配时应成功: ${res.exceptionOrNull()}", res.isSuccess)
        } finally {
            s3.close(); t3.join(1_000)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `isSemanticVersionNewer handles demo prerelease suffix and promotion to stable`() {
        assertTrue(UpdateRepository.isSemanticVersionNewer("1.5.0-demo", "1.4.68"))
        assertTrue(UpdateRepository.isSemanticVersionNewer("1.5.0", "1.5.0-demo"))
        assertFalse(UpdateRepository.isSemanticVersionNewer("1.5.0-demo", "1.5.0"))
        assertFalse(UpdateRepository.isSemanticVersionNewer("1.5.0-demo", "1.5.0-demo"))
    }

    @Test
    fun `resolveGitHubFallbackMetadata assigns monotonic versionCode and marks single latest across 7 releases (Issue 105)`() {
        val releases = listOf(
            GitHubReleaseDto(tagName = "v1.5.2", name = "v1.5.2 补丁", body = "fix A", publishedAt = "2026-12-13T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.7", name = "v1.5.7 最新版", body = "fix F", publishedAt = "2026-12-18T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.3", name = "v1.5.3 优化", body = "fix B", publishedAt = "2026-12-14T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.6", name = "v1.5.6 更新", body = "fix E", publishedAt = "2026-12-17T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.4", name = "v1.5.4 修复", body = "fix C", publishedAt = "2026-12-15T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.5", name = "v1.5.5 改进", body = "fix D", publishedAt = "2026-12-16T10:00:00Z"),
            GitHubReleaseDto(tagName = "v1.5.1", name = "v1.5.1 基线", body = "old", publishedAt = "2026-12-12T10:00:00Z")
        )

        val (resolvedCode, history) = UpdateRepository.resolveGitHubFallbackMetadata(
            releases = releases,
            currentVersionName = "1.5.1",
            currentVersionCode = 113
        )
        assertTrue(resolvedCode > 113)

        val info = AppUpdateInfo(
            versionCode = resolvedCode,
            versionName = "1.5.7",
            changelog = "fix F",
            downloadUrl = "https://example.com/app.apk",
            history = history
        )
        val pendingHistory = history.filter { it.versionCode > 113 }
        assertEquals(6, pendingHistory.size)
        assertEquals(
            listOf("1.5.7", "1.5.6", "1.5.5", "1.5.4", "1.5.3", "1.5.2"),
            pendingHistory.map { it.versionName }
        )

        val cumulative = info.getCumulativeChangelog(currentVersionCode = 113)
        assertEquals(1, Regex("""【v[\d.]+ 最新】""").findAll(cumulative).count())
        assertTrue(cumulative.contains("【v1.5.7 最新】"))
        assertTrue(cumulative.contains("【v1.5.2】"))
        assertTrue(cumulative.indexOf("v1.5.7") < cumulative.indexOf("v1.5.6"))
        assertTrue(cumulative.indexOf("v1.5.3") < cumulative.indexOf("v1.5.2"))
    }

    @Test
    fun `resolveGitHubFallbackMetadata formats UTC publishedAt into local timezone date (Issue 104)`() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            val (_, history) = UpdateRepository.resolveGitHubFallbackMetadata(
                releases = listOf(
                    GitHubReleaseDto(
                        tagName = "v1.5.2",
                        name = "v1.5.2",
                        body = "notes",
                        publishedAt = "2026-11-04T17:30:00Z"
                    )
                ),
                currentVersionName = "1.5.1",
                currentVersionCode = 113
            )
            assertEquals("2026-11-05", history.single().publishTime)
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun `resolveDownloadFileName preserves plus sign and literal percent without double decoding (Issue 103)`() {
        assertEquals(
            "C++ 入门指南.pdf",
            DownloadHelper.resolveDownloadFileName("C++ 入门指南.pdf", "https://example.com/files/C++%20入门指南.pdf")
        )
        assertEquals(
            "report+v2.zip",
            DownloadHelper.resolveDownloadFileName("report+v2.zip", "https://example.com/files/report+v2.zip")
        )
        assertEquals(
            "100%_done.txt",
            DownloadHelper.resolveDownloadFileName("100%_done.txt", "https://example.com/files/100%25_done.txt")
        )
    }

    @Test
    fun `UpdateRepository restricts APK downloads to apk_updates subdirectory and rejects external HTTP URLs (#9 #11)`() = runBlocking {
        val tempDir = createTempDirectory("apk_scope_test").toFile()
        val fakeContext = object : ContextWrapper(null) {
            override fun getCacheDir(): File = tempDir
        }
        try {
            val resolvedDir = UpdateRepository.resolveApkDownloadDir(fakeContext)
            assertEquals(UpdateRepository.APK_UPDATES_SUBDIR, resolvedDir.name)
            assertEquals(tempDir.absolutePath, resolvedDir.parentFile?.absolutePath)

            assertTrue(UpdateRepository.isAllowedUpdateEndpointUrl("https://example.com/app/version.json"))
            assertFalse(UpdateRepository.isAllowedUpdateEndpointUrl("http://203.0.113.10/app/version.json"))
            assertFalse(UpdateRepository.isAllowedUpdateEndpointUrl("http://example.com/app/LiuKoushui.apk"))

            val repo = UpdateRepository(fakeContext, OkHttpClient(), Json { ignoreUnknownKeys = true })
            val blockedDownload = repo.downloadApk("http://203.0.113.10/app/LiuKoushui.apk") { _, _, _ -> }
            assertTrue("外部明文 HTTP 下载链接必须被拒绝", blockedDownload.isFailure)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `file_paths xml exposes only explicit subdirectories without root wildcards (#9)`() {
        val candidates = listOf(
            File("src/main/res/xml/file_paths.xml"),
            File("app/src/main/res/xml/file_paths.xml")
        )
        val xmlFile = candidates.firstOrNull { it.exists() }
        assertTrue("file_paths.xml 必须存在", xmlFile != null)
        val xmlContent = xmlFile!!.readText()
        assertFalse("禁止暴露根目录 path=\".\"", xmlContent.contains("""path="."""""))
        assertTrue(xmlContent.contains("""path="exports/""""))
        assertTrue(xmlContent.contains("""path="apk_updates/""""))
        assertTrue(xmlContent.contains("""path="camera_photos/""""))
    }
}
