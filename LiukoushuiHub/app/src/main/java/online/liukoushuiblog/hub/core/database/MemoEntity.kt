package online.liukoushuiblog.hub.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto

private val jsonHelper = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

@Entity(tableName = "memos")
data class MemoEntity(
    @PrimaryKey val name: String,
    val content: String,
    val visibility: String,
    val pinned: Boolean,
    val createTime: String?,
    val updateTime: String?,
    val tagsString: String,
    val attachmentsJson: String = "",
    val creator: String? = null,
    val creatorName: String? = null
)

fun MemoDto.toEntity(): MemoEntity = MemoEntity(
    name = name,
    content = content,
    visibility = visibility,
    pinned = pinned,
    createTime = createTime,
    updateTime = updateTime,
    tagsString = tags.joinToString(","),
    attachmentsJson = if (attachments.isEmpty()) "" else jsonHelper.encodeToString(attachments),
    creator = creator,
    creatorName = creatorName
)

fun MemoEntity.toDto(): MemoDto {
    val parsedAttachments: List<MemoAttachmentDto> = try {
        if (attachmentsJson.isNotBlank()) {
            jsonHelper.decodeFromString(attachmentsJson)
        } else {
            emptyList()
        }
    } catch (_: Exception) {
        emptyList()
    }

    return MemoDto(
        name = name,
        content = content,
        visibility = visibility,
        pinned = pinned,
        createTime = createTime,
        updateTime = updateTime,
        tags = if (tagsString.isBlank()) emptyList() else tagsString.split(","),
        attachments = parsedAttachments,
        creator = creator,
        creatorName = creatorName
    )
}
