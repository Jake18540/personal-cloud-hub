package online.liukoushuiblog.hub.core.security

import android.content.Context
import android.content.ContextWrapper
import online.liukoushuiblog.hub.core.datastore.FocusSessionStorage
import online.liukoushuiblog.hub.core.datastore.PersistedFocusSession
import online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator
import online.liukoushuiblog.hub.core.notification.FocusTimerState
import online.liukoushuiblog.hub.core.notification.FocusTimerStatus
import online.liukoushuiblog.hub.core.sync.OpsAlertType
import online.liukoushuiblog.hub.core.sync.OpsHealthAlertEvaluator
import online.liukoushuiblog.hub.data.model.BackupVerifyDto
import online.liukoushuiblog.hub.data.model.OffsiteBackupDto
import online.liukoushuiblog.hub.data.model.OpsHealthResponse
import online.liukoushuiblog.hub.ui.ops.OpsBannerSeverity
import online.liukoushuiblog.hub.ui.ops.resolveOpsBannerSeverity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HubAuthAndSecurityFixTest {

    private val dummyContext: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    @Before
    fun setUp() {
        FocusTimerCoordinator.resetForTest()
    }

    @After
    fun tearDown() {
        FocusTimerCoordinator.resetForTest()
    }

    @Test
    fun `HubAccountVault enforces LiuKoushui setup, lockout backoff, password change preserve, recovery wipe, and encrypted transfer`() {
        var nowMs = 1_800_000_000_000L
        val storage = InMemoryHubVaultStorage()
        val crypto = SoftwareKeystoreCrypto()
        val vault = HubAccountVault(
            storage = storage,
            keystoreCrypto = crypto,
            nowEpochMsProvider = { nowMs },
            kdfIterations = 10_000
        )

        assertEquals(HubAuthPhase.NEEDS_SETUP, vault.authPhase.value)
        assertTrue(vault.createAccount("other_user", "StrongPass1!", "StrongPass1!") is HubAuthResult.Error)

        val created = vault.createAccount("LiuKoushui", "MasterPass123!", "MasterPass123!", rememberLogin = true)
        assertTrue(created is HubAuthResult.Success)
        val recoveryCode = (created as HubAuthResult.Success).recoveryCode
        assertNotNull(recoveryCode)
        assertEquals(HubAuthPhase.UNLOCKED, vault.authPhase.value)

        val bundle = HubServiceTokens(
            vikunjaToken = "tk_unit_test_1",
            memosToken = "memos_pat_unit_1",
            vanblogToken = "vb_unit_1",
            githubPat = "ghp_unit_1",
            aiGatewayKey = "sk-unit-1"
        )
        assertTrue(vault.updateTokens(bundle))

        // Lock and verify biometric Keystore session works
        vault.lockSession(clearRememberedKeystore = false)
        assertEquals(HubAuthPhase.LOCKED, vault.authPhase.value)
        assertNull(vault.getUnlockedTokensOrNull())
        val bioUnlock = vault.unlockWithKeystoreBiometric()
        assertTrue(bioUnlock is HubAuthResult.Success)
        assertEquals("tk_unit_test_1", (bioUnlock as HubAuthResult.Success).tokens.vikunjaToken)

        // Lock and trigger 3 wrong attempts -> 30s lockout, then 4th -> 60s lockout
        vault.lockSession(clearRememberedKeystore = true)
        assertFalse(vault.hasQuickUnlockSession())
        assertTrue(vault.loginWithPassword("LiuKoushui", "wrong1", true) is HubAuthResult.Error)
        assertTrue(vault.loginWithPassword("LiuKoushui", "wrong2", true) is HubAuthResult.Error)
        val third = vault.loginWithPassword("LiuKoushui", "wrong3", true)
        assertTrue(third is HubAuthResult.LockedOut)
        assertEquals(30L, (third as HubAuthResult.LockedOut).remainingSeconds)

        // Even correct password is blocked while locked out
        val blockedDuringCooldown = vault.loginWithPassword("LiuKoushui", "MasterPass123!", true)
        assertTrue(blockedDuringCooldown is HubAuthResult.LockedOut)

        // Advance clock past 30s cooldown and login succeeds
        nowMs += 31_000L
        val loginOk = vault.loginWithPassword("LiuKoushui", "MasterPass123!", rememberLogin = true)
        assertTrue(loginOk is HubAuthResult.Success)

        // Change master password preserves all tokens
        val changed = vault.changeMasterPassword("MasterPass123!", "NewMasterPass456!", "NewMasterPass456!")
        assertTrue(changed is HubAuthResult.Success)
        assertEquals("sk-unit-1", (changed as HubAuthResult.Success).tokens.aiGatewayKey)

        // Export & import across passphrase
        val exportedJson = vault.exportEncryptedBackup("transferSecret!").getOrThrow()
        assertFalse(exportedJson.contains("tk_unit_test_1"))
        assertTrue(vault.importEncryptedBackup(exportedJson, "wrongPass").isFailure)
        val imported = vault.importEncryptedBackup(exportedJson, "transferSecret!").getOrThrow()
        assertEquals(bundle.memosToken, imported.memosToken)

        // Recovery reset clears old tokens and issues a brand new recovery code
        val resetRes = vault.resetMasterPasswordWithRecoveryCode(
            recoveryCode = recoveryCode!!,
            newPassword = "RecoveredPass789!",
            confirmPassword = "RecoveredPass789!"
        )
        assertTrue(resetRes is HubAuthResult.Success)
        val resetSuccess = resetRes as HubAuthResult.Success
        assertEquals("", resetSuccess.tokens.vikunjaToken)
        assertEquals("", resetSuccess.tokens.aiGatewayKey)
        assertNotEquals(recoveryCode, resetSuccess.recoveryCode)
    }

    @Test
    fun `FocusTimerCoordinator remapTodoId migrates COMPLETED session and re-posts 9202 notification (Issue 118)`() = kotlinx.coroutines.test.runTest {
        val storage = object : FocusSessionStorage {
            var session = PersistedFocusSession()
            override suspend fun load() = session
            override fun loadBlocking() = session
            override suspend fun save(session: PersistedFocusSession) { this.session = session }
            override suspend fun clear() { session = PersistedFocusSession() }
        }
        var nowMs = 1_800_000_000_000L
        val cancelledIds = mutableListOf<Int>()
        val completedNotifs = mutableListOf<FocusTimerState>()

        FocusTimerCoordinator.resetForTest(
            storage = storage,
            wallClockMsProvider = { nowMs },
            alarmScheduler = { _, _ -> },
            alarmCanceller = {},
            ongoingNotifier = { _, _ -> },
            completedNotifier = { _, state -> completedNotifs += state },
            canceller = { _, id -> cancelledIds += id }
        )

        FocusTimerCoordinator.start(dummyContext, todoId = -17L, todoTitle = "离线电分作业", durationMinutes = 10, autoTick = false)
        FocusTimerCoordinator.awaitPersistenceForTest()

        // Simulate process death + timer expiration on restart -> COMPLETED & 9202 posted with -17L
        FocusTimerCoordinator.simulateProcessDeathForTest()
        nowMs += 700_000L
        val restored = FocusTimerCoordinator.restoreSessionIfNeeded(dummyContext, autoTick = false)
        assertEquals(FocusTimerStatus.COMPLETED, restored.status)
        assertEquals(-17L, completedNotifs.last().todoId)

        // Now promote temporary todo ID -17L -> 991L (even after process death hydration gap)
        FocusTimerCoordinator.simulateProcessDeathForTest()
        val remapped = FocusTimerCoordinator.remapTodoId(dummyContext, oldId = -17L, newId = 991L)
        assertTrue(remapped)
        assertTrue(FocusTimerCoordinator.NOTIFICATION_ID_FOCUS_DONE in cancelledIds)
        assertEquals(991L, completedNotifs.last().todoId)
    }

    @Test
    fun `OpsHealthAlertEvaluator and resolveOpsBannerSeverity alert on stale backup verify and stale offsite sync (Issue 121)`() {
        val nowSec = 1_800_000_000L
        val staleVerifyHealth = OpsHealthResponse(
            telemetryTimestamp = nowSec - 60L,
            offsiteBackup = OffsiteBackupDto(configured = true, status = "ok", lastSyncEpoch = nowSec - 300L),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7, ageDays = 9.5, stale = true)
        )
        val staleVerifyAlerts = OpsHealthAlertEvaluator.evaluate(staleVerifyHealth, nowEpochSeconds = nowSec)
        assertTrue(staleVerifyAlerts.any { it.type == OpsAlertType.BACKUP_ANOMALY && it.message.contains("超过 8 天") })
        assertEquals(
            OpsBannerSeverity.DEGRADED,
            resolveOpsBannerSeverity(emptyList(), emptyList(), backupVerify = staleVerifyHealth.backupVerify)
        )

        val staleOffsiteHealth = OpsHealthResponse(
            telemetryTimestamp = nowSec - 60L,
            offsiteBackup = OffsiteBackupDto(configured = true, status = "ok", lastSyncEpoch = nowSec - 38L * 3600L),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7, stale = false)
        )
        val staleOffsiteAlerts = OpsHealthAlertEvaluator.evaluate(staleOffsiteHealth, nowEpochSeconds = nowSec)
        assertTrue(staleOffsiteAlerts.any { it.type == OpsAlertType.BACKUP_ANOMALY && it.message.contains("36 小时") })

        val zeroEpochOffsiteHealth = OpsHealthResponse(
            telemetryTimestamp = nowSec - 60L,
            offsiteBackup = OffsiteBackupDto(configured = true, status = "ok", lastSyncEpoch = 0L),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7, stale = false)
        )
        assertTrue(
            OpsHealthAlertEvaluator.evaluate(zeroEpochOffsiteHealth, nowEpochSeconds = nowSec)
                .any { it.type == OpsAlertType.BACKUP_ANOMALY }
        )
    }

    @Test
    fun `HubAccountVault preserves updateTokens made after biometric or server unlock on next master password login`() {
        var nowMs = 1_900_000_000_000L
        val storage = InMemoryHubVaultStorage()
        val crypto = SoftwareKeystoreCrypto()
        val vault = HubAccountVault(
            storage = storage,
            keystoreCrypto = crypto,
            nowEpochMsProvider = { nowMs },
            kdfIterations = 10_000
        )

        assertTrue(vault.createAccount("LiuKoushui", "MasterPass123!", "MasterPass123!", rememberLogin = true) is HubAuthResult.Success)
        assertTrue(vault.updateTokens(HubServiceTokens(vikunjaToken = "tk_old")))

        // 锁定后通过生物识别或服务端 Token 解锁（此时 cachedMasterKeyBytes == null）
        vault.lockSession(clearRememberedKeystore = false)
        val bioUnlock = vault.unlockWithKeystoreBiometric()
        assertTrue(bioUnlock is HubAuthResult.Success)

        nowMs += 1_000L
        assertTrue(vault.updateTokens(HubServiceTokens(vikunjaToken = "tk_updated_after_bio")))

        // 再次锁定并用主密码登录，必须保留更新后的 tk_updated_after_bio 且不被旧密文覆盖
        vault.lockSession(clearRememberedKeystore = false)
        val pwUnlock = vault.loginWithPassword("LiuKoushui", "MasterPass123!", rememberLogin = true)
        assertTrue(pwUnlock is HubAuthResult.Success)
        assertEquals("tk_updated_after_bio", (pwUnlock as HubAuthResult.Success).tokens.vikunjaToken)
    }

    @Test
    fun `HubAccountVault adoptServerTokens unlocks friend session without local admin vault`() {
        val storage = InMemoryHubVaultStorage()
        val crypto = SoftwareKeystoreCrypto()
        val vault = HubAccountVault(
            storage = storage,
            keystoreCrypto = crypto,
            nowEpochMsProvider = { 1_900_000_000_000L },
            kdfIterations = 10_000
        )
        assertEquals(HubAuthPhase.NEEDS_SETUP, vault.authPhase.value)

        // 好友首次安装直接用服务端账号密码登录，无本地主密码库，adoptServerTokens 必须直接解锁并支持指纹记住
        assertTrue(vault.adoptServerTokens(HubServiceTokens(vikunjaToken = "tk_friend_1"), rememberLogin = true))
        assertEquals(HubAuthPhase.UNLOCKED, vault.authPhase.value)
        assertTrue(vault.hasQuickUnlockSession())
        assertTrue(vault.updateTokens(HubServiceTokens(vikunjaToken = "tk_friend_2")))

        vault.lockSession(clearRememberedKeystore = false)
        assertEquals(HubAuthPhase.LOCKED, vault.authPhase.value)
        assertTrue(vault.isManuallyLocked())
        val bio = vault.unlockWithKeystoreBiometric()
        assertTrue(bio is HubAuthResult.Success)
        assertFalse(vault.isManuallyLocked())
        assertEquals("tk_friend_2", (bio as HubAuthResult.Success).tokens.vikunjaToken)

        // 好友取消“记住登录”时不应继承主账号或默认 true，且关闭即清除快捷会话
        vault.setRememberLogin(false)
        assertFalse(vault.isRememberLoginEnabled())
        assertFalse(vault.hasQuickUnlockSession())

        vault.lockSession(clearRememberedKeystore = true)
        assertEquals(HubAuthPhase.NEEDS_SETUP, vault.authPhase.value)
    }

    @Test
    fun `BrandConfig resolves icon URL and TimetableImportParser roundtrips share links`() {
        val cfg = online.liukoushuiblog.hub.core.datastore.BrandConfig(
            appName = "FriendHub",
            iconPath = "/api/hub-accounts/icons/abc123.png"
        )
        assertEquals(
            "https://accounts.example.com/api/hub-accounts/icons/abc123.png",
            cfg.resolvedIconUrl("https://accounts.example.com")
        )
        val link = online.liukoushuiblog.hub.core.util.TimetableImportParser.encodeShareLink(
            listOf(
                online.liukoushuiblog.hub.core.util.ImportedCourse(
                    name = "高等数学", teacher = "张老师", room = "A101", weekday = 2,
                    startTime = "08:30", endTime = "10:05", startWeek = 1, endWeek = 16
                )
            )
        )
        assertTrue(link.startsWith("liukoushuihub://timetable?data="))
        val parsed = online.liukoushuiblog.hub.core.util.TimetableImportParser.parseShareText(link)
        assertEquals(1, parsed.size)
        assertEquals("高等数学", parsed.first().name)
        assertEquals(2, parsed.first().weekday)
    }

    @Test
    fun `unsafe plaintext base URL is rejected except loopback debug hosts (Issue 114)`() {
        assertEquals(
            "https://api.example.com/",
            online.liukoushuiblog.hub.core.datastore.TokenManager.sanitizeBaseUrl("https://api.example.com", "https://fallback.example/")
        )
        assertEquals(
            "https://fallback.example/",
            online.liukoushuiblog.hub.core.datastore.TokenManager.sanitizeBaseUrl("http://api.example.com:8080", "https://fallback.example/")
        )
        assertEquals(
            "http://127.0.0.1:8080/",
            online.liukoushuiblog.hub.core.datastore.TokenManager.sanitizeBaseUrl("http://127.0.0.1:8080", "https://fallback.example/")
        )
        assertEquals(
            "http://localhost:8080/",
            online.liukoushuiblog.hub.core.datastore.TokenManager.sanitizeBaseUrl("http://localhost:8080", "https://fallback.example/")
        )
    }
}
