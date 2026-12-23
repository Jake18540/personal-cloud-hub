package online.liukoushuiblog.hub.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "ai_sessions")
data class AiSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "model_group", defaultValue = "FAST") val modelGroup: String = "FAST"
)

@Entity(
    tableName = "ai_messages",
    foreignKeys = [
        ForeignKey(
            entity = AiSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["session_id"]),
        Index(value = ["client_sync_key"], unique = true)
    ]
)
data class AiMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    val content: String,
    @ColumnInfo(name = "tool_name") val toolName: String? = null,
    @ColumnInfo(name = "tool_state") val toolState: String? = null,
    @ColumnInfo(name = "pending_action_card_json") val pendingActionCardJson: String? = null,
    @ColumnInfo(name = "client_sync_key") val clientSyncKey: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(tableName = "audit_log")
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "tool_name") val toolName: String,
    @ColumnInfo(name = "params_summary") val paramsSummary: String,
    @ColumnInfo(name = "risk_level") val riskLevel: String,
    @ColumnInfo(name = "confirm_method") val confirmMethod: String,
    @ColumnInfo(name = "entity_type") val entityType: String? = null,
    @ColumnInfo(name = "entity_id") val entityId: String? = null,
    @ColumnInfo(name = "undo_payload_json") val undoPayloadJson: String? = null,
    @ColumnInfo(defaultValue = "0") val reversible: Int = 0,
    @ColumnInfo(name = "undone_at") val undoneAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(tableName = "memory_entries")
data class MemoryEntryEntity(
    @PrimaryKey val id: String,
    val content: String,
    @ColumnInfo(name = "source_session_id") val sourceSessionId: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "rag_index",
    indices = [
        Index(value = ["source_type", "source_id"])
    ]
)
data class RagIndexEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(defaultValue = "") val title: String = "",
    @ColumnInfo(name = "chunk_text") val chunkText: String,
    @ColumnInfo(name = "embedding_blob") val embeddingBlob: ByteArray? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RagIndexEntity) return false
        return id == other.id &&
            sourceType == other.sourceType &&
            sourceId == other.sourceId &&
            title == other.title &&
            chunkText == other.chunkText &&
            embeddingBlob.contentEquals(other.embeddingBlob) &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + sourceType.hashCode()
        result = 31 * result + sourceId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + chunkText.hashCode()
        result = 31 * result + (embeddingBlob?.contentHashCode() ?: 0)
        result = 31 * result + updatedAt.hashCode()
        return result
    }
}

@Entity(tableName = "courses")
data class CourseEntity(
    @PrimaryKey val id: String,
    val name: String,
    val teacher: String,
    val room: String,
    val weekday: Int,
    @ColumnInfo(name = "start_time") val startTime: String,
    @ColumnInfo(name = "end_time") val endTime: String,
    @ColumnInfo(name = "start_week", defaultValue = "1") val startWeek: Int = 1,
    @ColumnInfo(name = "end_week", defaultValue = "20") val endWeek: Int = 20,
    @ColumnInfo(defaultValue = "ALL") val parity: String = "ALL",
    @ColumnInfo(defaultValue = "COURSE") val kind: String = "COURSE",
    @ColumnInfo(name = "exam_date") val examDate: String? = null
)

@Entity(tableName = "notifications")
data class HubNotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val title: String,
    val body: String,
    @ColumnInfo(name = "target_route") val targetRoute: String,
    @ColumnInfo(name = "read_at") val readAt: Long? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
