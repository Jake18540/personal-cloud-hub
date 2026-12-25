package online.liukoushuiblog.hub.data.repository

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.datastore.NoticeManager
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import online.liukoushuiblog.hub.data.model.NoticeApiResponse
import online.liukoushuiblog.hub.data.model.NoticeConfigResponse
import online.liukoushuiblog.hub.data.model.NoticeDto
import online.liukoushuiblog.hub.data.model.NoticePublishRequest
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NoticeRepository @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val noticeManager: NoticeManager
) {
    companion object {
        const val PRIMARY_NOTICE_URL = "https://example.com/app/notice.json"
        const val NOTICE_API_URL = "https://notice.example.com/api/notice"

        private val LOCAL_SPACE_DATETIME = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm[:ss]")

        internal fun parseNoticeTimestamp(raw: String): Instant? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return try {
                Instant.parse(trimmed)
            } catch (_: Exception) {
                try {
                    java.time.OffsetDateTime.parse(trimmed).toInstant()
                } catch (_: Exception) {
                    try {
                        java.time.LocalDateTime.parse(trimmed)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toInstant()
                    } catch (_: Exception) {
                        try {
                            java.time.LocalDateTime.parse(trimmed, LOCAL_SPACE_DATETIME)
                                .atZone(java.time.ZoneId.systemDefault())
                                .toInstant()
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }
        }

        /**
         * 时间窗口校验（N3 / 问题120）：支持标准 ISO-8601 与常见本地时间格式；
         * 一旦配置了非空 startTime / endTime 但无法解析，按 fail-closed 返回 false，禁止静默放行。
         */
        internal fun isNoticeWithinTimeWindow(
            startTime: String?,
            endTime: String?,
            now: Instant = Instant.now()
        ): Boolean {
            if (!startTime.isNullOrBlank()) {
                val startInstant = parseNoticeTimestamp(startTime) ?: return false
                if (now.isBefore(startInstant)) return false
            }
            if (!endTime.isNullOrBlank()) {
                val endInstant = parseNoticeTimestamp(endTime) ?: return false
                if (now.isAfter(endInstant)) return false
            }
            return true
        }

        internal fun fetchNoticeConfigFromUrls(
            client: OkHttpClient,
            json: Json,
            urls: List<String> = listOf(PRIMARY_NOTICE_URL)
        ): NoticeConfigResponse? {
            for (url in urls) {
                val rawJson = fetchRawFromNetwork(client, url)
                if (rawJson.isNullOrBlank()) {
                    Log.w("NoticeRepository", "Notice source unavailable or empty: $url")
                    continue
                }
                try {
                    val trimmed = rawJson.trim()
                    if (trimmed.contains("\"data\"")) {
                        val wrapped = runCatching {
                            json.decodeFromString<NoticeApiResponse>(trimmed)
                        }.getOrNull()
                        if (wrapped?.data != null) return wrapped.data
                    }
                    return json.decodeFromString<NoticeConfigResponse>(trimmed)
                } catch (e: Exception) {
                    Log.w("NoticeRepository", "Failed to parse notice JSON from $url: ${e.message}")
                }
            }
            return null
        }

        private fun fetchRawFromNetwork(client: OkHttpClient, url: String): String? {
            return try {
                val request = Request.Builder()
                    .url(url)
                    .header("Cache-Control", "no-cache")
                    .header("Pragma", "no-cache")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        response.body?.string()
                    } else {
                        Log.w("NoticeRepository", "Notice HTTP ${response.code} from $url")
                        null
                    }
                }
            } catch (e: Exception) {
                Log.w("NoticeRepository", "Notice request error from $url: ${e.message}")
                null
            }
        }
    }

    private val fastClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 异步拉取并根据当前版本、时间窗口、平台与频次策略筛选出最适合当前用户展示的一条有效公告。
     * 若无新公告或网络不可达，静默返回 null，严禁阻塞主线程与冷启动核心链路。
     */
    suspend fun fetchActiveNotice(): NoticeDto? = withContext(Dispatchers.IO) {
        val config = fetchNoticeConfigFromUrls(client = fastClient, json = json) ?: return@withContext null

        if (config.notices.isEmpty()) return@withContext null

        val currentVersionCode = BuildConfig.VERSION_CODE
        val now = Instant.now()

        // 1. 本地规则引擎过滤：版本范围、目标平台、生效时间窗口
        val filtered = config.notices.filter { notice ->
            val filter = notice.filter ?: return@filter true
            if (filter.minVersionCode != null && currentVersionCode < filter.minVersionCode) return@filter false
            if (filter.maxVersionCode != null && currentVersionCode > filter.maxVersionCode) return@filter false
            if (filter.platforms.isNotEmpty() && !filter.platforms.any { it.equals("ANDROID", ignoreCase = true) }) return@filter false
            isNoticeWithinTimeWindow(filter.startTime, filter.endTime, now)
        }

        if (filtered.isEmpty()) return@withContext null

        // 2. 本地已读与频次校验
        val candidates = mutableListOf<NoticeDto>()
        for (notice in filtered) {
            if (noticeManager.shouldShowNotice(notice.id, notice.frequency, currentVersionCode)) {
                candidates.add(notice)
            }
        }

        // 3. 按优先级（priority 降序）挑选出最高优先级的 1 条公告，杜绝弹窗堆叠
        candidates.maxByOrNull { it.priority }
    }

    /**
     * 拉取当前线上全量公告配置（用于管理端控制台展示当前生效状态）
     */
    suspend fun fetchOnlineNoticeConfig(): Result<NoticeConfigResponse> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val request = Request.Builder()
                .url(NOTICE_API_URL)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .get()
                .build()

            val rawJson = fastClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${response.message}")
                }
                response.body?.string() ?: throw IOException("Empty response body")
            }

            try {
                val apiResponse = json.decodeFromString<NoticeApiResponse>(rawJson)
                apiResponse.data ?: NoticeConfigResponse(1, emptyList())
            } catch (_: Exception) {
                json.decodeFromString<NoticeConfigResponse>(rawJson)
            }
        }
    }

    /**
     * 向服务器一键发布新公告
     */
    suspend fun publishNotice(
        requestDto: NoticePublishRequest,
        adminToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val jsonBody = json.encodeToString(NoticePublishRequest.serializer(), requestDto)
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBody = jsonBody.toRequestBody(mediaType)

            val request = Request.Builder()
                .url(NOTICE_API_URL)
                .header("X-Notice-Token", adminToken)
                .header("Content-Type", "application/json")
                .post(requestBody)
                .build()

            fastClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    try {
                        val parsed = json.decodeFromString<NoticeApiResponse>(bodyStr)
                        parsed.message.ifBlank { "公告发布成功！全网客户端自动拉取" }
                    } catch (_: Exception) {
                        "公告发布成功！全网客户端自动拉取"
                    }
                } else if (response.code == 401) {
                    throw IOException("管理员口令无效或已过期，请检查 Token 设置")
                } else {
                    throw IOException("发布失败 (HTTP ${response.code}): $bodyStr")
                }
            }
        }
    }

    /**
     * 一键下线/清空所有线上生效的公告
     */
    suspend fun clearOnlineNotices(adminToken: String): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val request = Request.Builder()
                .url(NOTICE_API_URL)
                .header("X-Notice-Token", adminToken)
                .delete()
                .build()

            fastClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    try {
                        val parsed = json.decodeFromString<NoticeApiResponse>(bodyStr)
                        parsed.message.ifBlank { "所有线上公告已成功下线清空" }
                    } catch (_: Exception) {
                        "所有线上公告已成功下线清空"
                    }
                } else if (response.code == 401) {
                    throw IOException("管理员口令无效或已过期")
                } else {
                    throw IOException("下线失败 (HTTP ${response.code}): $bodyStr")
                }
            }
        }
    }
}
