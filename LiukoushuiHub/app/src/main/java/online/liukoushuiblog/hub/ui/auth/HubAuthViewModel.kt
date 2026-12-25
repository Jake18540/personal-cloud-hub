package online.liukoushuiblog.hub.ui.auth

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import okhttp3.OkHttpClient
import okhttp3.Request
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.security.HubAccountScope
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubAccountsClient
import online.liukoushuiblog.hub.core.datastore.BrandConfigStore
import online.liukoushuiblog.hub.core.security.HubAuthPhase
import online.liukoushuiblog.hub.core.security.HubAuthResult
import online.liukoushuiblog.hub.core.security.HubServiceKind
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.ServiceConnectionState
import online.liukoushuiblog.hub.core.security.ServiceHealthRegistry
import online.liukoushuiblog.hub.core.security.ServiceStatusItem
import java.util.concurrent.TimeUnit
import javax.inject.Inject

data class HubAuthUiState(
    val phase: HubAuthPhase = HubAuthPhase.NEEDS_SETUP,
    val username: String = HubAccountVault.HUB_ADMIN_USERNAME,
    val rememberLogin: Boolean = true,
    val hasQuickUnlockSession: Boolean = false,
    val lockoutRemainingSeconds: Long = 0L,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val pendingRecoveryCodeToSave: String? = null,
    val needsTokenSetupWizard: Boolean = false,
    val serviceStatuses: Map<HubServiceKind, ServiceStatusItem> = emptyMap(),
    val isTestingServices: Boolean = false,
    val applyBusy: Boolean = false,
    val applyEmailVerified: Boolean = false,
    val applyStatusMessage: String? = null,
    val applyErrorMessage: String? = null,
    val applyCompleted: Boolean = false,
    val applyIconPath: String = "",
    val applyIconUploading: Boolean = false,
    val resetBusy: Boolean = false,
    val resetCodeSent: Boolean = false,
    val resetStatusMessage: String? = null,
    val resetErrorMessage: String? = null,
    val resetCompleted: Boolean = false
)

@HiltViewModel
class HubAuthViewModel @Inject constructor(
    private val vault: HubAccountVault,
    private val tokenManager: TokenManager,
    private val privacyLockManager: PrivacyLockManager,
    private val serviceHealthRegistry: ServiceHealthRegistry,
    private val okHttpClient: OkHttpClient,
    private val hubAccountsClient: HubAccountsClient,
    private val brandConfigStore: BrandConfigStore,
    private val todoAlarmScheduler: online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler,
    private val todoDao: online.liukoushuiblog.hub.core.database.TodoDao,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<HubAuthUiState> = _uiState.asStateFlow()
    val brandConfig = brandConfigStore.config

    private val probeClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    init {
        viewModelScope.launch {
            vault.authPhase.collect { phase ->
                _uiState.update {
                    it.copy(
                        phase = phase,
                        hasQuickUnlockSession = vault.hasQuickUnlockSession(HubAccountScope.currentAccount()),
                        lockoutRemainingSeconds = vault.getRemainingLockoutSeconds()
                    )
                }
            }
        }
        viewModelScope.launch {
            serviceHealthRegistry.statuses.collect { statuses ->
                _uiState.update { it.copy(serviceStatuses = statuses) }
            }
        }
        refreshLockoutTicker()
        restoreRememberedSessionIfNeeded()
        if (vault.authPhase.value == HubAuthPhase.UNLOCKED) {
            syncSessionBrandAndFeatures(HubAccountScope.currentAccount())
        }
    }

    /**
     * A5b 登录态持久：进程被系统回收/重启手机后，只要上次登录勾选了“记住登录”，
     * 且 Keystore 会话与会话 Token 仍在，就直接恢复进主界面（管理员与朋友账号一视同仁）。
     * 主动退出（manuallyLocked/clearRemembered）或卸载才会清。
     */
    private fun restoreRememberedSessionIfNeeded() {
        val currentAcc = HubAccountScope.currentAccount()
        if (vault.authPhase.value != HubAuthPhase.LOCKED) return
        if (vault.isManuallyLocked() || !vault.isRememberLoginEnabled() || !vault.hasQuickUnlockSession(currentAcc)) return
        if (hubAccountsClient.currentSessionToken().isBlank()) return
        val restored = vault.unlockWithKeystoreBiometric(currentAcc)
        if (restored is HubAuthResult.Success) {
            onUnlockedSuccess(restored.tokens, currentAcc)
        }
    }

    private fun buildInitialState(): HubAuthUiState {
        val currentAcc = HubAccountScope.currentAccount()
        return HubAuthUiState(
            phase = vault.refreshPhase(),
            username = currentAcc.takeIf { vault.hasAccount() || vault.hasQuickUnlockSession(currentAcc) }.orEmpty(),
            rememberLogin = vault.isRememberLoginEnabled(),
            hasQuickUnlockSession = vault.hasQuickUnlockSession(currentAcc),
            lockoutRemainingSeconds = vault.getRemainingLockoutSeconds(),
            serviceStatuses = serviceHealthRegistry.statuses.value
        )
    }

    private fun refreshLockoutTicker() {
        viewModelScope.launch {
            while (true) {
                val rem = vault.getRemainingLockoutSeconds()
                if (_uiState.value.lockoutRemainingSeconds != rem) {
                    _uiState.update { it.copy(lockoutRemainingSeconds = rem) }
                }
                delay(1000L)
            }
        }
    }

    fun updateRememberLogin(enabled: Boolean) {
        _uiState.update { it.copy(rememberLogin = enabled) }
        vault.setRememberLogin(enabled)
    }

    fun createAccount(username: String, password: String, confirmPassword: String) {
        when (val result = vault.createAccount(username, password, confirmPassword, _uiState.value.rememberLogin)) {
            is HubAuthResult.Success -> {
                HubAccountScope.switchTo(appContext, username.ifBlank { HubAccountScope.MAIN_ACCOUNT })
                tokenManager.applyUnlockedTokens(result.tokens)
                _uiState.update {
                    it.copy(
                        errorMessage = null,
                        infoMessage = "主账号已创建，请先妥善保存恢复码",
                        pendingRecoveryCodeToSave = result.recoveryCode,
                        needsTokenSetupWizard = false
                    )
                }
            }
            is HubAuthResult.LockedOut -> {
                _uiState.update {
                    it.copy(
                        lockoutRemainingSeconds = result.remainingSeconds,
                        errorMessage = "尝试过于频繁，请 ${result.remainingSeconds} 秒后重试"
                    )
                }
            }
            is HubAuthResult.Error -> {
                _uiState.update { it.copy(errorMessage = result.message) }
            }
        }
    }

    fun confirmRecoveryCodeSaved() {
        _uiState.update { it.copy(pendingRecoveryCodeToSave = null, infoMessage = null) }
    }

    fun loginWithPassword(username: String, password: String) {
        val cleanUser = username.trim().ifBlank { HubAccountScope.MAIN_ACCOUNT }
        when (val result = vault.loginWithPassword(cleanUser, password, _uiState.value.rememberLogin)) {
            is HubAuthResult.Success -> {
                onUnlockedSuccess(result.tokens, cleanUser)
            }
            is HubAuthResult.LockedOut -> {
                _uiState.update {
                    it.copy(
                        lockoutRemainingSeconds = result.remainingSeconds,
                        errorMessage = "连续输错次数过多，已锁定 ${result.remainingSeconds} 秒"
                    )
                }
            }
            is HubAuthResult.Error -> {
                _uiState.update { it.copy(errorMessage = result.message) }
            }
        }
    }

    /**
     * 多账号申请开通规划第一期 · C2.1：统一登录页的 hub-accounts 服务端登录入口。
     * 登录成功后以服务端下发的五服务绑定 token 覆盖本机令牌（落 HubAccountVault/Keystore）。
     */
    /**
     * 1.2：服务端凭据当前有效性校验（用于凭据轮换后确认旧 token 已被吊销）。
     * 返回 false 表示该服务已不可用（401/403），true 表示仍有效或未配置。
     */
    suspend fun probeBoundToken(service: String): Boolean {
        val tokens = getCurrentTokens()
        return when (service) {
            "vikunja" -> probeUrl(
                tokens.vikunjaBaseUrl.trimEnd('/') + "/api/v1/tasks?page=1&per_page=1",
                mapOf("Authorization" to "Bearer ${tokens.vikunjaToken}")
            ).first == ServiceConnectionState.CONNECTED
            "memos" -> probeUrl(
                tokens.memosBaseUrl.trimEnd('/') + "/api/v1/auth/me",
                mapOf("Authorization" to "Bearer ${tokens.memosToken}")
            ).first == ServiceConnectionState.CONNECTED
            "vanblog" -> probeUrl(
                tokens.blogBaseUrl.trimEnd('/') + "/api/admin/meta",
                mapOf("token" to tokens.vanblogToken)
            ).first == ServiceConnectionState.CONNECTED
            "ai_gateway" -> probeUrl(
                tokens.aiBaseUrl.trimEnd('/') + "/models",
                mapOf("Authorization" to "Bearer ${tokens.aiGatewayKey}")
            ).first == ServiceConnectionState.CONNECTED
            else -> false
        }
    }

    fun loginWithServerPassword(username: String, password: String) {
        viewModelScope.launch {
            val requestedUser = username.trim().ifBlank { HubAccountScope.MAIN_ACCOUNT }
            val res = hubAccountsClient.login(requestedUser, password)
            if (res.ok) {
                val resolvedUser = res.username.trim().ifBlank { requestedUser }
                val isFriendAccount = res.accountType == "friend" || !HubAccountScope.isMainAccount(resolvedUser)
                // A1：正式登录接口不再下发各板块 token；仅当旧服务端仍返回时兼容采用。
                val hasServerDeliveredTokens = res.tokens.isNotEmpty()
                val baseTokens = if (hasServerDeliveredTokens) {
                    HubAccountsClient.toServiceTokens(
                        tokens = res.tokens,
                        serviceUrls = res.serviceUrls,
                        username = resolvedUser,
                        isFriend = isFriendAccount
                    )
                } else if (HubAccountScope.normalizeAccountId(resolvedUser) == HubAccountScope.currentAccount()) {
                    // 仅同账号重登时保留本机已有的板块凭据（Vikunja/日记/VanBlog在各自界面内登录后存储）。
                    getCurrentTokens()
                } else {
                    // 切换到其他账号时使用干净的空凭据基线，避免携带上一账号的令牌/projectId/域名。
                    HubServiceTokens(
                        blogBaseUrl = if (isFriendAccount) {
                            "https://$resolvedUser.example.com/"
                        } else {
                            AppConfig.DEFAULT_BLOG_BASE_URL
                        }
                    )
                }
                // 2026-12-18 用户反馈：之前新账号登录后日记/博客直接登录态 → 登录响应带 memosToken/vanblogToken 时自动注入
                val tokens = baseTokens.copy(
                    memosToken = res.memosToken.ifBlank { baseTokens.memosToken },
                    vanblogToken = res.vanblogToken.ifBlank { baseTokens.vanblogToken },
                )
                if (res.sessionToken.isNotBlank()) {
                    hubAccountsClient.setSessionToken(res.sessionToken, resolvedUser)
                }
                brandConfigStore.saveFromServer(
                    res.brandConfig.copy(
                        notifications = res.features["notifications"] ?: true,
                        ops = res.features["ops"] ?: true,
                        whitelabel = res.features["whitelabel"] ?: false,
                        ownerAccount = resolvedUser
                    ),
                    ownerAccount = resolvedUser
                )
                if (!vault.adoptServerTokens(tokens, _uiState.value.rememberLogin, ownerAccount = resolvedUser)) {
                    vault.updateTokens(tokens, ownerAccount = resolvedUser)
                }
                onUnlockedSuccess(tokens, resolvedUser)
            } else {
                if (res.lockoutRemainingSeconds > 0) {
                    _uiState.update {
                        it.copy(
                            errorMessage = "账户处于安全锁定冷却中，请 ${res.lockoutRemainingSeconds} 秒后重试",
                            lockoutRemainingSeconds = res.lockoutRemainingSeconds.toLong()
                        )
                    }
                } else if (res.error != null && (res.error == "invalid credentials" || res.error == "locked")) {
                    _uiState.update { it.copy(errorMessage = "服务端登录失败：${res.error}") }
                } else if (requestedUser.equals(HubAccountScope.MAIN_ACCOUNT, ignoreCase = false) && vault.hasAccount()) {
                    // 主账号仅在服务端不可达/离线时，自动使用本机保险库主密码校验兜底
                    loginWithPassword(HubAccountScope.MAIN_ACCOUNT, password)
                } else if (vault.hasAccount() && HubAccountScope.isMainAccount(requestedUser)) {
                    loginWithPassword(username, password)
                } else {
                    _uiState.update { it.copy(errorMessage = "服务端连接失败，请检查网络或账号密码") }
                }
            }
        }
    }

    fun triggerBiometricUnlock(activity: FragmentActivity, silentIfUnavailable: Boolean = false) {
        val currentAcc = HubAccountScope.currentAccount()
        if (!vault.hasQuickUnlockSession(currentAcc)) {
            if (!silentIfUnavailable) {
                _uiState.update { it.copy(errorMessage = "请先使用密码登录一次以启用指纹解锁") }
            }
            return
        }
        val remaining = vault.getRemainingLockoutSeconds()
        if (remaining > 0L) {
            _uiState.update {
                it.copy(
                    lockoutRemainingSeconds = remaining,
                    errorMessage = "账户处于安全锁定冷却中，请 ${remaining} 秒后重试"
                )
            }
            return
        }
        if (!privacyLockManager.canAuthenticateBiometricOrCredential(activity)) {
            if (!silentIfUnavailable) {
                _uiState.update { it.copy(errorMessage = "系统未启用指纹或锁屏密码，请使用密码登录") }
            }
            return
        }
        privacyLockManager.authenticate(
            activity = activity,
            title = "解锁 LiuKoushuiHub",
            subtitle = "验证生物识别或锁屏密码以连接五项云服务",
            onSuccess = {
                val activeAcc = HubAccountScope.currentAccount()
                when (val res = vault.unlockWithKeystoreBiometric(activeAcc)) {
                    is HubAuthResult.Success -> onUnlockedSuccess(res.tokens, activeAcc)
                    is HubAuthResult.LockedOut -> _uiState.update {
                        it.copy(lockoutRemainingSeconds = res.remainingSeconds, errorMessage = "请 ${res.remainingSeconds} 秒后重试")
                    }
                    is HubAuthResult.Error -> _uiState.update { it.copy(errorMessage = res.message) }
                }
            },
            onError = { err ->
                _uiState.update { it.copy(errorMessage = err) }
            }
        )
    }

    fun resetPasswordWithRecoveryCode(recoveryCode: String, newPassword: String, confirmPassword: String) {
        when (val result = vault.resetMasterPasswordWithRecoveryCode(recoveryCode, newPassword, confirmPassword)) {
            is HubAuthResult.Success -> {
                tokenManager.clearUnlockedTokensInMemory()
                tokenManager.applyUnlockedTokens(result.tokens)
                _uiState.update {
                    it.copy(
                        errorMessage = null,
                        infoMessage = "主密码已重置，旧凭据已清空；请保存新恢复码并重新填写各服务 Token",
                        pendingRecoveryCodeToSave = result.recoveryCode,
                        needsTokenSetupWizard = false
                    )
                }
            }
            is HubAuthResult.LockedOut -> {
                _uiState.update {
                    it.copy(
                        lockoutRemainingSeconds = result.remainingSeconds,
                        errorMessage = "验证失败过多，已锁定 ${result.remainingSeconds} 秒"
                    )
                }
            }
            is HubAuthResult.Error -> {
                _uiState.update { it.copy(errorMessage = result.message) }
            }
        }
    }

    fun getCurrentTokens(): HubServiceTokens = vault.getUnlockedTokensOrNull() ?: HubServiceTokens()

    fun saveAndVerifyTokens(tokens: HubServiceTokens, finishWizardAfterVerify: Boolean) {
        vault.updateTokens(tokens)
        tokenManager.applyUnlockedTokens(tokens)
        viewModelScope.launch {
            verifyAllServices(tokens)
            if (finishWizardAfterVerify) {
                _uiState.update { it.copy(needsTokenSetupWizard = false) }
            }
        }
    }

    fun skipTokenSetupWizard() {
        _uiState.update { it.copy(needsTokenSetupWizard = false) }
        vault.getUnlockedTokensOrNull()?.let { tokens ->
            viewModelScope.launch { verifyAllServices(tokens) }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    fun resetApplyDialogState() {
        _uiState.update {
            it.copy(
                applyBusy = false,
                applyEmailVerified = false,
                applyStatusMessage = null,
                applyErrorMessage = null,
                applyCompleted = false,
                applyIconPath = "",
                applyIconUploading = false
            )
        }
    }

    fun uploadApplyIcon(email: String, pngBytes: ByteArray) {
        viewModelScope.launch {
            _uiState.update { it.copy(applyIconUploading = true, applyErrorMessage = null) }
            val res = hubAccountsClient.uploadApplyIcon(email, pngBytes)
            _uiState.update {
                if (res.ok && res.iconPath.isNotBlank()) {
                    it.copy(applyIconUploading = false, applyIconPath = res.iconPath, applyStatusMessage = "图标已裁剪并上传")
                } else {
                    it.copy(applyIconUploading = false, applyErrorMessage = "图标上传失败：${res.error ?: "未知错误"}")
                }
            }
        }
    }

    fun requestApplyEmailCode(email: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(applyBusy = true, applyErrorMessage = null, applyStatusMessage = null) }
            val res = hubAccountsClient.requestApplyEmailCode(email)
            _uiState.update {
                if (res.ok) {
                    it.copy(applyBusy = false, applyStatusMessage = "验证码已发送至邮箱，请查收（10 分钟内有效）")
                } else {
                    val hint = if (res.error == "cooldown") "发送过于频繁，请 ${res.retryAfterSeconds.coerceAtLeast(60)} 秒后重试" else "发送失败：${res.error ?: "请检查邮箱格式"}"
                    it.copy(applyBusy = false, applyErrorMessage = hint)
                }
            }
        }
    }

    fun verifyApplyEmailCode(email: String, code: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(applyBusy = true, applyErrorMessage = null) }
            val res = hubAccountsClient.verifyApplyEmailCode(email, code)
            _uiState.update {
                if (res.ok) {
                    it.copy(applyBusy = false, applyEmailVerified = true, applyStatusMessage = "邮箱验证成功，请填写申请信息")
                } else {
                    it.copy(applyBusy = false, applyErrorMessage = "验证码错误或已过期")
                }
            }
        }
    }

    fun submitAccountApplication(
        username: String,
        email: String,
        password: String,
        appName: String,
        color: String,
        purpose: String
    ) {
        if (password.length < 8) {
            _uiState.update { it.copy(applyErrorMessage = "请设置至少 8 位的登录密码") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(applyBusy = true, applyErrorMessage = null) }
            val iconPath = _uiState.value.applyIconPath
            // D15：软件名默认填用户名（可改），空串兜底为用户名
            val effectiveAppName = appName.trim().ifBlank { username.trim() }
            val res = hubAccountsClient.submitApplication(username, email, effectiveAppName, color, purpose, iconPath, password)
            _uiState.update {
                if (res.ok) {
                    it.copy(
                        applyBusy = false,
                        applyCompleted = true,
                        applyStatusMessage = "申请已提交（状态：待审批），审批通过后可使用你设置的账号与密码登录"
                    )
                } else {
                    it.copy(applyBusy = false, applyErrorMessage = "提交失败：${res.error ?: "未知错误"}")
                }
            }
        }
    }

    fun resetServerPasswordDialogState() {
        _uiState.update {
            it.copy(
                resetBusy = false,
                resetCodeSent = false,
                resetStatusMessage = null,
                resetErrorMessage = null,
                resetCompleted = false
            )
        }
    }

    fun requestServerPasswordReset(username: String) {
        val clean = username.trim()
        if (clean.isBlank()) {
            _uiState.update { it.copy(resetErrorMessage = "请先输入账号名") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(resetBusy = true, resetErrorMessage = null, resetStatusMessage = null) }
            val res = hubAccountsClient.requestServerPasswordReset(clean)
            _uiState.update {
                if (res.ok) {
                    it.copy(
                        resetBusy = false,
                        resetCodeSent = true,
                        resetStatusMessage = "若账号已绑定邮箱，验证码已发出（10 分钟内有效）"
                    )
                } else {
                    it.copy(resetBusy = false, resetErrorMessage = "发送失败：${res.error ?: "网络异常"}")
                }
            }
        }
    }

    fun confirmServerPasswordReset(username: String, code: String, newPassword: String, confirmPassword: String) {
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || code.trim().isBlank()) {
            _uiState.update { it.copy(resetErrorMessage = "请填写账号名和验证码") }
            return
        }
        if (newPassword.length < 8) {
            _uiState.update { it.copy(resetErrorMessage = "新密码长度不能少于 8 位") }
            return
        }
        if (newPassword != confirmPassword) {
            _uiState.update { it.copy(resetErrorMessage = "两次输入的新密码不一致") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(resetBusy = true, resetErrorMessage = null) }
            val res = hubAccountsClient.confirmServerPasswordReset(cleanUser, code, newPassword)
            _uiState.update {
                if (res.ok) {
                    hubAccountsClient.clearSessionToken(cleanUser)
                    it.copy(
                        resetBusy = false,
                        resetCompleted = true,
                        resetStatusMessage = "密码已重置并吊销全部旧会话，请使用新密码登录"
                    )
                } else {
                    it.copy(resetBusy = false, resetErrorMessage = "重置失败：${res.error ?: "验证码无效或已过期"}")
                }
            }
        }
    }

    fun syncSessionBrandAndFeatures(account: String = HubAccountScope.currentAccount()) {
        if (hubAccountsClient.currentSessionToken().isBlank()) return
        viewModelScope.launch {
            val res = hubAccountsClient.fetchFeatures()
            if (res.ok) {
                brandConfigStore.saveFromServer(
                    res.brandConfig.copy(
                        notifications = res.features["notifications"] ?: true,
                        ops = res.features["ops"] ?: true,
                        whitelabel = res.features["whitelabel"] ?: false,
                        ownerAccount = account
                    ),
                    ownerAccount = account
                )
            } else if (res.httpCode == 401 && HubAccountScope.normalizeAccountId(account) == HubAccountScope.currentAccount()) {
                hubAccountsClient.clearSessionToken(account)
                vault.lockSession(clearRememberedKeystore = false)
                _uiState.update { it.copy(errorMessage = "服务端会话已过期或被吊销，请重新登录") }
            }
        }
    }

    private fun onUnlockedSuccess(tokens: HubServiceTokens, authenticatedUsername: String) {
        val cleanUser = HubAccountScope.normalizeAccountId(authenticatedUsername)
        val effectiveTokens = if (!HubAccountScope.isMainAccount(cleanUser) &&
            tokens.blogBaseUrl.trimEnd('/') == AppConfig.DEFAULT_BLOG_BASE_URL.trimEnd('/')
        ) {
            tokens.copy(blogBaseUrl = "https://$cleanUser.example.com/")
        } else {
            tokens
        }
        val previousAccount = HubAccountScope.currentAccount()
        if (previousAccount != cleanUser) {
            // #123：换号前撤销旧账号已排定的闹钟与活跃专注态，再切换作用域与数据库
            todoAlarmScheduler.cancelAllForAccount(previousAccount)
        }
        HubAccountScope.switchTo(appContext, cleanUser)
        // 2026-12-18：把“算出来的子域 blogBaseUrl”写回 vault 持久化。先 switchTo 再 updateTokens，并明确 ownerAccount 防止串写主库。
        if (effectiveTokens != tokens) vault.updateTokens(effectiveTokens, ownerAccount = cleanUser)
        // A3：换号不重启。关旧 Room、按 databaseNameFor 重建（AppDatabaseRuntime + 动态 DAO 代理），
        // 不再走 startActivity + Process.killProcess 的整进程重启老路。
        if (previousAccount != cleanUser) {
            online.liukoushuiblog.hub.core.database.AppDatabaseRuntime.switchTo(appContext, cleanUser)
            online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.onAccountSwitched(appContext, previousAccount, cleanUser)
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val todos = todoDao.getAllTodos().map { entity -> entity.toDomain() }
                    todoAlarmScheduler.rescheduleAll(todos)
                }
            }
        }
        brandConfigStore.reloadForCurrentAccount()
        syncSessionBrandAndFeatures(cleanUser)
        viewModelScope.launch { online.liukoushuiblog.hub.widget.refreshAllWidgets(appContext) }
        // A4：隐私锁按账号隔离，切号后重新绑定新账号的锁配置（默认 OFF）
        privacyLockManager.bindAccount(cleanUser)
        privacyLockManager.unlockAll()
        tokenManager.applyUnlockedTokens(effectiveTokens)
        _uiState.update {
            it.copy(
                username = cleanUser,
                errorMessage = null,
                infoMessage = null,
                lockoutRemainingSeconds = 0L,
                // A1：统一登录只做账号体系；不再进入“配置五服务 Token”向导。
                needsTokenSetupWizard = false
            )
        }
        viewModelScope.launch {
            verifyAllServices(effectiveTokens)
        }
    }

    suspend fun verifyAllServices(tokens: HubServiceTokens) {
        _uiState.update { it.copy(isTestingServices = true) }
        HubServiceKind.entries.forEach {
            serviceHealthRegistry.updateStatus(it, ServiceConnectionState.CHECKING, "正在验证...")
        }
        supervisorScope {
            val jobs = listOf(
                async(Dispatchers.IO) { verifySingleService(HubServiceKind.VIKUNJA, tokens) },
                async(Dispatchers.IO) { verifySingleService(HubServiceKind.MEMOS, tokens) },
                async(Dispatchers.IO) { verifySingleService(HubServiceKind.VANBLOG, tokens) },
                async(Dispatchers.IO) { verifySingleService(HubServiceKind.AI_GATEWAY, tokens) }
            )
            jobs.awaitAll()
        }
        _uiState.update { it.copy(isTestingServices = false) }
    }

    private fun verifySingleService(kind: HubServiceKind, tokens: HubServiceTokens) {
        val result: Pair<ServiceConnectionState, String> = when (kind) {
            HubServiceKind.VIKUNJA -> {
                val tok = tokens.vikunjaToken.trim()
                if (tok.isBlank()) {
                    ServiceConnectionState.UNCONFIGURED to "未填写 待办凭据"
                } else {
                    val base = tokens.vikunjaBaseUrl.ifBlank { AppConfig.DEFAULT_TODO_BASE_URL }.trimEnd('/')
                    probeUrl("$base/api/v1/tasks?page=1&per_page=1", mapOf("Authorization" to "Bearer $tok"))
                }
            }
            HubServiceKind.MEMOS -> {
                val tok = tokens.memosToken.trim()
                if (tok.isBlank()) {
                    ServiceConnectionState.UNCONFIGURED to "未填写 日记凭据"
                } else {
                    val base = tokens.memosBaseUrl.ifBlank { AppConfig.DEFAULT_MEMOS_BASE_URL }.trimEnd('/')
                    probeUrl("$base/api/v1/auth/me", mapOf("Authorization" to "Bearer $tok"))
                }
            }
            HubServiceKind.VANBLOG -> {
                val tok = tokens.vanblogToken.trim()
                val haloFallback = tokens.haloPat.trim()
                if (tok.isBlank() && haloFallback.isBlank()) {
                    ServiceConnectionState.UNCONFIGURED to "未填写 博客凭据"
                } else if (tok.isNotBlank()) {
                    val base = tokens.blogBaseUrl.ifBlank { AppConfig.DEFAULT_BLOG_BASE_URL }.trimEnd('/')
                    // 地基阶段 A 允许先保存 VanBlog凭据，实际切换前可通过公网元接口或 Tailscale 探活
                    probeVanBlogOrPublic(base, tok)
                } else {
                    ServiceConnectionState.CONNECTED to "暂保持兼容配置"
                }
            }
            HubServiceKind.AI_GATEWAY -> {
                val key = tokens.aiGatewayKey.trim()
                if (key.isBlank()) {
                    ServiceConnectionState.UNCONFIGURED to "未填写 ai-gateway Key"
                } else {
                    val base = tokens.aiBaseUrl.ifBlank { AppConfig.DEFAULT_AI_BASE_URL }.trimEnd('/')
                    probeUrl("$base/models", mapOf("Authorization" to "Bearer $key"))
                }
            }
        }
        serviceHealthRegistry.updateStatus(kind, result.first, result.second)
    }

    private fun probeVanBlogOrPublic(base: String, token: String): Pair<ServiceConnectionState, String> {
        val adminProbe = probeUrl("$base/api/admin/meta", mapOf("token" to token))
        return if (adminProbe.first == ServiceConnectionState.ERROR && adminProbe.second.contains("404")) {
            ServiceConnectionState.CONNECTED to "已保存独立 Token（待块 B 切流激活）"
        } else {
            adminProbe
        }
    }

    private fun probeUrl(url: String, headers: Map<String, String>): Pair<ServiceConnectionState, String> {
        return try {
            val builder = Request.Builder().url(url).get()
            headers.forEach { (k, v) -> builder.header(k, v) }
            probeClient.newCall(builder.build()).execute().use { resp ->
                when (resp.code) {
                    in 200..299 -> ServiceConnectionState.CONNECTED to "连接正常 (HTTP ${resp.code})"
                    401, 403 -> ServiceConnectionState.UNAUTHORIZED_EXPIRED to "Token 失效或无权限 (HTTP ${resp.code})"
                    else -> ServiceConnectionState.ERROR to "响应异常 (HTTP ${resp.code})"
                }
            }
        } catch (e: Exception) {
            ServiceConnectionState.ERROR to "网络不可达: ${e.javaClass.simpleName}"
        }
    }
}
