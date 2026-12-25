package online.liukoushuiblog.hub.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.uiDataStore: DataStore<Preferences> by preferencesDataStore(name = "hub_ui_preferences")

enum class AppThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
}

/**
 * 界面主题偏好与最近全局搜索历史存储（独立于认证凭据 DataStore，支持纯内存单元测试模式）
 */
@Singleton
open class UiPreferenceStore private constructor(
    private val context: Context?,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, false)

    constructor() : this(null, true)

    private val testThemeMode = MutableStateFlow(AppThemeMode.SYSTEM)
    private val testDynamicColor = MutableStateFlow(true)
    private val testSearchHistory = MutableStateFlow<List<String>>(emptyList())
    private var testDailySuggestionPair: Pair<String, String>? = null

    open val themeModeFlow: Flow<AppThemeMode>
        get() = context?.uiDataStore?.data?.map { prefs ->
            parseThemeMode(prefs[KEY_THEME_MODE])
        } ?: testThemeMode

    open val dynamicColorFlow: Flow<Boolean>
        get() = context?.uiDataStore?.data?.map { prefs ->
            prefs[KEY_DYNAMIC_COLOR] ?: true
        } ?: testDynamicColor

    open val searchHistoryFlow: Flow<List<String>>
        get() = context?.uiDataStore?.data?.map { prefs ->
            decodeSearchHistory(prefs[scopedKey("search_history_json")])
        } ?: testSearchHistory

    open suspend fun setThemeMode(mode: AppThemeMode) {
        val ctx = context ?: run {
            testThemeMode.value = mode
            return
        }
        ctx.uiDataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    open suspend fun setDynamicColor(enabled: Boolean) {
        val ctx = context ?: run {
            testDynamicColor.value = enabled
            return
        }
        ctx.uiDataStore.edit { it[KEY_DYNAMIC_COLOR] = enabled }
    }

    open suspend fun recordSearchQuery(rawQuery: String) {
        val clean = rawQuery.trim()
        if (clean.isBlank()) return
        val ctx = context ?: run {
            testSearchHistory.value = mergeSearchHistory(testSearchHistory.value, clean)
            return
        }
        ctx.uiDataStore.edit { prefs ->
            val key = scopedKey("search_history_json")
            val current = decodeSearchHistory(prefs[key])
            prefs[key] = HISTORY_JSON.encodeToString(mergeSearchHistory(current, clean))
        }
    }

    open suspend fun removeSearchHistoryItem(query: String) {
        val clean = query.trim()
        val ctx = context ?: run {
            testSearchHistory.value = testSearchHistory.value.filterNot { it == clean }
            return
        }
        ctx.uiDataStore.edit { prefs ->
            val key = scopedKey("search_history_json")
            val current = decodeSearchHistory(prefs[key]).filterNot { it == clean }
            prefs[key] = HISTORY_JSON.encodeToString(current)
        }
    }

    open suspend fun clearSearchHistory() {
        val ctx = context ?: run {
            testSearchHistory.value = emptyList()
            return
        }
        ctx.uiDataStore.edit { it.remove(scopedKey("search_history_json")) }
    }

    open suspend fun getCachedDailySuggestion(dateKey: String): String? {
        val ctx = context ?: return testDailySuggestionPair?.takeIf { it.first == dateKey }?.second
        return runCatching {
            val prefs = ctx.uiDataStore.data.first()
            if (prefs[scopedKey("daily_ai_suggestion_date")] == dateKey) {
                prefs[scopedKey("daily_ai_suggestion_text")]
            } else {
                null
            }
        }.getOrNull()
    }

    open suspend fun saveDailySuggestion(dateKey: String, suggestion: String) {
        val clean = suggestion.trim()
        if (clean.isBlank()) return
        val ctx = context ?: run {
            testDailySuggestionPair = dateKey to clean
            return
        }
        ctx.uiDataStore.edit { prefs ->
            prefs[scopedKey("daily_ai_suggestion_date")] = dateKey
            prefs[scopedKey("daily_ai_suggestion_text")] = clean
        }
    }

    companion object {
        const val MAX_HISTORY_COUNT = 10
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val HISTORY_JSON = Json { ignoreUnknownKeys = true }

        private fun scopedKey(base: String): Preferences.Key<String> {
            val acc = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
                .trim()
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
            return if (acc.isBlank() || acc == online.liukoushuiblog.hub.core.security.HubAccountVault.HUB_ADMIN_USERNAME) {
                stringPreferencesKey(base)
            } else {
                stringPreferencesKey("${base}__${acc}")
            }
        }

        internal fun parseThemeMode(raw: String?): AppThemeMode =
            AppThemeMode.entries.firstOrNull { it.name == raw } ?: AppThemeMode.SYSTEM

        internal fun mergeSearchHistory(
            existing: List<String>,
            newQuery: String,
            maxSize: Int = MAX_HISTORY_COUNT
        ): List<String> {
            val clean = newQuery.trim()
            if (clean.isBlank()) return existing.take(maxSize)
            return (listOf(clean) + existing.filterNot { it.equals(clean, ignoreCase = false) })
                .take(maxSize)
        }

        internal fun decodeSearchHistory(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                HISTORY_JSON.decodeFromString<List<String>>(raw)
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(MAX_HISTORY_COUNT)
            }.getOrDefault(emptyList())
        }
    }
}
