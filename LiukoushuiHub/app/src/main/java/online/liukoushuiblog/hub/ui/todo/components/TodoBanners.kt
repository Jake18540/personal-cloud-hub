package online.liukoushuiblog.hub.ui.todo.components

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import online.liukoushuiblog.hub.core.util.AutoStartHelper

@Composable
internal fun TodoDateWeatherHeader(
    todayDate: String,
    weather: String,
    onRefreshWeather: () -> Unit,
    modifier: Modifier = Modifier
) {
    val compactWeather = remember(weather) {
        weather.trim()
            .removePrefix("📍")
            .trim()
            .replace(Regex("""\s*·\s*"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
    Surface(
        onClick = onRefreshWeather,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val combinedText = if (compactWeather.isNotBlank()) {
                "$todayDate · $compactWeather"
            } else {
                todayDate
            }
            Text(
                text = combinedText,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (compactWeather.isNotBlank()) {
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "刷新实时天气",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun DashboardBanners(
    deadLetterCount: Int,
    exactAlarmGranted: Boolean,
    pendingSyncCount: Int,
    undeliveredReminderCount: Int = 0,
    deferredReminderCount: Int = 0,
    onRetryDeadLetters: () -> Unit,
    onClearDeadLetters: () -> Unit,
    onAuthorizeExactAlarm: () -> Unit,
    onOpenNotificationSettings: () -> Unit = {},
    onDismissUndeliveredReminders: () -> Unit = {}
) {
    if (deadLetterCount > 0) {
        DeadLetterBanner(
            deadLetterCount = deadLetterCount,
            onRetry = onRetryDeadLetters,
            onClear = onClearDeadLetters
        )
    }
    if (undeliveredReminderCount > 0) {
        UndeliveredReminderBanner(
            undeliveredCount = undeliveredReminderCount,
            onOpenSettings = onOpenNotificationSettings,
            onDismiss = onDismissUndeliveredReminders
        )
    }
    if (deferredReminderCount > 0) {
        DeferredReminderBanner(deferredCount = deferredReminderCount)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarmGranted) {
        ExactAlarmBanner(
            onAuthorizeClick = onAuthorizeExactAlarm
        )
    }
    if (pendingSyncCount > 0) {
        OfflinePendingBanner(pendingCount = pendingSyncCount)
    }
}

@Composable
private fun OfflinePendingBanner(pendingCount: Int) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "离线操作队列: $pendingCount 项待网络恢复后同步",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun UndeliveredReminderBanner(
    undeliveredCount: Int,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = Color(0xFFFEE2E2),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "⏰ 有 $undeliveredCount 条到期提醒因通知权限未送达",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB91C1C),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "系统通知开关未启用，请前往开启以防遗漏提醒",
                    fontSize = 11.sp,
                    color = Color(0xFFDC2626)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = onOpenSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFFDC2626),
                        contentColor = Color.White
                    )
                ) {
                    Text("去开启", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                    border = BorderStroke(1.dp, Color(0xFFB91C1C).copy(alpha = 0.45f))
                ) {
                    Text("忽略", fontSize = 11.sp, color = Color(0xFFB91C1C))
                }
            }
        }
    }
}

@Composable
private fun DeferredReminderBanner(deferredCount: Int) {
    Surface(
        color = Color(0xFFE0F2FE),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Text(
            text = "📅 另有 $deferredCount 条远期定时提醒已进入接力队列，将在近期闹钟到期后自动补位调度",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF0369A1),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun DeadLetterBanner(
    deadLetterCount: Int,
    onRetry: () -> Unit,
    onClear: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "离线同步失败 ($deadLetterCount 项)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "部分修改未被云端接收，请重试或丢弃",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f)
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("重试", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onClear,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.5f))
                ) {
                    Text("清除", fontSize = 11.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
private fun ExactAlarmBanner(
    onAuthorizeClick: () -> Unit
) {
    Surface(
        color = Color(0xFFFEF3C7),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "⏰ 精确闹钟未授权",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB45309),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "受系统限制，待办到期提醒可能出现延迟或漂移",
                    fontSize = 11.sp,
                    color = Color(0xFFD97706)
                )
            }
            FilledTonalButton(
                onClick = onAuthorizeClick,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xFFD97706),
                    contentColor = Color.White
                )
            ) {
                Text("去授权", fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun KeepAliveGuidanceDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var overlayGranted by remember { mutableStateOf(AutoStartHelper.canDrawOverlays(context)) }
    var batteryIgnored by remember { mutableStateOf(AutoStartHelper.isIgnoringBatteryOptimizations(context)) }
    var exactAlarmGranted by remember { mutableStateOf(AutoStartHelper.canScheduleExactAlarms(context)) }
    var autoStartGranted by remember { mutableStateOf(AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = AutoStartHelper.canDrawOverlays(context)
                batteryIgnored = AutoStartHelper.isIgnoringBatteryOptimizations(context)
                exactAlarmGranted = AutoStartHelper.canScheduleExactAlarms(context)
                autoStartGranted = AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("后台提醒与应用外弹窗配置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "当前设备: ${AutoStartHelper.getDeviceManufacturerLabel()}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                Text(
                    text = "为保证紧急待办到期时，即便在桌面或其他应用使用中也能直接弹出全屏强提醒，并防止被系统后台误杀，需要以下权限支持：",
                    style = MaterialTheme.typography.bodyMedium
                )

                PermissionGuidanceRow(
                    granted = overlayGranted,
                    containerColor = if (overlayGranted) Color(0xFFDCFCE7) else Color(0xFFFEE2E2),
                    title = "1. 应用外弹窗 (悬浮窗)",
                    titleColor = if (overlayGranted) Color(0xFF15803D) else Color(0xFFB91C1C),
                    subtitle = if (overlayGranted) "已开启 · 允许跨应用跳出强提醒" else "未开启 · 处于应用外时无法跳出弹窗",
                    subtitleColor = if (overlayGranted) Color(0xFF16A34A) else Color(0xFFDC2626),
                    actionLabel = "去开启",
                    grantedLabel = "已开启",
                    actionContainerColor = Color(0xFFDC2626),
                    actionContentColor = Color.White,
                    onAction = { AutoStartHelper.openOverlaySetting(context) }
                )

                PermissionGuidanceRow(
                    granted = autoStartGranted,
                    containerColor = if (autoStartGranted) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.surfaceVariant,
                    title = if (AutoStartHelper.isXiaomi()) "2. 小米「后台弹出界面」与自启动" else "2. 厂商后台自启动",
                    titleColor = if (autoStartGranted) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurface,
                    subtitle = if (autoStartGranted) {
                        "已开启/已配置 · 保障后台唤醒与弹窗"
                    } else if (AutoStartHelper.isXiaomi()) {
                        "MIUI关键：开启【后台弹出界面】与【显示悬浮窗】"
                    } else {
                        "保持后台进程活性，确保定时闹钟唤醒全屏强提醒"
                    },
                    subtitleColor = if (autoStartGranted) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant,
                    actionLabel = "去配置",
                    grantedLabel = "已配置",
                    actionContainerColor = null,
                    actionContentColor = null,
                    onAction = {
                        AutoStartHelper.setAutoStartConfigured(context, true)
                        autoStartGranted = true
                        if (AutoStartHelper.isXiaomi()) {
                            AutoStartHelper.openMiuiPermissionEditor(context)
                        } else {
                            AutoStartHelper.openAutoStartSetting(context)
                        }
                    }
                )

                PermissionGuidanceRow(
                    granted = batteryIgnored,
                    containerColor = if (batteryIgnored) Color(0xFFDCFCE7) else Color(0xFFFEF3C7),
                    title = "3. 忽略电池优化 (后台保活)",
                    titleColor = if (batteryIgnored) Color(0xFF15803D) else Color(0xFFB45309),
                    subtitle = if (batteryIgnored) "已加入 · 防止长时间待机被深度休眠" else "未加入 · 手机息屏休眠时可能延迟唤醒",
                    subtitleColor = if (batteryIgnored) Color(0xFF16A34A) else Color(0xFFD97706),
                    actionLabel = "去允许",
                    grantedLabel = "已加入",
                    actionContainerColor = Color(0xFFD97706),
                    actionContentColor = Color.White,
                    onAction = { AutoStartHelper.requestIgnoreBatteryOptimizations(context) }
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PermissionGuidanceRow(
                        granted = exactAlarmGranted,
                        containerColor = if (exactAlarmGranted) Color(0xFFDCFCE7) else Color(0xFFFEF3C7),
                        title = "4. ⏰ 精确闹钟权限",
                        titleColor = if (exactAlarmGranted) Color(0xFF15803D) else Color(0xFFB45309),
                        subtitle = if (exactAlarmGranted) "已授权 · 精准在到期秒级唤醒" else "未授权 · 到期提醒可能产生漂移",
                        subtitleColor = if (exactAlarmGranted) Color(0xFF16A34A) else Color(0xFFD97706),
                        actionLabel = "去授权",
                        grantedLabel = "已授权",
                        actionContainerColor = Color(0xFFD97706),
                        actionContentColor = Color.White,
                        onAction = { AutoStartHelper.openExactAlarmSetting(context) }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text("我知道了 / 完成")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("稍后再说")
            }
        }
    )
}

@Composable
private fun PermissionGuidanceRow(
    granted: Boolean,
    containerColor: Color,
    title: String,
    titleColor: Color,
    subtitle: String,
    subtitleColor: Color,
    actionLabel: String,
    grantedLabel: String,
    actionContainerColor: Color?,
    actionContentColor: Color?,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = titleColor
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = subtitleColor
                )
            }
            if (!granted) {
                val colors = if (actionContainerColor != null && actionContentColor != null) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = actionContainerColor,
                        contentColor = actionContentColor
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                }
                FilledTonalButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                    colors = colors
                ) {
                    Text(actionLabel, fontSize = 11.sp)
                }
            } else {
                Text(grantedLabel, fontSize = 11.sp, color = Color(0xFF15803D), fontWeight = FontWeight.Bold)
            }
        }
    }
}
