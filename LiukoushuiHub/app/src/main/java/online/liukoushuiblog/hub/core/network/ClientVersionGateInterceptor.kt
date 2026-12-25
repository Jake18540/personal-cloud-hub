package online.liukoushuiblog.hub.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Interceptor
import okhttp3.Response
import online.liukoushuiblog.hub.core.security.HubServiceKind
import online.liukoushuiblog.hub.core.security.ServiceHealthRegistry
import javax.inject.Inject
import javax.inject.Singleton

data class ClientRetirementState(
    val retired: Boolean = false,
    val message: String = "",
    val minVersionCode: Int = 126
)

@Singleton
class ClientVersionGateState @Inject constructor() {
    private val _state = MutableStateFlow(ClientRetirementState())
    val state: StateFlow<ClientRetirementState> = _state.asStateFlow()

    fun markRetired(message: String, minVersionCode: Int = 126) {
        _state.value = ClientRetirementState(
            retired = true,
            message = message.ifBlank { "当前客户端版本已停止服务，请立即升级至最新版" },
            minVersionCode = minVersionCode
        )
    }
}

/**
 * 响应状态守卫拦截器：
 * 1. 当服务端返回 HTTP 426（CLIENT_VERSION_RETIRED）时触发全局不可绕过的强制升级提示；
 * 2. 当业务服务返回 401（Token 缺失/过期/失效）时标记对应服务 Token 已过期，供设置页与顶栏标红提示续期；
 *    HTTP 403 仅表示角色/资源权限不足（如非管理员 Memos USER 调用用户列表），不误判为凭据失效。
 */
@Singleton
class ClientVersionGateInterceptor @Inject constructor(
    private val versionGateState: ClientVersionGateState,
    private val serviceHealthRegistry: ServiceHealthRegistry
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (response.code == 426) {
            val host = request.url.host.lowercase()
            if (host == "example.com" || host.endsWith(".example.com")) {
                versionGateState.markRetired("当前客户端版本凭据已停用，请立即更新至 v1.5.15 以上版本")
            }
        } else if (response.code == 401) {
            val host = request.url.host.lowercase()
            val path = request.url.encodedPath
            when {
                host.startsWith("todo.") || path.startsWith("/api/v1/tasks") ->
                    serviceHealthRegistry.markUnauthorizedFromNetwork(HubServiceKind.VIKUNJA, response.code)
                host.startsWith("memos.") || path.startsWith("/api/v1/memos") ->
                    serviceHealthRegistry.markUnauthorizedFromNetwork(HubServiceKind.MEMOS, response.code)
                path.startsWith("/api/admin/") ->
                    serviceHealthRegistry.markUnauthorizedFromNetwork(HubServiceKind.VANBLOG, response.code)
                host.startsWith("magpie.") || host.startsWith("ai.") ->
                    serviceHealthRegistry.markUnauthorizedFromNetwork(HubServiceKind.AI_GATEWAY, response.code)
            }
        }
        return response
    }
}
