package online.liukoushuiblog.hub.core.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import online.liukoushuiblog.hub.core.datastore.TokenManager
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthInterceptor @Inject constructor(
    private val tokenManager: TokenManager
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val originalUrl = originalRequest.url
        val path = originalUrl.encodedPath

        // 1. 动态 Base URL 实时重写（使设置页保存的 Base URL 无需重启进程、即时在内存中生效）
        val isVanBlogPath = path.startsWith("/api/admin/") ||
                path.startsWith("/api/comment") ||
                path.startsWith("/api/public/article") ||
                path.startsWith("/api/public/meta") ||
                path.startsWith("/api/public/search") ||
                path.startsWith("/api/public/viewer") ||
                path.startsWith("/api/public/timeline") ||
                path.startsWith("/api/public/category") ||
                path.startsWith("/api/public/tag")
        val targetBaseUrl: String? = when {
            isVanBlogPath || path.startsWith("/apis/") || path.startsWith("/api/public/") -> tokenManager.getCachedBlogBaseUrl()
            path.startsWith("/api/v1/tasks") || path.startsWith("/api/v1/info") || path.startsWith("/api/v1/projects") -> tokenManager.getCachedTodoBaseUrl()
            path.startsWith("/api/v1/memos") || path.startsWith("/api/v1/auth") || path.startsWith("/api/v1/resources") || path.startsWith("/file/") || path.startsWith("/api/v1/users") || path.startsWith("/api/v1/attachments") -> tokenManager.getCachedMemosBaseUrl()
            else -> null
        }

        val effectiveUrl = if (!targetBaseUrl.isNullOrBlank()) {
            val targetParsed = targetBaseUrl.toHttpUrlOrNull()
            if (targetParsed != null) {
                val targetBasePath = targetParsed.encodedPath.trimEnd('/')
                val combinedPath = if (targetBasePath.isNotEmpty() && !path.startsWith(targetBasePath)) {
                    "$targetBasePath$path"
                } else {
                    path
                }
                originalUrl.newBuilder()
                    .scheme(targetParsed.scheme)
                    .host(targetParsed.host)
                    .port(targetParsed.port)
                    .encodedPath(combinedPath)
                    .build()
            } else {
                originalUrl
            }
        } else {
            originalUrl
        }

        val requestBuilder = originalRequest.newBuilder().url(effectiveUrl)
        val urlStr = effectiveUrl.toString()

        // 2. OpenResty Lua 公开极速接口直接放行，零鉴权开销
        if (urlStr.contains("/api/public/todos")) {
            return chain.proceed(requestBuilder.build())
        }

        // 3. VanBlog 管理端接口注入独立 token 请求头（VanBlog 协议使用小写 token 头，非 Bearer）
        if (effectiveUrl.encodedPath.startsWith("/api/admin/")) {
            val vbToken = tokenManager.getCachedVanBlogToken().trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (vbToken.isNotBlank()) {
                requestBuilder.header("token", vbToken)
            }
        }

        // 3b. 兼容保留路径：旧 Halo 后端接口 PAT 注入（如有残留回源）
        if (effectiveUrl.encodedPath.startsWith("/apis/")) {
            val pat = tokenManager.getCachedHaloPat().trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (pat.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $pat")
            }
        }

        // 4. 日记接口及附件文件资源自动注入 Memos Token
        val isMemosRequest = path.startsWith("/api/v1/memos") || path.startsWith("/api/v1/auth") ||
                path.startsWith("/api/v1/resources") || path.startsWith("/file/") ||
                path.startsWith("/api/v1/users") || path.startsWith("/api/v1/attachments")
        val isMemosAuthEndpoint = urlStr.contains("/api/v1/auth/signin") ||
                (originalRequest.method == "POST" && effectiveUrl.encodedPath.endsWith("/api/v1/users"))

        if (isMemosRequest && !isMemosAuthEndpoint && (urlStr.contains("/api/v1/") || urlStr.contains("/file/"))) {
            val memosToken = tokenManager.awaitMemosTokenBlocking()
            if (memosToken.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $memosToken")
            }
        } else if (!isMemosRequest && effectiveUrl.encodedPath.contains("/api/v1/")) {
            // 5. Vikunja后端接口自动注入 Token / JWT
            val token = tokenManager.getCachedVikunjaToken().trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (token.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $token")
            }
        }

        val builtRequest = requestBuilder.build()
        val response = chain.proceed(builtRequest)
        if (response.code == 401 &&
            effectiveUrl.encodedPath.startsWith("/api/admin/") &&
            !builtRequest.header("token").isNullOrBlank()
        ) {
            tokenManager.clearExpiredVanBlogToken()
        }
        return response
    }
}
