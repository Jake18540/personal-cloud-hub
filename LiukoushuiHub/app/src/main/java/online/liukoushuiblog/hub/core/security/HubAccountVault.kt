package online.liukoushuiblog.hub.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.common.AppConfig
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class HubServiceTokens(
    val vikunjaToken: String = "",
    val memosToken: String = "",
    val vanblogToken: String = "",
    val githubPat: String = "",
    val aiGatewayKey: String = "",
    val haloPat: String = "",
    val noticeAdminToken: String = "",
    val vikunjaBaseUrl: String = AppConfig.DEFAULT_TODO_BASE_URL,
    val memosBaseUrl: String = AppConfig.DEFAULT_MEMOS_BASE_URL,
    val blogBaseUrl: String = AppConfig.DEFAULT_BLOG_BASE_URL,
    val aiBaseUrl: String = AppConfig.DEFAULT_AI_BASE_URL,
    val githubRepo: String = "",
    /** 私有待办库的默认项目 id（todo_login 返回并保存；0 时回落 1）。 */
    val todoProjectId: Long = 0L
)

@Serializable
data class StoredVaultRecord(
    val username: String = HubAccountVault.HUB_ADMIN_USERNAME,
    val kdfIterations: Int = HubAccountVault.DEFAULT_KDF_ITERATIONS,
    val saltBase64: String,
    val authVerifierHashBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String,
    val recoverySaltBase64: String,
    val recoveryHashBase64: String,
    val rememberLogin: Boolean = true,
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
data class KeystoreSessionBlob(
    val ivBase64: String,
    val ciphertextBase64: String,
    val ownerAccount: String = HubAccountVault.HUB_ADMIN_USERNAME
)

@Serializable
data class PendingTokenOverlayBlob(
    val ivBase64: String,
    val ciphertextBase64: String,
    val updatedAtEpochMs: Long,
    val ownerAccount: String = HubAccountVault.HUB_ADMIN_USERNAME
)

@Serializable
data class ExportedHubVault(
    val format: String = "hub-creds-v1",
    val username: String = HubAccountVault.HUB_ADMIN_USERNAME,
    val kdfIterations: Int = HubAccountVault.DEFAULT_KDF_ITERATIONS,
    val saltBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String,
    val exportedAtEpochMs: Long
)

enum class HubAuthPhase {
    NEEDS_SETUP,
    LOCKED,
    UNLOCKED
}

sealed interface HubAuthResult {
    data class Success(val tokens: HubServiceTokens, val recoveryCode: String? = null) : HubAuthResult
    data class LockedOut(val remainingSeconds: Long) : HubAuthResult
    data class Error(val message: String, val failedAttempts: Int = 0) : HubAuthResult
}

interface HubVaultStorage {
    fun readMainVault(): String?
    fun writeMainVault(content: String)
    fun readKeystoreSession(account: String = HubAccountVault.HUB_ADMIN_USERNAME): String?
    fun writeKeystoreSession(content: String?, account: String = HubAccountVault.HUB_ADMIN_USERNAME)
    fun readPendingSyncBlob(): String? = null
    fun writePendingSyncBlob(content: String?) {}
}

interface HubKeystoreCrypto {
    fun isAvailable(): Boolean
    fun encrypt(plaintext: ByteArray): KeystoreSessionBlob
    fun decrypt(blob: KeystoreSessionBlob): ByteArray
    fun deleteKey()
}

internal class FileHubVaultStorage(private val dir: File) : HubVaultStorage {
    private val mainFile = File(dir, "hub_account_vault.json")
    private val sessionFile = File(dir, "hub_keystore_session.json")
    private val pendingSyncFile = File(dir, "hub_pending_token_sync.json")

    private fun sessionFileFor(account: String): File {
        val clean = account.trim()
        return if (clean.isBlank() || clean.equals(HubAccountVault.HUB_ADMIN_USERNAME, ignoreCase = false)) {
            sessionFile
        } else {
            val safe = clean.replace(Regex("[^A-Za-z0-9_-]"), "_")
            File(dir, "hub_keystore_session_${safe}.json")
        }
    }

    override fun readMainVault(): String? = if (mainFile.isFile) mainFile.readText(Charsets.UTF_8) else null

    override fun writeMainVault(content: String) {
        dir.mkdirs()
        val tmp = File(dir, "${mainFile.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(mainFile)) {
            mainFile.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    override fun readKeystoreSession(account: String): String? {
        val target = sessionFileFor(account)
        return if (target.isFile) target.readText(Charsets.UTF_8) else null
    }

    override fun writeKeystoreSession(content: String?, account: String) {
        val target = sessionFileFor(account)
        if (content == null) {
            if (target.exists()) target.delete()
            return
        }
        dir.mkdirs()
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    override fun readPendingSyncBlob(): String? = if (pendingSyncFile.isFile) pendingSyncFile.readText(Charsets.UTF_8) else null

    override fun writePendingSyncBlob(content: String?) {
        if (content == null) {
            if (pendingSyncFile.exists()) pendingSyncFile.delete()
            return
        }
        dir.mkdirs()
        val tmp = File(dir, "${pendingSyncFile.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(pendingSyncFile)) {
            pendingSyncFile.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

internal class InMemoryHubVaultStorage : HubVaultStorage {
    private var main: String? = null
    private val sessions: MutableMap<String, String> = mutableMapOf()
    private var pendingSync: String? = null
    private fun normKey(account: String): String {
        val clean = account.trim()
        return if (clean.isBlank()) HubAccountVault.HUB_ADMIN_USERNAME else clean
    }
    override fun readMainVault(): String? = main
    override fun writeMainVault(content: String) { main = content }
    override fun readKeystoreSession(account: String): String? = sessions[normKey(account)]
    override fun writeKeystoreSession(content: String?, account: String) {
        val k = normKey(account)
        if (content == null) sessions.remove(k) else sessions[k] = content
    }
    override fun readPendingSyncBlob(): String? = pendingSync
    override fun writePendingSyncBlob(content: String?) { pendingSync = content }
}

internal class AndroidKeystoreCrypto(
    private val keyAlias: String = "HubBiometricSessionAesKey"
) : HubKeystoreCrypto {
    override fun isAvailable(): Boolean = try {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        true
    } catch (_: Exception) {
        false
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plaintext: ByteArray): KeystoreSessionBlob {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plaintext)
        return KeystoreSessionBlob(
            ivBase64 = Base64.getEncoder().encodeToString(cipher.iv),
            ciphertextBase64 = Base64.getEncoder().encodeToString(ct)
        )
    }

    override fun decrypt(blob: KeystoreSessionBlob): ByteArray {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = ks.getKey(keyAlias, null) as? SecretKey
            ?: throw IllegalStateException("Keystore key missing")
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val iv = Base64.getDecoder().decode(blob.ivBase64)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(Base64.getDecoder().decode(blob.ciphertextBase64))
    }

    override fun deleteKey() {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(keyAlias)) {
                ks.deleteEntry(keyAlias)
            }
        } catch (_: Exception) { }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

internal class SoftwareKeystoreCrypto : HubKeystoreCrypto {
    private var secretKey: SecretKeySpec? = null
    override fun isAvailable(): Boolean = true
    override fun encrypt(plaintext: ByteArray): KeystoreSessionBlob {
        val key = secretKey ?: SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also {
            secretKey = it
        }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext)
        return KeystoreSessionBlob(
            ivBase64 = Base64.getEncoder().encodeToString(iv),
            ciphertextBase64 = Base64.getEncoder().encodeToString(ct)
        )
    }

    override fun decrypt(blob: KeystoreSessionBlob): ByteArray {
        val key = secretKey ?: throw IllegalStateException("Software key missing")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(blob.ivBase64)))
        return cipher.doFinal(Base64.getDecoder().decode(blob.ciphertextBase64))
    }

    override fun deleteKey() {
        secretKey = null
    }
}

@Singleton
class HubAccountVault internal constructor(
    private val storage: HubVaultStorage,
    private val keystoreCrypto: HubKeystoreCrypto,
    private val nowEpochMsProvider: () -> Long,
    private val kdfIterations: Int = DEFAULT_KDF_ITERATIONS
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        storage = FileHubVaultStorage(File(context.noBackupFilesDir, "hub_vault")),
        keystoreCrypto = AndroidKeystoreCrypto(),
        nowEpochMsProvider = { System.currentTimeMillis() },
        kdfIterations = DEFAULT_KDF_ITERATIONS
    )

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _authPhase = MutableStateFlow(computeInitialPhase())
    val authPhase: StateFlow<HubAuthPhase> = _authPhase.asStateFlow()

    private var unlockedTokens: HubServiceTokens? = null
    private var cachedMasterKeyBytes: ByteArray? = null
    @Volatile private var manuallyLocked: Boolean = false
    @Volatile private var transientRememberLogin: Boolean = true

    private fun computeInitialPhase(): HubAuthPhase =
        if (storage.readMainVault().isNullOrBlank() &&
            storage.readKeystoreSession(HubAccountScope.currentAccount()).isNullOrBlank() &&
            storage.readKeystoreSession(HUB_ADMIN_USERNAME).isNullOrBlank()
        ) {
            HubAuthPhase.NEEDS_SETUP
        } else {
            HubAuthPhase.LOCKED
        }

    fun refreshPhase(): HubAuthPhase = synchronized(lock) {
        val cur = HubAccountScope.currentAccount()
        val phase = when {
            unlockedTokens != null -> HubAuthPhase.UNLOCKED
            storage.readMainVault().isNullOrBlank() &&
                storage.readKeystoreSession(cur).isNullOrBlank() &&
                storage.readKeystoreSession(HUB_ADMIN_USERNAME).isNullOrBlank() -> HubAuthPhase.NEEDS_SETUP
            else -> HubAuthPhase.LOCKED
        }
        _authPhase.value = phase
        phase
    }

    fun hasAccount(): Boolean = !storage.readMainVault().isNullOrBlank()

    fun isRememberLoginEnabled(): Boolean = readVaultRecord()?.rememberLogin ?: transientRememberLogin

    fun isManuallyLocked(): Boolean = manuallyLocked

    fun hasQuickUnlockSession(account: String = HUB_ADMIN_USERNAME): Boolean =
        !storage.readKeystoreSession(account).isNullOrBlank() && keystoreCrypto.isAvailable()

    fun getRemainingLockoutSeconds(): Long = synchronized(lock) {
        val record = readVaultRecord() ?: return 0L
        val diff = record.lockoutUntilEpochMs - nowEpochMsProvider()
        if (diff > 0L) (diff + 999L) / 1000L else 0L
    }

    fun getUnlockedTokensOrNull(): HubServiceTokens? = synchronized(lock) { unlockedTokens }

    fun createAccount(
        username: String,
        password: String,
        confirmPassword: String,
        rememberLogin: Boolean = true
    ): HubAuthResult = synchronized(lock) {
        if (!username.trim().equals(HUB_ADMIN_USERNAME, ignoreCase = false)) {
            return HubAuthResult.Error("管理员账号必须为 $HUB_ADMIN_USERNAME")
        }
        if (hasAccount()) {
            return HubAuthResult.Error("Hub 主账号已初始化，请直接登录")
        }
        val pwValidation = validatePassword(password, confirmPassword)
        if (pwValidation != null) {
            return HubAuthResult.Error(pwValidation)
        }

        val initialTokens = HubServiceTokens()
        val recoveryCode = generateRecoveryCode()
        persistNewVault(
            password = password,
            tokens = initialTokens,
            recoveryCode = recoveryCode,
            rememberLogin = rememberLogin
        )
        unlockedTokens = initialTokens
        if (rememberLogin) {
            saveKeystoreSession(initialTokens, HUB_ADMIN_USERNAME)
        } else {
            storage.writeKeystoreSession(null)
        }
        manuallyLocked = false
        _authPhase.value = HubAuthPhase.UNLOCKED
        HubAuthResult.Success(tokens = initialTokens, recoveryCode = recoveryCode)
    }

    fun loginWithPassword(
        username: String,
        password: String,
        rememberLogin: Boolean
    ): HubAuthResult = synchronized(lock) {
        if (!username.trim().equals(HUB_ADMIN_USERNAME, ignoreCase = false)) {
            return HubAuthResult.Error("账号不存在，请使用管理员账号 $HUB_ADMIN_USERNAME")
        }
        val record = readVaultRecord() ?: return HubAuthResult.Error("尚未创建主账号，请先初始化")
        val remaining = getRemainingLockoutSeconds()
        if (remaining > 0L) {
            return HubAuthResult.LockedOut(remaining)
        }

        val salt = Base64.getDecoder().decode(record.saltBase64)
        val derived = deriveKeys(password, salt, record.kdfIterations)
        val expectedVerifier = Base64.getDecoder().decode(record.authVerifierHashBase64)
        if (!MessageDigest.isEqual(derived.authVerifierHash, expectedVerifier)) {
            val newFailed = record.failedAttempts + 1
            val backoffMs = computeLockoutDurationMs(newFailed)
            val lockUntil = if (backoffMs > 0L) nowEpochMsProvider() + backoffMs else 0L
            writeVaultRecord(
                record.copy(
                    failedAttempts = newFailed,
                    lockoutUntilEpochMs = lockUntil,
                    updatedAtEpochMs = nowEpochMsProvider()
                )
            )
            return if (backoffMs > 0L) {
                HubAuthResult.LockedOut((backoffMs + 999L) / 1000L)
            } else {
                val leftBeforeLock = 3 - newFailed
                HubAuthResult.Error("主密码错误（还可连续尝试 $leftBeforeLock 次）", newFailed)
            }
        }

        val decryptedBase = decryptTokensWithAesKey(
            aesKey = derived.kekBytes,
            ivBase64 = record.ivBase64,
            ciphertextBase64 = record.ciphertextBase64
        )
        val pendingOverlay = readAndConsumePendingSyncOverlay(record.updatedAtEpochMs, record.username)
        val decrypted = pendingOverlay ?: decryptedBase
        cachedMasterKeyBytes = derived.kekBytes
        unlockedTokens = decrypted
        val (nextIv, nextCipher) = if (pendingOverlay != null) {
            encryptTokensWithAesKey(derived.kekBytes, decrypted)
        } else {
            record.ivBase64 to record.ciphertextBase64
        }
        writeVaultRecord(
            record.copy(
                ivBase64 = nextIv,
                ciphertextBase64 = nextCipher,
                rememberLogin = rememberLogin,
                failedAttempts = 0,
                lockoutUntilEpochMs = 0L,
                updatedAtEpochMs = nowEpochMsProvider()
            )
        )
        if (pendingOverlay != null) {
            storage.writePendingSyncBlob(null)
        }
        if (rememberLogin) {
            saveKeystoreSession(decrypted, record.username)
        } else {
            storage.writeKeystoreSession(null)
        }
        manuallyLocked = false
        _authPhase.value = HubAuthPhase.UNLOCKED
        HubAuthResult.Success(tokens = decrypted)
    }

    /**
     * 指纹/生物识别兜底解锁：仅在 Android BiometricPrompt 验证通过后调用，解封 Keystore 中受保护的会话 Token。
     */
    fun unlockWithKeystoreBiometric(expectedAccount: String = HUB_ADMIN_USERNAME): HubAuthResult = synchronized(lock) {
        val cleanExpected = expectedAccount.trim().ifBlank { HUB_ADMIN_USERNAME }
        val isMainOwner = cleanExpected.equals(HUB_ADMIN_USERNAME, ignoreCase = false)
        val record = if (isMainOwner) readVaultRecord() else null
        if (record != null) {
            val remaining = getRemainingLockoutSeconds()
            if (remaining > 0L) {
                return HubAuthResult.LockedOut(remaining)
            }
        }
        val rawBlob = storage.readKeystoreSession(cleanExpected)
            ?: return HubAuthResult.Error("尚未保存指纹快捷解锁会话，请先使用密码登录一次")
        return try {
            val blob = json.decodeFromString<KeystoreSessionBlob>(rawBlob)
            val expectedOwner = record?.username ?: cleanExpected
            if (!blob.ownerAccount.equals(expectedOwner, ignoreCase = false)) {
                return HubAuthResult.Error("当前快捷解锁会话不属于账号 $expectedOwner，请使用账号密码登录")
            }
            val plaintext = keystoreCrypto.decrypt(blob)
            val tokens = json.decodeFromString<HubServiceTokens>(plaintext.toString(Charsets.UTF_8))
            unlockedTokens = tokens
            manuallyLocked = false
            _authPhase.value = HubAuthPhase.UNLOCKED
            if (record != null && record.failedAttempts > 0) {
                writeVaultRecord(record.copy(failedAttempts = 0, lockoutUntilEpochMs = 0L))
            }
            HubAuthResult.Success(tokens = tokens)
        } catch (e: Exception) {
            HubAuthResult.Error("Keystore 解锁失败，请改用账号密码登录")
        }
    }

    /**
     * 修改主密码：验证旧密码后用新主密码派生新密钥重加密保留全部 Token。
     */
    fun changeMasterPassword(
        oldPassword: String,
        newPassword: String,
        confirmPassword: String
    ): HubAuthResult = synchronized(lock) {
        val record = readVaultRecord() ?: return HubAuthResult.Error("尚未创建主账号")
        val remaining = getRemainingLockoutSeconds()
        if (remaining > 0L) {
            return HubAuthResult.LockedOut(remaining)
        }
        val pwErr = validatePassword(newPassword, confirmPassword)
        if (pwErr != null) return HubAuthResult.Error(pwErr)

        val salt = Base64.getDecoder().decode(record.saltBase64)
        val oldDerived = deriveKeys(oldPassword, salt, record.kdfIterations)
        val expectedVerifier = Base64.getDecoder().decode(record.authVerifierHashBase64)
        if (!MessageDigest.isEqual(oldDerived.authVerifierHash, expectedVerifier)) {
            val newFailed = record.failedAttempts + 1
            val backoffMs = computeLockoutDurationMs(newFailed)
            val lockUntil = if (backoffMs > 0L) nowEpochMsProvider() + backoffMs else 0L
            writeVaultRecord(
                record.copy(
                    failedAttempts = newFailed,
                    lockoutUntilEpochMs = lockUntil,
                    updatedAtEpochMs = nowEpochMsProvider()
                )
            )
            return if (backoffMs > 0L) {
                HubAuthResult.LockedOut((backoffMs + 999L) / 1000L)
            } else {
                HubAuthResult.Error("当前主密码验证失败", newFailed)
            }
        }
        val currentTokens = decryptTokensWithAesKey(
            aesKey = oldDerived.kekBytes,
            ivBase64 = record.ivBase64,
            ciphertextBase64 = record.ciphertextBase64
        )
        val newSalt = randomBytes(16)
        val newDerived = deriveKeys(newPassword, newSalt, kdfIterations)
        val (newIv, newCipher) = encryptTokensWithAesKey(newDerived.kekBytes, currentTokens)

        writeVaultRecord(
            record.copy(
                kdfIterations = kdfIterations,
                saltBase64 = Base64.getEncoder().encodeToString(newSalt),
                authVerifierHashBase64 = Base64.getEncoder().encodeToString(newDerived.authVerifierHash),
                ivBase64 = newIv,
                ciphertextBase64 = newCipher,
                failedAttempts = 0,
                lockoutUntilEpochMs = 0L,
                updatedAtEpochMs = nowEpochMsProvider()
            )
        )
        cachedMasterKeyBytes = newDerived.kekBytes
        unlockedTokens = currentTokens
        if (record.rememberLogin) {
            saveKeystoreSession(currentTokens, record.username)
        }
        _authPhase.value = HubAuthPhase.UNLOCKED
        HubAuthResult.Success(tokens = currentTokens)
    }

    /**
     * 忘记密码恢复码重置：校验一次性恢复码，清空旧 Token 库并生成新主密码与新恢复码（重置后 Token 需重新填写）。
     */
    fun resetMasterPasswordWithRecoveryCode(
        recoveryCode: String,
        newPassword: String,
        confirmPassword: String
    ): HubAuthResult = synchronized(lock) {
        val record = readVaultRecord() ?: return HubAuthResult.Error("尚未创建主账号")
        val remaining = getRemainingLockoutSeconds()
        if (remaining > 0L) {
            return HubAuthResult.LockedOut(remaining)
        }
        val pwErr = validatePassword(newPassword, confirmPassword)
        if (pwErr != null) return HubAuthResult.Error(pwErr)

        val normalizedCode = normalizeRecoveryCode(recoveryCode)
        val recSalt = Base64.getDecoder().decode(record.recoverySaltBase64)
        val recDerived = deriveKeys(normalizedCode, recSalt, record.kdfIterations)
        val expectedRecHash = Base64.getDecoder().decode(record.recoveryHashBase64)
        if (!MessageDigest.isEqual(recDerived.authVerifierHash, expectedRecHash)) {
            val newFailed = record.failedAttempts + 1
            val backoffMs = computeLockoutDurationMs(newFailed)
            val lockUntil = if (backoffMs > 0L) nowEpochMsProvider() + backoffMs else 0L
            writeVaultRecord(record.copy(failedAttempts = newFailed, lockoutUntilEpochMs = lockUntil))
            return if (backoffMs > 0L) {
                HubAuthResult.LockedOut((backoffMs + 999L) / 1000L)
            } else {
                HubAuthResult.Error("恢复码校验失败", newFailed)
            }
        }

        // 重置主密码时清空旧 Token 库与 Keystore 缓存，防止未授权留存
        val cleanTokens = HubServiceTokens()
        val nextRecoveryCode = generateRecoveryCode()
        persistNewVault(
            password = newPassword,
            tokens = cleanTokens,
            recoveryCode = nextRecoveryCode,
            rememberLogin = record.rememberLogin
        )
        keystoreCrypto.deleteKey()
        storage.writeKeystoreSession(null)
        unlockedTokens = cleanTokens
        _authPhase.value = HubAuthPhase.UNLOCKED
        HubAuthResult.Success(tokens = cleanTokens, recoveryCode = nextRecoveryCode)
    }

    /**
     * 在已解锁态保存更新后的五服务 Token，并按当前主密钥加密落盘与同步 Keystore 会话。
     */
    fun updateTokens(updated: HubServiceTokens, ownerAccount: String = HUB_ADMIN_USERNAME): Boolean = synchronized(lock) {
        val cleanOwner = ownerAccount.trim().ifBlank { HUB_ADMIN_USERNAME }
        val record = readVaultRecord()
        val isOwnerOfMainVault = record != null && cleanOwner.equals(record.username, ignoreCase = false)
        if (!isOwnerOfMainVault) {
            if (unlockedTokens == null) return false
            unlockedTokens = updated
            if (hasQuickUnlockSession(cleanOwner)) {
                saveKeystoreSession(updated, cleanOwner)
            }
            return true
        }
        val kek = cachedMasterKeyBytes
        val nowMs = nowEpochMsProvider()
        if (kek != null) {
            val (iv, cipher) = encryptTokensWithAesKey(kek, updated)
            writeVaultRecord(
                record.copy(
                    ivBase64 = iv,
                    ciphertextBase64 = cipher,
                    updatedAtEpochMs = nowMs
                )
            )
            storage.writePendingSyncBlob(null)
        } else {
            savePendingSyncOverlay(updated, nowMs, record.username)
        }
        unlockedTokens = updated
        if (record.rememberLogin) {
            saveKeystoreSession(updated, record.username)
        }
        true
    }

    private fun savePendingSyncOverlay(
        tokens: HubServiceTokens,
        updatedAtEpochMs: Long,
        ownerAccount: String = HUB_ADMIN_USERNAME
    ) {
        runCatching {
            val plaintext = json.encodeToString(HubServiceTokens.serializer(), tokens).toByteArray(Charsets.UTF_8)
            val blob = keystoreCrypto.encrypt(plaintext)
            val overlay = PendingTokenOverlayBlob(
                ivBase64 = blob.ivBase64,
                ciphertextBase64 = blob.ciphertextBase64,
                updatedAtEpochMs = updatedAtEpochMs,
                ownerAccount = ownerAccount
            )
            storage.writePendingSyncBlob(json.encodeToString(PendingTokenOverlayBlob.serializer(), overlay))
        }
    }

    private fun readAndConsumePendingSyncOverlay(
        baseUpdatedAtMs: Long,
        expectedOwner: String = HUB_ADMIN_USERNAME
    ): HubServiceTokens? {
        val raw = storage.readPendingSyncBlob() ?: return null
        return runCatching {
            val overlay = json.decodeFromString<PendingTokenOverlayBlob>(raw)
            if (!overlay.ownerAccount.equals(expectedOwner, ignoreCase = false)) return@runCatching null
            if (overlay.updatedAtEpochMs < baseUpdatedAtMs) return@runCatching null
            val plaintext = keystoreCrypto.decrypt(
                KeystoreSessionBlob(ivBase64 = overlay.ivBase64, ciphertextBase64 = overlay.ciphertextBase64)
            )
            json.decodeFromString<HubServiceTokens>(plaintext.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    /**
     * 多账号申请开通规划第一期 · C2：使用 hub-accounts 服务端下发的五服务 token 直接进入已解锁态
     * （不经过本地主密码，因为登录使用的是服务端账号密码；非主账号绝不覆盖主账号 Vault 或快捷解锁会话）。
     */
    fun adoptServerTokens(
        tokens: HubServiceTokens,
        rememberLogin: Boolean = true,
        ownerAccount: String = HUB_ADMIN_USERNAME
    ): Boolean = synchronized(lock) {
        val cleanOwner = ownerAccount.trim().ifBlank { HUB_ADMIN_USERNAME }
        unlockedTokens = tokens
        transientRememberLogin = rememberLogin
        val isMainOwner = cleanOwner.equals(HUB_ADMIN_USERNAME, ignoreCase = false)
        if (isMainOwner && hasAccount()) {
            readVaultRecord()?.let {
                writeVaultRecord(it.copy(rememberLogin = rememberLogin, updatedAtEpochMs = nowEpochMsProvider()))
            }
        }
        if (rememberLogin) {
            saveKeystoreSession(tokens, cleanOwner)
        } else {
            storage.writeKeystoreSession(null, cleanOwner)
        }
        manuallyLocked = false
        _authPhase.value = HubAuthPhase.UNLOCKED
        true
    }

    fun lockSession(clearRememberedKeystore: Boolean = false, account: String = HUB_ADMIN_USERNAME) {
        synchronized(lock) {
            val cleanAccount = account.trim().ifBlank { HUB_ADMIN_USERNAME }
            val isMainOwner = cleanAccount.equals(HUB_ADMIN_USERNAME, ignoreCase = false)
            manuallyLocked = true
            unlockedTokens = null
            cachedMasterKeyBytes = null
            if (clearRememberedKeystore) {
                transientRememberLogin = false
                storage.writeKeystoreSession(null, cleanAccount)
                if (isMainOwner) {
                    keystoreCrypto.deleteKey()
                    readVaultRecord()?.let { writeVaultRecord(it.copy(rememberLogin = false)) }
                }
            }
            _authPhase.value = when {
                hasAccount() || (!clearRememberedKeystore && hasQuickUnlockSession(cleanAccount)) -> HubAuthPhase.LOCKED
                else -> HubAuthPhase.NEEDS_SETUP
            }
        }
    }

    fun setRememberLogin(enabled: Boolean) {
        synchronized(lock) {
            transientRememberLogin = enabled
            val record = readVaultRecord()
            if (record != null) {
                writeVaultRecord(record.copy(rememberLogin = enabled, updatedAtEpochMs = nowEpochMsProvider()))
            }
            if (!enabled) {
                storage.writeKeystoreSession(null)
            } else {
                unlockedTokens?.let { saveKeystoreSession(it) }
            }
        }
    }

    /**
     * 换机加密导出（PBKDF2 + AES-256-GCM 封装）。
     */
    fun exportEncryptedBackup(transferPassphrase: String): Result<String> = synchronized(lock) {
        val tokens = unlockedTokens ?: return Result.failure(IllegalStateException("请先解锁 Hub 账号后再导出"))
        if (transferPassphrase.length < 6) {
            return Result.failure(IllegalArgumentException("导出保护口令至少需要 6 个字符"))
        }
        val salt = randomBytes(16)
        val derived = deriveKeys(transferPassphrase, salt, kdfIterations)
        val (iv, cipher) = encryptTokensWithAesKey(derived.kekBytes, tokens)
        val payload = ExportedHubVault(
            kdfIterations = kdfIterations,
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            ivBase64 = iv,
            ciphertextBase64 = cipher,
            exportedAtEpochMs = nowEpochMsProvider()
        )
        Result.success(json.encodeToString(ExportedHubVault.serializer(), payload))
    }

    /**
     * 换机加密导入：解密后合并写入当前已解锁的凭据库。
     */
    fun importEncryptedBackup(rawExportJson: String, transferPassphrase: String): Result<HubServiceTokens> = synchronized(lock) {
        return try {
            val payload = json.decodeFromString<ExportedHubVault>(rawExportJson.trim())
            if (payload.format != "hub-creds-v1") {
                return Result.failure(IllegalArgumentException("不支持的备份格式: ${payload.format}"))
            }
            val salt = Base64.getDecoder().decode(payload.saltBase64)
            val derived = deriveKeys(transferPassphrase, salt, payload.kdfIterations)
            val imported = decryptTokensWithAesKey(derived.kekBytes, payload.ivBase64, payload.ciphertextBase64)
            if (unlockedTokens != null) {
                updateTokens(imported)
            }
            Result.success(imported)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("备份解析或口令解密失败，请核对文件与保护口令"))
        }
    }

    private fun persistNewVault(
        password: String,
        tokens: HubServiceTokens,
        recoveryCode: String,
        rememberLogin: Boolean
    ) {
        val salt = randomBytes(16)
        val derived = deriveKeys(password, salt, kdfIterations)
        val (iv, cipher) = encryptTokensWithAesKey(derived.kekBytes, tokens)

        val recSalt = randomBytes(16)
        val recDerived = deriveKeys(normalizeRecoveryCode(recoveryCode), recSalt, kdfIterations)

        val record = StoredVaultRecord(
            kdfIterations = kdfIterations,
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            authVerifierHashBase64 = Base64.getEncoder().encodeToString(derived.authVerifierHash),
            ivBase64 = iv,
            ciphertextBase64 = cipher,
            recoverySaltBase64 = Base64.getEncoder().encodeToString(recSalt),
            recoveryHashBase64 = Base64.getEncoder().encodeToString(recDerived.authVerifierHash),
            rememberLogin = rememberLogin,
            failedAttempts = 0,
            lockoutUntilEpochMs = 0L,
            updatedAtEpochMs = nowEpochMsProvider()
        )
        writeVaultRecord(record)
        cachedMasterKeyBytes = derived.kekBytes
    }

    private fun saveKeystoreSession(tokens: HubServiceTokens, ownerAccount: String = HUB_ADMIN_USERNAME) {
        if (!keystoreCrypto.isAvailable()) return
        runCatching {
            val rawJson = json.encodeToString(HubServiceTokens.serializer(), tokens).toByteArray(Charsets.UTF_8)
            val blob = keystoreCrypto.encrypt(rawJson).copy(ownerAccount = ownerAccount)
            storage.writeKeystoreSession(json.encodeToString(KeystoreSessionBlob.serializer(), blob), ownerAccount)
        }
    }

    private fun readVaultRecord(): StoredVaultRecord? {
        val raw = storage.readMainVault() ?: return null
        return runCatching { json.decodeFromString<StoredVaultRecord>(raw) }.getOrNull()
    }

    private fun writeVaultRecord(record: StoredVaultRecord) {
        storage.writeMainVault(json.encodeToString(StoredVaultRecord.serializer(), record))
    }

    private data class DerivedKeyPair(val kekBytes: ByteArray, val authVerifierHash: ByteArray)

    private fun deriveKeys(secret: String, salt: ByteArray, iterations: Int): DerivedKeyPair {
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, 512)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val full = factory.generateSecret(spec).encoded
        spec.clearPassword()
        val kek = full.copyOfRange(0, 32)
        val authSecret = full.copyOfRange(32, 64)
        val authHash = MessageDigest.getInstance("SHA-256").digest(authSecret)
        return DerivedKeyPair(kekBytes = kek, authVerifierHash = authHash)
    }

    private fun encryptTokensWithAesKey(aesKey: ByteArray, tokens: HubServiceTokens): Pair<String, String> {
        val iv = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val plaintext = json.encodeToString(HubServiceTokens.serializer(), tokens).toByteArray(Charsets.UTF_8)
        val ct = cipher.doFinal(plaintext)
        return Base64.getEncoder().encodeToString(iv) to Base64.getEncoder().encodeToString(ct)
    }

    private fun decryptTokensWithAesKey(aesKey: ByteArray, ivBase64: String, ciphertextBase64: String): HubServiceTokens {
        val iv = Base64.getDecoder().decode(ivBase64)
        val ct = Base64.getDecoder().decode(ciphertextBase64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val pt = cipher.doFinal(ct)
        return json.decodeFromString<HubServiceTokens>(pt.toString(Charsets.UTF_8))
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    companion object {
        const val HUB_ADMIN_USERNAME = "LiuKoushui"
        const val MIN_PASSWORD_LENGTH = 8
        const val DEFAULT_KDF_ITERATIONS = 120_000
        private const val RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun validatePassword(password: String, confirmPassword: String): String? {
            if (password.length < MIN_PASSWORD_LENGTH) {
                return "主密码至少需要 $MIN_PASSWORD_LENGTH 位字符"
            }
            if (password != confirmPassword) {
                return "两次输入的主密码不一致"
            }
            return null
        }

        fun computeLockoutDurationMs(failedAttempts: Int): Long = when {
            failedAttempts < 3 -> 0L
            failedAttempts == 3 -> 30_000L
            failedAttempts == 4 -> 60_000L
            failedAttempts == 5 -> 120_000L
            else -> 300_000L
        }

        fun generateRecoveryCode(): String {
            val rng = SecureRandom()
            val chars = CharArray(24) { RECOVERY_ALPHABET[rng.nextInt(RECOVERY_ALPHABET.length)] }
            return chars.concatToString().chunked(4).joinToString("-")
        }

        fun normalizeRecoveryCode(raw: String): String =
            raw.uppercase().filter { it in RECOVERY_ALPHABET }

        fun maskToken(token: String): String {
            val clean = token.trim()
            if (clean.isBlank()) return "未配置"
            if (clean.length <= 8) return "${clean.take(2)}****"
            return "${clean.take(6)}****${clean.takeLast(4)}"
        }
    }
}
