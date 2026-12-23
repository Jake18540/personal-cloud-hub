package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.Serializable

@Serializable
data class NoticeConfigResponse(
    val version: Int = 1,
    val notices: List<NoticeDto> = emptyList()
)

@Serializable
data class NoticeDto(
    val id: String = "",
    val priority: Int = 0,
    val type: String = "DIALOG", // DIALOG, BOTTOM_SHEET, BANNER
    val title: String = "",
    val content: String = "",
    val imageUrl: String? = null,
    val frequency: String = "ONCE", // ONCE, ONCE_PER_DAY, ONCE_PER_VERSION, ALWAYS
    val filter: NoticeFilterDto? = null,
    val actions: List<NoticeActionDto> = emptyList()
)

@Serializable
data class NoticeFilterDto(
    val minVersionCode: Int? = null,
    val maxVersionCode: Int? = null,
    val platforms: List<String> = listOf("ANDROID"),
    val startTime: String? = null,
    val endTime: String? = null
)

@Serializable
data class NoticeActionDto(
    val text: String = "",
    val actionType: String = "DISMISS", // DISMISS, NAVIGATE_PAGE, OPEN_URL
    val actionUrl: String = "",
    val isPrimary: Boolean = false
)

@Serializable
data class NoticePublishRequest(
    val title: String,
    val content: String,
    val type: String = "DIALOG", // DIALOG, BOTTOM_SHEET, BANNER
    val frequency: String = "ONCE", // ONCE, ONCE_PER_DAY, ONCE_PER_VERSION, ALWAYS
    val imageUrl: String? = null,
    val actionText: String = "我知道了",
    val actionUrl: String = "",
    val minVersionCode: Int? = null,
    val maxVersionCode: Int? = null,
    val priority: Int = 100
)

@Serializable
data class NoticeApiResponse(
    val code: Int = 0,
    val message: String = "",
    val data: NoticeConfigResponse? = null
)
