package online.liukoushuiblog.hub.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

private val Context.noticeDataStore: DataStore<Preferences> by preferencesDataStore(name = "hub_notices")

@Singleton
class NoticeManager private constructor(
    private val dataStore: DataStore<Preferences>,
    private val maxTrackedNotices: Int = MAX_TRACKED_NOTICES
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.noticeDataStore, MAX_TRACKED_NOTICES)

    /**
     * 判断指定公告当前是否应该展示
     * 策略支持：
     * - ALWAYS: 每次冷启动或切前台均展示
     * - ONCE: 仅展示一次，用户点击任一按钮后永不再展示
     * - ONCE_PER_DAY: 每日仅展示一次（当天展示过或关闭后，跨日才可再次提醒）
     * - ONCE_PER_VERSION: 每个版本仅展示一次
     */
    suspend fun shouldShowNotice(noticeId: String, frequency: String, currentVersionCode: Int): Boolean {
        if (noticeId.isBlank()) return false
        val prefs = dataStore.data.first()
        val keyDismissed = booleanPreferencesKey("dismissed_${noticeId}")
        val keyLastDate = stringPreferencesKey("last_date_${noticeId}")
        val keyVersion = intPreferencesKey("version_${noticeId}")

        val isDismissed = prefs[keyDismissed] ?: false
        val lastDateStr = prefs[keyLastDate]
        val recordedVersion = prefs[keyVersion] ?: -1

        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

        return when (frequency.uppercase()) {
            "ALWAYS" -> true
            "ONCE" -> !isDismissed
            "ONCE_PER_DAY" -> !isDismissed && lastDateStr != today
            "ONCE_PER_VERSION" -> !isDismissed && recordedVersion != currentVersionCode
            else -> !isDismissed
        }
    }

    /**
     * 当公告成功呈现给用户时记录展示时间与版本，避免同日重复弹出
     */
    suspend fun recordNoticeShown(noticeId: String, currentVersionCode: Int) {
        if (noticeId.isBlank()) return
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("last_date_${noticeId}")] = today
            prefs[intPreferencesKey("version_${noticeId}")] = currentVersionCode
            touchAndPruneTrackedIds(prefs, noticeId)
        }
    }

    /**
     * 记录用户与公告的交互（如点击“我知道了”或“永久不再提醒”）
     */
    suspend fun recordNoticeInteraction(noticeId: String, currentVersionCode: Int, isPermanentDismiss: Boolean) {
        if (noticeId.isBlank()) return
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        dataStore.edit { prefs ->
            if (isPermanentDismiss) {
                prefs[booleanPreferencesKey("dismissed_${noticeId}")] = true
            }
            prefs[stringPreferencesKey("last_date_${noticeId}")] = today
            prefs[intPreferencesKey("version_${noticeId}")] = currentVersionCode
            touchAndPruneTrackedIds(prefs, noticeId)
        }
    }

    private fun touchAndPruneTrackedIds(prefs: MutablePreferences, noticeId: String) {
        val tracked = decodeTrackedIds(prefs[KEY_TRACKED_IDS]).toMutableList()
        tracked.remove(noticeId)
        tracked.add(noticeId)
        while (tracked.size > maxTrackedNotices) {
            val evicted = tracked.removeAt(0)
            prefs.remove(booleanPreferencesKey("dismissed_${evicted}"))
            prefs.remove(stringPreferencesKey("last_date_${evicted}"))
            prefs.remove(intPreferencesKey("version_${evicted}"))
        }
        prefs[KEY_TRACKED_IDS] = Json.encodeToString(tracked)
    }

    internal suspend fun getTrackedIds(): List<String> =
        decodeTrackedIds(dataStore.data.first()[KEY_TRACKED_IDS])

    private fun decodeTrackedIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            Json.decodeFromString<List<String>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val MAX_TRACKED_NOTICES = 20
        private val KEY_TRACKED_IDS = stringPreferencesKey("tracked_notice_ids")

        internal fun createForTest(
            dataStore: DataStore<Preferences>,
            maxTrackedNotices: Int = MAX_TRACKED_NOTICES
        ): NoticeManager = NoticeManager(dataStore, maxTrackedNotices)
    }
}
