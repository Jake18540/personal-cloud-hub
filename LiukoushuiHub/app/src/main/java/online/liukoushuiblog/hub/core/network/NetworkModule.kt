package online.liukoushuiblog.hub.core.network

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.api.BlogAndPublicApiService
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        authInterceptor: AuthInterceptor,
        appVersionInterceptor: AppVersionInterceptor,
        clientVersionGateInterceptor: ClientVersionGateInterceptor,
        tokenManager: TokenManager
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        }

        // #128：若朋友使用的主待办委托令牌（hubmt_*）被服务端撤销并返回 401，自动清除缓存令牌
        val delegatedRevokeInterceptor = Interceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            if (response.code == 401) {
                val auth = request.header("Authorization").orEmpty()
                if (auth.startsWith("Bearer hubmt_")) {
                    tokenManager.clearDelegatedVikunjaToken()
                }
            }
            response
        }

        // 核心优化：将空闲连接保持时间缩短至 15 秒（必须小于服务端 Nginx 默认的 60~65 秒），
        // 彻底杜绝 App 挂起后台再恢复时复用已被远端单方面关闭的僵死 Socket，消除 15s 的卡顿死等
        val connectionPool = ConnectionPool(
            maxIdleConnections = 5,
            keepAliveDuration = 15,
            timeUnit = TimeUnit.SECONDS
        )

        return OkHttpClient.Builder()
            .addInterceptor(appVersionInterceptor)
            .addInterceptor(authInterceptor)
            .addInterceptor(clientVersionGateInterceptor)
            .addInterceptor(delegatedRevokeInterceptor)
            .addInterceptor(logging)
            .connectionPool(connectionPool)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @Named("BlogRetrofit")
    fun provideBlogRetrofit(
        okHttpClient: OkHttpClient,
        json: Json,
        tokenManager: TokenManager
    ): Retrofit {
        val rawUrl = tokenManager.getCachedBlogBaseUrl()
        val baseUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            AppConfig.DEFAULT_BLOG_BASE_URL
        }
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    @Named("VikunjaRetrofit")
    fun provideVikunjaRetrofit(
        okHttpClient: OkHttpClient,
        json: Json,
        tokenManager: TokenManager
    ): Retrofit {
        val rawUrl = tokenManager.getCachedTodoBaseUrl()
        val baseUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            AppConfig.DEFAULT_TODO_BASE_URL
        }
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideBlogApiService(@Named("BlogRetrofit") retrofit: Retrofit): BlogAndPublicApiService {
        return retrofit.create(BlogAndPublicApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideVikunjaApiService(@Named("VikunjaRetrofit") retrofit: Retrofit): VikunjaApiService {
        return retrofit.create(VikunjaApiService::class.java)
    }

    @Provides
    @Singleton
    @Named("MemosRetrofit")
    fun provideMemosRetrofit(
        okHttpClient: OkHttpClient,
        json: Json,
        tokenManager: TokenManager
    ): Retrofit {
        val rawUrl = tokenManager.getCachedMemosBaseUrl()
        val baseUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            "https://memos.invalid/"
        }
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideMemosApiService(@Named("MemosRetrofit") retrofit: Retrofit): MemosApiService {
        return retrofit.create(MemosApiService::class.java)
    }

    private fun buildDeepSeekOkHttpClient(
        tokenManager: TokenManager,
        appVersionInterceptor: AppVersionInterceptor,
        clientVersionGateInterceptor: ClientVersionGateInterceptor,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        writeTimeoutSec: Long
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        }

        val aiUrlRewriteInterceptor = Interceptor { chain ->
            val originalRequest = chain.request()
            val originalUrl = originalRequest.url
            val cachedBaseUrl = tokenManager.getCachedAiBaseUrl()
            val targetParsed = cachedBaseUrl.toHttpUrlOrNull()

            if (targetParsed != null) {
                val targetBasePath = targetParsed.encodedPath.trimEnd('/')
                val newPath = if (targetBasePath.isNotEmpty()) {
                    "$targetBasePath/chat/completions"
                } else {
                    "/chat/completions"
                }
                val newUrl = originalUrl.newBuilder()
                    .scheme(targetParsed.scheme)
                    .host(targetParsed.host)
                    .port(targetParsed.port)
                    .encodedPath(newPath)
                    .build()
                chain.proceed(originalRequest.newBuilder().url(newUrl).build())
            } else {
                chain.proceed(originalRequest)
            }
        }

        return OkHttpClient.Builder()
            .addInterceptor(appVersionInterceptor)
            .addInterceptor(clientVersionGateInterceptor)
            .addInterceptor(aiUrlRewriteInterceptor)
            .addInterceptor(logging)
            .retryOnConnectionFailure(true)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @Named("DeepSeekOkHttpClient")
    fun provideDeepSeekOkHttpClient(
        tokenManager: TokenManager,
        appVersionInterceptor: AppVersionInterceptor,
        clientVersionGateInterceptor: ClientVersionGateInterceptor
    ): OkHttpClient = buildDeepSeekOkHttpClient(
        tokenManager = tokenManager,
        appVersionInterceptor = appVersionInterceptor,
        clientVersionGateInterceptor = clientVersionGateInterceptor,
        connectTimeoutSec = 15,
        readTimeoutSec = 45,
        writeTimeoutSec = 20
    )

    @Provides
    @Singleton
    @Named("DeepSeekFastOkHttpClient")
    fun provideDeepSeekFastOkHttpClient(
        tokenManager: TokenManager,
        appVersionInterceptor: AppVersionInterceptor,
        clientVersionGateInterceptor: ClientVersionGateInterceptor
    ): OkHttpClient = buildDeepSeekOkHttpClient(
        tokenManager = tokenManager,
        appVersionInterceptor = appVersionInterceptor,
        clientVersionGateInterceptor = clientVersionGateInterceptor,
        connectTimeoutSec = 5,
        readTimeoutSec = 6,
        writeTimeoutSec = 5
    )

    @Provides
    @Singleton
    @Named("DeepSeekRetrofit")
    fun provideDeepSeekRetrofit(
        @Named("DeepSeekOkHttpClient") okHttpClient: OkHttpClient,
        json: Json,
        tokenManager: TokenManager
    ): Retrofit {
        val rawUrl = tokenManager.getCachedAiBaseUrl()
        val baseUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            AppConfig.DEFAULT_AI_BASE_URL
        }
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideDeepSeekApiService(@Named("DeepSeekRetrofit") retrofit: Retrofit): DeepSeekApiService {
        return retrofit.create(DeepSeekApiService::class.java)
    }

    @Provides
    @Singleton
    @Named("FeedbackOkHttpClient")
    fun provideFeedbackOkHttpClient(
        appVersionInterceptor: AppVersionInterceptor,
        clientVersionGateInterceptor: ClientVersionGateInterceptor
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        }
        val connectionPool = ConnectionPool(
            maxIdleConnections = 5,
            keepAliveDuration = 15,
            timeUnit = TimeUnit.SECONDS
        )
        return OkHttpClient.Builder()
            .addInterceptor(appVersionInterceptor)
            .addInterceptor(clientVersionGateInterceptor)
            .addInterceptor(logging)
            .connectionPool(connectionPool)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @Named("FeedbackRetrofit")
    fun provideFeedbackRetrofit(
        @Named("FeedbackOkHttpClient") okHttpClient: OkHttpClient,
        json: Json,
        tokenManager: TokenManager
    ): Retrofit {
        val rawUrl = tokenManager.getCachedFeedbackBaseUrl()
        val baseUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            AppConfig.DEFAULT_FEEDBACK_BASE_URL
        }
        val contentType = "application/json".toMediaType()

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    @Provides
    @Singleton
    fun provideFeedbackApiService(@Named("FeedbackRetrofit") retrofit: Retrofit): FeedbackApiService {
        return retrofit.create(FeedbackApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideKtorHttpClient(
        okHttpClient: OkHttpClient,
        json: Json
    ): HttpClient = HttpClient(OkHttp) {
        engine {
            preconfigured = okHttpClient
        }
        install(ContentNegotiation) {
            json(json)
        }
    }
}

