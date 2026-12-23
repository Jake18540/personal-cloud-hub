package online.liukoushuiblog.hub.ui.ops

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import online.liukoushuiblog.hub.data.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class OpsBannerSeverity {
    HEALTHY,
    CERT_WARNING,
    DEGRADED,
    DOWN
}

/**
 * 统一聚合服务端健康状态、证书预警与每日热备齐全度（W3 修复：DEGRADED 不再被横幅视作全绿在线）。
 */
internal fun resolveOpsBannerSeverity(
    services: List<ServiceHealthDto>,
    sslCertificates: List<SslCertDto>,
    backups: BackupSummaryDto? = null,
    diskTrend: DiskTrendDto? = null,
    offsiteBackup: OffsiteBackupDto? = null,
    backupVerify: BackupVerifyDto? = null
): OpsBannerSeverity {
    val hasMissingBackup = backups != null && backups.totalCount > 0 && backups.readyCount < backups.totalCount
    val hasDiskHigh = (diskTrend?.usagePct ?: 0.0) >= 80.0
    val hasVerifyFailed = backupVerify != null && (!backupVerify.passed || backupVerify.stale)
    val hasOffsiteFailed = offsiteBackup != null && offsiteBackup.configured &&
        (offsiteBackup.status in setOf("failed", "auth_expired") || offsiteBackup.lastSyncEpoch <= 0L)
    return when {
        services.any { it.status == "DOWN" } -> OpsBannerSeverity.DOWN
        services.any { it.status == "DEGRADED" } || hasMissingBackup || hasDiskHigh || hasVerifyFailed || hasOffsiteFailed ->
            OpsBannerSeverity.DEGRADED
        sslCertificates.any { resolveSslCertTier(it.daysRemaining) != "HEALTHY" || it.status != "HEALTHY" } -> OpsBannerSeverity.CERT_WARNING
        else -> OpsBannerSeverity.HEALTHY
    }
}

internal fun formatDiskTrendSummary(trend: DiskTrendDto): String {
    val dailyDelta = trend.avgDailyDeltaGb30d ?: trend.avgDailyDeltaGb7d
    val rateText = when {
        dailyDelta == null || trend.sampleDays < 2 -> "样本积累中（需满 2 天）"
        dailyDelta > 0.01 -> String.format(Locale.US, "日均 +%.2f GB", dailyDelta)
        dailyDelta < -0.01 -> String.format(Locale.US, "日均 %.2f GB", dailyDelta)
        else -> "增量平稳（≈ 0 GB/天）"
    }
    val horizonText = when (val days = trend.estimatedDaysTo85Pct) {
        null -> if (trend.usagePct >= 85.0) "已超 85% 警戒水位" else "容量裕度充足"
        0 -> "已触达 85% 警戒水位"
        else -> "预计 ${days} 天达 85% 水位"
    }
    return "${trend.mount} 趋势：$rateText · $horizonText"
}

internal fun resolveSslCertTier(daysRemaining: Int): String = when {
    daysRemaining > 15 -> "HEALTHY"
    daysRemaining > 7 -> "WARNING"
    else -> "CRITICAL"
}

/**
 * 延迟徽章语义分级：服务在线且 < 600ms 为翡翠绿，>= 600ms 为琥珀黄警告；
 * 仅在服务离线/异常（非 UP）时才使用珊瑚红，避免正常高延迟误报为故障。
 */
internal fun resolveLatencySeverityTier(status: String, latencyMs: Long): String = when {
    status != "UP" -> "ERROR"
    latencyMs < 600L -> "HEALTHY"
    else -> "WARNING"
}

internal fun resolveSslCertProgress(daysRemaining: Int): Float =
    (daysRemaining / 90f).coerceIn(0f, 1f)

internal fun formatBackupSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

internal fun formatBackupTime(epochSecondsOrMillis: Long): String {
    if (epochSecondsOrMillis <= 0L) return "--:--"
    val normalizedSeconds = if (epochSecondsOrMillis >= 100_000_000_000L) {
        epochSecondsOrMillis / 1000L
    } else {
        epochSecondsOrMillis
    }
    return runCatching {
        Instant.ofEpochSecond(normalizedSeconds)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    }.getOrDefault("--:--")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpsDashboardScreen(
    viewModel: OpsDashboardViewModel,
    onBackClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "云中枢运维与健康看板",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (uiState.lastRefreshTime.isNotBlank()) {
                            Text(
                                text = if (uiState.isStale) {
                                    "上次成功: ${uiState.lastRefreshTime}（缓存可能已过期）"
                                } else {
                                    "最后更新: ${uiState.lastRefreshTime}"
                                },
                                fontSize = 11.sp,
                                color = if (uiState.isStale) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refresh() },
                        enabled = !uiState.isLoading
                    ) {
                        if (uiState.isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "刷新看板"
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = uiState.isLoading,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val data = uiState.data
            if (data == null && uiState.isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("正在进行全链路端点探活与 SSL 证书审计...", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            } else if (data == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = uiState.errorMessage ?: "暂无运维监控数据",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { viewModel.refresh() }) {
                            Text("重新探测")
                        }
                    }
                }
            } else {
                val bannerSeverity = resolveOpsBannerSeverity(
                    services = data.services,
                    sslCertificates = data.sslCertificates,
                    backups = data.backups,
                    diskTrend = data.diskTrend,
                    offsiteBackup = data.offsiteBackup,
                    backupVerify = data.backupVerify
                )

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // W1：后台/手动刷新失败但保留缓存时，顶部必须明确渲染告警与重试入口
                    if (!uiState.errorMessage.isNullOrBlank()) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "刷新失败（${uiState.errorMessage}），当前展示缓存数据",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    TextButton(
                                        onClick = { viewModel.refresh() },
                                        enabled = !uiState.isLoading
                                    ) {
                                        Text("重试", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }

                    // 1. 全局系统健康状态摘要横幅
                    item {
                        HealthSummaryBanner(
                            severity = bannerSeverity,
                            servicesCount = data.services.size,
                            upCount = data.services.count { it.status == "UP" },
                            backups = data.backups,
                            diskTrend = data.diskTrend,
                            offsiteBackup = data.offsiteBackup,
                            backupVerify = data.backupVerify,
                            sslCertificates = data.sslCertificates
                        )
                    }

                    // 2. VPS 基础设施指标卡片
                    item {
                        if (data.vps != null) {
                            VpsHardwareCard(vps = data.vps, diskTrend = data.diskTrend)
                        } else {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.outline
                                    )
                                    Column {
                                        Text(
                                            text = "VPS 硬件指标离线",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "未能拉取到 ops_health.json 硬件指标，业务探针与 SSL 证书正常监控中",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3. 核心业务服务雷达
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Dns,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "核心业务容器探活雷达",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                data.services.forEachIndexed { index, svc ->
                                    ServiceHealthRow(service = svc)
                                    if (index < data.services.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 8.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. 每日数据库热备状态卡片
                    item {
                        DailyBackupsCard(
                            backups = data.backups,
                            offsiteBackup = data.offsiteBackup,
                            backupVerify = data.backupVerify
                        )
                    }

                    // 5. SSL 证书健康生命周期
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Security,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "SSL 证书到期生命周期",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                data.sslCertificates.forEachIndexed { index, cert ->
                                    SslCertRow(cert = cert)
                                    if (index < data.sslCertificates.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 8.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 底部说明
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "运维指标由端点 TLS 探测生成 · 自动隔离敏感配置",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }
        }
    }
}

internal data class HardwareMetricSpec(
    val label: String,
    val mainValue: String,
    val subValue: String,
    val progress: Float,
    val isAvailable: Boolean,
    val isWarning: Boolean = false
)

internal fun resolveVpsHardwareMetrics(vps: VpsHardwareDto): List<HardwareMetricSpec> {
    val firstLoad = vps.loadAverage.firstOrNull()
    val loadSpec = if (firstLoad != null) {
        HardwareMetricSpec(
            label = "系统负载",
            mainValue = firstLoad.toString(),
            subValue = "1m/5m/15m",
            progress = (firstLoad / 2.0).toFloat().coerceIn(0f, 1f),
            isAvailable = true,
            isWarning = firstLoad > 2.0
        )
    } else {
        HardwareMetricSpec(
            label = "系统负载",
            mainValue = "--",
            subValue = "指标不可用",
            progress = 0f,
            isAvailable = false
        )
    }

    val mem = vps.memory
    val memSpec = if (mem != null) {
        val memPct = mem.usagePct.toFloat()
        HardwareMetricSpec(
            label = "内存使用",
            mainValue = "${memPct.toInt()}%",
            subValue = "${mem.usedMb}M / ${mem.totalMb}M",
            progress = (memPct / 100f).coerceIn(0f, 1f),
            isAvailable = true,
            isWarning = memPct > 80f
        )
    } else {
        HardwareMetricSpec(
            label = "内存使用",
            mainValue = "--",
            subValue = "指标不可用",
            progress = 0f,
            isAvailable = false
        )
    }

    val diskSpecs = if (vps.disks.isNotEmpty()) {
        vps.disks.map { d ->
            val diskPct = d.usagePct.toFloat()
            HardwareMetricSpec(
                label = d.label.ifBlank { "磁盘 ${d.mount}" },
                mainValue = "${diskPct.toInt()}%",
                subValue = "${d.usedGb}G/${d.totalGb}G · 余${d.freeGb}G",
                progress = (diskPct / 100f).coerceIn(0f, 1f),
                isAvailable = true,
                isWarning = diskPct > 85f
            )
        }
    } else {
        val disk = vps.disk
        val singleDiskSpec = if (disk != null) {
            val diskPct = disk.usagePct.toFloat()
            HardwareMetricSpec(
                label = "磁盘空间",
                mainValue = "${diskPct.toInt()}%",
                subValue = "${disk.usedGb}G / ${disk.totalGb}G",
                progress = (diskPct / 100f).coerceIn(0f, 1f),
                isAvailable = true,
                isWarning = diskPct > 85f
            )
        } else {
            HardwareMetricSpec(
                label = "磁盘空间",
                mainValue = "--",
                subValue = "指标不可用",
                progress = 0f,
                isAvailable = false
            )
        }
        listOf(singleDiskSpec)
    }

    return listOf(loadSpec, memSpec) + diskSpecs
}

private data class BannerStyle(
    val bgColor: Color,
    val contentColor: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val desc: String
)

@Composable
private fun HealthSummaryBanner(
    severity: OpsBannerSeverity,
    servicesCount: Int,
    upCount: Int,
    backups: BackupSummaryDto? = null,
    diskTrend: DiskTrendDto? = null,
    offsiteBackup: OffsiteBackupDto? = null,
    backupVerify: BackupVerifyDto? = null,
    sslCertificates: List<SslCertDto> = emptyList()
) {
    val missingBackup = backups != null && backups.totalCount > 0 && backups.readyCount < backups.totalCount
    val diskHigh = (diskTrend?.usagePct ?: 0.0) >= 80.0
    val verifyFailed = backupVerify != null && !backupVerify.passed
    val offsiteFailed = offsiteBackup != null && offsiteBackup.configured &&
        offsiteBackup.status in setOf("failed", "auth_expired")
    val minSslDays = sslCertificates.minOfOrNull { it.daysRemaining }
    val style = when (severity) {
        OpsBannerSeverity.DOWN -> BannerStyle(
            bgColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            icon = Icons.Default.Error,
            title = "存在服务异常宕机",
            desc = "检测到部分关键业务服务未响应，请检查 VPS 容器状态"
        )
        OpsBannerSeverity.DEGRADED -> {
            val allServicesUp = upCount == servicesCount
            val (title, desc) = when {
                allServicesUp && diskHigh ->
                    "磁盘容量达到高水位" to "${diskTrend?.mount ?: "/data"} 已使用 ${String.format(Locale.US, "%.1f", diskTrend?.usagePct ?: 0.0)}%，请及时清理历史数据"
                allServicesUp && missingBackup ->
                    "每日热备存在缺失" to "今日核心库热备完成 ${backups!!.readyCount}/${backups.totalCount}，请排查备份脚本日志"
                allServicesUp && verifyFailed ->
                    "备份恢复校验异常" to "周检校验失败项：${backupVerify?.failedNames?.joinToString()?.ifBlank { "见下方明细" }}"
                allServicesUp && offsiteFailed ->
                    "异地冷备同步异常" to (offsiteBackup?.errorSummary ?: "rclone 异地同步未成功，请检查远端配置")
                else ->
                    "部分服务状态降级" to "$upCount/$servicesCount 个核心服务正常，部分节点响应异常，请留意下方列表"
            }
            BannerStyle(
                bgColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                icon = Icons.Default.Warning,
                title = title,
                desc = desc
            )
        }
        OpsBannerSeverity.CERT_WARNING -> BannerStyle(
            bgColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            icon = Icons.Default.Warning,
            title = "SSL 证书临期预警",
            desc = "部分域名 SSL 证书剩余有效天数不足 15 天，建议提前续签"
        )
        OpsBannerSeverity.HEALTHY -> {
            val certSuffix = if (minSslDays != null) " · 证书均在安全期（剩余 $minSslDays 天）" else " · 证书均在安全期"
            BannerStyle(
                bgColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                icon = Icons.Default.CheckCircle,
                title = "所有云端节点健康在线",
                desc = "全网反向代理正常 · $upCount/$servicesCount 个核心服务在线$certSuffix"
            )
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = style.bgColor,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = style.contentColor
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = style.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = style.contentColor
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = style.desc,
                    fontSize = 12.sp,
                    color = style.contentColor.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun VpsHardwareCard(vps: VpsHardwareDto, diskTrend: DiskTrendDto? = null) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Computer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "VPS 节点基本信息",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                val compactUptime = vps.uptime.replace(" ", "")
                val hostText = if (compactUptime.isNotBlank()) {
                    "${vps.hostname} · 运行 $compactUptime"
                } else {
                    vps.hostname
                }
                Text(
                    text = hostText,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 硬件指标布局：3 项单行展示，支持双盘（系统盘 / + 数据盘 /data）2x2 网格防止文字挤压
            val specs = resolveVpsHardwareMetrics(vps)
            val rows = if (specs.size <= 3) listOf(specs) else specs.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var globalIndex = 0
                rows.forEach { rowSpecs ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowSpecs.forEach { spec ->
                            val idx = globalIndex++
                            val metricColor = when {
                                !spec.isAvailable -> MaterialTheme.colorScheme.outline
                                spec.isWarning -> MaterialTheme.colorScheme.error
                                idx == 0 -> MaterialTheme.colorScheme.primary
                                idx == 1 -> MaterialTheme.colorScheme.secondary
                                idx == 2 -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            }
                            ResourceMetricBox(
                                modifier = Modifier.weight(1f),
                                label = spec.label,
                                mainValue = spec.mainValue,
                                subValue = spec.subValue,
                                progress = spec.progress,
                                color = metricColor
                            )
                        }
                        if (rowSpecs.size == 1 && rows.size > 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            if (diskTrend != null) {
                Spacer(modifier = Modifier.height(10.dp))
                val isHighRisk = diskTrend.usagePct >= 80.0 ||
                    (diskTrend.estimatedDaysTo85Pct != null && diskTrend.estimatedDaysTo85Pct <= 14)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = if (isHighRisk) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isHighRisk) Icons.Default.Warning else Icons.AutoMirrored.Filled.TrendingUp,
                            contentDescription = null,
                            tint = if (isHighRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = formatDiskTrendSummary(diskTrend),
                            fontSize = 11.sp,
                            color = if (isHighRisk) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyBackupsCard(
    backups: BackupSummaryDto?,
    offsiteBackup: OffsiteBackupDto? = null,
    backupVerify: BackupVerifyDto? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CloudDone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "每日数据库热备",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (backups != null && backups.date.isNotBlank()) {
                            Text(
                                text = "周期: ${backups.date} · 数据盘 /data/backups",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }

                when {
                    backups == null -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = "未获取",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    backups.readyCount >= backups.totalCount && backups.totalCount > 0 -> {
                        val okColor = Color(0xFF2E7D32)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = okColor.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = "${backups.readyCount}/${backups.totalCount} 齐全",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = okColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = "${backups.readyCount}/${backups.totalCount} 缺失",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (backups == null || backups.items.isEmpty()) {
                Text(
                    text = "暂未获取到热备明细（兼容旧版 ops_health.json 或探针尚未就绪）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                backups.items.forEachIndexed { index, item ->
                    val statusColor = if (item.present) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = item.label.ifBlank { item.name },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (item.present) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = item.fileName ?: "今日备份文件未生成",
                                    fontSize = 10.sp,
                                    color = if (item.present) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error
                                )
                            }
                        }

                        if (item.present) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = statusColor.copy(alpha = 0.1f)
                            ) {
                                Text(
                                    text = "${formatBackupSize(item.sizeBytes)} · ${formatBackupTime(item.modifiedEpoch)}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = statusColor,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    text = "今日缺失",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    if (index < backups.items.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }

            if (offsiteBackup != null || backupVerify != null) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(10.dp))
                if (offsiteBackup != null) {
                    val offsiteColor = when (offsiteBackup.status) {
                        "ok" -> Color(0xFF2E7D32)
                        "failed", "auth_expired" -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.outline
                    }
                    val offsiteLabel = when (offsiteBackup.status) {
                        "ok" -> "已同步 (${offsiteBackup.remote ?: "remote"} · ${offsiteBackup.lastSyncAt.ifBlank { "-" }})"
                        "auth_expired" -> "OAuth 已过期 (${offsiteBackup.remote ?: "remote"})"
                        "failed" -> offsiteBackup.errorSummary ?: "同步失败"
                        else -> "未启用（待配置 rclone 加密远端）"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "异地冷备 (3-2-1)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = offsiteLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = offsiteColor
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (backupVerify != null) {
                    val verifyColor = if (backupVerify.passed) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "本周恢复校验",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (backupVerify.passed) {
                                "✅ 通过 (${backupVerify.passedCount}/${backupVerify.totalCount} · ${backupVerify.checkedAt})"
                            } else {
                                "❌ 异常 (${backupVerify.passedCount}/${backupVerify.totalCount} · ${backupVerify.failedNames.joinToString()})"
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = verifyColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ResourceMetricBox(
    modifier: Modifier = Modifier,
    label: String,
    mainValue: String,
    subValue: String,
    progress: Float,
    color: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = label, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = mainValue, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = color)
            Spacer(modifier = Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = color,
                trackColor = color.copy(alpha = 0.2f)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = subValue, fontSize = 9.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1)
        }
    }
}

@Composable
private fun ServiceHealthRow(service: ServiceHealthDto) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val statusColor = when (service.status) {
                "UP" -> Color(0xFF2E7D32)
                "DEGRADED" -> Color(0xFFF57F17)
                else -> MaterialTheme.colorScheme.error
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = service.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = service.endpoint,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            val latencyTier = resolveLatencySeverityTier(service.status, service.latencyMs)
            val latencyColor = when (latencyTier) {
                "HEALTHY" -> Color(0xFF2E7D32)
                "WARNING" -> Color(0xFFF57F17)
                else -> MaterialTheme.colorScheme.error
            }
            val latencyBgColor = when (latencyTier) {
                "HEALTHY" -> Color(0xFF2E7D32).copy(alpha = 0.12f)
                "WARNING" -> Color(0xFFF57F17).copy(alpha = 0.14f)
                else -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = latencyBgColor
            ) {
                Text(
                    text = "${service.latencyMs}ms",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = latencyColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SslCertRow(cert: SslCertDto) {
    val tier = resolveSslCertTier(cert.daysRemaining)
    val badgeColor = when (tier) {
        "HEALTHY" -> Color(0xFF2E7D32)
        "WARNING" -> Color(0xFFF57F17)
        else -> MaterialTheme.colorScheme.error
    }
    val progress = resolveSslCertProgress(cert.daysRemaining)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cert.domain,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "颁发机构: ${cert.issuer}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeColor.copy(alpha = 0.12f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when (tier) {
                            "HEALTHY" -> Icons.Default.Lock
                            else -> Icons.Default.Warning
                        },
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "剩余 ${cert.daysRemaining} 天",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape),
            color = badgeColor,
            trackColor = badgeColor.copy(alpha = 0.18f)
        )
    }
}
