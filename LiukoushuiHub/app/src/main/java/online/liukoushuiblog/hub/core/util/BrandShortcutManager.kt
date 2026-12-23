package online.liukoushuiblog.hub.core.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.URL

/**
 * 2.3.2 桌面图标与 ShortcutManager 动态品牌同步：
 * 1. 按当前账号品牌主题色自动切换 AndroidManifest `<activity-alias>`（Launcher 图标实体变色）；
 * 2. 拉取已上传的定制头像图标并更新 ShortcutManager 动态快捷方式，支持一键固定专属桌面图标与名称。
 */
object BrandShortcutManager {
    private val presetAliases: List<Pair<String, Int>> = listOf(
        ".LauncherBlue" to 0x4F6BFF,
        ".LauncherCyan" to 0x0EA5E9,
        ".LauncherGreen" to 0x10B981,
        ".LauncherAmber" to 0xF59E0B,
        ".LauncherRed" to 0xEF4444,
        ".LauncherPurple" to 0x8B5CF6,
        ".LauncherPink" to 0xEC4899
    )

    private const val DEFAULT_ALIAS = ".LauncherDefault"

    /**
     * D14（2026-12-18）：七色 activity-alias 切换已停用，所有账号统一回落默认 Launcher。
     * 保留函数签名给历史调用/测试兼容；任何输入都返回 DEFAULT_ALIAS。
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolveAliasForBrand(colorHex: String, whitelabel: Boolean): String = DEFAULT_ALIAS

    /** 存量已切彩色 alias 的用户升级后回落默认：启用 LauncherDefault、禁用 7 个彩色 alias。 */
    fun resetLauncherToDefault(context: Context) {
        runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val defaultCn = ComponentName(pkg, "$pkg$DEFAULT_ALIAS")
            if (pm.getComponentEnabledSetting(defaultCn) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(
                    defaultCn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            presetAliases.forEach { (alias, _) ->
                val cn = ComponentName(pkg, "$pkg$alias")
                if (pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                    pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        }
    }

    private fun parseHexRgb(raw: String): Int? {
        val clean = raw.trim().removePrefix("#")
        if (clean.length != 6 && clean.length != 8) return null
        val six = if (clean.length == 8) clean.substring(2) else clean
        return six.toIntOrNull(16)
    }

    fun sync(
        context: Context,
        brandName: String,
        colorHex: String = "",
        iconUrl: String = "",
        whitelabel: Boolean = false
    ) {
        syncLauncherAlias(context, resolveAliasForBrand(colorHex, whitelabel))
        syncDynamicShortcut(context, brandName, iconUrl)
    }

    private fun syncLauncherAlias(context: Context, targetAlias: String) {
        runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val allAliases = listOf(DEFAULT_ALIAS) + presetAliases.map { it.first }
            val targetCn = ComponentName(pkg, "$pkg$targetAlias")
            val currentState = pm.getComponentEnabledSetting(targetCn)
            val alreadyTarget = if (targetAlias == DEFAULT_ALIAS) {
                currentState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                    currentState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            } else {
                currentState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
            if (alreadyTarget && allAliases.all { alias ->
                    alias == targetAlias ||
                        pm.getComponentEnabledSetting(ComponentName(pkg, "$pkg$alias")) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            ) {
                return
            }
            pm.setComponentEnabledSetting(
                targetCn,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            allAliases.filter { it != targetAlias }.forEach { alias ->
                runCatching {
                    val cn = ComponentName(pkg, "$pkg$alias")
                    if (pm.getComponentEnabledSetting(cn) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                        pm.setComponentEnabledSetting(
                            cn,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                }
            }
        }
    }

    private fun syncDynamicShortcut(context: Context, brandName: String, iconUrl: String) {
        if (android.os.Build.VERSION.SDK_INT < 25) return
        val sm = context.getSystemService(ShortcutManager::class.java) ?: return
        val label = brandName.trim().ifBlank { "LiuKoushuiHub" }.take(10)
        val appCtx = context.applicationContext ?: context
        CoroutineScope(Dispatchers.IO).launch {
            val bmp = fetchBrandBitmap(iconUrl)
            val intent = Intent(Intent.ACTION_MAIN).setClassName(appCtx.packageName, "online.liukoushuiblog.hub.MainActivity")
            val icon = if (bmp != null) {
                Icon.createWithBitmap(bmp)
            } else {
                Icon.createWithResource(appCtx, appCtx.applicationInfo.icon)
            }
            val shortcut = ShortcutInfo.Builder(appCtx, "brand_home")
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(icon)
                .setIntent(intent)
                .build()
            runCatching { sm.dynamicShortcuts = listOf(shortcut) }
        }
    }

    fun pinBrandShortcut(
        context: Context,
        brandName: String,
        iconUrl: String,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val notifyMain: (Boolean, String) -> Unit = { ok, msg ->
            if (onResult != null) {
                CoroutineScope(Dispatchers.Main).launch { onResult(ok, msg) }
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 26) {
            notifyMain(false, "系统版本低于 Android 8.0，不支持固定桌面快捷图标")
            return
        }
        val sm = context.getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            notifyMain(false, "当前手机桌面未开放固定快捷方式权限，请在系统权限中允许创建桌面快捷方式")
            return
        }
        val label = brandName.trim().ifBlank { "LiuKoushuiHub" }.take(12)
        val appCtx = context.applicationContext ?: context
        CoroutineScope(Dispatchers.IO).launch {
            val bmp = fetchBrandBitmap(iconUrl)
            val intent = Intent(Intent.ACTION_MAIN).setClassName(appCtx.packageName, "online.liukoushuiblog.hub.MainActivity")
            val icon = if (bmp != null) {
                Icon.createWithBitmap(bmp)
            } else {
                Icon.createWithResource(appCtx, appCtx.applicationInfo.icon)
            }
            val shortcut = ShortcutInfo.Builder(appCtx, "brand_pinned_${label.hashCode()}")
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(icon)
                .setIntent(intent)
                .build()
            val submitted = runCatching { sm.requestPinShortcut(shortcut, null) }.getOrDefault(false)
            if (submitted) {
                notifyMain(true, "已发起系统创建「$label」定制桌面图标，请在系统弹窗确认添加")
            } else {
                notifyMain(false, "系统桌面拒绝了固定快捷方式请求，请检查桌面创建快捷方式权限")
            }
        }
    }

    private const val PROMPT_PREFS = "hub_brand_shortcut_prompt"

    private fun promptKey(ownerAccount: String, appName: String, iconPath: String): String =
        "prompted_${ownerAccount.trim()}_${appName.trim()}_${iconPath.trim().hashCode()}"

    fun shouldPromptBrandShortcut(context: Context, ownerAccount: String, appName: String, iconPath: String): Boolean {
        val prefs = context.getSharedPreferences(PROMPT_PREFS, Context.MODE_PRIVATE)
        return !prefs.getBoolean(promptKey(ownerAccount, appName, iconPath), false)
    }

    fun markBrandShortcutPrompted(context: Context, ownerAccount: String, appName: String, iconPath: String) {
        context.getSharedPreferences(PROMPT_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(promptKey(ownerAccount, appName, iconPath), true)
            .apply()
    }

    private fun fetchBrandBitmap(iconUrl: String): Bitmap? {
        val clean = iconUrl.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) return null
        return runCatching {
            val conn = URL(clean).openConnection().apply {
                connectTimeout = 5000
                readTimeout = 5000
            }
            conn.getInputStream().use { stream ->
                BitmapFactory.decodeStream(stream)?.let { raw ->
                    val side = minOf(raw.width, raw.height).coerceAtLeast(1)
                    val x = (raw.width - side) / 2
                    val y = (raw.height - side) / 2
                    val cropped = Bitmap.createBitmap(raw, x, y, side, side)
                    Bitmap.createScaledBitmap(cropped, 256, 256, true)
                }
            }
        }.getOrNull()
    }
}
