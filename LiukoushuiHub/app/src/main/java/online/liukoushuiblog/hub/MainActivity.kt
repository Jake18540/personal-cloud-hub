package online.liukoushuiblog.hub

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import online.liukoushuiblog.hub.core.datastore.AppThemeMode
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.core.network.ClientVersionGateState
import online.liukoushuiblog.hub.core.security.HubAuthPhase
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.ui.auth.HubAuthViewModel
import online.liukoushuiblog.hub.ui.auth.UnifiedLoginScreen
import online.liukoushuiblog.hub.ui.navigation.HubApp
import online.liukoushuiblog.hub.ui.theme.LiukoushuiHubTheme
import online.liukoushuiblog.hub.widget.QuickCaptureGlanceWidget
import online.liukoushuiblog.hub.widget.QuickLaunchRequest
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * 主页面入口：继承 [FragmentActivity] 以原生支持 [androidx.biometric.BiometricPrompt] 生物识别/PIN 隐私锁。
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var uiPreferenceStore: UiPreferenceStore

    @Inject
    lateinit var privacyLockManager: PrivacyLockManager

    @Inject
    lateinit var clientVersionGateState: ClientVersionGateState

    private val launchSeqGenerator = AtomicLong(0L)
    private var pendingQuickLaunch by mutableStateOf<QuickLaunchRequest?>(null)
    private var requestedInitialTab by mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        lifecycleScope.launch {
            privacyLockManager.syncInitialLockState()
        }

        // 关键性能优化：在主线程空闲时静默预热 Chromium WebView 内核，消除打开VanBlog与后台的 800ms 冷启动卡顿
        android.os.Looper.myQueue().addIdleHandler {
            try {
                android.webkit.WebView(applicationContext).destroy()
            } catch (_: Exception) { }
            false
        }

        setContent {
            val themeMode by uiPreferenceStore.themeModeFlow.collectAsState(initial = AppThemeMode.SYSTEM)
            val dynamicColor by uiPreferenceStore.dynamicColorFlow.collectAsState(initial = true)
            val secureScreen by privacyLockManager.secureScreenEnabledFlow.collectAsState(initial = false)
            val lockMode by privacyLockManager.lockModeFlow.collectAsState(initial = PrivacyLockMode.OFF)
            val isAppUnlocked by privacyLockManager.isAppUnlocked.collectAsState()
            val authViewModel: HubAuthViewModel = hiltViewModel()
            val authState by authViewModel.uiState.collectAsState()
            val brandConfig by authViewModel.brandConfig.collectAsState()
            val retirementState by clientVersionGateState.state.collectAsState()

            LaunchedEffect(secureScreen) {
                if (secureScreen) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            val darkTheme = when (themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            LiukoushuiHubTheme(
                darkTheme = darkTheme,
                dynamicColor = dynamicColor,
                brandAccentColor = online.liukoushuiblog.hub.ui.theme.parseBrandAccentColor(brandConfig.color)
            ) {
                if (retirementState.retired) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { /* 旧版停用强制拦截不可跳过 */ },
                        title = { Text("当前版本已停止服务") },
                        text = {
                            Text(
                                retirementState.message.ifBlank {
                                    "服务器已完成凭据轮换，当前客户端已失效，请升级至 v1.5.15 以上版本后重新登录。"
                                }
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    requestedInitialTab = 3
                                    val openSettingsIntent = Intent(
                                        Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://example.com/download")
                                    )
                                    startActivity(openSettingsIntent)
                                }
                            ) {
                                Text("前往下载新版")
                            }
                        }
                    )
                }

                val needsHubAuth = authState.phase != HubAuthPhase.UNLOCKED ||
                    authState.pendingRecoveryCodeToSave != null ||
                    authState.needsTokenSetupWizard

                if (needsHubAuth) {
                    UnifiedLoginScreen(
                        state = authState,
                        activity = this@MainActivity,
                        onCreateAccount = authViewModel::createAccount,
                        onLoginWithPassword = authViewModel::loginWithServerPassword,
                        onToggleRememberLogin = authViewModel::updateRememberLogin,
                        onTriggerBiometric = { act, silent -> authViewModel.triggerBiometricUnlock(act, silent) },
                        onResetWithRecoveryCode = authViewModel::resetPasswordWithRecoveryCode,
                        onConfirmRecoveryCodeSaved = authViewModel::confirmRecoveryCodeSaved,
                        onSaveAndVerifyTokens = authViewModel::saveAndVerifyTokens,
                        onSkipTokenWizard = authViewModel::skipTokenSetupWizard,
                        onRequestApplyEmailCode = authViewModel::requestApplyEmailCode,
                        onVerifyApplyEmailCode = authViewModel::verifyApplyEmailCode,
                        onSubmitAccountApplication = authViewModel::submitAccountApplication,
                        onUploadApplyIcon = authViewModel::uploadApplyIcon,
                        onResetApplyDialog = authViewModel::resetApplyDialogState,
                        onRequestServerPasswordReset = authViewModel::requestServerPasswordReset,
                        onConfirmServerPasswordReset = authViewModel::confirmServerPasswordReset,
                        onResetServerPasswordDialog = authViewModel::resetServerPasswordDialogState,
                        initialTokens = authViewModel.getCurrentTokens(),
                        darkTheme = darkTheme
                    )
                } else if (PrivacyLockManager.shouldRequireAppUnlock(lockMode, isAppUnlocked)) {
                    AppPrivacyLockScreen(
                        activity = this@MainActivity,
                        privacyLockManager = privacyLockManager
                    )
                } else {
                    HubApp(
                        initialTab = requestedInitialTab,
                        quickLaunchRequest = pendingQuickLaunch,
                        onQuickLaunchConsumed = {
                            pendingQuickLaunch = null
                            requestedInitialTab = null
                        },
                        privacyLockManager = privacyLockManager
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        privacyLockManager.evaluateForegroundRelock(SystemClock.elapsedRealtime())
    }

    override fun onResume() {
        super.onResume()

        // 核心优化 1: 从后台切回前台时，主动清空 OkHttp 连接池中的空闲/死连接，避免复用因后台挂起被远端断开的 Socket
        try {
            okHttpClient.connectionPool.evictAll()
        } catch (_: Exception) { }
    }

    override fun onStop() {
        super.onStop()
        privacyLockManager.markMovedToBackground(SystemClock.elapsedRealtime())
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val quickAction = QuickCaptureGlanceWidget.parseQuickCaptureAction(incoming)
        if (quickAction != null) {
            requestedInitialTab = quickAction.tabIndex
            pendingQuickLaunch = QuickLaunchRequest(
                action = quickAction,
                requestSeq = launchSeqGenerator.incrementAndGet()
            )
            incoming.removeExtra(QuickCaptureGlanceWidget.EXTRA_QUICK_ACTION)
            incoming.data = null
            return
        }
        val targetRoute = incoming.getStringExtra(QuickCaptureGlanceWidget.EXTRA_NAVIGATE_TO)
        when (targetRoute) {
            "todo" -> {
                requestedInitialTab = 1
                incoming.removeExtra(QuickCaptureGlanceWidget.EXTRA_NAVIGATE_TO)
            }
            "settings" -> {
                requestedInitialTab = 0
                incoming.removeExtra(QuickCaptureGlanceWidget.EXTRA_NAVIGATE_TO)
            }
        }
    }
}

@Composable
private fun AppPrivacyLockScreen(
    activity: FragmentActivity,
    privacyLockManager: PrivacyLockManager
) {
    var authError by remember { mutableStateOf<String?>(null) }
    var lastAutoAttemptAt by remember { mutableLongStateOf(0L) }

    val triggerPrompt: () -> Unit = {
        privacyLockManager.authenticate(
            activity = activity,
            title = "解锁 LiuKoushui",
            subtitle = "请验证指纹、面容或系统锁屏密码",
            onSuccess = {
                authError = null
                privacyLockManager.unlockAll()
            },
            onError = { err ->
                authError = err
            }
        )
    }

    LaunchedEffect(Unit) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoAttemptAt > 1000L) {
            lastAutoAttemptAt = now
            triggerPrompt()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(22.dp)
                        .size(44.dp)
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "LiuKoushui 已锁定",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "隐私保护已开启，请验证身份以继续访问",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!authError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = authError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Button(onClick = triggerPrompt) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text("验证身份解锁")
            }
        }
    }
}
