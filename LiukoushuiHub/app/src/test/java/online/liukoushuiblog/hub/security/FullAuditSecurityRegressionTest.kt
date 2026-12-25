package online.liukoushuiblog.hub.security

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.network.AuthInterceptor
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubAuthResult
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import online.liukoushuiblog.hub.core.security.InMemoryHubVaultStorage
import online.liukoushuiblog.hub.core.security.SoftwareKeystoreCrypto
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullAuditSecurityRegressionTest {

    @Test
    fun friendSessionIsolationPreservesAdminVaultAndFriendQuickUnlock() {
        val storage = InMemoryHubVaultStorage()
        val crypto = SoftwareKeystoreCrypto()
        val vault = HubAccountVault(
            storage = storage,
            keystoreCrypto = crypto,
            nowEpochMsProvider = { 1_700_000_000_000L },
            kdfIterations = 1_000
        )

        val adminTokens = HubServiceTokens(
            vikunjaToken = "tk_admin_111",
            memosToken = "memos_admin_111",
            vanblogToken = "vb_admin_111"
        )
        val created = vault.createAccount("LiuKoushui", "AdminPass123", "AdminPass123", rememberLogin = true)
        assertTrue(created is HubAuthResult.Success)
        assertTrue(vault.updateTokens(adminTokens, ownerAccount = "LiuKoushui"))

        // 朋友登录与改 token：不得污染主账号 vault 或快捷解锁会话
        val friendTokens = HubServiceTokens(
            vikunjaToken = "hubmt_friend1_abc",
            memosToken = "memos_friend_222",
            vanblogToken = "vb_friend_222"
        )
        assertTrue(vault.adoptServerTokens(friendTokens, rememberLogin = true, ownerAccount = "friend1"))
        val friendUpdated = friendTokens.copy(vanblogToken = "vb_friend_updated")
        assertTrue(vault.updateTokens(friendUpdated, ownerAccount = "friend1"))

        // 朋友账号保留 A5b 快捷解锁会话
        assertTrue(vault.hasQuickUnlockSession("friend1"))
        val friendUnlocked = vault.unlockWithKeystoreBiometric("friend1")
        assertTrue(friendUnlocked is HubAuthResult.Success)
        assertEquals("vb_friend_updated", (friendUnlocked as HubAuthResult.Success).tokens.vanblogToken)

        // 朋友登出清会话不影响主账号会话
        vault.lockSession(clearRememberedKeystore = true, account = "friend1")
        assertFalse(vault.hasQuickUnlockSession("friend1"))
        assertTrue(vault.hasQuickUnlockSession("LiuKoushui"))

        // 主账号重新解锁仍为自己的 Token
        val adminUnlocked = vault.unlockWithKeystoreBiometric("LiuKoushui")
        assertTrue(adminUnlocked is HubAuthResult.Success)
        assertEquals("vb_admin_111", (adminUnlocked as HubAuthResult.Success).tokens.vanblogToken)
    }

    @Test
    fun decodeStreamingFragmentDoesNotRecurseInfinitely() {
        val malformedBatch = """{"items": [{"invalid": true}]}"""
        val result = DeepSeekAiRepository.decodeStreamingFragment(malformedBatch)
        assertTrue(result.isEmpty())
    }

    @Test
    fun authInterceptorDoesNotLeakTokensToUntrustedOrigin() {
        val tm = TokenManager()
        tm.applyUnlockedTokens(
            HubServiceTokens(
                vikunjaToken = "tk_secret",
                memosToken = "memos_secret",
                vanblogToken = "vb_secret",
                blogBaseUrl = "https://blog.example.org/",
                vikunjaBaseUrl = "https://todo.example.org/",
                memosBaseUrl = "https://memos.example.org/"
            )
        )
        var capturedRequest: Request? = null
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tm))
            .addInterceptor(Interceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody())
                    .build()
            })
            .build()

        val req = Request.Builder()
            .url("https://evil.example.net/api/v1/other")
            .build()
        client.newCall(req).execute().close()

        assertNull(capturedRequest?.header("Authorization"))
        assertNull(capturedRequest?.header("token"))
    }
}
