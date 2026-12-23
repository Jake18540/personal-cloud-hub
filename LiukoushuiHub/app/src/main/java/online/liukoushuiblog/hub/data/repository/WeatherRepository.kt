package online.liukoushuiblog.hub.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import online.liukoushuiblog.hub.core.util.LocationHelper
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

interface WeatherProvider {
    fun getFormattedTodayDate(): String
    suspend fun fetchCurrentWeather(forceRefresh: Boolean = false): String
}

@Singleton
class WeatherRepository @Inject constructor(
    private val okHttpClient: OkHttpClient,
    @ApplicationContext private val context: Context
) : WeatherProvider {
    private val prefs = context.getSharedPreferences("weather_cache", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_CACHED_WEATHER = "cached_weather"
        private const val KEY_CACHE_TIMESTAMP = "cache_timestamp"
        private const val KEY_CACHE_DATE = "cache_date"
        private const val KEY_CACHE_SOURCE = "cache_source"
        internal const val SOURCE_AUTO = "auto"
        internal const val SOURCE_MANUAL = "manual"
        internal const val UNAVAILABLE_WEATHER_TEXT = "天气暂不可用"
        // 实时天气防抖短期缓存（15分钟，避免频繁切换页面导致不必要发包与电量损耗；若 forceRefresh 为 true 则直接绕过）
        private const val REALTIME_CACHE_EXPIRATION_MS = 15 * 60 * 1000L

        /**
         * 评估当前日期与来源下的缓存命中（2026-12-09 W1）：
         * 1. 严禁跨日复用昨日/历史天气（cachedDate != todayStr 一律失效）；
         * 2. 同日手动选择的天气受保护，非强制刷新时永不被自动抓取覆盖。
         */
        internal fun resolveCachedWeatherHit(
            cachedWeather: String?,
            cachedDate: String?,
            cachedSource: String?,
            cachedTimeMillis: Long,
            todayStr: String,
            nowMillis: Long,
            forceRefresh: Boolean
        ): String? {
            if (forceRefresh || cachedWeather.isNullOrBlank()) return null
            if (cachedDate != todayStr) return null
            if (cachedSource == SOURCE_MANUAL) return cachedWeather
            val ageMillis = nowMillis - cachedTimeMillis
            return if (ageMillis in 0 until REALTIME_CACHE_EXPIRATION_MS) cachedWeather else null
        }

        /**
         * 离线全通道失败兜底（2026-12-09 W1）：仅允许沿用当日已记录天气，跨日旧天气降级为不可用提示。
         */
        internal fun resolveOfflineWeatherFallback(
            cachedWeather: String?,
            cachedDate: String?,
            todayStr: String
        ): String {
            return if (cachedDate == todayStr && !cachedWeather.isNullOrBlank()) {
                cachedWeather
            } else {
                UNAVAILABLE_WEATHER_TEXT
            }
        }

        val DEFAULT_WEATHER_LIST = listOf(
            "☀️ 晴",
            "⛅ 多云",
            "☁️ 阴",
            "🌧️ 小雨",
            "⛈️ 雷雨",
            "❄️ 雪",
            "💨 刮风",
            "🌫️ 雾"
        )

        internal fun fetchWttrWeather(
            client: OkHttpClient,
            lat: Double?,
            lon: Double?,
            cityName: String?,
            wttrBaseUrl: String = "https://wttr.in"
        ): String? {
            try {
                val base = wttrBaseUrl.trimEnd('/')
                val url = if (lat != null && lon != null) {
                    String.format(
                        Locale.US,
                        "$base/%.2f,%.2f?format=%%c+%%C+%%t&lang=zh-cn",
                        lat,
                        lon
                    )
                } else {
                    "$base/?format=%c+%C+%t&lang=zh-cn"
                }
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "curl/8.0 (LiuKoushuiHub-Android)")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val raw = response.body?.string()?.trim().orEmpty()
                        if (raw.isNotBlank() && !raw.contains("<html", ignoreCase = true) && !raw.contains("error", ignoreCase = true)) {
                            val sanitized = sanitizeWttrText(raw)
                            if (sanitized.isNotBlank()) {
                                return if (!cityName.isNullOrBlank()) {
                                    "📍 $cityName · $sanitized"
                                } else {
                                    sanitized
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            return null
        }

        private fun sanitizeWttrText(raw: String): String {
            var text = raw
                .replace("\\s+".toRegex(), " ")
                .replace("✨", "⛅")
                .replace("+", "")
                .trim()
            val translations = mapOf(
                "Sunny" to "晴",
                "Clear" to "晴",
                "Partly cloudy" to "多云",
                "Cloudy" to "阴",
                "Overcast" to "阴",
                "Mist" to "薄雾",
                "Fog" to "雾",
                "Smoky haze" to "霾",
                "Haze" to "霾",
                "Light rain" to "小雨",
                "Moderate rain" to "中雨",
                "Heavy rain" to "大雨",
                "Thundery outbreaks possible" to "雷阵雨",
                "Patchy rain nearby" to "局部小雨",
                "Patchy light rain" to "小雨",
                "Light snow" to "小雪",
                "Moderate snow" to "中雪",
                "Heavy snow" to "大雪"
            )
            for ((en, zh) in translations) {
                text = text.replace(en, zh, ignoreCase = true)
            }
            return text
        }
    }

    /**
     * 检查手机端是否已授予精准或粗略定位权限
     */
    fun hasLocationPermission(): Boolean {
        return LocationHelper.hasLocationPermission(context)
    }

    /**
     * 获取今天友好的日期字符串，例如：2026年10月25日 星期日
     */
    override fun getFormattedTodayDate(): String {
        val today = LocalDate.now()
        val formatter = DateTimeFormatter.ofPattern("yyyy年MM月dd日 EEEE", Locale.CHINESE)
        return today.format(formatter)
    }

    /**
     * 获取当前实时天气：
     * 1. forceRefresh = true 时，彻底绕过缓存，立即向网络与传感器拉取最新实时气温与天气状况
     * 2. forceRefresh = false 时，15分钟内复用本地短期防抖缓存
     * 3. 定位策略：优先获取手机 GPS 定位城市；若未授权或无信号，自动通过安全 HTTPS IP 归属地获取当前城市与经纬度
     * 4. 气象源策略：首选 Open-Meteo 实时气象引擎（精准气温、湿度、WMO 标准汉化气象代码）；故障时备选 wttr.in 智能清洗源
     */
    override suspend fun fetchCurrentWeather(forceRefresh: Boolean): String = withContext(Dispatchers.IO) {
        val todayStr = LocalDate.now().toString()
        val nowMillis = System.currentTimeMillis()
        val cachedTime = prefs.getLong(KEY_CACHE_TIMESTAMP, 0L)
        val cachedDate = prefs.getString(KEY_CACHE_DATE, null)
        val cachedSource = prefs.getString(KEY_CACHE_SOURCE, SOURCE_AUTO)
        val cachedWeather = prefs.getString(KEY_CACHED_WEATHER, null)

        // 1. 仅允许同日有效缓存（或同日手动选择的天气偏好）在非强制刷新时命中（2026-12-09 W1）
        resolveCachedWeatherHit(
            cachedWeather = cachedWeather,
            cachedDate = cachedDate,
            cachedSource = cachedSource,
            cachedTimeMillis = cachedTime,
            todayStr = todayStr,
            nowMillis = nowMillis,
            forceRefresh = forceRefresh
        )?.let { return@withContext it }

        val fastClient = okHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()

        var latitude: Double? = null
        var longitude: Double? = null
        var resolvedCityName: String? = null

        // 2. 优先尝试获取手机端新鲜 GPS 定位与逆地理编码城市；若已过期（问题 191），跳过旧坐标并回退 IP 定位
        val location = LocationHelper.getCurrentLocation(context)
        if (location != null && !location.isStale) {
            latitude = location.latitude
            longitude = location.longitude
            resolvedCityName = location.cityName
        }

        // 3. 若无 GPS 定位（室内、超时或未授权），自动通过安全 HTTPS IP 归属地获取当前城市与经纬度
        if (latitude == null || longitude == null) {
            val ipGeo = fetchIpGeolocation(fastClient)
            if (ipGeo != null) {
                latitude = ipGeo.latitude
                longitude = ipGeo.longitude
                if (resolvedCityName.isNullOrBlank()) {
                    resolvedCityName = ipGeo.city
                }
            }
        }

        // 4. 首选实时天气引擎：Open-Meteo（精准实时气温、WMO 中文气象代码）
        if (latitude != null && longitude != null) {
            val openMeteoResult = fetchOpenMeteoWeather(fastClient, latitude, longitude, resolvedCityName)
            if (openMeteoResult != null) {
                saveCache(openMeteoResult, todayStr, SOURCE_AUTO)
                return@withContext openMeteoResult
            }
        }

        // 5. 备选实时天气引擎：wttr.in（自动汉化与符号清洗）
        val wttrResult = fetchWttrWeather(fastClient, latitude, longitude, resolvedCityName)
        if (wttrResult != null) {
            saveCache(wttrResult, todayStr, SOURCE_AUTO)
            return@withContext wttrResult
        }

        // 6. 若所有实时通道均无网络连接，仅允许沿用当日缓存，跨日旧缓存降级为不可用提示
        return@withContext resolveOfflineWeatherFallback(cachedWeather, cachedDate, todayStr)
    }

    private data class IpGeoResult(val latitude: Double, val longitude: Double, val city: String?)

    private fun fetchIpGeolocation(client: OkHttpClient): IpGeoResult? {
        try {
            val req = Request.Builder()
                .url("https://ipwho.is/?lang=zh-CN")
                .header("User-Agent", "LiuKoushuiHub-Android/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    if (json.optBoolean("success", false)) {
                        val lat = json.optDouble("latitude", Double.NaN)
                        val lon = json.optDouble("longitude", Double.NaN)
                        val city = json.optString("city").takeIf { it.isNotBlank() }
                            ?: json.optString("region").takeIf { it.isNotBlank() }
                        if (!lat.isNaN() && !lon.isNaN()) {
                            return IpGeoResult(lat, lon, city)
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        try {
            val req = Request.Builder()
                .url("https://ipapi.co/json/")
                .header("User-Agent", "LiuKoushuiHub-Android/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val lat = json.optDouble("latitude", Double.NaN)
                    val lon = json.optDouble("longitude", Double.NaN)
                    val city = json.optString("city").takeIf { it.isNotBlank() }
                    if (!lat.isNaN() && !lon.isNaN()) {
                        return IpGeoResult(lat, lon, city)
                    }
                }
            }
        } catch (_: Exception) {}

        return null
    }

    private fun fetchOpenMeteoWeather(
        client: OkHttpClient,
        lat: Double,
        lon: Double,
        cityName: String?
    ): String? {
        try {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,relative_humidity_2m,weather_code&timezone=auto",
                lat,
                lon
            )
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "LiuKoushuiHub-Android/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val current = json.optJSONObject("current") ?: return null
                    val temp = current.optDouble("temperature_2m", Double.NaN)
                    val code = current.optInt("weather_code", -1)
                    if (!temp.isNaN() && code >= 0) {
                        val (emoji, desc) = parseWmoWeather(code)
                        val roundedTemp = temp.roundToInt()
                        val weatherPart = "$emoji $desc ${roundedTemp}°C"
                        return if (!cityName.isNullOrBlank()) {
                            "📍 $cityName · $weatherPart"
                        } else {
                            weatherPart
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun parseWmoWeather(code: Int): Pair<String, String> = when (code) {
        0 -> "☀️" to "晴"
        1 -> "🌤️" to "晴间多云"
        2 -> "⛅" to "多云"
        3 -> "☁️" to "阴"
        45, 48 -> "🌫️" to "雾"
        51, 53, 55 -> "🌧️" to "毛毛雨"
        56, 57 -> "🌧️" to "冻雨"
        61 -> "🌧️" to "小雨"
        63 -> "🌧️" to "中雨"
        65 -> "🌧️" to "大雨"
        66, 67 -> "🌨️" to "冻雨"
        71 -> "🌨️" to "小雪"
        73 -> "🌨️" to "中雪"
        75 -> "❄️" to "大雪"
        77 -> "❄️" to "冰粒"
        80 -> "🌧️" to "阵雨"
        81 -> "🌧️" to "强阵雨"
        82 -> "⛈️" to "特大暴雨"
        85 -> "🌨️" to "阵雪"
        86 -> "❄️" to "大阵雪"
        95 -> "⛈️" to "雷阵雨"
        96, 99 -> "⛈️" to "雷雨伴冰雹"
        else -> "⛅" to "多云"
    }

    private fun saveCache(weather: String, todayStr: String, source: String) {
        prefs.edit()
            .putString(KEY_CACHED_WEATHER, weather)
            .putLong(KEY_CACHE_TIMESTAMP, System.currentTimeMillis())
            .putString(KEY_CACHE_DATE, todayStr)
            .putString(KEY_CACHE_SOURCE, source)
            .apply()
    }

    /**
     * 保存用户手动选中的天气偏好作为当日受保护缓存（非强制刷新时不覆盖）
     */
    fun saveWeather(weather: String) {
        saveCache(weather, LocalDate.now().toString(), SOURCE_MANUAL)
    }
}
