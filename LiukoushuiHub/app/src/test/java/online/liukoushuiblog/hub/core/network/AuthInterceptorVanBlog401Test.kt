package online.liukoushuiblog.hub.core.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.security.HubAuthEvent
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthInterceptorVanBlog401Test {

    private fun newTokenManager(vanblogToken: String, memosToken: String = "memos-tok"): TokenManager {
        return TokenManager().apply {
            applyUnlockedTokens(
                HubServiceTokens(
                    vanblogToken = vanblogToken,
                    memosToken = memosToken,
                    blogBaseUrl = "https://blog.example.net/",
                    memosBaseUrl = "https://memos.example.net/",
                    vikunjaBaseUrl = "https://todo.example.net/"
                )
            )
        }
    }

    @Test
    fun `vanblog admin 401 clears cached token and emits VanBlogTokenExpired`() = runBlocking {
        val tm = newTokenManager(vanblogToken = "expired-vb-jwt")
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tm))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val eventDeferred = async(start = CoroutineStart.UNDISPATCHED) { tm.authEvents.first() }
        val resp = client.newCall(
            Request.Builder().url("https://blog.example.net/api/admin/article").build()
        ).execute()
        resp.close()

        assertEquals(401, resp.code)
        assertEquals("", tm.getCachedVanBlogToken())
        assertTrue(withTimeout(3_000L) { eventDeferred.await() } is HubAuthEvent.VanBlogTokenExpired)
    }

    @Test
    fun `vanblog admin 200 and non-vanblog 401 do not clear vanblogToken`() {
        val tm = newTokenManager(vanblogToken = "valid-vb-token")
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tm))
            .addInterceptor { chain ->
                val isAdmin = chain.request().url.encodedPath.startsWith("/api/admin/")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (isAdmin) 200 else 401)
                    .message(if (isAdmin) "OK" else "Unauthorized")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        client.newCall(Request.Builder().url("https://blog.example.net/api/admin/article").build()).execute().close()
        assertEquals("valid-vb-token", tm.getCachedVanBlogToken())

        client.newCall(Request.Builder().url("https://memos.example.net/api/v1/memos").build()).execute().close()
        assertEquals("valid-vb-token", tm.getCachedVanBlogToken())
    }
}
