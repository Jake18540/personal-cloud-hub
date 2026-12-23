package online.liukoushuiblog.hub.ui.settings

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class SettingsConnectivityTest {

    @Test
    fun `resolveAiPingPrecheck returns neutral precheck when aiKey is blank for external endpoint`() {
        val result = SettingsViewModel.resolveAiPingPrecheck(
            aiBase = "https://api.deepseek.com/v1",
            aiKey = ""
        )
        assertNotNull(result)
        assertEquals(null, result!!.isSuccess)
        assertFalse(result.isChecking)
        assertEquals("未配置 (本地解析)", result.message)
    }

    @Test
    fun `resolveAiPingPrecheck returns null for official ai domain allowing server managed auth ping`() {
        val result = SettingsViewModel.resolveAiPingPrecheck(
            aiBase = "https://ai.example.com/v1",
            aiKey = ""
        )
        assertNull("官方自建端点支持免密鉴权，允许发起 ping", result)
    }

    @Test
    fun `resolveAiPingPrecheck returns neutral precheck when aiBase is blank`() {
        val result = SettingsViewModel.resolveAiPingPrecheck(
            aiBase = "",
            aiKey = "sk-test"
        )
        assertNotNull(result)
        assertEquals(null, result!!.isSuccess)
        assertFalse(result.isChecking)
        assertEquals("未配置接口地址", result.message)
    }

    @Test
    fun `resolveAiPingPrecheck returns null when both base and key are provided`() {
        val result = SettingsViewModel.resolveAiPingPrecheck(
            aiBase = "https://api.deepseek.com/v1",
            aiKey = "sk-user-custom-key"
        )
        assertNull(result)
    }

    @Test
    fun `resolveMemosPingPrecheck returns neutral precheck when memosBase is blank`() {
        val result = SettingsViewModel.resolveMemosPingPrecheck(memosBase = "")
        assertNotNull(result)
        assertEquals(null, result!!.isSuccess)
        assertFalse(result.isChecking)
        assertEquals("未配置 (单机离线)", result.message)
    }

    @Test
    fun `resolveMemosPingPrecheck returns null when memosBase is provided`() {
        val result = SettingsViewModel.resolveMemosPingPrecheck(memosBase = "https://memos.example.com")
        assertNull(result)
    }

    @Test
    fun `formatAuthFailureMessage formats API Key without diary login hint`() {
        val msg = SettingsViewModel.formatAuthFailureMessage(
            tokenName = "API Key",
            url = "https://api.deepseek.com/v1/models",
            cost = 189
        )
        assertEquals("鉴权失败: API Key无效 (401, 189ms)", msg)
        assertFalse("API Key 报错绝对不能提示去日记页登录", msg.contains("日记页"))
    }

    @Test
    fun `formatAuthFailureMessage formats PAT without diary login hint`() {
        val msg = SettingsViewModel.formatAuthFailureMessage(
            tokenName = "PAT",
            url = "https://blog.example.com/api",
            cost = 120
        )
        assertEquals("鉴权失败: PAT失效 (401, 120ms)", msg)
        assertFalse("PAT 报错绝对不能提示去日记页登录", msg.contains("日记页"))
    }

    @Test
    fun `formatAuthFailureMessage formats Vikunja Token without diary login hint`() {
        val msg = SettingsViewModel.formatAuthFailureMessage(
            tokenName = "Token",
            url = "https://todo.example.com/api/v1/tasks",
            cost = 100
        )
        assertEquals("鉴权失败: Token失效 (401, 100ms)", msg)
        assertFalse("Vikunja Token 报错绝对不能提示去日记页登录", msg.contains("日记页"))
    }

    @Test
    fun `formatAuthFailureMessage formats Memos Token with diary login hint`() {
        val msg = SettingsViewModel.formatAuthFailureMessage(
            tokenName = "Token",
            url = "https://memos.example.com/api/v1/memos",
            cost = 150
        )
        assertEquals("鉴权失败: Token失效，请在日记页重新登录 (401, 150ms)", msg)
        assertTrue(msg.contains("日记页"))
    }

    @Test
    fun `token sanitization strips Bearer prefix and trims whitespace`() {
        val rawToken = "  Bearer tk_test_dummy_token_0001   "
        val cleanToken = rawToken.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
        assertEquals("tk_test_dummy_token_0001", cleanToken)
    }

    @Test
    fun `token sanitization handles lowercase bearer prefix`() {
        val rawToken = "bearer tk_12345"
        val cleanToken = rawToken.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
        assertEquals("tk_12345", cleanToken)
    }

    @Test
    fun `resolveMissingApkFeedback clears cached file and prompts redownload (N3)`() {
        val feedback = SettingsViewModel.resolveMissingApkFeedback()
        assertTrue(feedback.clearDownloadedFile)
        assertEquals("安装包已失效，请重新下载", feedback.progressText)
        assertNull(feedback.errorMessage)
    }

    @Test
    fun `resolveInstallLaunchFeedback distinguishes permission missing vs installer failure (N3)`() {
        val launched = SettingsViewModel.resolveInstallLaunchFeedback(installed = true, hasPermission = true)
        assertEquals("已启动系统安装程序", launched.progressText)
        assertNull(launched.errorMessage)

        val needPerm = SettingsViewModel.resolveInstallLaunchFeedback(installed = false, hasPermission = false)
        assertTrue(needPerm.progressText.contains("允许安装未知应用"))
        assertNull(needPerm.errorMessage)

        val failedWithPerm = SettingsViewModel.resolveInstallLaunchFeedback(installed = false, hasPermission = true)
        assertEquals("拉起系统安装程序失败，请重新下载或手动安装", failedWithPerm.progressText)
        assertNotNull(failedWithPerm.errorMessage)
    }

    @Test
    fun `runConcurrentConnectivityProbes runs in parallel and bounds all 4 hanging endpoints to terminal failure (W2)`() = runBlocking {
        val pool = Executors.newCachedThreadPool()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        pool.execute {
            while (running.get() && !server.isClosed) {
                try {
                    val socket = server.accept()
                    pool.execute {
                        try {
                            Thread.sleep(3_000L)
                            socket.close()
                        } catch (_: Exception) {
                        }
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val client = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()

            val haloRef = AtomicReference<ServicePingResult>()
            val vikunjaRef = AtomicReference<ServicePingResult>()
            val memosRef = AtomicReference<ServicePingResult>()
            val aiRef = AtomicReference<ServicePingResult>()

            val start = System.currentTimeMillis()
            SettingsViewModel.runConcurrentConnectivityProbes(
                client = client,
                blogBase = baseUrl,
                haloPat = "pat_test",
                todoBase = baseUrl,
                vikunjaToken = "vk_test",
                memosBase = baseUrl,
                memosToken = "memos_test",
                aiBase = baseUrl,
                aiKey = "ai_test",
                perServiceTimeoutMs = 500L,
                onHalo = { haloRef.set(it) },
                onVikunja = { vikunjaRef.set(it) },
                onMemos = { memosRef.set(it) },
                onAi = { aiRef.set(it) }
            )
            val elapsed = System.currentTimeMillis() - start

            assertTrue("四路并发单点 500ms 超时总耗时应远低于 4 倍串行耗时 (实际=${elapsed}ms)", elapsed < 1_800L)
            listOf(haloRef.get(), vikunjaRef.get(), memosRef.get(), aiRef.get()).forEach { res ->
                assertNotNull(res)
                assertFalse("超时结果不能停留在 isChecking=true", res.isChecking)
                assertEquals(false, res.isSuccess)
            }
        } finally {
            running.set(false)
            server.close()
            pool.shutdownNow()
        }
    }
}
