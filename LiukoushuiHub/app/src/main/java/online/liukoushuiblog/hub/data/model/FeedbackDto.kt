package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class FeedbackRequest(
    val type: String,
    val severity: String = "medium",
    val title: String,
    val content: String,
    val repro: String? = null,
    val contact: String? = null,
    val appVersion: String? = null,
    val versionCode: Int? = null,
    val android: String? = null,
    val device: String? = null,
    val tab: String? = null,
    val clientId: String? = null,
    val clientTime: String? = null,
    val clientSyncKey: String? = null
)

@Serializable
data class FeedbackResponse(
    val code: Int = 0,
    val message: String = "",
    @SerialName("api_version")
    val apiVersion: Int = 1,
    val duplicate: Boolean? = null,
    @SerialName("request_id")
    val requestId: String? = null,
    val data: FeedbackCreatedData? = null,
    val field: String? = null
)

@Serializable
data class FeedbackCreatedData(
    val id: String,
    val url: String,
    val status: String = "open",
    @SerialName("created_at")
    val createdAt: String
)

@Serializable
data class FeedbackListResponse(
    val code: Int = 0,
    @SerialName("api_version")
    val apiVersion: Int = 1,
    @SerialName("updated_at")
    val updatedAt: String = "",
    val count: Int = 0,
    @SerialName("next_cursor")
    val nextCursor: String? = null,
    val items: List<FeedbackItem> = emptyList()
)

@Serializable
data class FeedbackItem(
    val id: String,
    @SerialName("created_at")
    val createdAt: String,
    @SerialName("updated_at")
    val updatedAt: String,
    val type: String,
    val severity: String,
    val title: String,
    val content: String,
    val repro: String? = null,
    val contact: String? = null,
    @SerialName("app_version")
    val appVersion: String? = null,
    @SerialName("version_code")
    val versionCode: Int? = null,
    val android: String? = null,
    val device: String? = null,
    val tab: String? = null,
    val status: String,
    val tags: List<String> = emptyList(),
    val url: String,
    @SerialName("client_sync_key")
    val clientSyncKey: String? = null
)
