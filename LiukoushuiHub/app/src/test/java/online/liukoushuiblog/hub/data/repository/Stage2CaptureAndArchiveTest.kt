package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.util.WebClipContent
import online.liukoushuiblog.hub.core.util.WebClipHelper
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoice
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoiceMessage
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.widget.QuickCaptureAction
import online.liukoushuiblog.hub.widget.QuickCaptureGlanceWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class Stage2CaptureAndArchiveTest {

    @Test
    fun `WebClipHelper extracts URL and strips scripts styles and entities cleanly`() {
        val shareText = "推荐看看这篇教程 https://example.com/posts/kotlin-flow?ref=share，很有启发！"
        val url = WebClipHelper.extractFirstHttpUrl(shareText)
        assertEquals("https://example.com/posts/kotlin-flow?ref=share", url)
        assertNull(WebClipHelper.extractFirstHttpUrl("这是一条纯文字分享"))

        val html = """
            <html>
              <head><title>Kotlin &amp; Compose Guide</title><script>var secret=1;</script></head>
              <body>
                <style>.hidden{display:none;}</style>
                <h1>Kotlin 协程实践</h1>
                <p>使用 StateFlow &nbsp;管理 UI 状态 &lt;最佳实践&gt;。</p>
              </body>
            </html>
        """.trimIndent()
        val (title, body) = WebClipHelper.extractReadablePageContent(html)
        assertEquals("Kotlin & Compose Guide", title)
        assertTrue(body.contains("Kotlin 协程实践"))
        assertTrue(body.contains("<最佳实践>"))
        assertFalse(body.contains("var secret"))
        assertFalse(body.contains("display:none"))
    }

    @Test
    fun `summarizeWebClipForMemo degrades cleanly when page fetch fails and uses AI when available`() = runTest {
        val fakeTokenManager = object : TokenManager() {
            override fun getCachedAiBaseUrl(): String = AppConfig.DEFAULT_AI_BASE_URL
            override fun getCachedDeepSeekApiKey(): String = "sk-test-ai-key"
            override fun getCachedDeepSeekModel(): String = AppConfig.DEFAULT_AI_MODEL
        }
        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    return DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    content = "📌 **核心摘要**\n\n- 要点一\n- 要点二\n\n🔗 https://example.com/a\n#剪藏"
                                )
                            )
                        )
                    )
                }
            },
            tokenManager = fakeTokenManager,
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val clipRes = aiRepo.summarizeWebClipForMemo(
            url = "https://example.com/a",
            clipContent = WebClipContent("https://example.com/a", "示例文章", "正文内容"),
            originalShareText = "https://example.com/a"
        ).getOrThrow()
        assertTrue(clipRes.contains("核心摘要"))

        val offlineFallback = aiRepo.summarizeWebClipForMemo(
            url = "https://example.com/a",
            clipContent = null,
            originalShareText = ""
        ).getOrThrow()
        assertTrue(offlineFallback.contains("https://example.com/a"))
        assertTrue(offlineFallback.contains("#剪藏"))
    }

    @Test
    fun `QuickCaptureGlanceWidget parses VOICE_TODO route accurately`() {
        assertEquals(
            QuickCaptureAction.VOICE_TODO,
            QuickCaptureGlanceWidget.resolveQuickCaptureAction("voice_todo", null)
        )
        assertEquals(
            QuickCaptureAction.VOICE_TODO,
            QuickCaptureGlanceWidget.resolveQuickCaptureAction(null, "liukoushuihub://quick/voice_todo")
        )
    }

    @Test
    fun `MemosArchiveExporter filters by year and tag and packs Markdown plus deduplicated assets`() = runTest {
        val memo1 = MemoDto(
            name = "memos/101",
            content = "今日学习协程 <!--sync:abc-123--> #学习",
            visibility = "PRIVATE",
            createTime = "2026-12-13T08:30:00Z",
            tags = listOf("学习"),
            creatorName = "Liukoushui",
            attachments = listOf(
                MemoAttachmentDto(name = "attachments/1", filename = "photo.jpg", type = "image/jpeg"),
                MemoAttachmentDto(name = "attachments/missing", filename = "missing.jpg", type = "image/jpeg")
            )
        )
        val memo2 = MemoDto(
            name = "memos/102",
            content = "第二篇配图同名测试 #学习",
            visibility = "PUBLIC",
            createTime = "2026-12-12T10:00:00Z",
            tags = listOf("学习"),
            attachments = listOf(
                MemoAttachmentDto(name = "attachments/2", filename = "photo.jpg", type = "image/jpeg")
            )
        )
        val memoOld = MemoDto(
            name = "memos/99",
            content = "去年的日常 #生活",
            visibility = "PRIVATE",
            createTime = "2025-05-01T10:00:00Z",
            tags = listOf("生活")
        )

        val allMemos = listOf(memo1, memo2, memoOld)
        assertEquals(listOf(2026, 2025), MemosArchiveExporter.extractAvailableYears(allMemos))

        val baos = ByteArrayOutputStream()
        val exportResult = MemosArchiveExporter.exportMemosZip(
            memos = allMemos,
            filter = MemoArchiveFilter(year = 2026, tag = "学习"),
            memosBaseUrl = "https://memos.example.com",
            authToken = null,
            outputStream = baos,
            imageLoader = { url, _ ->
                if (url.contains("missing")) null else "FAKE_JPEG_$url".toByteArray()
            }
        )

        assertEquals(2, exportResult.exportedMemoCount)
        assertEquals(2, exportResult.exportedAssetCount)
        assertEquals(1, exportResult.skippedAssetCount)

        val entries = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries[entry.name] = String(zis.readBytes(), Charsets.UTF_8)
                zis.closeEntry()
            }
        }

        assertNotNull(entries["INDEX.md"])
        assertTrue(entries["INDEX.md"]!!.contains("收录日记：2 篇"))
        assertTrue(entries.keys.any { it.startsWith("memos/2026-12/") && it.endsWith("_101.md") })
        assertTrue(entries.keys.any { it.startsWith("memos/2026-12/") && it.endsWith("_102.md") })
        assertFalse(entries.keys.any { it.contains("_99.md") })
        assertTrue(entries.containsKey("assets/photo.jpg"))
        assertTrue(entries.containsKey("assets/photo_2.jpg"))

        val md101 = entries.entries.first { it.key.endsWith("_101.md") }.value
        assertFalse("归档 Markdown 必须剥离 sync 标记", md101.contains("<!--sync:"))
        assertTrue(md101.contains("![photo.jpg](../../assets/photo.jpg)"))
    }
}
