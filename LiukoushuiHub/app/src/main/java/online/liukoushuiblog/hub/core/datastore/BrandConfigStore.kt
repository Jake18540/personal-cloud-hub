package online.liukoushuiblog.hub.core.datastore

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.security.HubAccountScope
import javax.inject.Inject
import javax.inject.Singleton

/** 第二期：朋友账号登录时由 hub-accounts 下发并按账号隔离缓存的 brand_config。 */
@Serializable
data class BrandConfig(
    val appName: String = "",
    val color: String = "",
    val iconPath: String = "",
    val notifications: Boolean = true,
    val ops: Boolean = true,
    val whitelabel: Boolean = false,
    val ownerAccount: String = HubAccountScope.MAIN_ACCOUNT
) {
    fun resolvedIconUrl(
        baseUrl: String = online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_HUB_ACCOUNTS_BASE_URL
    ): String {
        val raw = iconPath.trim()
        if (raw.isBlank()) return ""
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        return baseUrl.trimEnd('/') + if (raw.startsWith("/")) raw else "/$raw"
    }
}

@Singleton
class BrandConfigStore @Inject constructor(@ApplicationContext private val appContext: Context) {
    private val prefs = appContext.getSharedPreferences("hub_brand_config", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _config = MutableStateFlow(read())
    val config: StateFlow<BrandConfig> = _config.asStateFlow()

    private fun keyFor(account: String): String = "brand_config_${HubAccountScope.normalizeAccountId(account)}"

    private fun read(): BrandConfig {
        val current = HubAccountScope.currentAccount()
        val raw = prefs.getString(keyFor(current), null) ?: return BrandConfig(ownerAccount = current)
        val decoded = runCatching { json.decodeFromString<BrandConfig>(raw) }.getOrDefault(BrandConfig(ownerAccount = current))
        return if (decoded.ownerAccount == current) decoded else BrandConfig(ownerAccount = current)
    }

    fun save(config: BrandConfig, ownerAccount: String = HubAccountScope.currentAccount()) {
        val cleanOwner = HubAccountScope.normalizeAccountId(ownerAccount)
        val scoped = config.copy(ownerAccount = cleanOwner)
        prefs.edit().putString(keyFor(cleanOwner), json.encodeToString(BrandConfig.serializer(), scoped)).commit()
        if (cleanOwner == HubAccountScope.currentAccount()) {
            _config.value = scoped
            // D13：白标只影响应用内显示，不再同步桌面图标/快捷方式。
        }
    }

    /** A1（修订版）：服务端 brandConfig 只作首次初始值；已有本地配置不得被重新登录覆盖。 */
    fun saveFromServer(config: BrandConfig, ownerAccount: String = HubAccountScope.currentAccount()) {
        val cleanOwner = HubAccountScope.normalizeAccountId(ownerAccount)
        if (prefs.contains(keyFor(cleanOwner))) return
        save(config, cleanOwner)
    }

    fun reloadForCurrentAccount() {
        val reloaded = read()
        _config.value = reloaded
        // D13：桌面同步已切断；仅刷新应用内品牌配置。
    }

    fun clear(ownerAccount: String = HubAccountScope.currentAccount()) {
        val cleanOwner = HubAccountScope.normalizeAccountId(ownerAccount)
        prefs.edit().remove(keyFor(cleanOwner)).commit()
        if (cleanOwner == HubAccountScope.currentAccount()) {
            _config.value = BrandConfig(ownerAccount = cleanOwner)
        }
    }

    fun effectiveAppName(): String = _config.value.appName.ifBlank { "LiuKoushuiHub" }

    /** D16：设置里改首页显示的软件名 / 主题色 / 图标（仅应用内，桌面不动的），立即生效。 */
    fun updateLocalDisplay(appName: String, color: String, iconPath: String = _config.value.iconPath) {
        save(_config.value.copy(
            appName = appName.trim(),
            color = color.trim(),
            iconPath = iconPath.trim()
        ))
    }
}
