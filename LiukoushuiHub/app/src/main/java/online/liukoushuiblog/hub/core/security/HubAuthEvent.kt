package online.liukoushuiblog.hub.core.security

sealed interface HubAuthEvent {
    data object VanBlogTokenExpired : HubAuthEvent
}
