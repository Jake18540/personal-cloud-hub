package online.liukoushuiblog.hub.ui.notice

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.data.repository.NoticeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NoticeAndDialogRegressionTest {

    private val testJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    @Test
    fun `resolveNoticePresentationType dispatches DIALOG, BOTTOM_SHEET, BANNER and falls back on unknown (W1)`() {
        assertEquals(NoticePresentationType.BANNER, resolveNoticePresentationType("BANNER"))
        assertEquals(NoticePresentationType.BANNER, resolveNoticePresentationType(" banner "))
        assertEquals(NoticePresentationType.BOTTOM_SHEET, resolveNoticePresentationType("BOTTOM_SHEET"))
        assertEquals(NoticePresentationType.BOTTOM_SHEET, resolveNoticePresentationType("bottom_sheet"))
        assertEquals(NoticePresentationType.DIALOG, resolveNoticePresentationType("DIALOG"))
        assertEquals(NoticePresentationType.DIALOG, resolveNoticePresentationType("UNKNOWN_STYLE"))
        assertEquals(NoticePresentationType.DIALOG, resolveNoticePresentationType(null))
    }

    @Test
    fun `fetchNoticeConfigFromUrls falls back to backup URL when primary returns 200 HTML or empty body (N2)`() {
        val backupHits = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val bodyStr = when {
                    url.endsWith("/html-200") -> "<html><body>502 Bad Gateway</body></html>"
                    url.endsWith("/empty-200") -> ""
                    url.endsWith("/backup-valid") -> {
                        backupHits.incrementAndGet()
                        """{"version":1,"notices":[{"id":"notice_backup_1","priority":10,"type":"BANNER","title":"备用源公告","content":"ok"}]}"""
                    }
                    else -> ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val fromHtmlFallback = NoticeRepository.fetchNoticeConfigFromUrls(
            client = client,
            json = testJson,
            urls = listOf("https://primary.test/html-200", "https://backup.test/backup-valid")
        )
        assertNotNull("主源 200 HTML 页面必须回退到备用源", fromHtmlFallback)
        assertEquals("notice_backup_1", fromHtmlFallback!!.notices.single().id)

        val fromEmptyFallback = NoticeRepository.fetchNoticeConfigFromUrls(
            client = client,
            json = testJson,
            urls = listOf("https://primary.test/empty-200", "https://backup.test/backup-valid")
        )
        assertNotNull("主源 200 空响应必须回退到备用源", fromEmptyFallback)
        assertEquals(2, backupHits.get())
    }

    @Test
    fun `fetchNoticeConfigFromUrls accepts valid empty notices list without hitting backup (N2)`() {
        val backupHits = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val bodyStr = if (url.endsWith("/primary-empty-list")) {
                    """{"version":1,"notices":[]}"""
                } else {
                    backupHits.incrementAndGet()
                    """{"version":1,"notices":[{"id":"should_not_use","title":"ignored","content":""}]}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyStr.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val result = NoticeRepository.fetchNoticeConfigFromUrls(
            client = client,
            json = testJson,
            urls = listOf("https://primary.test/primary-empty-list", "https://backup.test/backup")
        )
        assertNotNull(result)
        assertEquals(0, result!!.notices.size)
        assertEquals("合法空公告列表不应触发无意义回退", 0, backupHits.get())
    }

    @Test
    fun `NoticeViewModel does not permanently suppress ONCE_PER_DAY notice on normal DISMISS button click (11-24 W1)`() {
        assertFalse(NoticeViewModel.shouldPersistPermanentDismiss("ONCE_PER_DAY", "DISMISS"))
        assertFalse(NoticeViewModel.shouldPersistPermanentDismiss("ONCE_PER_DAY", "OPEN_URL"))
        assertFalse(NoticeViewModel.shouldPersistPermanentDismiss("ONCE_PER_VERSION", "DISMISS"))
        assertTrue(NoticeViewModel.shouldPersistPermanentDismiss("ONCE_PER_DAY", "DISMISS_PERMANENT"))
        assertTrue(NoticeViewModel.shouldPersistPermanentDismiss("ONCE", "DISMISS"))
    }
}
