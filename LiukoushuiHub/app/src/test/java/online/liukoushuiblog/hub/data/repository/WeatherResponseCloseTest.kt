package online.liukoushuiblog.hub.data.repository

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.ui.blog.resolvePostHttpError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WeatherResponseCloseTest {

    @Test
    fun `fetchWttrWeather closes non-2xx responses instead of leaking ConnectionPool connections (11-25 W2)`() {
        val pool = Executors.newCachedThreadPool()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        pool.execute {
            while (running.get() && !server.isClosed) {
                try {
                    val socket = server.accept()
                    pool.execute {
                        try {
                            socket.getOutputStream().use { out ->
                                val body = "Service Unavailable"
                                val resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${body.length}\r\nConnection: keep-alive\r\n\r\n$body"
                                out.write(resp.toByteArray())
                                out.flush()
                            }
                            socket.close()
                        } catch (_: Exception) {}
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }

        val okHttpPool = ConnectionPool(5, 15, TimeUnit.SECONDS)
        val client = OkHttpClient.Builder()
            .connectionPool(okHttpPool)
            .build()

        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            repeat(10) {
                val res = WeatherRepository.fetchWttrWeather(
                    client = client,
                    lat = 22.5,
                    lon = 114.0,
                    cityName = "Shenzhen",
                    wttrBaseUrl = baseUrl
                )
                assertNull(res)
            }
            assertEquals(
                "所有非 2xx 响应关闭后不应存在未归还的活跃连接",
                okHttpPool.connectionCount(),
                okHttpPool.idleConnectionCount()
            )
            assertTrue(okHttpPool.connectionCount() <= 5)
        } finally {
            running.set(false)
            server.close()
            okHttpPool.evictAll()
            pool.shutdownNow()
        }
    }

    @Test
    fun `TodoItem toEntity normalizes offset dueDate to UTC Z format for consistent SQLite ordering (11-25 N1)`() {
        val entity = TodoItem(
            id = 900L,
            title = "时区对齐测试",
            dueDate = "2026-11-26T00:30:00+08:00"
        ).toEntity()
        assertEquals("2026-11-25T16:30:00Z", entity.dueDate)
    }

    @Test
    fun `weather cache rejects cross-day stale weather and preserves same-day manual selection (2026-12-09 W1)`() {
        val nowMillis = 1_796_832_300_000L // e.g. 00:05 today
        val fiveMinAgo = nowMillis - 5 * 60 * 1000L
        val twoHoursAgo = nowMillis - 2 * 60 * 60 * 1000L

        // 昨日 23:55 缓存不可在今日 00:05 复用，即使仅相隔 5 分钟
        assertNull(
            WeatherRepository.resolveCachedWeatherHit(
                cachedWeather = "☀️ 晴 12°C",
                cachedDate = "2026-12-08",
                cachedSource = WeatherRepository.SOURCE_AUTO,
                cachedTimeMillis = fiveMinAgo,
                todayStr = "2026-12-09",
                nowMillis = nowMillis,
                forceRefresh = false
            )
        )

        // 跨日离线全通道失败时不可冒充今日天气
        assertEquals(
            WeatherRepository.UNAVAILABLE_WEATHER_TEXT,
            WeatherRepository.resolveOfflineWeatherFallback(
                cachedWeather = "☀️ 晴 12°C",
                cachedDate = "2026-12-01",
                todayStr = "2026-12-09"
            )
        )

        // 同日手动选择的天气超过 15 分钟仍受保护，除非用户显式强制刷新
        assertEquals(
            "❄️ 雪",
            WeatherRepository.resolveCachedWeatherHit(
                cachedWeather = "❄️ 雪",
                cachedDate = "2026-12-09",
                cachedSource = WeatherRepository.SOURCE_MANUAL,
                cachedTimeMillis = twoHoursAgo,
                todayStr = "2026-12-09",
                nowMillis = nowMillis,
                forceRefresh = false
            )
        )
        assertNull(
            WeatherRepository.resolveCachedWeatherHit(
                cachedWeather = "❄️ 雪",
                cachedDate = "2026-12-09",
                cachedSource = WeatherRepository.SOURCE_MANUAL,
                cachedTimeMillis = twoHoursAgo,
                todayStr = "2026-12-09",
                nowMillis = nowMillis,
                forceRefresh = true
            )
        )
    }

    @Test
    fun `resolvePostHttpError surfaces main-frame 4xx and 5xx while ignoring subresources (2026-12-09 N1)`() {
        assertEquals("文章加载失败 (HTTP 404)", resolvePostHttpError(isForMainFrame = true, statusCode = 404))
        assertEquals("文章加载失败 (HTTP 502)", resolvePostHttpError(isForMainFrame = true, statusCode = 502))
        assertNull(resolvePostHttpError(isForMainFrame = false, statusCode = 404))
        assertNull(resolvePostHttpError(isForMainFrame = true, statusCode = 200))
    }
}
