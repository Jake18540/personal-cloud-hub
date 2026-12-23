package online.liukoushuiblog.hub.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.model.stripSyncTag

@Entity(tableName = "todos")
data class TodoEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val description: String,
    val done: Boolean,
    val priority: Int,
    val dueDate: String?,
    val hexColor: String,
    val created: String?,
    val isUrgent: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val repeatAfter: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val repeatMode: Int = 0
)

val TodoEntity.displayDescription: String
    get() = stripSyncTag(description)

fun TodoEntity.toDomain(): TodoItem = TodoItem(
    id = id,
    title = title,
    description = description,
    done = done,
    priority = priority,
    dueDate = dueDate,
    hexColor = hexColor,
    created = created,
    isUrgent = isUrgent,
    repeatAfter = repeatAfter,
    repeatMode = repeatMode
)

fun TodoItem.toEntity(): TodoEntity = TodoEntity(
    id = id,
    title = title,
    description = description,
    done = done,
    priority = priority,
    dueDate = dueDate?.let { DateTimeUtils.normalizeIsoToUtc(it) ?: it },
    hexColor = hexColor,
    created = created,
    isUrgent = isUrgent,
    repeatAfter = repeatAfter,
    repeatMode = repeatMode
)
