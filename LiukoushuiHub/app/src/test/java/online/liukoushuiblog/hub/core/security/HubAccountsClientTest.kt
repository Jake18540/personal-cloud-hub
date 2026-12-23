package online.liukoushuiblog.hub.core.security

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubAccountsClientTest {

    @Test
    fun toServiceTokens_mapsFiveBoundServices() {
        val tokens = HubAccountsClient.toServiceTokens(
            mapOf(
                "vikunja" to "tk_v",
                "memos" to "tk_m",
                "vanblog" to "vb",
                "github" to "ghp_x",
                "ai_gateway" to "sk-x"
            )
        )
        assertEquals("tk_v", tokens.vikunjaToken)
        assertEquals("tk_m", tokens.memosToken)
        assertEquals("vb", tokens.vanblogToken)
        assertEquals("ghp_x", tokens.githubPat)
        assertEquals("sk-x", tokens.aiGatewayKey)
        assertEquals("your-org/obsidian-notes", tokens.githubRepo)
    }

    @Test
    fun loginResponse_decodesServerContract() {
        val json = Json { ignoreUnknownKeys = true }
        val res = json.decodeFromString<HubAccountsLoginResponse>(
            """{"ok":true,"username":"LiuKoushui","tokens":{"vikunja":"tk_v"},"sessionToken":"sess.tok","sessionEpoch":2,"bindingVersion":123}"""
        )
        assertTrue(res.ok)
        assertEquals("LiuKoushui", res.username)
        assertEquals("tk_v", res.tokens["vikunja"])
        assertEquals("sess.tok", res.sessionToken)
        assertEquals(2, res.sessionEpoch)
    }

    @Test
    fun sessionToken_storeRoundTrip() {
        val client = HubAccountsClient(okhttp3.OkHttpClient(), Json { ignoreUnknownKeys = true })
        assertEquals("", client.currentSessionToken())
        client.setSessionToken("tok_abc")
        assertEquals("tok_abc", client.currentSessionToken())
        client.clearSessionToken()
        assertEquals("", client.currentSessionToken())
    }

    @Test
    fun loginResponse_decodesLockoutError() {
        val json = Json { ignoreUnknownKeys = true }
        val res = json.decodeFromString<HubAccountsLoginResponse>(
            """{"ok":false,"error":"locked","lockoutRemainingSeconds":300}"""
        )
        assertFalse(res.ok)
        assertEquals(300, res.lockoutRemainingSeconds)
    }

    @Test
    fun hmacSha256Hex_matchesServerCanonicalJsonSignature() {
        val payload = Json.encodeToString(HubAccountsLoginRequest("a", "b"))
        assertEquals("""{"username":"a","password":"b"}""", payload)
        assertEquals(
            "d774caf7323acb2a3970c995f801f1c5966d002bfd8aec432602292e5f9671b5",
            HubAccountsClient.hmacSha256Hex(payload, "test-secret")
        )
    }

    @Test
    fun applyRequest_serializesPasswordAndResolvesIconUrl() {
        val raw = Json.encodeToString(
            HubApplyAccountRequest("friend_a", "a@b.com", "AppA", "#4F6BFF", "/api/hub-accounts/icons/x.png", "study", "myPw12345")
        )
        assertTrue(raw.contains("\"password\":\"myPw12345\""))
        val item = HubApplicationItem(username = "friend_a", iconPath = "/api/hub-accounts/icons/x.png")
        assertEquals(
            "https://accounts.example.com/api/hub-accounts/icons/x.png",
            item.resolvedIconUrl("https://accounts.example.com")
        )
    }

    @Test
    fun adminApplicationsAndReview_parse200And403Cleanly() = runBlocking {
        var mode = 200
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val (code, mime, body) = when {
                    path.endsWith("/admin/applications") && mode == 200 -> Triple(
                        200,
                        "application/json",
                        """{"ok":true,"applications":[{"username":"friend_a","email":"a@b.com","appName":"AppA","color":"#4F6BFF","status":"pending","submittedAt":1700000000,"hasPassword":true}]}"""
                    )
                    path.endsWith("/admin/applications") -> Triple(403, "text/html", "<html>403 Forbidden</html>")
                    path.endsWith("/admin/review") && mode == 200 -> Triple(
                        200,
                        "application/json",
                        """{"ok":true,"status":"approved","username":"friend_a","subdomain":"friend_a.example.com","initialPassword":null,"userChosenPassword":true}"""
                    )
                    else -> Triple(403, "application/json", """{"ok":false,"error":"forbidden"}""")
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            }
            .build()

        val client = HubAccountsClient(okHttp, Json { ignoreUnknownKeys = true })
        client.setSessionToken("main_tok")

        val listOk = client.listAdminApplications("pending", "https://accounts.example.com")
        assertTrue(listOk.ok)
        assertEquals(200, listOk.httpCode)
        assertEquals(1, listOk.applications.size)
        assertTrue(listOk.applications[0].hasPassword)

        val revOk = client.reviewAdminApplication("a@b.com", "approved", "", "https://accounts.example.com")
        assertTrue(revOk.ok)
        assertEquals(200, revOk.httpCode)
        assertTrue(revOk.userChosenPassword)
        assertNull(revOk.initialPassword)

        mode = 403
        val listDenied = client.listAdminApplications("pending", "https://accounts.example.com")
        assertFalse(listDenied.ok)
        assertEquals(403, listDenied.httpCode)

        val revDenied = client.reviewAdminApplication("a@b.com", "approved", "", "https://accounts.example.com")
        assertFalse(revDenied.ok)
        assertEquals(403, revDenied.httpCode)
    }

    @Test
    fun adminAccounts_parse200AndDeleteCleanly_andSocialApiRemoved() = runBlocking {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    path.endsWith("/admin/accounts") ->
                        """{"ok":true,"accounts":[{"username":"LiuKoushui","accountType":"admin","domain":"example.com"},{"username":"koushui","accountType":"friend","email":"a@163.com","appName":"Koushui","domain":"koushui.example.com","vanblogPort":3101}]}"""
                    path.endsWith("/admin/account/delete") ->
                        """{"ok":true,"username":"koushui","deleted":true}"""
                    else -> """{"ok":false,"error":"not found"}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = HubAccountsClient(okHttp, Json { ignoreUnknownKeys = true })
        client.setSessionToken("main_tok")

        // E17：群聊/私信/联系人客户端方法已删除
        assertFalse(HubAccountsClient::class.members.any { it.name in setOf("listContacts", "openDirectMessage", "listGroups", "createGroup", "postGroupMessage") })

        val adminAccounts = client.listAdminAccounts("https://accounts.example.com")
        assertTrue(adminAccounts.ok)
        assertEquals(2, adminAccounts.accounts.size)
        assertEquals("koushui.example.com", adminAccounts.accounts[1].domain)

        val deleted = client.deleteAdminAccount("koushui", "https://accounts.example.com")
        assertTrue(deleted.ok)
        assertTrue(deleted.deleted)
    }

    @Test
    fun toServiceTokens_usesTenantBlogUrlAndBrandShortcutResolvesAlias() {
        val friendTokens = HubAccountsClient.toServiceTokens(
            tokens = mapOf("vanblog" to "vb_f", "vikunja" to "tk_f"),
            serviceUrls = mapOf("blog" to "https://koushui.example.com/"),
            username = "koushui",
            isFriend = true
        )
        assertEquals("https://koushui.example.com/", friendTokens.blogBaseUrl)

        val friendFallback = HubAccountsClient.toServiceTokens(
            tokens = mapOf("vanblog" to "vb_f"),
            serviceUrls = emptyMap(),
            username = "koushui",
            isFriend = true
        )
        assertEquals("https://koushui.example.com/", friendFallback.blogBaseUrl)

        val mainTokens = HubAccountsClient.toServiceTokens(
            tokens = mapOf("vanblog" to "vb_m"),
            serviceUrls = emptyMap(),
            username = "LiuKoushui",
            isFriend = false
        )
        assertEquals("https://example.com/", mainTokens.blogBaseUrl)

        assertEquals(
            ".LauncherDefault",
            online.liukoushuiblog.hub.core.util.BrandShortcutManager.resolveAliasForBrand("#EF4444", whitelabel = true)
        )
        assertEquals(
            ".LauncherDefault",
            online.liukoushuiblog.hub.core.util.BrandShortcutManager.resolveAliasForBrand("#EF4444", whitelabel = false)
        )
    }

    @Test
    fun clientVersionGateInterceptor_onlyMarksUnauthorizedOn401Not403() {
        val gateState = online.liukoushuiblog.hub.core.network.ClientVersionGateState()
        val health = ServiceHealthRegistry()
        val interceptor = online.liukoushuiblog.hub.core.network.ClientVersionGateInterceptor(gateState, health)

        var nextCode = 403
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(nextCode)
                    .message("Err")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        client.newCall(okhttp3.Request.Builder().url("https://memos.example.com/api/v1/users").build()).execute().close()
        assertFalse(health.hasExpiredToken())

        nextCode = 401
        client.newCall(okhttp3.Request.Builder().url("https://todo.example.com/api/v1/tasks").build()).execute().close()
        assertTrue(health.hasExpiredToken())
        assertEquals(ServiceConnectionState.UNAUTHORIZED_EXPIRED, health.statuses.value[HubServiceKind.VIKUNJA]?.state)
        assertEquals(ServiceConnectionState.UNKNOWN, health.statuses.value[HubServiceKind.MEMOS]?.state)
    }

    @Test
    fun todoLogin_mainModeParsesSharedMainTokenFlag() = runBlocking {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"ok":true,"token":"tk_main_shared","created":false,"groups":[],"shared":true}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()
        val client = HubAccountsClient(okHttp, Json { ignoreUnknownKeys = true })
        val res = client.todoLogin("friend1", "", "main")
        assertTrue(res.ok)
        assertEquals("tk_main_shared", res.token)
        assertTrue(res.shared)
    }

    @Test
    fun todoLogin_postsCredentialsAndParsesNarrowedToken() = runBlocking {
        var seenPath = ""
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                seenPath = req.url.encodedPath
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"ok":true,"token":"tk_narrow_todo","created":true,"groups":["tasks","projects"]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()
        val client = HubAccountsClient(okHttp, Json { ignoreUnknownKeys = true })
        val res = client.todoLogin("friend1", "pw-test", "private")
        assertTrue(res.ok)
        assertEquals("tk_narrow_todo", res.token)
        assertTrue(res.created)
        assertEquals(listOf("tasks", "projects"), res.groups)
        assertEquals("/api/hub-accounts/todo/login", seenPath)
    }
}
