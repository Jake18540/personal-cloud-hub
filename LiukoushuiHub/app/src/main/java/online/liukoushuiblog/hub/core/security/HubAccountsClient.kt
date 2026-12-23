package online.liukoushuiblog.hub.core.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.BrandConfig
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class HubAccountsLoginRequest(val username: String, val password: String)

@Serializable
data class HubEmailCodeRequest(val email: String, val purpose: String = "apply")

@Serializable
data class HubEmailVerifyRequest(val email: String, val code: String, val purpose: String = "apply")

@Serializable
data class HubApplyAccountRequest(
    val username: String,
    val email: String,
    val appName: String,
    val color: String,
    val iconPath: String = "",
    val purpose: String = "",
    val password: String = ""
)

@Serializable
data class HubApplicationItem(
    val username: String = "",
    val email: String = "",
    val appName: String = "",
    val color: String = "",
    val iconPath: String = "",
    val purpose: String = "",
    val status: String = "",
    val submittedAt: Long = 0L,
    val reviewedAt: Long = 0L,
    val reviewNote: String = "",
    val hasPassword: Boolean = false
) {
    fun resolvedIconUrl(baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL): String {
        val clean = iconPath.trim()
        if (clean.isBlank()) return ""
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        return baseUrl.trimEnd('/') + if (clean.startsWith("/")) clean else "/$clean"
    }
}

@Serializable
data class HubAdminApplicationsResponse(
    val ok: Boolean = false,
    val applications: List<HubApplicationItem> = emptyList(),
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubAdminReviewRequest(
    val email: String,
    val decision: String,
    val note: String = ""
)

@Serializable
data class HubAdminReviewResponse(
    val ok: Boolean = false,
    val status: String? = null,
    val username: String? = null,
    val subdomain: String? = null,
    val initialPassword: String? = null,
    val userChosenPassword: Boolean = false,
    /** C10：审批后异步开通任务号（HTTP 202 返回），App 轮询其状态。 */
    val jobId: String = "",
    val queued: Boolean = false,
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubProvisionStep(
    val step: String = "",
    val status: String = "",
    val detail: String = "",
    val updatedAt: Long = 0L
)

@Serializable
data class HubProvisionJob(
    val id: String = "",
    val email: String = "",
    val username: String = "",
    val status: String = "queued",
    val steps: List<HubProvisionStep> = emptyList(),
    val error: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
) {
    fun failedStep(): HubProvisionStep? = steps.lastOrNull { it.status == "failed" }
}

@Serializable
data class HubProvisionJobResponse(
    val ok: Boolean = false,
    val job: HubProvisionJob? = null,
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubAdminAccountItem(
    val username: String = "",
    val accountType: String = "friend",
    val email: String = "",
    val appName: String = "",
    val color: String = "",
    val iconPath: String = "",
    val vanblogPort: Int = 0,
    val domain: String = "",
    val services: List<String> = emptyList(),
    val createdAt: Long = 0L
) {
    fun resolvedIconUrl(baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL): String {
        val clean = iconPath.trim()
        if (clean.isBlank()) return ""
        if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
        return baseUrl.trimEnd('/') + if (clean.startsWith("/")) clean else "/$clean"
    }
}

@Serializable
data class HubAdminAccountsResponse(
    val ok: Boolean = false,
    val accounts: List<HubAdminAccountItem> = emptyList(),
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubDeleteAccountRequest(val username: String)

@Serializable
data class HubDeleteAccountResponse(
    val ok: Boolean = false,
    val username: String = "",
    val deleted: Boolean = false,
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubIconUploadRequest(val email: String, val imageBase64: String)

@Serializable
data class HubIconUploadResponse(val ok: Boolean = false, val iconPath: String = "", val error: String? = null)

@Serializable
data class HubSimpleOkResponse(
    val ok: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val retryAfterSeconds: Int = 0
)

@Serializable
data class HubTodoLoginRequest(val username: String, val password: String, val mode: String = "private")

@Serializable
data class HubTodoLoginResponse(
    val ok: Boolean = false,
    val token: String = "",
    val created: Boolean = false,
    val groups: List<String> = emptyList(),
    /** 主数据库：与主账号共用同一个令牌。 */
    val shared: Boolean = false,
    /** 该待办账号的默认项目 id（私有数据库注册后由服务端 GET /projects 取得）。 */
    val projectId: Long = 0L,
    val error: String? = null
)

@Serializable
data class HubPasswordResetRequestPayload(val username: String)

@Serializable
data class HubPasswordResetConfirmPayload(val username: String, val code: String, val newPassword: String)

@Serializable
data class HubFeaturesResponse(
    val ok: Boolean = false,
    val features: Map<String, Boolean> = emptyMap(),
    val brandConfig: BrandConfig = BrandConfig(),
    val error: String? = null,
    val httpCode: Int = 0
)

@Serializable
data class HubAccountsLoginResponse(
    val ok: Boolean = false,
    val username: String = "",
    val accountType: String = "admin",
    val tokens: Map<String, String> = emptyMap(),
    val serviceUrls: Map<String, String> = emptyMap(),
    val sessionToken: String = "",
    val sessionEpoch: Int = 0,
    /** 2026-12-18：日记自动登录——登录响应携带账号已存的 Memos 个人凭据。 */
    val memosToken: String = "",
    /** 2026-12-18：博客自动登录——登录响应携带账号已存的 VanBlog 凭据。 */
    val vanblogToken: String = "",
    val brandConfig: BrandConfig = BrandConfig(),
    val features: Map<String, Boolean> = emptyMap(),
    val error: String? = null,
    val lockoutRemainingSeconds: Int = 0
)

/**
 * 多账号申请开通规划第一期 · App 侧登录客户端：
 * 统一登录页使用账号密码向 hub-accounts 拉取五服务绑定 token 与会话 Bearer Token，
 * 落本机 Keystore（HubServiceTokens），之后直连各服务；共享/群聊/状态接口统一附带会话 Authorization。
 */
@Singleton
class HubAccountsClient private constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val appContext: Context?,
    @Suppress("UNUSED_PARAMETER") marker: Int
) {
    @Inject
    constructor(
        client: OkHttpClient,
        json: Json,
        @ApplicationContext context: Context
    ) : this(client, json, context.applicationContext ?: context, 1)

    constructor(client: OkHttpClient, json: Json) : this(client, json, null, 0)

    @Volatile
    private var inMemorySessionToken: String = ""

    @Volatile
    internal var sessionCipher: HubKeystoreCrypto = AndroidKeystoreCrypto("hub_accounts_session_v1")

    private fun encodeSessionToken(rawToken: String): String {
        val blob = sessionCipher.encrypt(rawToken.toByteArray(Charsets.UTF_8))
        return "enc:v1:${blob.ivBase64}:${blob.ciphertextBase64}"
    }

    private fun decodeSessionToken(stored: String): String? {
        if (!stored.startsWith("enc:v1:")) return null
        val parts = stored.removePrefix("enc:v1:").split(":", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return runCatching {
            String(sessionCipher.decrypt(KeystoreSessionBlob(parts[0], parts[1])), Charsets.UTF_8).trim()
        }.getOrNull()
    }

    fun currentSessionToken(): String {
        val mem = inMemorySessionToken.trim()
        if (mem.isNotBlank()) return mem
        val ctx = appContext ?: return ""
        val prefs = ctx.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
        val key = sessionPrefKey(HubAccountScope.currentAccount())
        val raw = prefs.getString(key, "")?.trim().orEmpty()
        if (raw.isBlank()) return ""
        if (raw.startsWith("enc:v1:")) {
            val dec = decodeSessionToken(raw).orEmpty()
            if (dec.isNotBlank()) inMemorySessionToken = dec
            return dec
        }
        // #127：一次性自动迁移历史明文 session token 至 Keystore AES-GCM 密文
        runCatching {
            prefs.edit().putString(key, encodeSessionToken(raw)).commit()
        }
        inMemorySessionToken = raw
        return raw
    }

    fun setSessionToken(token: String, account: String = HubAccountScope.currentAccount()) {
        val clean = token.trim()
        inMemorySessionToken = clean
        val ctx = appContext ?: return
        val key = sessionPrefKey(account)
        val encoded = if (clean.isBlank()) {
            ""
        } else {
            runCatching { encodeSessionToken(clean) }.getOrNull() ?: return
        }
        ctx.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit().putString(key, encoded).commit()
    }

    fun clearSessionToken(account: String = HubAccountScope.currentAccount()) {
        inMemorySessionToken = ""
        val ctx = appContext ?: return
        val key = sessionPrefKey(account)
        ctx.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit().remove(key).commit()
    }

    private fun sessionPrefKey(account: String): String = "session_${HubAccountScope.normalizeAccountId(account)}"

    suspend fun login(
        username: String,
        password: String,
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubAccountsLoginResponse = withContext(Dispatchers.IO) {
        try {
            val payload = json.encodeToString(HubAccountsLoginRequest(username, password))
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/login")
                .post(payload.toRequestBody("application/json".toMediaType()))
            if (AppConfig.HUB_ACCOUNTS_SIGNING_SECRET.isNotBlank()) {
                builder.header("X-Hub-Signature", hmacSha256Hex(payload, AppConfig.HUB_ACCOUNTS_SIGNING_SECRET))
            }
            val request = builder.build()
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext HubAccountsLoginResponse(ok = false, error = "HTTP ${resp.code}")
                }
                val parsed = json.decodeFromString<HubAccountsLoginResponse>(text)
                if (parsed.ok && parsed.sessionToken.isNotBlank()) {
                    setSessionToken(parsed.sessionToken, parsed.username.ifBlank { username })
                }
                parsed
            }
        } catch (t: Throwable) {
            HubAccountsLoginResponse(ok = false, error = t.message ?: t.javaClass.simpleName)
        }
    }

    private suspend fun postSigned(path: String, payload: String, withAuth: Boolean = true): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL.trimEnd('/') + path)
            .post(payload.toRequestBody("application/json".toMediaType()))
        if (AppConfig.HUB_ACCOUNTS_SIGNING_SECRET.isNotBlank()) {
            builder.header("X-Hub-Signature", hmacSha256Hex(payload, AppConfig.HUB_ACCOUNTS_SIGNING_SECRET))
        }
        if (withAuth) {
            val tok = currentSessionToken()
            if (tok.isNotBlank()) {
                builder.header("Authorization", "Bearer $tok")
            }
        }
        client.newCall(builder.build()).execute().use { it.body?.string().orEmpty() }
    }

    suspend fun requestApplyEmailCode(email: String): HubSimpleOkResponse =
        runCatching {
            json.decodeFromString<HubSimpleOkResponse>(
                postSigned("/api/hub-accounts/email/request", json.encodeToString(HubEmailCodeRequest(email.trim(), "apply")), withAuth = false)
            )
        }.getOrDefault(HubSimpleOkResponse(error = "network"))

    suspend fun verifyApplyEmailCode(email: String, code: String): HubSimpleOkResponse =
        runCatching {
            json.decodeFromString<HubSimpleOkResponse>(
                postSigned("/api/hub-accounts/email/verify", json.encodeToString(HubEmailVerifyRequest(email.trim(), code.trim(), "apply")), withAuth = false)
            )
        }.getOrDefault(HubSimpleOkResponse(error = "network"))

    suspend fun uploadApplyIcon(email: String, pngBytes: ByteArray): HubIconUploadResponse =
        runCatching {
            val b64 = Base64.getEncoder().encodeToString(pngBytes)
            json.decodeFromString<HubIconUploadResponse>(
                postSigned(
                    "/api/hub-accounts/icon/upload",
                    json.encodeToString(HubIconUploadRequest(email.trim(), b64)),
                    withAuth = false
                )
            )
        }.getOrDefault(HubIconUploadResponse(error = "network"))

    suspend fun submitApplication(
        username: String,
        email: String,
        appName: String,
        color: String,
        purpose: String,
        iconPath: String = "",
        password: String = ""
    ): HubSimpleOkResponse =
        runCatching {
            json.decodeFromString<HubSimpleOkResponse>(
                postSigned(
                    "/api/hub-accounts/apply",
                    json.encodeToString(HubApplyAccountRequest(username.trim(), email.trim(), appName.trim(), color.trim(), iconPath.trim(), purpose.trim(), password)),
                    withAuth = false
                )
            )
        }.getOrDefault(HubSimpleOkResponse(error = "network"))

    suspend fun listAdminApplications(
        status: String = "pending",
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubAdminApplicationsResponse = withContext(Dispatchers.IO) {
        try {
            val q = if (status.isBlank()) "" else "?status=${java.net.URLEncoder.encode(status.trim(), "UTF-8")}"
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/admin/applications$q")
                .get()
            val tok = currentSessionToken()
            if (tok.isNotBlank()) builder.header("Authorization", "Bearer $tok")
            client.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { json.decodeFromString<HubAdminApplicationsResponse>(text).error }.getOrNull()
                    return@withContext HubAdminApplicationsResponse(ok = false, error = err ?: "HTTP ${resp.code}", httpCode = resp.code)
                }
                json.decodeFromString<HubAdminApplicationsResponse>(text).copy(httpCode = resp.code)
            }
        } catch (t: Throwable) {
            HubAdminApplicationsResponse(ok = false, error = t.message ?: "network")
        }
    }

    private val provisioningClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    suspend fun reviewAdminApplication(
        email: String,
        decision: String,
        note: String = "",
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubAdminReviewResponse = withContext(Dispatchers.IO) {
        try {
            val payload = json.encodeToString(HubAdminReviewRequest(email.trim(), decision.trim(), note.trim()))
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/admin/review")
                .post(payload.toRequestBody("application/json".toMediaType()))
            if (AppConfig.HUB_ACCOUNTS_SIGNING_SECRET.isNotBlank()) {
                builder.header("X-Hub-Signature", hmacSha256Hex(payload, AppConfig.HUB_ACCOUNTS_SIGNING_SECRET))
            }
            val tok = currentSessionToken()
            if (tok.isNotBlank()) builder.header("Authorization", "Bearer $tok")
            provisioningClient.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<HubAdminReviewResponse>(text) }.getOrNull()
                if (parsed != null) return@withContext parsed.copy(httpCode = resp.code)
                HubAdminReviewResponse(ok = false, error = "HTTP ${resp.code}", httpCode = resp.code)
            }
        } catch (t: Throwable) {
            HubAdminReviewResponse(ok = false, error = t.message ?: "network")
        }
    }

    /** C10：轮询审批开通任务状态（queued / running / succeeded / failed + 每步进度）。 */
    suspend fun fetchProvisionJob(
        jobId: String,
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubProvisionJobResponse = withContext(Dispatchers.IO) {
        try {
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/admin/provision/job?jobId=" + java.net.URLEncoder.encode(jobId, "UTF-8"))
                .get()
            val tok = currentSessionToken()
            if (tok.isNotBlank()) builder.header("Authorization", "Bearer $tok")
            provisioningClient.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<HubProvisionJobResponse>(text) }.getOrNull()
                if (parsed != null) return@withContext parsed.copy(httpCode = resp.code)
                HubProvisionJobResponse(ok = false, error = "HTTP ${resp.code}", httpCode = resp.code)
            }
        } catch (t: Throwable) {
            HubProvisionJobResponse(ok = false, error = t.message ?: "network")
        }
    }

    suspend fun listAdminAccounts(
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubAdminAccountsResponse = withContext(Dispatchers.IO) {
        try {
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/admin/accounts")
                .get()
            val tok = currentSessionToken()
            if (tok.isNotBlank()) builder.header("Authorization", "Bearer $tok")
            client.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { json.decodeFromString<HubAdminAccountsResponse>(text).error }.getOrNull()
                    return@withContext HubAdminAccountsResponse(ok = false, error = err ?: "HTTP ${resp.code}", httpCode = resp.code)
                }
                json.decodeFromString<HubAdminAccountsResponse>(text).copy(httpCode = resp.code)
            }
        } catch (t: Throwable) {
            HubAdminAccountsResponse(ok = false, error = t.message ?: "network")
        }
    }

    /**
     * B6：待办板块内登录。账号密码发 hub-accounts，由服务端向待办服务登录取 JWT
     * 并签发仅含待办相关权限组的 tk_，App 存本地安全存储。
     */
    suspend fun todoLogin(
        username: String,
        password: String,
        mode: String = "private"
    ): HubTodoLoginResponse = runCatching {
        json.decodeFromString<HubTodoLoginResponse>(
            postSigned(
                "/api/hub-accounts/todo/login",
                json.encodeToString(HubTodoLoginRequest(username.trim(), password, mode))
            )
        )
    }.getOrDefault(HubTodoLoginResponse(error = "network"))

    suspend fun deleteAdminAccount(
        username: String,
        baseUrl: String = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): HubDeleteAccountResponse = withContext(Dispatchers.IO) {
        try {
            val payload = json.encodeToString(HubDeleteAccountRequest(username.trim()))
            val builder = Request.Builder()
                .url(baseUrl.trimEnd('/') + "/api/hub-accounts/admin/account/delete")
                .post(payload.toRequestBody("application/json".toMediaType()))
            if (AppConfig.HUB_ACCOUNTS_SIGNING_SECRET.isNotBlank()) {
                builder.header("X-Hub-Signature", hmacSha256Hex(payload, AppConfig.HUB_ACCOUNTS_SIGNING_SECRET))
            }
            val tok = currentSessionToken()
            if (tok.isNotBlank()) builder.header("Authorization", "Bearer $tok")
            provisioningClient.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<HubDeleteAccountResponse>(text) }.getOrNull()
                if (parsed != null) return@withContext parsed.copy(httpCode = resp.code)
                HubDeleteAccountResponse(ok = false, error = "HTTP ${resp.code}", httpCode = resp.code)
            }
        } catch (t: Throwable) {
            HubDeleteAccountResponse(ok = false, error = t.message ?: "network")
        }
    }

    suspend fun requestServerPasswordReset(username: String): HubSimpleOkResponse =
        runCatching {
            json.decodeFromString<HubSimpleOkResponse>(
                postSigned(
                    "/api/hub-accounts/password/reset/request",
                    json.encodeToString(HubPasswordResetRequestPayload(username.trim())),
                    withAuth = false
                )
            )
        }.getOrDefault(HubSimpleOkResponse(error = "network"))

    suspend fun confirmServerPasswordReset(username: String, code: String, newPassword: String): HubSimpleOkResponse =
        runCatching {
            json.decodeFromString<HubSimpleOkResponse>(
                postSigned(
                    "/api/hub-accounts/password/reset",
                    json.encodeToString(HubPasswordResetConfirmPayload(username.trim(), code.trim(), newPassword)),
                    withAuth = false
                )
            )
        }.getOrDefault(HubSimpleOkResponse(error = "network"))

    suspend fun fetchFeatures(): HubFeaturesResponse = withContext(Dispatchers.IO) {
        runCatching {
            val url = AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL.trimEnd('/') + "/api/hub-accounts/features"
            val builder = Request.Builder().url(url).get()
            val tok = currentSessionToken()
            if (tok.isNotBlank()) {
                builder.header("Authorization", "Bearer $tok")
            }
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use HubFeaturesResponse(ok = false, error = "HTTP ${resp.code}", httpCode = resp.code)
                json.decodeFromString<HubFeaturesResponse>(resp.body?.string().orEmpty()).copy(httpCode = resp.code)
            }
        }.getOrDefault(HubFeaturesResponse(error = "network"))
    }

    companion object {
        private const val SESSION_PREFS = "hub_accounts_session"

        internal fun hmacSha256Hex(payload: String, secret: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        fun toServiceTokens(
            tokens: Map<String, String>,
            serviceUrls: Map<String, String> = emptyMap(),
            username: String = "",
            isFriend: Boolean = false
        ): HubServiceTokens {
            val cleanUser = username.trim()
            val resolvedBlogUrl = serviceUrls["blog"]?.trim()?.takeIf { it.isNotBlank() }
                ?: if (isFriend && cleanUser.isNotBlank() && cleanUser != HubAccountScope.MAIN_ACCOUNT) {
                    "https://$cleanUser.example.com/"
                } else {
                    AppConfig.DEFAULT_BLOG_BASE_URL
                }
            return HubServiceTokens(
                vikunjaToken = tokens["vikunja"].orEmpty(),
                memosToken = tokens["memos"].orEmpty(),
                vanblogToken = tokens["vanblog"].orEmpty(),
                githubPat = tokens["github"].orEmpty(),
                aiGatewayKey = tokens["ai_gateway"].orEmpty(),
                blogBaseUrl = resolvedBlogUrl,
                githubRepo = AppConfig.DEFAULT_GITHUB_REPO
            )
        }
    }
}
