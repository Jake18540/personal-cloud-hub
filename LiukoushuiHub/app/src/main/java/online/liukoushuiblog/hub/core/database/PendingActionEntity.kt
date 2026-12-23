package online.liukoushuiblog.hub.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 离线操作队列表实体
 * 记录用户在弱网或断网环境下触发的增删改动作，由 WorkManager 在网络连通时按序消费
 */
@Entity(tableName = "pending_actions")
data class PendingActionEntity(
    @PrimaryKey(autoGenerate = true)
    val actionId: Long = 0,
    val entityType: String,       // "TODO" 或 "MEMO"
    val actionType: String,       // "TOGGLE_DONE", "CREATE", "DELETE", "UPDATE"
    val localEntityId: String,    // 本地任务 ID 或便签 name
    val payloadJson: String = "", // 序列化参数，如 {"done": true}
    val createdAt: Long = System.currentTimeMillis(),
    val retryCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val transientRetryCount: Int = 0,
    val lastError: String? = null,
    val deadLetterReason: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isDeadLetter: Boolean = false
)
