package online.liukoushuiblog.hub.core.network

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class AppVersionInterceptorTest {

    @Test
    fun testAppVersionInterceptorInjectsHeaders() {
        val interceptor = AppVersionInterceptor()

        val originalRequest = Request.Builder()
            .url("https://api.deepseek.com/v1/models")
            .build()

        var capturedRequest: Request? = null

        val fakeChain = object : Interceptor.Chain {
            override fun request(): Request = originalRequest
            override fun proceed(request: Request): Response {
                capturedRequest = request
                return Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            override fun connection() = null
            override fun call() = throw UnsupportedOperationException()
            override fun connectTimeoutMillis() = 10000
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
            override fun readTimeoutMillis() = 10000
            override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
            override fun writeTimeoutMillis() = 10000
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
        }

        val response = interceptor.intercept(fakeChain)
        assertEquals(200, response.code)
        assertNotNull(capturedRequest)

        val req = capturedRequest!!
        assertEquals(BuildConfig.VERSION_NAME, req.header("X-App-Version"))
        assertEquals(BuildConfig.VERSION_CODE.toString(), req.header("X-App-Version-Code"))
        val userAgent = req.header("User-Agent")
        assertNotNull(userAgent)
        assertTrue(userAgent!!.startsWith("LiuKoushuiHub/${BuildConfig.VERSION_NAME}"))
    }
}
