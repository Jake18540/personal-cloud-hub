package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 服务端 `ops_health.json` 真实契约模型（与 `scripts/generate_ops_health.py` 字段 1:1 对齐，不含端侧自探字段）。
 */
@Serializable
data class OpsRemoteHealthDto(
    val code: Int = 200,
    val timestamp: Long = 0,
    @SerialName("telemetry_timestamp")
    val telemetryTimestamp: Long = 0,
    val vps: VpsHardwareDto? = null,
    val backups: BackupSummaryDto? = null,
    @SerialName("disk_trend")
    val diskTrend: DiskTrendDto? = null,
    @SerialName("offsite_backup")
    val offsiteBackup: OffsiteBackupDto? = null,
    @SerialName("backup_verify")
    val backupVerify: BackupVerifyDto? = null
)

/**
 * 客户端本地并发探活结果（延迟探活 + X.509 SSL 证书解析）。
 */
data class ClientProbeResult(
    val services: List<ServiceHealthDto> = emptyList(),
    val sslCertificates: List<SslCertDto> = emptyList()
)

/**
 * 云中枢看板与告警 Worker 使用的聚合视图模型（服务端遥测 + 端侧探活）。
 */
data class OpsHealthResponse(
    val code: Int = 200,
    val timestamp: Long = 0,
    val telemetryTimestamp: Long = 0,
    val vps: VpsHardwareDto? = null,
    val probeResult: ClientProbeResult = ClientProbeResult(),
    val backups: BackupSummaryDto? = null,
    val diskTrend: DiskTrendDto? = null,
    val offsiteBackup: OffsiteBackupDto? = null,
    val backupVerify: BackupVerifyDto? = null
) {
    val services: List<ServiceHealthDto>
        get() = probeResult.services

    val sslCertificates: List<SslCertDto>
        get() = probeResult.sslCertificates
}

@Serializable
data class VpsHardwareDto(
    val hostname: String = "vps-main",
    val uptime: String = "正常运行中",
    @SerialName("load_average")
    val loadAverage: List<Double> = emptyList(),
    val memory: MemoryUsageDto? = null,
    val disk: DiskUsageDto? = null,
    val disks: List<DiskMetricDto> = emptyList()
)

@Serializable
data class MemoryUsageDto(
    @SerialName("used_mb")
    val usedMb: Int = 0,
    @SerialName("total_mb")
    val totalMb: Int = 0,
    @SerialName("usage_pct")
    val usagePct: Double = 0.0
)

@Serializable
data class DiskUsageDto(
    @SerialName("used_gb")
    val usedGb: Double = 0.0,
    @SerialName("total_gb")
    val totalGb: Double = 0.0,
    @SerialName("usage_pct")
    val usagePct: Double = 0.0
)

@Serializable
data class ServiceHealthDto(
    val name: String,
    val endpoint: String,
    val status: String = "UP", // UP, DOWN, DEGRADED
    @SerialName("latency_ms")
    val latencyMs: Long = 0
)

@Serializable
data class SslCertDto(
    val domain: String,
    @SerialName("days_remaining")
    val daysRemaining: Int = 0,
    val issuer: String = "Let's Encrypt",
    val status: String = "HEALTHY" // HEALTHY, WARNING, CRITICAL
)

@Serializable
data class DiskMetricDto(
    val mount: String = "/",
    val label: String = "磁盘",
    @SerialName("used_gb")
    val usedGb: Double = 0.0,
    @SerialName("total_gb")
    val totalGb: Double = 0.0,
    @SerialName("free_gb")
    val freeGb: Double = 0.0,
    @SerialName("usage_pct")
    val usagePct: Double = 0.0
)

@Serializable
data class BackupSummaryDto(
    val date: String = "",
    @SerialName("ready_count")
    val readyCount: Int = 0,
    @SerialName("total_count")
    val totalCount: Int = 8,
    val items: List<BackupItemDto> = emptyList(),
    @SerialName("tenant_backups")
    val tenantBackups: List<BackupItemDto> = emptyList()
)

@Serializable
data class BackupItemDto(
    val name: String = "",
    val label: String = "",
    val present: Boolean = false,
    @SerialName("file_name")
    val fileName: String? = null,
    @SerialName("size_bytes")
    val sizeBytes: Long = 0L,
    @SerialName("modified_epoch")
    val modifiedEpoch: Long = 0L
)

@Serializable
data class DiskTrendDto(
    val mount: String = "/data",
    @SerialName("used_gb")
    val usedGb: Double = 0.0,
    @SerialName("total_gb")
    val totalGb: Double = 0.0,
    @SerialName("usage_pct")
    val usagePct: Double = 0.0,
    @SerialName("sample_days")
    val sampleDays: Int = 0,
    @SerialName("avg_daily_delta_gb_7d")
    val avgDailyDeltaGb7d: Double? = null,
    @SerialName("avg_daily_delta_gb_30d")
    val avgDailyDeltaGb30d: Double? = null,
    @SerialName("estimated_days_to_85pct")
    val estimatedDaysTo85Pct: Int? = null
)

@Serializable
data class OffsiteBackupDto(
    val configured: Boolean = false,
    val status: String = "unconfigured",
    val remote: String? = null,
    @SerialName("last_sync_epoch")
    val lastSyncEpoch: Long = 0L,
    @SerialName("last_sync_at")
    val lastSyncAt: String = "",
    @SerialName("duration_seconds")
    val durationSeconds: Double = 0.0,
    @SerialName("retention_days")
    val retentionDays: Int = 30,
    @SerialName("error_summary")
    val errorSummary: String? = null
)

@Serializable
data class BackupVerifyDto(
    @SerialName("checked_epoch")
    val checkedEpoch: Long = 0L,
    @SerialName("checked_at")
    val checkedAt: String = "",
    val passed: Boolean = true,
    @SerialName("passed_count")
    val passedCount: Int = 0,
    @SerialName("total_count")
    val totalCount: Int = 0,
    @SerialName("failed_names")
    val failedNames: List<String> = emptyList(),
    @SerialName("age_days")
    val ageDays: Double? = null,
    val stale: Boolean = false,
    val items: List<BackupVerifyItemDto> = emptyList()
)

@Serializable
data class BackupVerifyItemDto(
    val name: String = "",
    val label: String = "",
    @SerialName("file_name")
    val fileName: String? = null,
    val ok: Boolean = false,
    val detail: String = ""
)
