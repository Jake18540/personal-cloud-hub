package online.liukoushuiblog.hub.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingActionDao {

    @Query("SELECT * FROM pending_actions WHERE isDeadLetter = 0 ORDER BY actionId ASC")
    fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>>

    @Query("SELECT * FROM pending_actions WHERE isDeadLetter = 0 ORDER BY actionId ASC")
    suspend fun getAllPendingActions(): List<PendingActionEntity>

    @Query("SELECT COUNT(*) FROM pending_actions WHERE isDeadLetter = 0")
    fun getPendingCountFlow(): Flow<Int>

    @Query("SELECT * FROM pending_actions WHERE isDeadLetter = 1 ORDER BY actionId DESC")
    fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>>

    @Query("SELECT * FROM pending_actions WHERE isDeadLetter = 1 ORDER BY actionId DESC")
    suspend fun getAllDeadLetterActions(): List<PendingActionEntity>

    @Query("SELECT COUNT(*) FROM pending_actions WHERE isDeadLetter = 1")
    fun getDeadLetterCountFlow(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAction(action: PendingActionEntity): Long

    @Query("DELETE FROM pending_actions WHERE actionId = :actionId")
    suspend fun deleteActionById(actionId: Long)

    @Query("UPDATE pending_actions SET retryCount = retryCount + 1, lastError = :error WHERE actionId = :actionId")
    suspend fun updateRetry(actionId: Long, error: String?)

    @Query("UPDATE pending_actions SET transientRetryCount = :transientRetryCount, lastError = :error WHERE actionId = :actionId")
    suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?)

    @Query("UPDATE pending_actions SET lastError = :error WHERE actionId = :actionId")
    suspend fun updateLastError(actionId: Long, error: String?)

    @Query("UPDATE pending_actions SET payloadJson = :payloadJson WHERE actionId = :actionId")
    suspend fun updatePayloadJson(actionId: Long, payloadJson: String)

    @Query("UPDATE pending_actions SET isDeadLetter = 1, lastError = :error, deadLetterReason = :reason WHERE actionId = :actionId")
    suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?)

    @Query("UPDATE pending_actions SET isDeadLetter = 0, retryCount = 0, transientRetryCount = 0, lastError = NULL, deadLetterReason = NULL, createdAt = :resetCreatedAt WHERE actionId = :actionId")
    suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long)

    @Query("UPDATE pending_actions SET isDeadLetter = 0, retryCount = 0, transientRetryCount = 0, lastError = NULL, deadLetterReason = NULL, createdAt = :resetCreatedAt WHERE isDeadLetter = 1")
    suspend fun retryAllDeadLetters(resetCreatedAt: Long)

    @Query("DELETE FROM pending_actions WHERE isDeadLetter = 1")
    suspend fun clearAllDeadLetters()

    @Query("SELECT * FROM pending_actions WHERE entityType = :entityType AND isDeadLetter = 0")
    suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity>

    @Query("SELECT localEntityId FROM pending_actions WHERE entityType = 'TODO' AND isDeadLetter = 1")
    suspend fun getDeadLetterTodoIds(): List<String>

    @Query("SELECT DISTINCT localEntityId FROM pending_actions WHERE entityType = 'TODO'")
    suspend fun getAllReferencedTodoIds(): List<String>

    @Query("SELECT DISTINCT localEntityId FROM pending_actions WHERE entityType = 'MEMO' AND actionType = 'DELETE' AND isDeadLetter = 0")
    suspend fun getReferencedDeleteMemoIds(): List<String>

    @Query("UPDATE pending_actions SET localEntityId = :newId WHERE entityType = 'TODO' AND localEntityId = :oldId")
    suspend fun remapTodoEntityId(oldId: String, newId: String)

    @Query("UPDATE pending_actions SET localEntityId = :newId WHERE entityType = 'MEMO' AND localEntityId = :oldId")
    suspend fun remapMemoEntityId(oldId: String, newId: String)
}
