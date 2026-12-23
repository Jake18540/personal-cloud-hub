package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import online.liukoushuiblog.hub.core.util.DateTimeUtils

@Serializable
data class VikunjaTaskDto(
    val id: Long = 0,
    val title: String,
    val description: String = "",
    val done: Boolean = false,
    val priority: Int = 0,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("hex_color") val hexColor: String = "",
    val created: String? = null,
    @SerialName("repeat_after") val repeatAfter: Long = 0L,
    @SerialName("repeat_mode") val repeatMode: Int = 0
)

fun VikunjaTaskDto.toDomain(): TodoItem = TodoItem(
    id = id,
    title = title,
    description = description,
    done = done,
    priority = priority,
    dueDate = DateTimeUtils.normalizeIsoToUtc(dueDate),
    hexColor = hexColor,
    created = created,
    isUrgent = hasUrgentMarker(description),
    repeatAfter = repeatAfter,
    repeatMode = repeatMode
)

fun TodoItem.toVikunjaDto(): VikunjaTaskDto = VikunjaTaskDto(
    id = id,
    title = title,
    description = syncUrgentMarker(description, isUrgent),
    done = done,
    priority = priority,
    dueDate = DateTimeUtils.buildLocalDeadlineIso(dueDate),
    hexColor = hexColor,
    created = created,
    repeatAfter = repeatAfter,
    repeatMode = repeatMode
)
