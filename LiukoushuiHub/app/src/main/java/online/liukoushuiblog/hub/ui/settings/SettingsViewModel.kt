package online.liukoushuiblog.hub.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import online.liukoushuiblog.hub.BuildConfig
import androidx.fragment.app.FragmentActivity
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.PendingActionDao
import online.liukoushuiblog.hub.core.datastore.AppThemeMode
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.core.datastore.BrandConfigStore
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubAuthResult
import online.liukoushuiblog.hub.core.security.HubServiceKind
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.core.security.ServiceConnectionState
import online.liukoushuiblog.hub.core.security.ServiceHealthRegistry
import online.liukoushuiblog.hub.core.security.ServiceStatusItem
import online.liukoushuiblog.hub.core.util.InstallHelper
import online.liukoushuiblog.hub.data.model.AppUpdateInfo
import online.liukoushuiblog.hub.data.repository.UpdateRepository
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.coroutines.resume

data class ServicePingResult(
    val isChecking: Boolean = false,
    val isSuccess: Boolean? = null,
    val message: String = ""
)

data class ConnectivityStatus(
    val isTesting: Boolean = false,
    val halo: ServicePingResult = ServicePingResult(),
    val vikunja: ServicePingResult = ServicePingResult(),
    val memos: ServicePingResult = ServicePingResult(),
    val ai: ServicePingResult = ServicePingResult()
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val tokenManager: TokenManager,
    private val updateRepository: UpdateRepository,
    private val okHttpClient: OkHttpClient,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: Context,
    private val uiPreferenceStore: UiPreferenceStore,
    private val brandConfigStore: BrandConfigStore,
    private val privacyLockManager: PrivacyLockManager,
    private val pendingActionDao: PendingActionDao? = null,
    private val hubAccountVault: HubAccountVault? = null,
    private val serviceHealthRegistry: ServiceHealthRegistry? = null,
    private val hubAccountsClient: online.liukoushuiblog.hub.core.security.HubAccountsClient? = null
) : ViewModel() {

    val pendingSyncCount: StateFlow<Int> = (pendingActionDao?.getPendingCountFlow() ?: kotlinx.coroutines.flow.flowOf(0))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val deadLetterCount: StateFlow<Int> = (pendingActionDao?.getDeadLetterCountFlow() ?: kotlinx.coroutines.flow.flowOf(0))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val themeMode: StateFlow<AppThemeMode> = uiPreferenceStore.themeModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppThemeMode.SYSTEM)

    val dynamicColorEnabled: StateFlow<Boolean> = uiPreferenceStore.dynamicColorFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val privacyLockMode: StateFlow<PrivacyLockMode> = privacyLockManager.lockModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PrivacyLockMode.OFF)

    val brandConfig: StateFlow<online.liukoushuiblog.hub.core.datastore.BrandConfig> = brandConfigStore.config

    val relockDelaySeconds: StateFlow<Int> = privacyLockManager.relockDelaySecondsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val secureScreenEnabled: StateFlow<Boolean> = privacyLockManager.secureScreenEnabledFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { uiPreferenceStore.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { uiPreferenceStore.setDynamicColor(enabled) }
    }

    /** D16：首页显示（仅应用内）软件名/主题色/图标保存。 */
    fun updateBrandDisplay(appName: String, color: String, iconPath: String) {
        brandConfigStore.updateLocalDisplay(appName, color, iconPath)
    }

    fun setRelockDelaySeconds(seconds: Int) {
        viewModelScope.launch { privacyLockManager.setRelockDelaySeconds(seconds) }
    }

    fun setSecureScreenEnabled(enabled: Boolean) {
        viewModelScope.launch { privacyLockManager.setSecureScreenEnabled(enabled) }
    }

    fun updatePrivacyLockModeWithAuth(
        targetMode: PrivacyLockMode,
        activity: FragmentActivity?,
        onFeedback: (String) -> Unit
    ) {
        val currentMode = privacyLockManager.lockModeState.value
        if (targetMode == PrivacyLockMode.OFF && currentMode == PrivacyLockMode.OFF) {
            viewModelScope.launch {
                privacyLockManager.setLockMode(PrivacyLockMode.OFF)
                onFeedback("已关闭隐私锁")
            }
            return
        }
        if (activity == null) {
            onFeedback("当前页面状态无法调起身份验证")
            return
        }
        if (!privacyLockManager.canAuthenticateBiometricOrCredential(activity)) {
            onFeedback(
                if (targetMode == PrivacyLockMode.OFF) {
                    "系统未配置生物识别或锁屏密码，无法校验并关闭隐私锁"
                } else {
                    "系统尚未设置锁屏密码或生物识别，无法开启隐私锁"
                }
            )
            return
        }
        val title = if (targetMode == PrivacyLockMode.OFF) "关闭隐私锁" else "启用隐私锁"
        val subtitle = if (targetMode == PrivacyLockMode.OFF) {
            "请验证指纹、面容或锁屏密码以关闭隐私锁"
        } else {
            "请验证一次指纹、面容或锁屏密码以确认可用"
        }
        privacyLockManager.authenticate(
            activity = activity,
            title = title,
            subtitle = subtitle,
            onSuccess = {
                viewModelScope.launch {
                    privacyLockManager.setLockMode(targetMode)
                    onFeedback(
                        if (targetMode == PrivacyLockMode.OFF) "已关闭隐私锁" else "已开启「${targetMode.label}」"
                    )
                }
            },
            onError = { err -> onFeedback(err) }
        )
    }

    val serviceStatuses: StateFlow<Map<HubServiceKind, ServiceStatusItem>> =
        (serviceHealthRegistry?.statuses ?: MutableStateFlow(emptyMap()))

    fun verifyCredentialsGateWithBiometric(
        activity: FragmentActivity?,
        onGranted: () -> Unit,
        onDenied: (String) -> Unit
    ) {
        if (activity == null) {
            onDenied("当前页面无法调起生物识别")
            return
        }
        if (!privacyLockManager.canAuthenticateBiometricOrCredential(activity)) {
            onDenied("系统未设置锁屏密码或生物识别，无法打开凭据管理")
            return
        }
        privacyLockManager.authenticate(
            activity = activity,
            title = "验证身份查看/管理凭据",
            subtitle = "保护各服务独立 Token 与换机导出安全",
            onSuccess = onGranted,
            onError = onDenied
        )
    }

    fun getCurrentServiceTokens(): HubServiceTokens =
        hubAccountVault?.getUnlockedTokensOrNull() ?: HubServiceTokens(
            vikunjaToken = tokenManager.getCachedVikunjaToken(),
            memosToken = tokenManager.getCachedMemosToken(),
            vanblogToken = tokenManager.getCachedVanBlogToken(),
            githubPat = tokenManager.getCachedGithubPat(),
            aiGatewayKey = tokenManager.getCachedDeepSeekApiKey(),
            haloPat = tokenManager.getCachedHaloPat(),
            noticeAdminToken = tokenManager.getCachedNoticeAdminToken(),
            vikunjaBaseUrl = tokenManager.getCachedTodoBaseUrl(),
            memosBaseUrl = tokenManager.getCachedMemosBaseUrl(),
            blogBaseUrl = tokenManager.getCachedBlogBaseUrl(),
            aiBaseUrl = tokenManager.getCachedAiBaseUrl(),
            githubRepo = tokenManager.getCachedGithubRepo()
        )

    fun saveServiceTokens(tokens: HubServiceTokens, onFeedback: (String) -> Unit) {
        val vault = hubAccountVault
        if (vault != null && vault.updateTokens(tokens)) {
            tokenManager.applyUnlockedTokens(tokens)
            syncCredentialFlowsFromTokenManager()
            testConnectivity()
            onFeedback("独立凭据已加密保存并触发连通性检验")
        } else {
            tokenManager.applyUnlockedTokens(tokens)
            syncCredentialFlowsFromTokenManager()
            onFeedback("已刷新内存凭据")
        }
    }

    fun changeMasterPassword(
        oldPassword: String,
        newPassword: String,
        confirmPassword: String,
        onResult: (Boolean, String) -> Unit
    ) {
        val vault = hubAccountVault ?: run {
            onResult(false, "主账号模块不可用")
            return
        }
        when (val res = vault.changeMasterPassword(oldPassword, newPassword, confirmPassword)) {
            is HubAuthResult.Success -> onResult(true, "主密码已更新，全部服务 Token 已重新加密保留")
            is HubAuthResult.LockedOut -> onResult(false, "尝试过多，请 ${res.remainingSeconds} 秒后重试")
            is HubAuthResult.Error -> onResult(false, res.message)
        }
    }

    fun exportEncryptedVaultBackup(passphrase: String): Result<String> =
        hubAccountVault?.exportEncryptedBackup(passphrase)
            ?: Result.failure(IllegalStateException("主账号保险库未就绪"))

    fun importEncryptedVaultBackup(rawJson: String, passphrase: String, onResult: (Boolean, String) -> Unit) {
        val vault = hubAccountVault ?: run {
            onResult(false, "主账号保险库未就绪")
            return
        }
        vault.importEncryptedBackup(rawJson, passphrase).fold(
            onSuccess = { imported ->
                tokenManager.applyUnlockedTokens(imported)
                syncCredentialFlowsFromTokenManager()
                testConnectivity()
                onResult(true, "换机加密凭据已导入并更新至本机保险库")
            },
            onFailure = { err ->
                onResult(false, err.localizedMessage ?: "导入失败")
            }
        )
    }

    fun lockHubSession(clearRemembered: Boolean = false) {
        val currentAcc = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        tokenManager.clearUnlockedTokensInMemory()
        syncCredentialFlowsFromTokenManager()
        hubAccountVault?.lockSession(clearRemembered, account = currentAcc)
        if (clearRemembered) {
            if (!online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount(currentAcc)) {
                brandConfigStore.clear(currentAcc)
            }
            hubAccountsClient?.clearSessionToken(currentAcc)
            online.liukoushuiblog.hub.core.security.HubAccountScope.switchTo(
                appContext,
                online.liukoushuiblog.hub.core.security.HubAccountScope.MAIN_ACCOUNT
            )
            online.liukoushuiblog.hub.core.database.AppDatabaseRuntime.switchTo(
                appContext,
                online.liukoushuiblog.hub.core.security.HubAccountScope.MAIN_ACCOUNT
            )
            brandConfigStore.reloadForCurrentAccount()
            viewModelScope.launch { online.liukoushuiblog.hub.widget.refreshAllWidgets(appContext) }
        }
        privacyLockManager.lockNow()
    }

    private fun syncCredentialFlowsFromTokenManager() {
        _haloPat.value = tokenManager.getCachedHaloPat()
        _vikunjaToken.value = tokenManager.getCachedVikunjaToken()
        _blogBaseUrl.value = tokenManager.getCachedBlogBaseUrl()
        _todoBaseUrl.value = tokenManager.getCachedTodoBaseUrl()
        _memosBaseUrl.value = tokenManager.getCachedMemosBaseUrl()
        _aiBaseUrl.value = tokenManager.getCachedAiBaseUrl()
        _deepSeekApiKey.value = tokenManager.getCachedDeepSeekApiKey()
        _deepSeekModel.value = tokenManager.getCachedDeepSeekModel()
    }

    private val _haloPat = MutableStateFlow("")
    val haloPat: StateFlow<String> = _haloPat.asStateFlow()

    private val _vikunjaToken = MutableStateFlow("")
    val vikunjaToken: StateFlow<String> = _vikunjaToken.asStateFlow()

    private val _blogBaseUrl = MutableStateFlow("")
    val blogBaseUrl: StateFlow<String> = _blogBaseUrl.asStateFlow()

    private val _todoBaseUrl = MutableStateFlow("")
    val todoBaseUrl: StateFlow<String> = _todoBaseUrl.asStateFlow()

    private val _memosBaseUrl = MutableStateFlow("")
    val memosBaseUrl: StateFlow<String> = _memosBaseUrl.asStateFlow()

    private val _aiBaseUrl = MutableStateFlow("")
    val aiBaseUrl: StateFlow<String> = _aiBaseUrl.asStateFlow()

    private val _deepSeekApiKey = MutableStateFlow("")
    val deepSeekApiKey: StateFlow<String> = _deepSeekApiKey.asStateFlow()

    private val _deepSeekModel = MutableStateFlow("")
    val deepSeekModel: StateFlow<String> = _deepSeekModel.asStateFlow()

    fun validateUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return "网址必须以 http:// 或 https:// 开头"
        }
        val withSlash = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        val httpUrl = withSlash.toHttpUrlOrNull() ?: return "请输入合法的 URL 网址"
        if (httpUrl.host.isBlank()) return "网址必须包含有效的主机名"
        // 问题114：AndroidManifest usesCleartextTraffic=false，明文 http 会在运行期被 OkHttp 拒绝。
        // 仅 127.0.0.1/localhost 本机调试例外，其余明确拒绝，避免「保存成功、请求必失败」。
        if (httpUrl.scheme == "http" && httpUrl.host !in setOf("127.0.0.1", "localhost", "::1")) {
            return "已禁用明文 HTTP：请使用 https://（仅本机 127.0.0.1/localhost 调试例外）"
        }
        return null
    }

    val blogUrlError: StateFlow<String?> = _blogBaseUrl
        .map { validateUrl(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val todoUrlError: StateFlow<String?> = _todoBaseUrl
        .map { validateUrl(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val memosUrlError: StateFlow<String?> = combine(_memosBaseUrl, tokenManager.memosTokenFlow) { url, token ->
        val syntaxError = validateUrl(url)
        if (syntaxError != null) {
            syntaxError
        } else if (token.isNotBlank() && url.trim().isBlank()) {
            "已配置日记凭据，请同时填写日记服务地址"
        } else {
            null
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val aiUrlError: StateFlow<String?> = _aiBaseUrl
        .map { validateUrl(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _connectivityStatus = MutableStateFlow(ConnectivityStatus())
    val connectivityStatus: StateFlow<ConnectivityStatus> = _connectivityStatus.asStateFlow()

    private var connectivityJob: Job? = null
    private var downloadJob: Job? = null

    private val fastPingClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    // 检查更新与下载状态
    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _updateInfo = MutableStateFlow<AppUpdateInfo?>(null)
    val updateInfo: StateFlow<AppUpdateInfo?> = _updateInfo.asStateFlow()

    private val _isLatestVersion = MutableStateFlow(false)
    val isLatestVersion: StateFlow<Boolean> = _isLatestVersion.asStateFlow()

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val _downloadProgress = MutableStateFlow(0)
    val downloadProgress: StateFlow<Int> = _downloadProgress.asStateFlow()

    private val _downloadProgressText = MutableStateFlow("")
    val downloadProgressText: StateFlow<String> = _downloadProgressText.asStateFlow()

    private val _downloadedApkFile = MutableStateFlow<File?>(null)
    val downloadedApkFile: StateFlow<File?> = _downloadedApkFile.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    init {
        viewModelScope.launch {
            syncCredentialFlowsFromTokenManager()
            tokenManager.vikunjaTokenFlow.collect { _vikunjaToken.value = it }
        }
        viewModelScope.launch {
            tokenManager.haloPatFlow.collect { _haloPat.value = it }
        }
        viewModelScope.launch {
            tokenManager.deepSeekApiKeyFlow.collect { _deepSeekApiKey.value = it }
        }
    }

    /**
     * 连通性与凭据快速诊断（四路并发探测 + 独立 fast client + 单点超时控制）
     */
    fun testConnectivity() {
        connectivityJob?.cancel()
        connectivityJob = viewModelScope.launch(Dispatchers.IO) {
            val activeJob = coroutineContext[Job]
            _connectivityStatus.value = ConnectivityStatus(
                isTesting = true,
                halo = ServicePingResult(isChecking = true),
                vikunja = ServicePingResult(isChecking = true),
                memos = ServicePingResult(isChecking = true),
                ai = ServicePingResult(isChecking = true)
            )

            val blogBase = _blogBaseUrl.value.trim().ifBlank { AppConfig.DEFAULT_BLOG_BASE_URL }.trimEnd('/')
            val haloPat = _haloPat.value.trim()
            val vanblogToken = tokenManager.getCachedVanBlogToken().trim()
            val todoBase = _todoBaseUrl.value.trim().ifBlank { AppConfig.DEFAULT_TODO_BASE_URL }.trimEnd('/')
            val cleanVikunjaToken = _vikunjaToken.value.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
            val memosBase = _memosBaseUrl.value.trim().ifBlank { AppConfig.DEFAULT_MEMOS_BASE_URL }.trimEnd('/')
            val memosToken = tokenManager.getCachedMemosToken()
            val aiBase = _aiBaseUrl.value.trim().ifBlank { AppConfig.DEFAULT_AI_BASE_URL }.trimEnd('/')
            val aiKey = _deepSeekApiKey.value.trim()

            try {
                runConcurrentConnectivityProbes(
                    client = fastPingClient,
                    blogBase = blogBase,
                    haloPat = haloPat,
                    vanblogToken = vanblogToken,
                    todoBase = todoBase,
                    vikunjaToken = cleanVikunjaToken,
                    memosBase = memosBase,
                    memosToken = memosToken,
                    aiBase = aiBase,
                    aiKey = aiKey,
                    perServiceTimeoutMs = DEFAULT_PING_TIMEOUT_MS,
                    onHalo = { res -> if (connectivityJob === activeJob) _connectivityStatus.update { it.copy(halo = res) } },
                    onVikunja = { res -> if (connectivityJob === activeJob) _connectivityStatus.update { it.copy(vikunja = res) } },
                    onMemos = { res -> if (connectivityJob === activeJob) _connectivityStatus.update { it.copy(memos = res) } },
                    onAi = { res -> if (connectivityJob === activeJob) _connectivityStatus.update { it.copy(ai = res) } }
                )
            } finally {
                if (connectivityJob === activeJob) {
                    _connectivityStatus.update { it.copy(isTesting = false) }
                }
            }
        }
    }

    /**
     * 触发在线检查更新（双源协同：网站源为主，GitHub 为备）
     */
    fun checkUpdate() {
        if (_isCheckingUpdate.value) return
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            _errorMessage.value = null
            _isLatestVersion.value = false

            updateRepository.checkForUpdate()
                .onSuccess { info ->
                    _isCheckingUpdate.value = false
                    if (info.versionCode > BuildConfig.VERSION_CODE) {
                        val cumulativeChangelog = info.getCumulativeChangelog(BuildConfig.VERSION_CODE)
                        _updateInfo.value = info.copy(changelog = cumulativeChangelog)
                    } else {
                        _isLatestVersion.value = true
                    }
                }
                .onFailure { error ->
                    _isCheckingUpdate.value = false
                    _errorMessage.value = "检查更新失败: ${error.localizedMessage ?: "网络异常"}"
                }
        }
    }

    /**
     * 开始下载并自动安装（使用 Job 身份校验防止取消后旧 finally 回写覆盖新任务句柄）
     */
    fun startDownload(context: Context) {
        val info = _updateInfo.value ?: return
        if (downloadJob?.isActive == true) return
        lateinit var job: Job
        job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _isDownloading.value = true
            _downloadProgress.value = 0
            _downloadProgressText.value = "准备连接下载..."

            try {
                updateRepository.downloadApk(
                    downloadUrl = info.downloadUrl,
                    expectedSha256 = info.sha256,
                    expectedFileSizeBytes = info.fileSize
                ) { progress, currentBytes, totalBytes ->
                    if (downloadJob === job) {
                        _downloadProgress.value = progress
                        _downloadProgressText.value = formatDownloadProgressText(progress, currentBytes, totalBytes)
                    }
                }.onSuccess { file ->
                    if (downloadJob === job) {
                        _downloadedApkFile.value = file
                        _downloadProgress.value = 100
                        launchApkInstaller(context, file)
                    }
                }.onFailure { error ->
                    if (downloadJob === job) {
                        _downloadProgressText.value = "下载失败"
                        _errorMessage.value = "下载安装包失败: ${error.localizedMessage ?: "网络中断"}"
                    }
                }
            } catch (_: CancellationException) {
                if (downloadJob === job) {
                    _downloadProgress.value = 0
                    _downloadProgressText.value = ""
                }
            } finally {
                if (downloadJob === job) {
                    _isDownloading.value = false
                    downloadJob = null
                }
            }
        }
        downloadJob = job
        job.start()
    }

    /**
     * 取消正在进行中的更新包下载，重置状态并清理未完成的 .part 残片
     */
    fun cancelDownload() {
        val previousJob = downloadJob
        downloadJob = null
        previousJob?.cancel()
        _isDownloading.value = false
        _downloadProgress.value = 0
        _downloadProgressText.value = ""
        updateRepository.cleanupStaleDownloads(keepFile = _downloadedApkFile.value)
    }

    fun installDownloadedApk(context: Context) {
        val file = _downloadedApkFile.value
        if (file == null || !file.exists()) {
            val feedback = resolveMissingApkFeedback()
            if (feedback.clearDownloadedFile) _downloadedApkFile.value = null
            _downloadProgressText.value = feedback.progressText
            return
        }
        launchApkInstaller(context, file)
    }

    private fun launchApkInstaller(context: Context, file: File) {
        val installed = InstallHelper.installApk(context, file)
        val feedback = resolveInstallLaunchFeedback(
            installed = installed,
            hasPermission = InstallHelper.hasInstallPermission(context)
        )
        _downloadProgressText.value = feedback.progressText
        if (feedback.errorMessage != null) {
            _errorMessage.value = feedback.errorMessage
        }
    }

    fun dismissUpdateDialog() {
        if (_isDownloading.value || downloadJob?.isActive == true) {
            downloadJob?.cancel()
            downloadJob = null
            _isDownloading.value = false
            _downloadProgress.value = 0
        }
        _downloadedApkFile.value?.let { file ->
            try {
                if (file.exists()) file.delete()
            } catch (_: Exception) {}
        }
        updateRepository.cleanupStaleDownloads()
        _updateInfo.value = null
        _downloadedApkFile.value = null
        _downloadProgressText.value = ""
    }

    override fun onCleared() {
        super.onCleared()
        downloadJob?.cancel()
        downloadJob = null
        updateRepository.cleanupStaleDownloads(keepFile = _downloadedApkFile.value)
    }

    fun dismissLatestVersionNotice() {
        _isLatestVersion.value = false
    }

    fun dismissError() {
        _errorMessage.value = null
    }

    companion object {
        internal const val DEFAULT_PING_TIMEOUT_MS = 5_000L

        internal suspend fun runConcurrentConnectivityProbes(
            client: OkHttpClient,
            blogBase: String,
            haloPat: String,
            vanblogToken: String = "",
            todoBase: String,
            vikunjaToken: String,
            memosBase: String,
            memosToken: String,
            aiBase: String,
            aiKey: String,
            perServiceTimeoutMs: Long = DEFAULT_PING_TIMEOUT_MS,
            onHalo: (ServicePingResult) -> Unit,
            onVikunja: (ServicePingResult) -> Unit,
            onMemos: (ServicePingResult) -> Unit,
            onAi: (ServicePingResult) -> Unit
        ) = supervisorScope {
            val haloJob = async {
                val res = pingWithTimeout(perServiceTimeoutMs) {
                    if (vanblogToken.isNotBlank()) {
                        pingEndpointAsync(
                            client = client,
                            url = "$blogBase/api/admin/meta",
                            authHeader = vanblogToken,
                            tokenName = "Token",
                            authHeaderName = "token"
                        )
                    } else {
                        pingEndpointAsync(
                            client = client,
                            url = "$blogBase/api/public/meta",
                            authHeader = null,
                            tokenName = "Token"
                        )
                    }
                }
                onHalo(res)
            }

            val vikunjaJob = async {
                val res = pingWithTimeout(perServiceTimeoutMs) {
                    if (vikunjaToken.isNotBlank()) {
                        pingEndpointAsync(
                            client = client,
                            url = "$todoBase/api/v1/tasks?page=1&per_page=1",
                            authHeader = "Bearer $vikunjaToken",
                            tokenName = "Token"
                        )
                    } else {
                        val infoPing = pingEndpointAsync(
                            client = client,
                            url = "$todoBase/api/v1/info",
                            authHeader = null,
                            tokenName = "Token"
                        )
                        if (infoPing.isSuccess == true) {
                            ServicePingResult(
                                isChecking = false,
                                isSuccess = false,
                                message = "未配置 Token (离线单机模式，多端无法同步)"
                            )
                        } else {
                            infoPing
                        }
                    }
                }
                onVikunja(res)
            }

            val memosJob = async {
                val res = pingWithTimeout(perServiceTimeoutMs) {
                    val memosPrecheck = resolveMemosPingPrecheck(memosBase)
                    if (memosPrecheck != null) {
                        memosPrecheck
                    } else if (memosToken.isNotBlank()) {
                        pingEndpointAsync(
                            client = client,
                            url = "$memosBase/api/v1/memos?pageSize=1",
                            authHeader = "Bearer $memosToken",
                            tokenName = "Token"
                        )
                    } else {
                        pingEndpointAsync(
                            client = client,
                            url = "$memosBase/",
                            authHeader = null,
                            tokenName = "Token"
                        )
                    }
                }
                onMemos(res)
            }

            val aiJob = async {
                val res = pingWithTimeout(perServiceTimeoutMs) {
                    val aiPrecheck = resolveAiPingPrecheck(aiBase, aiKey)
                    if (aiPrecheck != null) {
                        aiPrecheck
                    } else {
                        pingEndpointAsync(
                            client = client,
                            url = "$aiBase/models",
                            authHeader = if (aiKey.startsWith("Bearer ")) aiKey else "Bearer $aiKey",
                            tokenName = "API Key"
                        )
                    }
                }
                onAi(res)
            }

            awaitAll(haloJob, vikunjaJob, memosJob, aiJob)
        }

        private suspend inline fun pingWithTimeout(
            timeoutMs: Long,
            crossinline block: suspend () -> ServicePingResult
        ): ServicePingResult {
            val start = System.currentTimeMillis()
            return try {
                withTimeout(timeoutMs) { block() }
            } catch (_: TimeoutCancellationException) {
                val cost = System.currentTimeMillis() - start
                ServicePingResult(
                    isChecking = false,
                    isSuccess = false,
                    message = "探测超时 (${cost}ms)"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val cost = System.currentTimeMillis() - start
                ServicePingResult(
                    isChecking = false,
                    isSuccess = false,
                    message = "连接失败 (${e.localizedMessage ?: "异常"}, ${cost}ms)"
                )
            }
        }

        private suspend fun pingEndpointAsync(
            client: OkHttpClient,
            url: String,
            authHeader: String?,
            tokenName: String = "凭据",
            authHeaderName: String = "Authorization"
        ): ServicePingResult {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return ServicePingResult(
                    isChecking = false,
                    isSuccess = false,
                    message = "未配置有效服务地址"
                )
            }
            val start = System.currentTimeMillis()
            val reqBuilder = Request.Builder().url(url).get()
            if (!authHeader.isNullOrBlank()) {
                reqBuilder.header(authHeaderName, authHeader)
            }
            val call = client.newCall(reqBuilder.build())
            return suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isActive) return
                        val cost = System.currentTimeMillis() - start
                        cont.resume(
                            ServicePingResult(
                                isChecking = false,
                                isSuccess = false,
                                message = "连接失败 (${e.localizedMessage ?: "超时"}, ${cost}ms)"
                            )
                        )
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            if (!cont.isActive) return
                            val cost = System.currentTimeMillis() - start
                            val result = when (res.code) {
                                200 -> ServicePingResult(
                                    isChecking = false,
                                    isSuccess = true,
                                    message = if (authHeader.isNullOrBlank() && url.contains("ai.example.com")) {
                                        "服务在线 (内置免密, 200, ${cost}ms)"
                                    } else if (authHeader.isNullOrBlank()) {
                                        "服务在线 (200, ${cost}ms)"
                                    } else {
                                        "凭据与服务正常 (200, ${cost}ms)"
                                    }
                                )
                                401 -> ServicePingResult(
                                    isChecking = false,
                                    isSuccess = false,
                                    message = formatAuthFailureMessage(tokenName, url, cost)
                                )
                                else -> ServicePingResult(
                                    isChecking = false,
                                    isSuccess = false,
                                    message = "响应异常 (${res.code}, ${cost}ms)"
                                )
                            }
                            cont.resume(result)
                        }
                    }
                })
            }
        }

        internal data class ApkInstallFeedback(
            val clearDownloadedFile: Boolean,
            val progressText: String,
            val errorMessage: String? = null
        )

        internal fun resolveMissingApkFeedback(): ApkInstallFeedback = ApkInstallFeedback(
            clearDownloadedFile = true,
            progressText = "安装包已失效，请重新下载"
        )

        internal fun resolveInstallLaunchFeedback(installed: Boolean, hasPermission: Boolean): ApkInstallFeedback = when {
            installed -> ApkInstallFeedback(
                clearDownloadedFile = false,
                progressText = "已启动系统安装程序"
            )
            !hasPermission -> ApkInstallFeedback(
                clearDownloadedFile = false,
                progressText = "请先开启「允许安装未知应用」权限，开启后返回点击「立即安装」"
            )
            else -> ApkInstallFeedback(
                clearDownloadedFile = false,
                progressText = "拉起系统安装程序失败，请重新下载或手动安装",
                errorMessage = "拉起系统安装程序失败"
            )
        }

        internal fun formatDownloadProgressText(
            progress: Int,
            currentBytes: Long,
            totalBytes: Long
        ): String {
            val currentMb = currentBytes / (1024.0 * 1024.0)
            return if (progress >= 0 && totalBytes > 0L) {
                val totalMb = totalBytes / (1024.0 * 1024.0)
                String.format(
                    Locale.getDefault(),
                    "已下载 %d%% (%.1f MB / %.1f MB)",
                    progress,
                    currentMb,
                    totalMb
                )
            } else {
                String.format(
                    Locale.getDefault(),
                    "正在下载 (已下载 %.1f MB)",
                    currentMb
                )
            }
        }

        fun formatAuthFailureMessage(tokenName: String, url: String, cost: Long): String {
            val hint = when (tokenName) {
                "PAT" -> "PAT失效"
                "API Key" -> "API Key无效"
                "Token" -> if (url.contains("memos")) "Token失效，请在日记页重新登录" else "Token失效"
                else -> "凭据失效"
            }
            return "鉴权失败: $hint (401, ${cost}ms)"
        }

        fun resolveMemosPingPrecheck(memosBase: String): ServicePingResult? {
            if (memosBase.isBlank()) {
                return ServicePingResult(isChecking = false, isSuccess = null, message = "未配置 (单机离线)")
            }
            return null
        }

        fun resolveAiPingPrecheck(aiBase: String, aiKey: String): ServicePingResult? {
            if (aiBase.isBlank()) {
                return ServicePingResult(isChecking = false, isSuccess = null, message = "未配置接口地址")
            }
            // 若为自建服务端免密端点（如 ai.example.com），服务端自带免密鉴权，允许直接发起真实连通性测试
            if (aiBase.contains("ai.example.com")) {
                return null
            }
            if (aiKey.isBlank()) {
                return ServicePingResult(isChecking = false, isSuccess = null, message = "未配置 (本地解析)")
            }
            return null
        }
    }
}
