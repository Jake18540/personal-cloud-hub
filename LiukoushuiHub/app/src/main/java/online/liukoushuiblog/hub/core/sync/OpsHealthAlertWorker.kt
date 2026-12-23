package online.liukoushuiblog.hub.core.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import online.liukoushuiblog.hub.MainActivity
import online.liukoushuiblog.hub.R
import online.liukoushuiblog.hub.data.model.OpsHealthResponse
import online.liukoushuiblog.hub.data.repository.OpsRepository
import online.liukoushuiblog.hub.widget.QuickCaptureGlanceWidget
import retrofit2.HttpException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class OpsAlertType(
    val key: String,
    val notificationId: Int,
    val debounceWindowMs: Long = OpsHealthAlertEvaluator.DEBOUNCE_WINDOW_MS
) {
    DISK_USAGE("disk_usage", 9101),
    SSL_EXPIRING("ssl_expiring", 9102),
    BACKUP_ANOMALY("backup_anomaly", 9103),
    TELEMETRY_STALE("telemetry_stale", 9104),
    OFFSITE_UNCONFIGURED(
        key = "offsite_unconfigured",
        notificationId = 9105,
        debounceWindowMs = 7L * 24L * 60L * 60L * 1000L
    )
}

data class OpsAlert(
    val type: OpsAlertType,
    val title: String,
    val message: String
)

object OpsHealthAlertEvaluator {
    const val DISK_WARNING_THRESHOLD_PCT = 80.0
    const val SSL_WARNING_DAYS = 14
    const val TELEMETRY_STALE_SECONDS = 30L * 60L
    const val DEBOUNCE_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun evaluate(
        health: OpsHealthResponse,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): List<OpsAlert> {
        val alerts = mutableListOf<OpsAlert>()

        // 1. 磁盘占用 >= 80% 告警（检查所有磁盘挂载及 legacy disk）
        val diskCandidates = buildList {
            health.vps?.disks?.forEach { add(it.mount to it.usagePct) }
            if (isEmpty() && health.vps?.disk != null) {
                add("/" to health.vps.disk.usagePct)
            }
            health.diskTrend?.let { trend ->
                if (none { it.first == trend.mount }) {
                    add(trend.mount to trend.usagePct)
                }
            }
        }
        val highDisks = diskCandidates.filter { it.second >= DISK_WARNING_THRESHOLD_PCT }
        if (highDisks.isNotEmpty()) {
            val detail = highDisks.joinToString("，") { (mount, pct) ->
                "$mount ${String.format(Locale.US, "%.1f%%", pct)}"
            }
            val daysHint = health.diskTrend?.estimatedDaysTo85Pct?.let { days ->
                if (days <= 0) "（已触及 85% 水位）" else "（预计 ${days} 天达 85% 水位）"
            }.orEmpty()
            alerts += OpsAlert(
                type = OpsAlertType.DISK_USAGE,
                title = "VPS 磁盘空间预警",
                message = "高占用分区：$detail$daysHint，请及时清理历史数据。"
            )
        }

        // 2. SSL 证书剩余天数 < 14 天告警
        val expiringCerts = health.sslCertificates.filter { it.daysRemaining < SSL_WARNING_DAYS }
        if (expiringCerts.isNotEmpty()) {
            val minCert = expiringCerts.minBy { it.daysRemaining }
            val extra = if (expiringCerts.size > 1) " 等 ${expiringCerts.size} 个域名" else ""
            alerts += OpsAlert(
                type = OpsAlertType.SSL_EXPIRING,
                title = "SSL 证书临期预警",
                message = "${minCert.domain}$extra 证书仅剩 ${minCert.daysRemaining} 天到期，请检查自动续签。"
            )
        }

        // 3. 当日热备缺失 / 异地冷备失败 / 本周校验失败
        val backupIssues = mutableListOf<String>()
        health.backups?.let { backups ->
            if (backups.totalCount > 0 && backups.readyCount < backups.totalCount) {
                val missingTenants = backups.tenantBackups.filter { !it.present }.map { it.label.ifBlank { it.name } }
                val tenantSuffix = if (missingTenants.isNotEmpty()) "（缺失租户：${missingTenants.joinToString("、")}）" else ""
                backupIssues += "今日热备仅 ${backups.readyCount}/${backups.totalCount}$tenantSuffix"
            }
        }
        health.backupVerify?.let { verify ->
            if (!verify.passed) {
                val failedText = verify.failedNames.joinToString(",").ifBlank { "部分数据库" }
                backupIssues += "周检恢复校验失败（$failedText）"
            } else if (verify.stale) {
                backupIssues += "每周恢复校验已过期（超过 8 天未巡检）"
            }
        }
        health.offsiteBackup?.let { offsite ->
            if (offsite.configured && offsite.status in setOf("failed", "auth_expired")) {
                backupIssues += if (offsite.status == "auth_expired") {
                    "异地冷备授权过期（需重连 ${offsite.remote ?: "rclone"}）"
                } else {
                    "异地冷备同步失败"
                }
            } else if (offsite.configured) {
                val syncAgeSec = nowEpochSeconds - offsite.lastSyncEpoch
                if (offsite.lastSyncEpoch <= 0L || syncAgeSec > 36L * 3600L) {
                    backupIssues += "异地冷备超过 36 小时未同步成功"
                }
            }
        }
        if (backupIssues.isNotEmpty()) {
            alerts += OpsAlert(
                type = OpsAlertType.BACKUP_ANOMALY,
                title = "VPS 备份体系告警",
                message = backupIssues.joinToString("；") + "，请前往云中枢看板核查。"
            )
        }

        // 4. ops_health.json 超过 30 分钟未更新（stale）
        val isTimestampStale = health.telemetryTimestamp > 0L &&
            (nowEpochSeconds - health.telemetryTimestamp) > TELEMETRY_STALE_SECONDS
        val isMissingWhileOnline = health.telemetryTimestamp <= 0L &&
            health.vps == null &&
            health.services.any { it.status == "UP" }
        if (isTimestampStale || isMissingWhileOnline) {
            val staleMinutes = if (health.telemetryTimestamp > 0L) {
                ((nowEpochSeconds - health.telemetryTimestamp) / 60L).coerceAtLeast(31L)
            } else {
                0L
            }
            val msg = if (staleMinutes > 0L) {
                "ops_health.json 已超过 $staleMinutes 分钟未刷新，请检查 VPS cron 探针。"
            } else {
                "业务服务在线但未获取到 ops_health.json 遥测快照，请检查静态分发状态。"
            }
            alerts += OpsAlert(
                type = OpsAlertType.TELEMETRY_STALE,
                title = "运维遥测快照过期",
                message = msg
            )
        }

        // 5. 异地冷备未启用（#1 低频每 7 天提醒一次，避免长期静默）
        health.offsiteBackup?.let { offsite ->
            if (!offsite.configured) {
                alerts += OpsAlert(
                    type = OpsAlertType.OFFSITE_UNCONFIGURED,
                    title = "异地冷备未启用提醒",
                    message = "当前仅保留本地热备，建议完成 Cloudflare R2 / 加密远端配置以补齐 3-2-1 容灾。"
                )
            }
        }

        return alerts
    }

    fun filterDebouncedAlerts(
        alerts: List<OpsAlert>,
        prefs: SharedPreferences,
        nowMillis: Long,
        debounceWindowMs: Long? = null
    ): List<OpsAlert> {
        if (alerts.isEmpty()) return emptyList()
        val pending = mutableListOf<OpsAlert>()
        for (alert in alerts) {
            val key = "last_alert_${alert.type.key}_ms"
            val lastSent = prefs.getLong(key, 0L)
            val windowMs = debounceWindowMs ?: alert.type.debounceWindowMs
            if (lastSent <= 0L || (nowMillis - lastSent) >= windowMs) {
                pending += alert
            }
        }
        return pending
    }

    fun recordAlertSent(
        alertType: OpsAlertType,
        prefs: SharedPreferences,
        nowMillis: Long
    ) {
        prefs.edit().putLong("last_alert_${alertType.key}_ms", nowMillis).apply()
    }

    fun recordAlertsSent(
        alerts: List<OpsAlert>,
        prefs: SharedPreferences,
        nowMillis: Long
    ) {
        if (alerts.isEmpty()) return
        val editor = prefs.edit()
        for (alert in alerts) {
            editor.putLong("last_alert_${alert.type.key}_ms", nowMillis)
        }
        editor.apply()
    }

    fun filterAndRecordDebouncedAlerts(
        alerts: List<OpsAlert>,
        prefs: SharedPreferences,
        nowMillis: Long,
        debounceWindowMs: Long? = null
    ): List<OpsAlert> {
        val dispatched = filterDebouncedAlerts(alerts, prefs, nowMillis, debounceWindowMs)
        recordAlertsSent(dispatched, prefs, nowMillis)
        return dispatched
    }
}

@HiltWorker
class OpsHealthAlertWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val opsRepository: OpsRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        createNotificationChannel(appContext)
        val prefs = appContext.getSharedPreferences(PREFS_OPS_ALERTS, Context.MODE_PRIVATE)
        return executeAlertCheck(
            canPostNotification = { canPostNotification(appContext) },
            fetchHealth = { opsRepository.getHealthDashboardData() },
            prefs = prefs,
            nowMillis = System.currentTimeMillis(),
            runAttemptCount = runAttemptCount,
            postAlert = { alert -> postOpsAlertNotification(appContext, alert) }
        )
    }

    private fun canPostNotification(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun postOpsAlertNotification(context: Context, alert: OpsAlert): Boolean {
        return try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(QuickCaptureGlanceWidget.EXTRA_NAVIGATE_TO, "settings")
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                alert.type.notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID_OPS_ALERTS)
                .setSmallIcon(R.drawable.ic_quick_memo)
                .setContentTitle(alert.title)
                .setContentText(alert.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            NotificationManagerCompat.from(context).notify(alert.type.notificationId, notification)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission denied while posting ${alert.type.key}", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post notification for ${alert.type.key}", e)
            false
        }
    }

    companion object {
        private const val TAG = "OpsHealthAlertWorker"
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val UNIQUE_WORK_NAME = "OpsHealthAlertWork"
        private const val PREFS_OPS_ALERTS = "ops_health_alerts"
        const val CHANNEL_ID_OPS_ALERTS = "ops_health_alerts"

        internal suspend fun executeAlertCheck(
            canPostNotification: () -> Boolean,
            fetchHealth: suspend () -> kotlin.Result<OpsHealthResponse>,
            prefs: SharedPreferences,
            nowMillis: Long,
            runAttemptCount: Int,
            postAlert: (OpsAlert) -> Boolean
        ): Result {
            if (!canPostNotification()) {
                return Result.success()
            }
            return try {
                val res = fetchHealth()
                val err = res.exceptionOrNull()
                if (err != null) {
                    return classifyFailureResult(err, runAttemptCount)
                }
                val health = res.getOrNull() ?: return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
                val rawAlerts = OpsHealthAlertEvaluator.evaluate(
                    health = health,
                    nowEpochSeconds = nowMillis / 1000L
                )
                val pendingAlerts = OpsHealthAlertEvaluator.filterDebouncedAlerts(
                    alerts = rawAlerts,
                    prefs = prefs,
                    nowMillis = nowMillis
                )
                for (alert in pendingAlerts) {
                    if (postAlert(alert)) {
                        OpsHealthAlertEvaluator.recordAlertSent(alert.type, prefs, nowMillis)
                    }
                }
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                classifyFailureResult(e, runAttemptCount)
            }
        }

        internal fun classifyFailureResult(error: Throwable, runAttemptCount: Int): Result {
            return when (error) {
                is CancellationException -> throw error
                is IOException -> if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
                is HttpException -> if (error.code() >= 500 && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
                else -> {
                    runCatching { Log.e(TAG, "OpsHealthAlertWorker failed", error) }
                    Result.failure()
                }
            }
        }

        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID_OPS_ALERTS,
                    "云中枢运维预警通知",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "VPS 磁盘水位、SSL 证书临期、热备缺失及遥测断联主动预警"
                    enableVibration(true)
                }
                nm.createNotificationChannel(channel)
            }
        }

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<OpsHealthAlertWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
