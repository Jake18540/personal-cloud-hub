package online.liukoushuiblog.hub.core.network

import okhttp3.OkHttpClient
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RetrofitBaseUrlResilienceTest {

    private val okHttpClient = OkHttpClient()
    private val json = NetworkModule.provideJson()

    class FakeResilienceTokenManager(
        var blogBaseUrl: String = "",
        var todoBaseUrl: String = "",
        var memosBaseUrl: String = "",
        var aiBaseUrl: String = ""
    ) : TokenManager() {
        override fun getCachedBlogBaseUrl(): String = blogBaseUrl
        override fun getCachedTodoBaseUrl(): String = todoBaseUrl
        override fun getCachedMemosBaseUrl(): String = memosBaseUrl
        override fun getCachedAiBaseUrl(): String = aiBaseUrl
    }

    @Test
    fun testProvideMemosRetrofitDoesNotThrowWhenBaseUrlBlank() {
        val fakeTokenManager = FakeResilienceTokenManager(memosBaseUrl = "")
        val retrofit = NetworkModule.provideMemosRetrofit(okHttpClient, json, fakeTokenManager)
        assertNotNull(retrofit)
        assertEquals("https://memos.invalid/", retrofit.baseUrl().toString())

        val apiService = NetworkModule.provideMemosApiService(retrofit)
        assertNotNull(apiService)
    }

    @Test
    fun testProvideBlogRetrofitDoesNotThrowWhenBaseUrlBlankOrInvalid() {
        val fakeTokenManager = FakeResilienceTokenManager(blogBaseUrl = "")
        val retrofit = NetworkModule.provideBlogRetrofit(okHttpClient, json, fakeTokenManager)
        assertNotNull(retrofit)
        assertEquals(AppConfig.DEFAULT_BLOG_BASE_URL, retrofit.baseUrl().toString())

        val apiService = NetworkModule.provideBlogApiService(retrofit)
        assertNotNull(apiService)
    }

    @Test
    fun testProvideVikunjaRetrofitDoesNotThrowWhenBaseUrlBlankOrInvalid() {
        val fakeTokenManager = FakeResilienceTokenManager(todoBaseUrl = "")
        val retrofit = NetworkModule.provideVikunjaRetrofit(okHttpClient, json, fakeTokenManager)
        assertNotNull(retrofit)
        assertEquals(AppConfig.DEFAULT_TODO_BASE_URL, retrofit.baseUrl().toString())

        val apiService = NetworkModule.provideVikunjaApiService(retrofit)
        assertNotNull(apiService)
    }

    @Test
    fun testProvideDeepSeekRetrofitDoesNotThrowWhenBaseUrlBlankOrInvalid() {
        val fakeTokenManager = FakeResilienceTokenManager(aiBaseUrl = "")
        val retrofit = NetworkModule.provideDeepSeekRetrofit(okHttpClient, json, fakeTokenManager)
        assertNotNull(retrofit)
        assertEquals(AppConfig.DEFAULT_AI_BASE_URL, retrofit.baseUrl().toString())

        val apiService = NetworkModule.provideDeepSeekApiService(retrofit)
        assertNotNull(apiService)
    }

    @Test
    fun testAllRetrofitProvidersSupportCustomValidBaseUrls() {
        val fakeTokenManager = FakeResilienceTokenManager(
            blogBaseUrl = "https://myblog.example.com/",
            todoBaseUrl = "https://mytodo.example.com/",
            memosBaseUrl = "https://mymemos.example.com/",
            aiBaseUrl = "https://magpie.example.com/v1/"
        )

        val memosRetrofit = NetworkModule.provideMemosRetrofit(okHttpClient, json, fakeTokenManager)
        assertEquals("https://mymemos.example.com/", memosRetrofit.baseUrl().toString())

        val blogRetrofit = NetworkModule.provideBlogRetrofit(okHttpClient, json, fakeTokenManager)
        assertEquals("https://myblog.example.com/", blogRetrofit.baseUrl().toString())

        val todoRetrofit = NetworkModule.provideVikunjaRetrofit(okHttpClient, json, fakeTokenManager)
        assertEquals("https://mytodo.example.com/", todoRetrofit.baseUrl().toString())

        val aiRetrofit = NetworkModule.provideDeepSeekRetrofit(okHttpClient, json, fakeTokenManager)
        assertEquals("https://magpie.example.com/v1/", aiRetrofit.baseUrl().toString())
    }
}
