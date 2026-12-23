package online.liukoushuiblog.hub.core.network

import android.os.Build
import okhttp3.Interceptor
import okhttp3.Response
import online.liukoushuiblog.hub.BuildConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 客户端版本标识拦截器：
 * 统一在所有对外发出的 HTTP 请求头中注入客户端版本信息与规范 User-Agent，
 * 作为服务端的请求观测维度、日志统计、旧版本升级引导及异常流量限流依据。
 *
 * 注：该请求头属于客户端常规可观测性标识，并非不可伪造的特权凭据，
 * 服务端的安全准入与权限隔离仍然基于 Token 鉴权机制。
 */
@Singleton
class AppVersionInterceptor @Inject constructor() : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val requestWithVersion = originalRequest.newBuilder()
            .header("X-App-Version", BuildConfig.VERSION_NAME)
            .header("X-App-Version-Code", BuildConfig.VERSION_CODE.toString())
            .header("User-Agent", "LiuKoushuiHub/${BuildConfig.VERSION_NAME} (Android; SDK ${Build.VERSION.SDK_INT})")
            .build()
        return chain.proceed(requestWithVersion)
    }
}
