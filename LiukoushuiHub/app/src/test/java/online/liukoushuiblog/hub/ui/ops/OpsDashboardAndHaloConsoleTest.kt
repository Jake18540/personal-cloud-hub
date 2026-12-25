package online.liukoushuiblog.hub.ui.ops

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import online.liukoushuiblog.hub.data.model.BackupItemDto
import online.liukoushuiblog.hub.data.model.BackupSummaryDto
import online.liukoushuiblog.hub.data.model.BackupVerifyDto
import online.liukoushuiblog.hub.data.model.ClientProbeResult
import online.liukoushuiblog.hub.data.model.DiskMetricDto
import online.liukoushuiblog.hub.data.model.DiskTrendDto
import online.liukoushuiblog.hub.data.model.MemoryUsageDto
import online.liukoushuiblog.hub.data.model.OffsiteBackupDto
import online.liukoushuiblog.hub.data.model.OpsHealthResponse
import online.liukoushuiblog.hub.data.model.ServiceHealthDto
import online.liukoushuiblog.hub.data.model.SslCertDto
import online.liukoushuiblog.hub.data.model.VpsHardwareDto
import online.liukoushuiblog.hub.core.sync.OpsAlertType
import online.liukoushuiblog.hub.core.sync.OpsHealthAlertEvaluator
import online.liukoushuiblog.hub.data.repository.OpsRepository
import online.liukoushuiblog.hub.ui.blog.VanBlogLoginPageAction
import online.liukoushuiblog.hub.ui.blog.buildVanBlogBootstrapHtml
import online.liukoushuiblog.hub.ui.blog.decideVanBlogLoginPageAction
import online.liukoushuiblog.hub.ui.blog.isAllowedConsoleHost
import online.liukoushuiblog.hub.ui.blog.resolveBlogConsoleBaseUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpsDashboardAndHaloConsoleTest {

    @Test
    fun `OpsDashboardViewModel marks cache stale and retains errorMessage on refresh failure after success (2026-12-07 W1)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            var shouldFail = false
            val fakeRepo = object : OpsRepository() {
                override suspend fun getHealthDashboardData(): Result<OpsHealthResponse> {
                    return if (shouldFail) {
                        Result.failure(RuntimeException("network timeout"))
                    } else {
                        Result.success(
                            OpsHealthResponse(
                                probeResult = ClientProbeResult(
                                    services = listOf(ServiceHealthDto("Halo", "https://example.com", "UP", 35L)),
                                    sslCertificates = listOf(SslCertDto("example.com", 45, "Let's Encrypt", "HEALTHY"))
                                )
                            )
                        )
                    }
                }
            }

            val vm = OpsDashboardViewModel(fakeRepo)
            advanceUntilIdle()
            val first = vm.uiState.value
            assertNotNull(first.data)
            assertFalse(first.isStale)
            assertNull(first.errorMessage)
            assertTrue(first.lastRefreshTime.isNotBlank())

            shouldFail = true
            vm.refresh()
            advanceUntilIdle()
            val staleState = vm.uiState.value
            assertNotNull("刷新失败应保留上次数据而非清屏", staleState.data)
            assertTrue("刷新失败必须置 isStale=true 以防止继续渲染成全绿最新态", staleState.isStale)
            assertTrue("errorMessage 应保留给 UI 消费者", staleState.errorMessage?.contains("network timeout") == true)

            shouldFail = false
            vm.refresh()
            advanceUntilIdle()
            val recovered = vm.uiState.value
            assertFalse(recovered.isStale)
            assertNull(recovered.errorMessage)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `resolveVpsHardwareMetrics renders unavailable placeholders with zero progress when fields are null (2026-12-07 W2)`() {
        val specs = resolveVpsHardwareMetrics(
            VpsHardwareDto(
                hostname = "vps-test",
                loadAverage = emptyList(),
                memory = null,
                disk = null
            )
        )
        assertEquals(3, specs.size)
        specs.forEach { spec ->
            assertFalse("缺失字段不应标记为可用指标", spec.isAvailable)
            assertEquals("--", spec.mainValue)
            assertEquals("指标不可用", spec.subValue)
            assertEquals(0f, spec.progress, 0.0001f)
        }
    }

    @Test
    fun `resolveOpsBannerSeverity treats DEGRADED as degraded instead of healthy (2026-12-07 W3)`() {
        val healthyCert = listOf(SslCertDto("example.com", 40, status = "HEALTHY"))
        val warningCert = listOf(SslCertDto("example.com", 10, status = "WARNING"))

        assertEquals(
            OpsBannerSeverity.DEGRADED,
            resolveOpsBannerSeverity(
                services = listOf(
                    ServiceHealthDto("Halo", "https://a", "UP", 10),
                    ServiceHealthDto("Magpie", "https://b", "DEGRADED", 120)
                ),
                sslCertificates = healthyCert
            )
        )
        assertEquals(
            OpsBannerSeverity.DOWN,
            resolveOpsBannerSeverity(
                services = listOf(
                    ServiceHealthDto("Halo", "https://a", "DOWN", 10),
                    ServiceHealthDto("Magpie", "https://b", "DEGRADED", 120)
                ),
                sslCertificates = healthyCert
            )
        )
        assertEquals(
            OpsBannerSeverity.CERT_WARNING,
            resolveOpsBannerSeverity(
                services = listOf(ServiceHealthDto("Halo", "https://a", "UP", 10)),
                sslCertificates = warningCert
            )
        )
        assertEquals(
            OpsBannerSeverity.HEALTHY,
            resolveOpsBannerSeverity(
                services = listOf(ServiceHealthDto("Halo", "https://a", "UP", 10)),
                sslCertificates = healthyCert
            )
        )
    }

    @Test
    fun `HaloConsole baseUrl and host whitelist respect configured blogUrl (2026-12-07 W4)`() {
        assertEquals(
            "https://blog.example.net",
            resolveBlogConsoleBaseUrl("https://blog.example.net/")
        )
        assertTrue(isAllowedConsoleHost("https://blog.example.net/console/posts", "https://blog.example.net/"))
        assertTrue(isAllowedConsoleHost("https://cdn.blog.example.net/a.png", "https://blog.example.net"))
        assertTrue(isAllowedConsoleHost("https://example.com/console", "https://blog.example.net"))
        assertFalse(isAllowedConsoleHost("https://evil.example.org/phish", "https://blog.example.net"))

        val html = buildVanBlogBootstrapHtml(
            startUrl = "https://example.com/admin",
            vanblogToken = "tok'\"<script>"
        )
        assertTrue(html.contains("localStorage.setItem('token'"))
        assertTrue(html.contains("window.location.replace(\"https://example.com/admin\")"))
        assertFalse("特殊字符必须被安全转义以免破坏脚本语法", html.contains("tok'\"<script>)"))
    }

    @Test
    fun `decideVanBlogLoginPageAction injects once then expires and prompts`() {
        assertEquals(
            VanBlogLoginPageAction.NONE,
            decideVanBlogLoginPageAction("https://blog.example.net/admin", "tok", 0)
        )
        assertEquals(
            VanBlogLoginPageAction.NONE,
            decideVanBlogLoginPageAction("https://blog.example.net/user/login", "", 0)
        )
        assertEquals(
            VanBlogLoginPageAction.INJECT_TOKEN_ONCE,
            decideVanBlogLoginPageAction("https://blog.example.net/user/login", "tok", 0)
        )
        assertEquals(
            VanBlogLoginPageAction.EXPIRE_AND_PROMPT,
            decideVanBlogLoginPageAction("https://blog.example.net/user/login", "tok", 1)
        )
    }

    @Test
    fun `OpsRepository decodes both legacy ops_health JSON without backups and Phase 4 extended JSON cleanly`() {
        val repo = OpsRepository()

        val legacyJson = """
            {
              "code": 200,
              "timestamp": 1793635200,
              "vps": {
                "hostname": "vps-legacy",
                "uptime": "3天",
                "load_average": [0.25, 0.30, 0.28],
                "memory": { "used_mb": 1200, "total_mb": 4096, "usage_pct": 29.3 },
                "disk": { "used_gb": 10.0, "total_gb": 30.0, "usage_pct": 33.3 },
                "unknown_future_field": "ignored"
              }
            }
        """.trimIndent()
        val legacyParsed = repo.decodeRemoteOpsHealth(legacyJson)
        assertNull(legacyParsed.backups)
        assertNotNull(legacyParsed.vps)
        assertTrue(legacyParsed.vps!!.disks.isEmpty())
        assertEquals(3, resolveVpsHardwareMetrics(legacyParsed.vps!!).size)

        val extendedJson = """
            {
              "code": 200,
              "timestamp": 1797074583,
              "vps": {
                "hostname": "ser420953624204",
                "uptime": "10天 4小时",
                "load_average": [0.26, 0.42, 0.42],
                "memory": { "used_mb": 2131, "total_mb": 3915, "usage_pct": 54.4 },
                "disk": { "used_gb": 8.2, "total_gb": 29.9, "usage_pct": 27.3 },
                "disks": [
                  { "mount": "/", "label": "系统盘 /", "used_gb": 8.2, "total_gb": 29.9, "free_gb": 21.8, "usage_pct": 27.3 },
                  { "mount": "/data", "label": "数据盘 /data", "used_gb": 9.4, "total_gb": 29.4, "free_gb": 18.5, "usage_pct": 33.6 }
                ]
              },
              "backups": {
                "date": "2026-12-12",
                "ready_count": 6,
                "total_count": 7,
                "items": [
                  { "name": "halo", "label": "Halo 博客", "present": true, "file_name": "halo_backup_20261212_033001.sql.gz", "size_bytes": 246125, "modified_epoch": 1797017402 },
                  { "name": "magpie", "label": "Magpie", "present": false, "file_name": null, "size_bytes": 0, "modified_epoch": 0 }
                ]
              }
            }
        """.trimIndent()
        val extendedParsed = repo.decodeRemoteOpsHealth(extendedJson)
        assertEquals(2, extendedParsed.vps!!.disks.size)
        val specs = resolveVpsHardwareMetrics(extendedParsed.vps!!)
        assertEquals(4, specs.size)
        assertEquals("系统盘 /", specs[2].label)
        assertEquals("数据盘 /data", specs[3].label)
        assertNotNull(extendedParsed.backups)
        assertEquals(6, extendedParsed.backups!!.readyCount)
        assertEquals(7, extendedParsed.backups!!.totalCount)
        assertFalse(extendedParsed.backups!!.items[1].present)

        // 缺少备份时横幅应升级为 DEGRADED 而非全绿健康
        assertEquals(
            OpsBannerSeverity.DEGRADED,
            resolveOpsBannerSeverity(
                services = listOf(ServiceHealthDto("Halo", "https://example.com", "UP", 20)),
                sslCertificates = listOf(SslCertDto("example.com", 60, status = "HEALTHY")),
                backups = extendedParsed.backups
            )
        )
    }

    @Test
    fun `SSL 90-day progress tiers and backup byte formatting behave accurately`() {
        assertEquals("HEALTHY", resolveSslCertTier(45))
        assertEquals("HEALTHY", resolveSslCertTier(16))
        assertEquals("WARNING", resolveSslCertTier(15))
        assertEquals("WARNING", resolveSslCertTier(8))
        assertEquals("CRITICAL", resolveSslCertTier(7))
        assertEquals("CRITICAL", resolveSslCertTier(0))

        assertEquals(0.5f, resolveSslCertProgress(45), 0.001f)
        assertEquals(1.0f, resolveSslCertProgress(120), 0.001f)
        assertEquals(0.0f, resolveSslCertProgress(-3), 0.001f)

        assertEquals("0 B", formatBackupSize(0L))
        assertEquals("11.5 KB", formatBackupSize(11754L))
        assertEquals("119.7 MB", formatBackupSize(125526440L))

        val sampleEpochSec = 1797017402L
        assertEquals(formatBackupTime(sampleEpochSec), formatBackupTime(sampleEpochSec * 1000L))
        assertEquals("--:--", formatBackupTime(0L))
    }

    @Test
    fun `Stage1 extended ops_health telemetry decodes disk_trend offsite_backup and backup_verify cleanly`() {
        val repo = OpsRepository()
        val jsonStr = """
            {
              "code": 200,
              "timestamp": 1797100000,
              "vps": {
                "hostname": "ser420953624204",
                "disks": [
                  { "mount": "/data", "label": "数据盘 /data", "used_gb": 15.0, "total_gb": 30.0, "free_gb": 15.0, "usage_pct": 50.0 }
                ]
              },
              "backups": { "date": "2026-12-13", "ready_count": 7, "total_count": 7 },
              "disk_trend": {
                "mount": "/data",
                "used_gb": 15.0,
                "total_gb": 30.0,
                "usage_pct": 50.0,
                "sample_days": 10,
                "avg_daily_delta_gb_7d": 0.45,
                "avg_daily_delta_gb_30d": 0.5,
                "estimated_days_to_85pct": 21
              },
              "offsite_backup": {
                "configured": true,
                "status": "auth_expired",
                "remote": "gdrive",
                "last_sync_epoch": 1797090000,
                "last_sync_at": "2026-12-13 03:35",
                "retention_days": 30,
                "error_summary": "token expired"
              },
              "backup_verify": {
                "checked_epoch": 1797095000,
                "checked_at": "2026-12-13 04:30",
                "passed": false,
                "passed_count": 6,
                "total_count": 7,
                "failed_names": ["halo"]
              }
            }
        """.trimIndent()

        val decoded = repo.decodeRemoteOpsHealth(jsonStr)
        assertEquals(0L, decoded.telemetryTimestamp)
        assertNotNull(decoded.diskTrend)
        assertEquals(21, decoded.diskTrend?.estimatedDaysTo85Pct)
        assertTrue(formatDiskTrendSummary(decoded.diskTrend!!).contains("21 天"))
        assertEquals("auth_expired", decoded.offsiteBackup?.status)
        assertFalse(decoded.backupVerify!!.passed)
        assertEquals(
            OpsBannerSeverity.DEGRADED,
            resolveOpsBannerSeverity(
                services = listOf(ServiceHealthDto("Halo", "https://example.com", "UP", 20)),
                sslCertificates = listOf(SslCertDto("example.com", 60, status = "HEALTHY")),
                backups = decoded.backups,
                diskTrend = decoded.diskTrend,
                offsiteBackup = decoded.offsiteBackup,
                backupVerify = decoded.backupVerify
            )
        )
    }

    @Test
    fun `OpsHealthAlertEvaluator triggers threshold alerts and enforces 24h per-type debounce`() {
        val nowSec = 1_800_000_000L
        val riskyHealth = OpsHealthResponse(
            telemetryTimestamp = nowSec - 2400L, // > 30 分钟
            vps = VpsHardwareDto(
                disks = listOf(DiskMetricDto(mount = "/data", usedGb = 25.0, totalGb = 30.0, usagePct = 83.3))
            ),
            probeResult = ClientProbeResult(
                services = listOf(ServiceHealthDto("Halo", "https://example.com", "UP", 30)),
                sslCertificates = listOf(SslCertDto("example.com", daysRemaining = 10, status = "WARNING"))
            ),
            backups = BackupSummaryDto(date = "2026-12-13", readyCount = 6, totalCount = 7),
            diskTrend = DiskTrendDto(mount = "/data", usedGb = 25.0, totalGb = 30.0, usagePct = 83.3, estimatedDaysTo85Pct = 2)
        )

        val alerts = OpsHealthAlertEvaluator.evaluate(riskyHealth, nowEpochSeconds = nowSec)
        assertEquals(
            setOf(
                OpsAlertType.DISK_USAGE,
                OpsAlertType.SSL_EXPIRING,
                OpsAlertType.BACKUP_ANOMALY,
                OpsAlertType.TELEMETRY_STALE
            ),
            alerts.map { it.type }.toSet()
        )

        val memPrefs = InMemorySharedPreferences()
        val firstPass = OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(alerts, memPrefs, nowMillis = nowSec * 1000L)
        assertEquals(4, firstPass.size)

        // 6 小时内再次巡检不应重复发通知
        val secondPass = OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(
            alerts,
            memPrefs,
            nowMillis = (nowSec + 6L * 3600L) * 1000L
        )
        assertTrue("24 小时防抖窗口内不应重复告警", secondPass.isEmpty())

        // 超过 24 小时后允许再次发出告警
        val thirdPass = OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(
            alerts,
            memPrefs,
            nowMillis = (nowSec + 25L * 3600L) * 1000L
        )
        assertEquals(4, thirdPass.size)

        // 健康状态应返回零告警
        val healthy = OpsHealthResponse(
            telemetryTimestamp = nowSec - 120L,
            vps = VpsHardwareDto(
                disks = listOf(DiskMetricDto(mount = "/data", usedGb = 12.0, totalGb = 30.0, usagePct = 40.0))
            ),
            probeResult = ClientProbeResult(
                services = listOf(ServiceHealthDto("Halo", "https://example.com", "UP", 30)),
                sslCertificates = listOf(SslCertDto("example.com", daysRemaining = 60, status = "HEALTHY"))
            ),
            backups = BackupSummaryDto(date = "2026-12-13", readyCount = 7, totalCount = 7),
            offsiteBackup = OffsiteBackupDto(configured = true, status = "ok", lastSyncEpoch = nowSec - 600L),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7, stale = false)
        )
        assertTrue(OpsHealthAlertEvaluator.evaluate(healthy, nowEpochSeconds = nowSec).isEmpty())
    }

    @Test
    fun `resolveLatencySeverityTier separates fast online, high latency warning, and offline error`() {
        assertEquals("HEALTHY", resolveLatencySeverityTier("UP", 180L))
        assertEquals("HEALTHY", resolveLatencySeverityTier("UP", 567L))
        assertEquals("WARNING", resolveLatencySeverityTier("UP", 870L))
        assertEquals("ERROR", resolveLatencySeverityTier("DEGRADED", 120L))
        assertEquals("ERROR", resolveLatencySeverityTier("DOWN", 0L))
    }

    @Test
    fun `OpsHealthAlertWorker skips recording debounce when notification permission denied and delivers once granted (#109)`() = runTest {
        val nowMs = 1_800_000_000_000L
        val prefs = InMemorySharedPreferences()
        val riskyHealth = OpsHealthResponse(
            telemetryTimestamp = nowMs / 1000L - 60L,
            vps = VpsHardwareDto(
                disks = listOf(DiskMetricDto(mount = "/data", usedGb = 26.0, totalGb = 30.0, usagePct = 86.7))
            ),
            offsiteBackup = OffsiteBackupDto(configured = true, status = "ok", lastSyncEpoch = nowMs / 1000L - 300L),
            backups = BackupSummaryDto(date = "2026-12-14", readyCount = 7, totalCount = 7),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7)
        )

        var permissionGranted = false
        val postedTypes = mutableListOf<online.liukoushuiblog.hub.core.sync.OpsAlertType>()

        val deniedRes = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { permissionGranted },
            fetchHealth = { Result.success(riskyHealth) },
            prefs = prefs,
            nowMillis = nowMs,
            runAttemptCount = 0,
            postAlert = { alert ->
                postedTypes += alert.type
                true
            }
        )
        assertEquals(androidx.work.ListenableWorker.Result.success(), deniedRes)
        assertTrue("无通知权限时不得触发发送", postedTypes.isEmpty())
        assertEquals("无通知权限时严禁写入去抖时间戳", 0L, prefs.getLong("last_alert_disk_usage_ms", 0L))

        // 2 小时后用户开启通知权限并重新巡检：必须立刻补发
        permissionGranted = true
        val laterMs = nowMs + 2L * 3600L * 1000L
        val grantedRes = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { permissionGranted },
            fetchHealth = { Result.success(riskyHealth.copy(telemetryTimestamp = laterMs / 1000L - 60L)) },
            prefs = prefs,
            nowMillis = laterMs,
            runAttemptCount = 0,
            postAlert = { alert ->
                postedTypes += alert.type
                true
            }
        )
        assertEquals(androidx.work.ListenableWorker.Result.success(), grantedRes)
        assertEquals(listOf(online.liukoushuiblog.hub.core.sync.OpsAlertType.DISK_USAGE), postedTypes)
        assertEquals(laterMs, prefs.getLong("last_alert_disk_usage_ms", 0L))
    }

    @Test
    fun `OpsHealthAlertWorker retries transient IOException and HTTP 5xx up to 3 attempts and fails on non-retryable errors (#10)`() = runTest {
        val prefs = InMemorySharedPreferences()
        val ioRetry = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { true },
            fetchHealth = { Result.failure(java.io.IOException("network blip")) },
            prefs = prefs,
            nowMillis = 1_800_000_000_000L,
            runAttemptCount = 0,
            postAlert = { true }
        )
        assertEquals(androidx.work.ListenableWorker.Result.retry(), ioRetry)

        val ioExhausted = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { true },
            fetchHealth = { Result.failure(java.io.IOException("network down")) },
            prefs = prefs,
            nowMillis = 1_800_000_000_000L,
            runAttemptCount = 3,
            postAlert = { true }
        )
        assertEquals(androidx.work.ListenableWorker.Result.failure(), ioExhausted)

        val resp503 = retrofit2.Response.error<String>(
            503,
            okhttp3.ResponseBody.create(null, "unavailable")
        )
        val http503Retry = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { true },
            fetchHealth = { Result.failure(retrofit2.HttpException(resp503)) },
            prefs = prefs,
            nowMillis = 1_800_000_000_000L,
            runAttemptCount = 2,
            postAlert = { true }
        )
        assertEquals(androidx.work.ListenableWorker.Result.retry(), http503Retry)

        val unexpectedFail = online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.executeAlertCheck(
            canPostNotification = { true },
            fetchHealth = { Result.failure(IllegalStateException("bad json")) },
            prefs = prefs,
            nowMillis = 1_800_000_000_000L,
            runAttemptCount = 0,
            postAlert = { true }
        )
        assertEquals(androidx.work.ListenableWorker.Result.failure(), unexpectedFail)
    }

    @Test
    fun `OpsHealthAlertEvaluator reminds unconfigured offsite backup once per 7 days (#1)`() {
        val nowSec = 1_800_000_000L
        val health = OpsHealthResponse(
            telemetryTimestamp = nowSec - 60L,
            vps = VpsHardwareDto(disks = listOf(DiskMetricDto(mount = "/data", usedGb = 10.0, totalGb = 30.0, usagePct = 33.3))),
            backups = BackupSummaryDto(date = "2026-12-14", readyCount = 7, totalCount = 7),
            offsiteBackup = OffsiteBackupDto(configured = false, status = "unconfigured"),
            backupVerify = BackupVerifyDto(passed = true, passedCount = 7, totalCount = 7)
        )
        val alerts = OpsHealthAlertEvaluator.evaluate(health, nowEpochSeconds = nowSec)
        assertEquals(listOf(online.liukoushuiblog.hub.core.sync.OpsAlertType.OFFSITE_UNCONFIGURED), alerts.map { it.type })

        val prefs = InMemorySharedPreferences()
        assertEquals(1, OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(alerts, prefs, nowSec * 1000L).size)
        // 3 天后仍在 7 天静默窗口内
        assertTrue(
            OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(alerts, prefs, (nowSec + 3L * 86400L) * 1000L).isEmpty()
        )
        // 8 天后允许再次低频提醒
        assertEquals(
            1,
            OpsHealthAlertEvaluator.filterAndRecordDebouncedAlerts(alerts, prefs, (nowSec + 8L * 86400L) * 1000L).size
        )
    }

    @Test
    fun `OpsRemoteHealthDto decodes explicit telemetry_timestamp separately from client probe model (#4)`() {
        val repo = OpsRepository()
        val payload = """
            {
              "code": 200,
              "timestamp": 1797240000,
              "telemetry_timestamp": 1797239940,
              "vps": { "hostname": "ser420953624204", "uptime": "12天 1小时" },
              "backups": { "date": "2026-12-14", "ready_count": 7, "total_count": 7 },
              "backup_verify": {
                "checked_epoch": 1797164317,
                "checked_at": "2026-12-14 16:30",
                "passed": true,
                "passed_count": 7,
                "total_count": 7,
                "age_days": 0.9,
                "stale": false
              }
            }
        """.trimIndent()
        val remote = repo.decodeRemoteOpsHealth(payload)
        assertEquals(1797239940L, remote.telemetryTimestamp)
        assertEquals(0.9, remote.backupVerify?.ageDays ?: 0.0, 0.01)
        assertFalse(remote.backupVerify!!.stale)
    }

    private class InMemorySharedPreferences : android.content.SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { map.clear(); pending.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
