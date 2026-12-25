package online.liukoushuiblog.hub.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubAuthEvent
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "hub_settings")

@Singleton
open class TokenManager private constructor(
    private val context: Context?,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean,
    private val vault: HubAccountVault? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        vault: HubAccountVault
    ) : this(context, false, vault)

    constructor() : this(null, true, null)

    companion object {
        @Volatile
        var instance: TokenManager? = null
            private set

        private val KEY_MEMOS_TOKEN = stringPreferencesKey("memos_token")
        private val KEY_MEMOS_USERNAME = stringPreferencesKey("memos_username")
        private val KEY_MEMOS_USER_ID = stringPreferencesKey("memos_user_id")
        private val KEY_MEMOS_USER_ROLE = stringPreferencesKey("memos_user_role")
        private val KEY_CLIENT_ID = stringPreferencesKey("client_id")
        private val KEY_FEEDBACK_BASE_URL = stringPreferencesKey("feedback_base_url")

        private fun scopedKey(base: String): Preferences.Key<String> {
            val acc = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                .trim()
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
            return if (acc.isBlank() || acc == online.liukoushuiblog.hub.core.security.HubAccountVault.HUB_ADMIN_USERNAME) {
                stringPreferencesKey(base)
            } else {
                stringPreferencesKey("${base}__${acc}")
            }
        }

        private fun cleanBearerToken(raw: String?): String =
            raw?.ifBlank { null }?.trim()?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim().orEmpty()

        fun resolveEffectiveApiKey(stored: String?): String {
            if (stored.isNullOrBlank() || stored.startsWith("sk-0e357")) {
                return AppConfig.DEFAULT_AI_API_KEY
            }
            return stored.trim()
        }

        fun resolveEffectiveModel(stored: String?): String {
            if (stored.isNullOrBlank() ||
                stored == "deepseek-flash" ||
                stored == "deepseek-chat" ||
                stored == "deepseek-coder" ||
                stored == "deepseek-reasoner"
            ) {
                return AppConfig.DEFAULT_AI_MODEL
            }
            return stored.trim()
        }

        fun resolveEffectiveAiUrl(stored: String?): String {
            if (stored.isNullOrBlank() ||
                stored.contains("legacy.example.com") ||
                stored.contains("203.0.113.10") ||
                stored.contains("api.deepseek.com") ||
                stored.contains("ai.example.com")
            ) {
                return AppConfig.DEFAULT_AI_BASE_URL
            }
            return sanitizeBaseUrl(stored, AppConfig.DEFAULT_AI_BASE_URL)
        }

        data class EffectiveAiConfig(
            val baseUrl: String,
            val model: String,
            val apiKey: String,
            val needsPersist: Boolean,
            val migratedBaseUrl: String?,
            val migratedModel: String?,
            val shouldClearKey: Boolean
        )

        fun resolveAiMigration(
            @Suppress("UNUSED_PARAMETER") isMigrated: Boolean = false,
            rawUrl: String?,
            rawModel: String?,
            rawApiKey: String?
        ): EffectiveAiConfig {
            val effectiveUrl = resolveEffectiveAiUrl(rawUrl)
            val effectiveModel = resolveEffectiveModel(rawModel)
            val effectiveApiKey = resolveEffectiveApiKey(rawApiKey)

            val needsPersist = (rawUrl != effectiveUrl) ||
                (rawModel != effectiveModel) ||
                (rawApiKey != effectiveApiKey)

            return EffectiveAiConfig(
                baseUrl = effectiveUrl,
                model = effectiveModel,
                apiKey = effectiveApiKey,
                needsPersist = needsPersist,
                migratedBaseUrl = if (rawUrl != effectiveUrl) effectiveUrl else null,
                migratedModel = if (rawModel != effectiveModel) effectiveModel else null,
                shouldClearKey = false
            )
        }

        /**
         * 严格清洗与校验 Base URL：必须为包含有效主机的完整 http(s):// 地址且以 / 结尾，杜绝空白或 "/" 引发冷启动崩溃
         */
        fun sanitizeBaseUrl(raw: String?, default: String): String {
            if (raw.isNullOrBlank()) return default
            val trimmed = raw.trim()
            if (trimmed == "/" || (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) {
                return default
            }
            val formatted = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
            val httpUrl = formatted.toHttpUrlOrNull() ?: return default
            if (httpUrl.host.isBlank()) return default
            // 问题114：与 AndroidManifest usesCleartextTraffic=false 对齐，非本机 http 一律拒绝回落默认值
            if (httpUrl.scheme == "http" && httpUrl.host !in setOf("127.0.0.1", "localhost", "::1")) return default
            return formatted
        }
    }

    // 所有敏感凭据默认空值，仅在 Hub 主账号解锁后由安全保险库注入内存，禁止任何内置硬编码凭据
    @Volatile private var cachedHaloPat: String = ""
    @Volatile private var cachedVikunjaToken: String = ""
    @Volatile private var cachedVanBlogToken: String = ""
    @Volatile private var cachedGithubPat: String = ""
    @Volatile private var cachedMemosToken: String = ""
    @Volatile private var cachedMemosUsername: String? = null
    @Volatile private var cachedMemosUserId: String? = null
    @Volatile private var cachedMemosUserRole: String = "USER"
    @Volatile private var cachedBlogBaseUrl: String = AppConfig.DEFAULT_BLOG_BASE_URL
    @Volatile private var cachedTodoBaseUrl: String = AppConfig.DEFAULT_TODO_BASE_URL
    @Volatile private var cachedMemosBaseUrl: String = AppConfig.DEFAULT_MEMOS_BASE_URL
    @Volatile private var cachedAiBaseUrl: String = AppConfig.DEFAULT_AI_BASE_URL
    @Volatile private var cachedDeepSeekApiKey: String = ""
    @Volatile private var cachedDeepSeekModel: String = AppConfig.DEFAULT_AI_MODEL
    @Volatile private var cachedNoticeAdminToken: String = ""
    @Volatile private var cachedGithubRepo: String = ""
    @Volatile private var cachedTodoProjectId: Long = 0L
    @Volatile private var cachedClientId: String = ""
    @Volatile private var cachedFeedbackBaseUrl: String = AppConfig.DEFAULT_FEEDBACK_BASE_URL
    private val initialLoadComplete = CompletableDeferred<Unit>()
    private val clientIdMutex = Mutex()

    private val _haloPatState = MutableStateFlow("")
    private val _vikunjaTokenState = MutableStateFlow("")
    private val _vanBlogTokenState = MutableStateFlow("")
    private val _githubPatState = MutableStateFlow("")
    private val _deepSeekApiKeyState = MutableStateFlow("")
    private val _noticeAdminTokenState = MutableStateFlow("")
    private val _blogBaseUrlState = MutableStateFlow(AppConfig.DEFAULT_BLOG_BASE_URL)
    private val _todoBaseUrlState = MutableStateFlow(AppConfig.DEFAULT_TODO_BASE_URL)
    private val _memosBaseUrlState = MutableStateFlow(AppConfig.DEFAULT_MEMOS_BASE_URL)
    private val _aiBaseUrlState = MutableStateFlow(AppConfig.DEFAULT_AI_BASE_URL)
    private val _feedbackBaseUrlState = MutableStateFlow(AppConfig.DEFAULT_FEEDBACK_BASE_URL)
    private val _deepSeekModelState = MutableStateFlow(AppConfig.DEFAULT_AI_MODEL)
    private val _memosTokenOverrideState = MutableStateFlow("")
    private val _authEvents = MutableSharedFlow<HubAuthEvent>(extraBufferCapacity = 4)
    val authEvents: SharedFlow<HubAuthEvent> = _authEvents.asSharedFlow()

    init {
        instance = this
        vault?.getUnlockedTokensOrNull()?.let { applyUnlockedTokens(it) }
        val ctx = context
        if (ctx != null) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    ctx.dataStore.data.collect { prefs ->
                        val dsMemosToken = cleanBearerToken(prefs[KEY_MEMOS_TOKEN])
                        val unlocked = vault?.getUnlockedTokensOrNull()
                        if (dsMemosToken.isNotBlank() && unlocked != null &&
                            online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount(
                                online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                            )
                        ) {
                            // 迁移历史明文 DataStore memosToken 进入加密 Vault 并立即清除明文键（仅主账号）
                            if (cachedMemosToken.isBlank()) {
                                cachedMemosToken = dsMemosToken
                                _memosTokenOverrideState.value = dsMemosToken
                                vault.updateTokens(
                                    unlocked.copy(memosToken = dsMemosToken),
                                    ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountVault.HUB_ADMIN_USERNAME
                                )
                            }
                            runCatching { ctx.dataStore.edit { it.remove(KEY_MEMOS_TOKEN) } }
                        }
                        cachedMemosUsername = prefs[scopedKey("memos_username")]?.ifBlank { null }
                        cachedMemosUserId = prefs[scopedKey("memos_user_id")]?.ifBlank { null }
                        cachedMemosUserRole = prefs[scopedKey("memos_user_role")]?.ifBlank { null } ?: "USER"
                        cachedClientId = prefs[KEY_CLIENT_ID]?.ifBlank { null }.orEmpty()
                        prefs[KEY_FEEDBACK_BASE_URL]?.ifBlank { null }?.let {
                            cachedFeedbackBaseUrl = sanitizeBaseUrl(it, AppConfig.DEFAULT_FEEDBACK_BASE_URL)
                            _feedbackBaseUrlState.value = cachedFeedbackBaseUrl
                        }
                        if (!initialLoadComplete.isCompleted) {
                            initialLoadComplete.complete(Unit)
                        }
                    }
                } finally {
                    if (!initialLoadComplete.isCompleted) {
                        initialLoadComplete.complete(Unit)
                    }
                }
            }
        } else {
            initialLoadComplete.complete(Unit)
        }
    }

    private val dataStoreFlow: Flow<Preferences> = context?.dataStore?.data ?: kotlinx.coroutines.flow.emptyFlow()

    val haloPatFlow: Flow<String> = _haloPatState.asStateFlow()
    val vikunjaTokenFlow: Flow<String> = _vikunjaTokenState.asStateFlow()
    val vanBlogTokenFlow: Flow<String> = _vanBlogTokenState.asStateFlow()
    val githubPatFlow: Flow<String> = _githubPatState.asStateFlow()
    val blogBaseUrlFlow: Flow<String> = _blogBaseUrlState.asStateFlow()
    val todoBaseUrlFlow: Flow<String> = _todoBaseUrlState.asStateFlow()
    val memosBaseUrlFlow: Flow<String> = _memosBaseUrlState.asStateFlow()
    val aiBaseUrlFlow: Flow<String> = _aiBaseUrlState.asStateFlow()
    val deepSeekApiKeyFlow: Flow<String> = _deepSeekApiKeyState.asStateFlow()
    val deepSeekModelFlow: Flow<String> = _deepSeekModelState.asStateFlow()
    val noticeAdminTokenFlow: Flow<String> = _noticeAdminTokenState.asStateFlow()
    val feedbackBaseUrl: Flow<String> = _feedbackBaseUrlState.asStateFlow()

    val memosTokenFlow: Flow<String> = _memosTokenOverrideState.asStateFlow()
    val memosUsernameFlow: Flow<String?> = dataStoreFlow.map {
        it[scopedKey("memos_username")]?.ifBlank { null }
    }
    val memosUserIdFlow: Flow<String?> = dataStoreFlow.map {
        it[scopedKey("memos_user_id")]?.ifBlank { null }
    }
    val memosUserRoleFlow: Flow<String> = dataStoreFlow.map {
        it[scopedKey("memos_user_role")]?.ifBlank { null } ?: "USER"
    }
    val isMemosLoggedInFlow: Flow<Boolean> = _memosTokenOverrideState.map { it.isNotBlank() }

    /**
     * 解锁 Hub 主账号后，将解密后的五服务独立 Token 注入内存缓存。
     */
    fun applyUnlockedTokens(tokens: HubServiceTokens) {
        val cleanVikunja = cleanBearerToken(tokens.vikunjaToken)
        val cleanMemos = cleanBearerToken(tokens.memosToken)
        val cleanVanblog = cleanBearerToken(tokens.vanblogToken)
        val cleanGithub = cleanBearerToken(tokens.githubPat)
        val cleanAi = cleanBearerToken(tokens.aiGatewayKey)
        val cleanHalo = cleanBearerToken(tokens.haloPat)
        val cleanNotice = tokens.noticeAdminToken.trim()

        val cleanBlogUrl = sanitizeBaseUrl(tokens.blogBaseUrl, AppConfig.DEFAULT_BLOG_BASE_URL)
        val cleanTodoUrl = sanitizeBaseUrl(tokens.vikunjaBaseUrl, AppConfig.DEFAULT_TODO_BASE_URL)
        val cleanMemosUrl = sanitizeBaseUrl(tokens.memosBaseUrl, AppConfig.DEFAULT_MEMOS_BASE_URL)
        val cleanAiUrl = sanitizeBaseUrl(tokens.aiBaseUrl, AppConfig.DEFAULT_AI_BASE_URL)

        cachedVikunjaToken = cleanVikunja
        cachedMemosToken = cleanMemos
        cachedVanBlogToken = cleanVanblog
        cachedGithubPat = cleanGithub
        cachedDeepSeekApiKey = cleanAi
        cachedHaloPat = cleanHalo
        cachedNoticeAdminToken = cleanNotice
        cachedGithubRepo = tokens.githubRepo.trim()
        cachedTodoProjectId = tokens.todoProjectId

        cachedBlogBaseUrl = cleanBlogUrl
        cachedTodoBaseUrl = cleanTodoUrl
        cachedMemosBaseUrl = cleanMemosUrl
        cachedAiBaseUrl = cleanAiUrl

        _vikunjaTokenState.value = cleanVikunja
        _memosTokenOverrideState.value = cleanMemos
        _vanBlogTokenState.value = cleanVanblog
        _githubPatState.value = cleanGithub
        _deepSeekApiKeyState.value = cleanAi
        _haloPatState.value = cleanHalo
        _noticeAdminTokenState.value = cleanNotice
        _blogBaseUrlState.value = cleanBlogUrl
        _todoBaseUrlState.value = cleanTodoUrl
        _memosBaseUrlState.value = cleanMemosUrl
        _aiBaseUrlState.value = cleanAiUrl
    }

    /**
     * 上锁或登出时立刻抹除内存中的所有明文 Token 缓存。
     */
    fun clearUnlockedTokensInMemory() {
        cachedVikunjaToken = ""
        cachedMemosToken = ""
        cachedMemosUsername = null
        cachedMemosUserId = null
        cachedMemosUserRole = "USER"
        cachedVanBlogToken = ""
        cachedGithubPat = ""
        cachedDeepSeekApiKey = ""
        cachedHaloPat = ""
        cachedNoticeAdminToken = ""
        cachedGithubRepo = ""
        cachedTodoProjectId = 0L
        cachedBlogBaseUrl = AppConfig.DEFAULT_BLOG_BASE_URL
        cachedTodoBaseUrl = AppConfig.DEFAULT_TODO_BASE_URL
        cachedMemosBaseUrl = AppConfig.DEFAULT_MEMOS_BASE_URL
        cachedAiBaseUrl = AppConfig.DEFAULT_AI_BASE_URL

        _vikunjaTokenState.value = ""
        _memosTokenOverrideState.value = ""
        _vanBlogTokenState.value = ""
        _githubPatState.value = ""
        _deepSeekApiKeyState.value = ""
        _haloPatState.value = ""
        _noticeAdminTokenState.value = ""
        _blogBaseUrlState.value = AppConfig.DEFAULT_BLOG_BASE_URL
        _todoBaseUrlState.value = AppConfig.DEFAULT_TODO_BASE_URL
        _memosBaseUrlState.value = AppConfig.DEFAULT_MEMOS_BASE_URL
        _aiBaseUrlState.value = AppConfig.DEFAULT_AI_BASE_URL
    }

    open fun getCachedHaloPat(): String = cachedHaloPat
    open fun getCachedVikunjaToken(): String = cachedVikunjaToken
    open fun getCachedVanBlogToken(): String = cachedVanBlogToken
    open fun getCachedGithubPat(): String = cachedGithubPat
    open fun getCachedGithubRepo(): String = cachedGithubRepo
    open fun getCachedTodoProjectId(): Long = cachedTodoProjectId
    open fun getCachedMemosToken(): String = cleanBearerToken(cachedMemosToken)

    open fun awaitMemosTokenBlocking(timeoutMs: Long = 1500L): String {
        if (!initialLoadComplete.isCompleted) {
            runBlocking {
                withTimeoutOrNull(timeoutMs) {
                    initialLoadComplete.await()
                }
            }
        }
        return getCachedMemosToken()
    }

    open fun getCachedMemosUsername(): String? = cachedMemosUsername
    open fun getCachedMemosUserId(): String? = cachedMemosUserId
    open fun getCachedMemosUserRole(): String = cachedMemosUserRole
    open fun getCachedBlogBaseUrl(): String = cachedBlogBaseUrl
    open fun getCachedTodoBaseUrl(): String = cachedTodoBaseUrl
    open fun getCachedMemosBaseUrl(): String = cachedMemosBaseUrl
    open fun getCachedAiBaseUrl(): String = cachedAiBaseUrl
    open fun getCachedDeepSeekApiKey(): String = resolveEffectiveApiKey(cachedDeepSeekApiKey)
    open fun getCachedDeepSeekModel(): String = cachedDeepSeekModel
    open fun getCachedNoticeAdminToken(): String = cachedNoticeAdminToken
    open fun getCachedClientId(): String = cachedClientId
    open fun getCachedFeedbackBaseUrl(): String = cachedFeedbackBaseUrl

    open suspend fun getOrCreateClientId(): String = clientIdMutex.withLock {
        val ds = dataStore ?: return@withLock cachedClientId.ifBlank {
            java.util.UUID.randomUUID().toString().also { cachedClientId = it }
        }
        var result = ""
        ds.edit { preferences ->
            val existing = preferences[KEY_CLIENT_ID]?.ifBlank { null }
            result = if (!existing.isNullOrBlank()) {
                existing
            } else {
                java.util.UUID.randomUUID().toString().also { preferences[KEY_CLIENT_ID] = it }
            }
        }
        cachedClientId = result
        result
    }

    suspend fun saveFeedbackBaseUrl(url: String) {
        val safeUrl = sanitizeBaseUrl(url, AppConfig.DEFAULT_FEEDBACK_BASE_URL)
        cachedFeedbackBaseUrl = safeUrl
        _feedbackBaseUrlState.value = safeUrl
        dataStore?.edit { preferences ->
            preferences[KEY_FEEDBACK_BASE_URL] = safeUrl
        }
    }

    private val dataStore: DataStore<Preferences>? get() = context?.dataStore

    open suspend fun getHaloPat(): String = cachedHaloPat
    open suspend fun getVikunjaToken(): String = cachedVikunjaToken
    open suspend fun getVanBlogToken(): String = cachedVanBlogToken
    open suspend fun getGithubPat(): String = cachedGithubPat

    open suspend fun getMemosToken(): String = cleanBearerToken(cachedMemosToken)

    suspend fun getMemosUsername(): String? =
        dataStore?.data?.first()?.get(scopedKey("memos_username"))?.ifBlank { null } ?: cachedMemosUsername

    suspend fun getMemosUserId(): String? =
        dataStore?.data?.first()?.get(scopedKey("memos_user_id"))?.ifBlank { null } ?: cachedMemosUserId

    suspend fun getMemosUserRole(): String =
        dataStore?.data?.first()?.get(scopedKey("memos_user_role"))?.ifBlank { null } ?: cachedMemosUserRole

    suspend fun getMemosBaseUrl(): String = cachedMemosBaseUrl

    suspend fun saveTokens(haloPat: String?, vikunjaToken: String?, memosToken: String? = null) {
        val current = vault?.getUnlockedTokensOrNull() ?: HubServiceTokens(
            vikunjaToken = cachedVikunjaToken,
            memosToken = cachedMemosToken,
            vanblogToken = cachedVanBlogToken,
            githubPat = cachedGithubPat,
            aiGatewayKey = cachedDeepSeekApiKey,
            haloPat = cachedHaloPat,
            noticeAdminToken = cachedNoticeAdminToken,
            vikunjaBaseUrl = cachedTodoBaseUrl,
            memosBaseUrl = cachedMemosBaseUrl,
            blogBaseUrl = cachedBlogBaseUrl,
            aiBaseUrl = cachedAiBaseUrl,
            githubRepo = cachedGithubRepo,
            todoProjectId = cachedTodoProjectId
        )
        val updated = current.copy(
            haloPat = haloPat?.let(::cleanBearerToken) ?: current.haloPat,
            vikunjaToken = vikunjaToken?.let(::cleanBearerToken) ?: current.vikunjaToken,
            memosToken = memosToken?.let(::cleanBearerToken) ?: current.memosToken
        )
        vault?.updateTokens(updated, ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount())
        applyUnlockedTokens(updated)
        // memosToken 统一仅写入加密 HubAccountVault，不再明文落 DataStore
        dataStore?.edit { it.remove(KEY_MEMOS_TOKEN) }
    }

    /** #128：撤销朋友委托主待办令牌（hubmt_*）时清除缓存与 Vault 中的 vikunjaToken。 */
    fun clearDelegatedVikunjaToken() {
        val currentTok = cachedVikunjaToken.trim()
        if (!currentTok.startsWith("hubmt_")) return
        cachedVikunjaToken = ""
        _vikunjaTokenState.value = ""
        vault?.getUnlockedTokensOrNull()?.let { cur ->
            if (cur.vikunjaToken.trim().startsWith("hubmt_")) {
                vault.updateTokens(
                    cur.copy(vikunjaToken = ""),
                    ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                )
            }
        }
    }

    suspend fun saveMemosUser(username: String?, token: String?, userId: String? = null, role: String? = null) {
        val cleanToken = token?.let(::cleanBearerToken)
        if (username != null) cachedMemosUsername = username
        if (cleanToken != null) {
            cachedMemosToken = cleanToken
            _memosTokenOverrideState.value = cleanToken
            vault?.getUnlockedTokensOrNull()?.let { cur ->
                vault.updateTokens(
                    cur.copy(memosToken = cleanToken),
                    ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                )
            }
        }
        if (userId != null) cachedMemosUserId = userId
        if (role != null) cachedMemosUserRole = role

        dataStore?.edit { preferences ->
            if (username != null) preferences[scopedKey("memos_username")] = username
            // memosToken 统一走 HubAccountVault 加密存储，不再明文落 DataStore
            preferences.remove(KEY_MEMOS_TOKEN)
            if (userId != null) preferences[scopedKey("memos_user_id")] = userId
            if (role != null) preferences[scopedKey("memos_user_role")] = role
            val legacyPasswordKey = stringPreferencesKey("memos_password")
            preferences.remove(legacyPasswordKey)
        }
    }

    suspend fun clearMemosAuth() {
        cachedMemosToken = ""
        _memosTokenOverrideState.value = ""
        cachedMemosUsername = null
        cachedMemosUserId = null
        cachedMemosUserRole = "USER"
        vault?.getUnlockedTokensOrNull()?.let { cur ->
            vault.updateTokens(
                cur.copy(memosToken = ""),
                ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            )
        }
        dataStore?.edit { preferences ->
            preferences.remove(KEY_MEMOS_TOKEN)
            preferences.remove(scopedKey("memos_username"))
            preferences.remove(scopedKey("memos_user_id"))
            preferences.remove(scopedKey("memos_user_role"))
            val legacyPasswordKey = stringPreferencesKey("memos_password")
            preferences.remove(legacyPasswordKey)
        }
    }

    suspend fun clearLegacyAdminTokenIfNeeded() {
        dataStore?.edit { preferences ->
            val token = preferences[KEY_MEMOS_TOKEN]
            val username = preferences[KEY_MEMOS_USERNAME]
            if ((token?.startsWith("memos_") == true) && username.isNullOrBlank()) {
                preferences.remove(KEY_MEMOS_TOKEN)
            }
        }
    }

    suspend fun saveBaseUrls(blogUrl: String, todoUrl: String, memosUrl: String? = null) {
        val current = vault?.getUnlockedTokensOrNull() ?: return
        val updated = current.copy(
            blogBaseUrl = sanitizeBaseUrl(blogUrl, AppConfig.DEFAULT_BLOG_BASE_URL),
            vikunjaBaseUrl = sanitizeBaseUrl(todoUrl, AppConfig.DEFAULT_TODO_BASE_URL),
            memosBaseUrl = memosUrl?.let { sanitizeBaseUrl(it, AppConfig.DEFAULT_MEMOS_BASE_URL) } ?: current.memosBaseUrl
        )
        vault.updateTokens(
            updated,
            ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        )
        applyUnlockedTokens(updated)
    }

    suspend fun saveAiConfig(baseUrl: String, apiKey: String, model: String) {
        val current = vault?.getUnlockedTokensOrNull() ?: return
        val updated = current.copy(
            aiBaseUrl = sanitizeBaseUrl(baseUrl, AppConfig.DEFAULT_AI_BASE_URL),
            aiGatewayKey = cleanBearerToken(apiKey)
        )
        cachedDeepSeekModel = model.trim().ifBlank { AppConfig.DEFAULT_AI_MODEL }
        _deepSeekModelState.value = cachedDeepSeekModel
        vault.updateTokens(
            updated,
            ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        )
        applyUnlockedTokens(updated)
    }

    open suspend fun saveDeepSeekConfig(apiKey: String, model: String) {
        saveAiConfig(cachedAiBaseUrl, apiKey, model)
    }

    /** 博客板块（邮件渠道）拿到访问凭据后填入；仅本机安全存储。 */
    suspend fun saveVanBlogToken(token: String) {
        val clean = cleanBearerToken(token)
        val cur = vault?.getUnlockedTokensOrNull() ?: return
        val updated = cur.copy(vanblogToken = clean)
        vault.updateTokens(
            updated,
            ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        )
        applyUnlockedTokens(updated)
    }

    /** VanBlog 管理端返回 401 或后台重入失败时清除过期凭据并通知界面提示。 */
    open fun clearExpiredVanBlogToken() {
        val hadToken = cachedVanBlogToken.isNotBlank() ||
            (vault?.getUnlockedTokensOrNull()?.vanblogToken?.isNotBlank() == true)
        cachedVanBlogToken = ""
        _vanBlogTokenState.value = ""
        vault?.getUnlockedTokensOrNull()?.let { cur ->
            if (cur.vanblogToken.isNotBlank()) {
                vault.updateTokens(
                    cur.copy(vanblogToken = ""),
                    ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                )
            }
        }
        if (hadToken) {
            _authEvents.tryEmit(HubAuthEvent.VanBlogTokenExpired)
        }
    }

    /** 私有待办库默认项目 id：todo_login 返回后保存，建单时作为 projectId。 */
    suspend fun saveTodoProjectId(projectId: Long) {
        cachedTodoProjectId = projectId.coerceAtLeast(0L)
        vault?.getUnlockedTokensOrNull()?.let { cur ->
            vault.updateTokens(
                cur.copy(todoProjectId = cachedTodoProjectId),
                ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            )
        }
    }

    suspend fun saveNoticeAdminToken(token: String) {
        val safeToken = token.trim()
        cachedNoticeAdminToken = safeToken
        _noticeAdminTokenState.value = safeToken
        vault?.getUnlockedTokensOrNull()?.let { cur ->
            vault.updateTokens(
                cur.copy(noticeAdminToken = safeToken),
                ownerAccount = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            )
        }
    }
}
