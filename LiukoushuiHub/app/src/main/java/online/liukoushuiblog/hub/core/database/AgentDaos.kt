package online.liukoushuiblog.hub.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AiSessionDao {
    @Query("SELECT * FROM ai_sessions ORDER BY updated_at DESC")
    fun getAllSessionsFlow(): Flow<List<AiSessionEntity>>

    @Query("SELECT * FROM ai_sessions ORDER BY updated_at DESC")
    suspend fun getAllSessions(): List<AiSessionEntity>

    @Query("SELECT * FROM ai_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AiSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: AiSessionEntity)

    @Query("UPDATE ai_sessions SET title = :title, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAt: Long)

    @Query("DELETE FROM ai_sessions WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface AiMessageDao {
    @Query("SELECT * FROM ai_messages WHERE session_id = :sessionId ORDER BY created_at ASC")
    fun getMessagesForSessionFlow(sessionId: String): Flow<List<AiMessageEntity>>

    @Query("SELECT * FROM ai_messages WHERE session_id = :sessionId ORDER BY created_at ASC")
    suspend fun getMessagesForSession(sessionId: String): List<AiMessageEntity>

    @Query("SELECT * FROM ai_messages WHERE id = :messageId LIMIT 1")
    suspend fun getById(messageId: String): AiMessageEntity?

    @Query("SELECT * FROM ai_messages WHERE client_sync_key = :clientSyncKey LIMIT 1")
    suspend fun getByClientSyncKey(clientSyncKey: String): AiMessageEntity?

    @Query("SELECT * FROM ai_messages WHERE tool_state = 'EXECUTING'")
    suspend fun getExecutingMessages(): List<AiMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: AiMessageEntity)

    @Query(
        "UPDATE ai_messages SET tool_state = :newState, pending_action_card_json = :newCardJson " +
            "WHERE id = :messageId AND (tool_state IS NULL OR tool_state IN (:allowedStates))"
    )
    suspend fun compareAndSetActionCard(
        messageId: String,
        allowedStates: List<String>,
        newState: String,
        newCardJson: String
    ): Int

    @Query("DELETE FROM ai_messages WHERE session_id = :sessionId")
    suspend fun deleteForSession(sessionId: String)
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_log ORDER BY created_at DESC LIMIT :limit OFFSET :offset")
    fun getLogsFlow(limit: Int = 100, offset: Int = 0): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_log ORDER BY created_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getLogs(limit: Int = 100, offset: Int = 0): List<AuditLogEntity>

    @Query("SELECT * FROM audit_log WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): AuditLogEntity?

    @Insert
    suspend fun insert(entry: AuditLogEntity): Long

    @Query("UPDATE audit_log SET undone_at = :undoneAt WHERE id = :id AND undone_at IS NULL")
    suspend fun markUndone(id: Long, undoneAt: Long): Int
}

@Dao
interface MemoryEntryDao {
    @Query("SELECT * FROM memory_entries ORDER BY updated_at DESC")
    fun getAllFlow(): Flow<List<MemoryEntryEntity>>

    @Query("SELECT * FROM memory_entries ORDER BY updated_at DESC")
    suspend fun getAll(): List<MemoryEntryEntity>

    @Query("SELECT * FROM memory_entries WHERE content LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY updated_at DESC")
    suspend fun search(query: String): List<MemoryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: MemoryEntryEntity)

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface RagIndexDao {
    @Query("SELECT * FROM rag_index WHERE source_type = :sourceType ORDER BY updated_at DESC")
    suspend fun getBySourceType(sourceType: String): List<RagIndexEntity>

    @Query("SELECT * FROM rag_index ORDER BY updated_at DESC LIMIT :limit")
    suspend fun getAll(limit: Int = 500): List<RagIndexEntity>

    @Query("SELECT * FROM rag_index WHERE chunk_text LIKE '%' || :query || '%' ESCAPE '\\' OR title LIKE '%' || :query || '%' ESCAPE '\\' LIMIT :limit")
    suspend fun searchKeyword(query: String, limit: Int = 20): List<RagIndexEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chunks: List<RagIndexEntity>)

    @Query("DELETE FROM rag_index WHERE source_type = :sourceType AND source_id = :sourceId")
    suspend fun deleteBySource(sourceType: String, sourceId: String)
}

@Dao
interface CourseDao {
    @Query("SELECT * FROM courses ORDER BY kind ASC, weekday ASC, start_time ASC")
    fun getAllFlow(): Flow<List<CourseEntity>>

    @Query("SELECT * FROM courses ORDER BY kind ASC, weekday ASC, start_time ASC")
    suspend fun getAll(): List<CourseEntity>

    @Query("SELECT * FROM courses WHERE kind = 'COURSE' AND weekday = :weekday ORDER BY start_time ASC")
    suspend fun getCoursesByWeekday(weekday: Int): List<CourseEntity>

    @Query("SELECT * FROM courses WHERE kind = 'EXAM' ORDER BY exam_date ASC, start_time ASC")
    suspend fun getExams(): List<CourseEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CourseEntity>)

    @Query("DELETE FROM courses WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM courses")
    suspend fun clearAll()
}

@Dao
interface HubNotificationDao {
    @Query("SELECT * FROM notifications ORDER BY created_at DESC LIMIT :limit")
    fun getRecentFlow(limit: Int = 100): Flow<List<HubNotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE read_at IS NULL")
    fun getUnreadCountFlow(): Flow<Int>

    @Insert
    suspend fun insert(notification: HubNotificationEntity): Long

    @Query("UPDATE notifications SET read_at = :readAt WHERE id = :id")
    suspend fun markRead(id: Long, readAt: Long)

    @Query("UPDATE notifications SET read_at = :readAt WHERE read_at IS NULL")
    suspend fun markAllRead(readAt: Long)
}
