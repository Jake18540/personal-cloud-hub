package online.liukoushuiblog.hub.core.security

import android.content.Context
import android.os.Looper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.fragment.app.FragmentActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

private val Context.privacyDataStore: DataStore<Preferences> by preferencesDataStore(name = "hub_privacy_lock")

enum class PrivacyLockMode(val label: String, val summary: String) {
    OFF("关闭", "无需验证即可直接浏览"),
    MEMOS_ONLY("仅随手日记", "打开私密日记页时验证指纹/面容/锁屏密码"),
    FULL_APP("全应用锁定", "冷启动或切回前台超时后全应用锁定（紧急闹钟提醒不受影响）")
}

/**
 * 生物识别隐私锁管理器：
 * 支持 `OFF / MEMOS_ONLY / FULL_APP` 模式、后台重锁宽限时间与 `FLAG_SECURE` 防窥屏，
 * 自动允许 `BIOMETRIC_STRONG or BIOMETRIC_WEAK or DEVICE_CREDENTIAL` 兜底，防止无指纹时锁定用户。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
open class PrivacyLockManager private constructor(
    private val context: Context?,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, false)

    constructor() : this(null, true)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val testLockMode = MutableStateFlow(PrivacyLockMode.OFF)
    private val testRelockDelaySec = MutableStateFlow(0)
    private val testSecureScreen = MutableStateFlow(false)

    private val _isAppUnlocked = MutableStateFlow(false)
    val isAppUnlocked: StateFlow<Boolean> = _isAppUnlocked.asStateFlow()

    private val _isMemosUnlocked = MutableStateFlow(false)
    val isMemosUnlocked: StateFlow<Boolean> = _isMemosUnlocked.asStateFlow()

    @Volatile
    private var backgroundEnteredElapsedMs: Long? = null

    @Volatile
    private var cachedRelockDelaySeconds: Int = 0

    /** A4：隐私锁配置按账号隔离（切号不再继承旧账号的锁设置）。 */
    private val accountFlow = MutableStateFlow(HubAccountScope.currentAccount())

    private fun keyLockMode(account: String = accountFlow.value): Preferences.Key<String> =
        stringPreferencesKey(scopedKeyName(KEY_LOCK_MODE.name, account))

    private fun keyRelockDelay(account: String = accountFlow.value): Preferences.Key<Int> =
        intPreferencesKey(scopedKeyName(KEY_RELOCK_DELAY_SEC.name, account))

    private fun keySecureScreen(account: String = accountFlow.value): Preferences.Key<Boolean> =
        booleanPreferencesKey(scopedKeyName(KEY_SECURE_SCREEN.name, account))

    /** 账号切换后调用：重置解锁态并切到新账号的隐私锁配置。 */
    fun bindAccount(account: String) {
        val clean = HubAccountScope.normalizeAccountId(account)
        if (clean == accountFlow.value) return
        accountFlow.value = clean
        lockNow()
        scope.launch { syncInitialLockState() }
    }

    val lockModeFlow: Flow<PrivacyLockMode>
        get() = accountFlow.flatMapLatest { acc ->
            context?.privacyDataStore?.data?.map { prefs ->
                // 兼容旧全局键：仅主账号继承历史全局设置，朋友账号一律默认 OFF
                val scoped = prefs[keyLockMode(acc)]
                val fallback = if (shouldInheritLegacyKey(acc)) prefs[KEY_LOCK_MODE] else null
                parseLockMode(scoped ?: fallback)
            } ?: testLockMode
        }

    val relockDelaySecondsFlow: Flow<Int>
        get() = accountFlow.flatMapLatest { acc ->
            (context?.privacyDataStore?.data?.map { prefs ->
                val scoped = prefs[keyRelockDelay(acc)]
                val fallback = if (shouldInheritLegacyKey(acc)) prefs[KEY_RELOCK_DELAY_SEC] else null
                scoped ?: fallback ?: 0
            } ?: testRelockDelaySec).onEach { cachedRelockDelaySeconds = it }
        }

    val secureScreenEnabledFlow: Flow<Boolean>
        get() = accountFlow.flatMapLatest { acc ->
            context?.privacyDataStore?.data?.map { prefs ->
                val scoped = prefs[keySecureScreen(acc)]
                val fallback = if (shouldInheritLegacyKey(acc)) prefs[KEY_SECURE_SCREEN] else null
                scoped ?: fallback ?: false
            } ?: testSecureScreen
        }

    val lockModeState: StateFlow<PrivacyLockMode> = lockModeFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = PrivacyLockMode.OFF
    )

    val relockDelaySecondsState: StateFlow<Int> = relockDelaySecondsFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = 0
    )

    suspend fun setLockMode(mode: PrivacyLockMode) {
        if (mode != PrivacyLockMode.OFF) {
            _isAppUnlocked.value = true
            _isMemosUnlocked.value = true
        }
        val ctx = context ?: run {
            testLockMode.value = mode
            return
        }
        ctx.privacyDataStore.edit { it[keyLockMode()] = mode.name }
    }

    suspend fun setRelockDelaySeconds(seconds: Int) {
        val coerced = seconds.coerceAtLeast(0)
        cachedRelockDelaySeconds = coerced
        val ctx = context ?: run {
            testRelockDelaySec.value = coerced
            return
        }
        ctx.privacyDataStore.edit { it[keyRelockDelay()] = coerced }
    }

    suspend fun setSecureScreenEnabled(enabled: Boolean) {
        val ctx = context ?: run {
            testSecureScreen.value = enabled
            return
        }
        ctx.privacyDataStore.edit { it[keySecureScreen()] = enabled }
    }

    fun markMovedToBackground(nowElapsedMs: Long) {
        backgroundEnteredElapsedMs = nowElapsedMs
    }

    fun evaluateForegroundRelock(nowElapsedMs: Long) {
        val bgAt = backgroundEnteredElapsedMs ?: return
        backgroundEnteredElapsedMs = null
        if (shouldRelockAfterBackground(bgAt, nowElapsedMs, cachedRelockDelaySeconds)) {
            lockNow()
        }
    }

    suspend fun syncInitialLockState() {
        val mode = lockModeFlow.first()
        cachedRelockDelaySeconds = relockDelaySecondsFlow.first()
        if (mode == PrivacyLockMode.OFF) {
            _isAppUnlocked.value = true
            _isMemosUnlocked.value = true
        }
    }

    fun unlockAll() {
        _isAppUnlocked.value = true
        _isMemosUnlocked.value = true
    }

    fun unlockMemos() {
        _isMemosUnlocked.value = true
    }

    fun lockNow() {
        _isAppUnlocked.value = false
        _isMemosUnlocked.value = false
    }

    fun canAuthenticateBiometricOrCredential(ctx: Context): Boolean {
        val manager = BiometricManager.from(ctx)
        return manager.canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (!canAuthenticateBiometricOrCredential(activity)) {
            onError("系统未设置锁屏密码、指纹或面容，请先在系统安全设置中开启屏幕锁定")
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        onError(errString.toString().ifBlank { "身份验证失败，请重试" })
                    }
                }
            }
        )
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            prompt.authenticate(promptInfo)
        } else {
            activity.runOnUiThread { prompt.authenticate(promptInfo) }
        }
    }

    companion object {
        const val ALLOWED_AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL

        private val KEY_LOCK_MODE = stringPreferencesKey("lock_mode")
        private val KEY_RELOCK_DELAY_SEC = intPreferencesKey("relock_delay_seconds")
        private val KEY_SECURE_SCREEN = booleanPreferencesKey("secure_screen_enabled")

        /** A4：隐私锁配置按账号隔离的键名（主账号保留历史全局键做兼容回退）。 */
        internal fun scopedKeyName(base: String, account: String): String =
            "${base}_${HubAccountScope.normalizeAccountId(account)}"

        /** 仅主账号继承历史全局键；朋友账号不继承，默认 OFF。 */
        internal fun shouldInheritLegacyKey(account: String): Boolean =
            HubAccountScope.isMainAccount(account)

        internal fun parseLockMode(raw: String?): PrivacyLockMode =
            PrivacyLockMode.entries.firstOrNull { it.name == raw } ?: PrivacyLockMode.OFF

        internal fun shouldRequireAppUnlock(mode: PrivacyLockMode, isUnlocked: Boolean): Boolean =
            mode == PrivacyLockMode.FULL_APP && !isUnlocked

        internal fun shouldRequireMemosUnlock(mode: PrivacyLockMode, isMemosUnlocked: Boolean): Boolean =
            mode == PrivacyLockMode.MEMOS_ONLY && !isMemosUnlocked

        internal fun shouldRelockAfterBackground(
            backgroundElapsedMs: Long,
            currentElapsedMs: Long,
            delaySeconds: Int
        ): Boolean {
            if (delaySeconds <= 0) return true
            val delta = (currentElapsedMs - backgroundElapsedMs).coerceAtLeast(0L)
            return delta >= delaySeconds * 1000L
        }
    }
}
