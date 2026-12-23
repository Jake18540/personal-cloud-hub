package online.liukoushuiblog.hub.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class HubServiceKind(val label: String) {
    VIKUNJA("待办"),
    MEMOS("日记"),
    VANBLOG("博客"),
    AI_GATEWAY("AI 网关 (Magpie)")
}

enum class ServiceConnectionState {
    UNKNOWN,
    CHECKING,
    CONNECTED,
    UNAUTHORIZED_EXPIRED,
    UNCONFIGURED,
    ERROR
}

data class ServiceStatusItem(
    val kind: HubServiceKind,
    val state: ServiceConnectionState = ServiceConnectionState.UNKNOWN,
    val detail: String = "未检测"
)

@Singleton
class ServiceHealthRegistry @Inject constructor() {
    private val _statuses = MutableStateFlow(
        HubServiceKind.entries.associateWith { ServiceStatusItem(kind = it) }
    )
    val statuses: StateFlow<Map<HubServiceKind, ServiceStatusItem>> = _statuses.asStateFlow()

    fun updateStatus(kind: HubServiceKind, state: ServiceConnectionState, detail: String) {
        _statuses.value = _statuses.value + (kind to ServiceStatusItem(kind = kind, state = state, detail = detail))
    }

    fun markUnauthorizedFromNetwork(kind: HubServiceKind, httpCode: Int) {
        updateStatus(
            kind = kind,
            state = ServiceConnectionState.UNAUTHORIZED_EXPIRED,
            detail = "凭据已失效 (HTTP $httpCode)，请前往设置续期"
        )
    }

    fun hasExpiredToken(): Boolean =
        _statuses.value.values.any { it.state == ServiceConnectionState.UNAUTHORIZED_EXPIRED }
}
