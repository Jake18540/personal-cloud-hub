package online.liukoushuiblog.hub.core.util

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * 厂商自启动、悬浮窗/顶层弹窗与后台保活路由辅助工具
 * 提供各手机品牌自启动页面一键跳转、电池优化白名单申请、悬浮窗权限与系统权限检测
 */
object AutoStartHelper {

    private const val TAG = "AutoStartHelper"
    private const val PREFS_NAME = "hub_autostart_prefs"
    private const val KEY_PROMPTED_V1 = "has_prompted_autostart_v1"
    private const val KEY_AUTOSTART_CONFIGURED = "has_configured_autostart_v1"
    private const val KEY_AUTOSTART_GUIDED = "has_guided_autostart_v1"

    /**
     * 判断是否已向用户弹窗提示过自启动与后台保活引导
     */
    fun hasPromptedAutoStart(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PROMPTED_V1, false)
    }

    /**
     * 标记已向用户提示过自启动与后台保活引导
     */
    fun setPromptedAutoStart(context: Context, prompted: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_PROMPTED_V1, prompted).apply()
    }

    /**
     * 判断用户是否已配置或确认过厂商自启动与后台保护
     */
    fun hasConfiguredAutoStart(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTOSTART_CONFIGURED, false)
    }

    /**
     * 标记用户已前往配置或确认过厂商自启动
     */
    fun setAutoStartConfigured(context: Context, configured: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTOSTART_CONFIGURED, configured).apply()
    }

    /**
     * 判断是否仅兜底跳转过系统应用详情页（仅作引导记录，不作为已授权依据）
     */
    fun hasGuidedAutoStart(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTOSTART_GUIDED, false)
    }

    /**
     * 记录仅进入系统通用应用详情页进行过引导（问题 193：不与已配置混淆）
     */
    fun setAutoStartGuided(context: Context, guided: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTOSTART_GUIDED, guided).apply()
    }

    /**
     * 通过反射安全检测 Android AppOps 权限状态（如 MIUI 私有权限、AOSP 后台权限）
     */
    fun checkOpAllowed(context: Context, op: Int): Boolean? {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager ?: return null
            val method = appOps.javaClass.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java
            )
            val mode = method.invoke(appOps, op, android.os.Process.myUid(), context.packageName) as? Int
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            null
        }
    }

    internal fun computeAutoStartOrBatteryGranted(
        batteryWhitelisted: Boolean,
        isXiaomiDevice: Boolean,
        miuiPopupAllowed: Boolean?,
        miuiAutoStartAllowed: Boolean?,
        runAnyBgAllowed: Boolean?,
        bootCompletedAllowed: Boolean?,
        configuredFlag: Boolean
    ): Boolean {
        if (batteryWhitelisted) {
            return true
        }
        if (isXiaomiDevice && (miuiPopupAllowed == true || miuiAutoStartAllowed == true)) {
            return true
        }
        if (runAnyBgAllowed == true || bootCompletedAllowed == true) {
            return true
        }
        return configuredFlag
    }

    internal fun dispatchManufacturerAutoStart(
        intents: List<Intent>,
        launchIntent: (Intent) -> Boolean,
        onManufacturerActivityLaunched: () -> Unit,
        openFallbackDetails: () -> Boolean,
        onFallbackGuided: () -> Unit
    ): Boolean {
        for (intent in intents) {
            if (launchIntent(intent)) {
                onManufacturerActivityLaunched()
                return true
            }
        }
        val openedFallback = openFallbackDetails()
        if (openedFallback) {
            onFallbackGuided()
        }
        return openedFallback
    }

    /**
     * 智能综合判断厂商自启动与后台保护权限是否已经开启/放行：
     * 1. 优先检测系统底层「忽略电池优化/允许完全后台行为」：已加白名单则各主流厂商（ColorOS/MIUI/EMUI等）均视为已放行
     * 2. 小米设备检测专用 AppOps【后台弹出界面】(10021) 与【自启动】(10008)
     * 3. AOSP/ColorOS AppOps 后台运行权限 (OP_RUN_ANY_IN_BACKGROUND=70, OP_BOOT_COMPLETED=29)
     * 4. 用户是否已成功跳转厂商自启动页配置或主动确认开启（不含通用详情页兜底跳转）
     */
    fun isAutoStartOrBatteryPermissionGranted(context: Context): Boolean {
        val batteryWhitelisted = isIgnoringBatteryOptimizations(context)
        val xiaomi = isXiaomi()
        return computeAutoStartOrBatteryGranted(
            batteryWhitelisted = batteryWhitelisted,
            isXiaomiDevice = xiaomi,
            miuiPopupAllowed = if (xiaomi) checkOpAllowed(context, 10021) else null,
            miuiAutoStartAllowed = if (xiaomi) checkOpAllowed(context, 10008) else null,
            runAnyBgAllowed = checkOpAllowed(context, 70),
            bootCompletedAllowed = checkOpAllowed(context, 29),
            configuredFlag = hasConfiguredAutoStart(context)
        )
    }

    /**
     * 按优先级引导下一项尚未授予的强提醒或后台保活权限（每次引导用户前往一个系统设置页）
     */
    fun requestNextMissingPermission(context: Context) {
        setPromptedAutoStart(context, true)
        if (!canDrawOverlays(context)) {
            openOverlaySetting(context)
            return
        }
        if (!isIgnoringBatteryOptimizations(context)) {
            requestIgnoreBatteryOptimizations(context)
            return
        }
        if (!canScheduleExactAlarms(context)) {
            openExactAlarmSetting(context)
            return
        }
        if (!canUseFullScreenIntent(context)) {
            openFullScreenIntentSetting(context)
            return
        }
        if (!isNotificationPolicyAccessGranted(context)) {
            openNotificationPolicyAccessSetting(context)
            return
        }
        if (isXiaomi()) {
            openMiuiPermissionEditor(context)
            return
        }
        openAutoStartSetting(context)
    }

    /**
     * 判断当前系统是否允许本应用在其他应用上层显示（悬浮窗权限）
     * 关键权限：应用外（桌面、微信等其他界面中）能够直接弹出强提醒告警窗口的前提！
     */
    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    /**
     * 打开「在其他应用上层显示」（悬浮窗权限）系统设置页面
     */
    fun openOverlaySetting(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                openAppDetails(context)
            }
        } else {
            openAppDetails(context)
        }
    }

    /**
     * 判断当前设备是否为小米/红米 (MIUI/HyperOS)
     */
    fun isXiaomi(): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        return manufacturer.contains("xiaomi") || manufacturer.contains("redmi")
    }

    /**
     * 打开小米/红米专用应用权限管理页（用于开启【后台弹出界面】、【锁屏显示】与【显示悬浮窗】）
     */
    fun openMiuiPermissionEditor(context: Context): Boolean {
        val miuiIntents = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            },
            Intent().apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            }
        )
        return dispatchManufacturerAutoStart(
            intents = miuiIntents,
            launchIntent = { intent ->
                try {
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    false
                }
            },
            onManufacturerActivityLaunched = { setAutoStartConfigured(context, true) },
            openFallbackDetails = { openAppDetails(context) },
            onFallbackGuided = { setAutoStartGuided(context, true) }
        )
    }

    /**
     * 检测 Android 14+ 全屏意图权限
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.canUseFullScreenIntent() ?: false
        } else {
            true
        }
    }

    /**
     * 打开 Android 14+ 全屏通知意图权限设置页
     */
    fun openFullScreenIntentSetting(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                    data = Uri.parse("package:${context.packageName}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                openAppDetails(context)
            }
        } else {
            openAppDetails(context)
        }
    }

    /**
     * 判断当前系统是否已将本应用加入「忽略电池优化」白名单
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to check battery optimization state", e)
            false
        }
    }

    /**
     * 申请加入「忽略电池优化」白名单（系统原生授权弹窗）
     */
    fun requestIgnoreBatteryOptimizations(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                openAppDetails(context)
            }
        }
    }

    /**
     * 检测通知总开关是否开启
     */
    fun areNotificationsEnabled(context: Context): Boolean {
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * 打开系统通知权限设置页
     */
    fun openNotificationSetting(context: Context) {
        try {
            val intent = Intent().apply {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                        action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    else -> {
                        action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                        data = Uri.parse("package:${context.packageName}")
                    }
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetails(context)
        }
    }

    /**
     * 检测 Android 12+ 精确闹钟权限
     */
    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            alarmManager?.canScheduleExactAlarms() ?: false
        } else {
            true
        }
    }

    /**
     * 打开 Android 12+ 精确闹钟授权设置页
     */
    fun openExactAlarmSetting(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${context.packageName}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                openAppDetails(context)
            }
        }
    }

    /**
     * 检测是否已获取勿扰模式（DND）穿透访问权限 (修复 W6)
     */
    fun isNotificationPolicyAccessGranted(context: Context): Boolean {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return notificationManager?.isNotificationPolicyAccessGranted ?: false
    }

    /**
     * 打开系统勿扰模式（DND）访问权限设置页 (修复 W6)
     */
    fun openNotificationPolicyAccessSetting(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetails(context)
        }
    }

    /**
     * 打开系统应用通知开关设置页 (N1 未送达提醒引导恢复)
     */
    fun openAppNotificationSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppDetails(context)
        }
    }

    /**
     * 获取人性化设备品牌标签
     */
    fun getDeviceManufacturerLabel(): String {
        val manufacturer = Build.MANUFACTURER.lowercase()
        return when {
            manufacturer.contains("xiaomi") || manufacturer.contains("redmi") -> "小米/红米 (MIUI/HyperOS)"
            manufacturer.contains("huawei") || manufacturer.contains("honor") -> "华为/荣耀 (HarmonyOS/MagicOS)"
            manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme") -> "OPPO/一加/真我 (ColorOS)"
            manufacturer.contains("vivo") || manufacturer.contains("iqoo") -> "vivo/iQOO (OriginOS)"
            manufacturer.contains("samsung") -> "三星 (One UI)"
            manufacturer.contains("meizu") -> "魅族 (Flyme)"
            else -> "${Build.MANUFACTURER.uppercase()} (标准 Android)"
        }
    }

    /**
     * 智能跳转至各手机厂商深度自启动/后台保护管理页
     * 全流程严格 try-catch，并最终无缝兜底到标准应用详情页，确保 100% 零崩溃
     */
    fun openAutoStartSetting(context: Context): Boolean {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val intentList = mutableListOf<Intent>()

        when {
            // 1. 小米 / 红米
            manufacturer.contains("xiaomi") || manufacturer.contains("redmi") -> {
                intentList.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
                intentList.add(Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT))
                intentList.add(Intent("miui.intent.action.APP_PERM_EDITOR").setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")).putExtra("extra_pkgname", context.packageName))
            }
            // 2. 华为 / 荣耀
            manufacturer.contains("huawei") || manufacturer.contains("honor") -> {
                intentList.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")))
            }
            // 3. OPPO / 一加 / 真我
            manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme") -> {
                intentList.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")))
            }
            // 4. vivo / iQOO
            manufacturer.contains("vivo") || manufacturer.contains("iqoo") -> {
                intentList.add(Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.MainGuideActivity")))
            }
            // 5. 三星
            manufacturer.contains("samsung") -> {
                intentList.add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity")))
                intentList.add(Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.app.dashboard.SmartManagerDashBoardActivity")))
            }
            // 6. 魅族
            manufacturer.contains("meizu") -> {
                intentList.add(Intent().setComponent(ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")))
            }
        }

        // 仅当厂商自启动专属页面成功打开时才记为已配置；若兜底到系统应用详情页，仅记为已引导（问题 193）
        return dispatchManufacturerAutoStart(
            intents = intentList,
            launchIntent = { intent ->
                try {
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    false
                }
            },
            onManufacturerActivityLaunched = { setAutoStartConfigured(context, true) },
            openFallbackDetails = { openAppDetails(context) },
            onFallbackGuided = { setAutoStartGuided(context, true) }
        )
    }

    /**
     * 打开系统通用应用信息详情页
     */
    fun openAppDetails(context: Context): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open application details settings", e)
            false
        }
    }
}
