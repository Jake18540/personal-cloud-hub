package online.liukoushuiblog.hub.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TodoDao {

    @Query("SELECT * FROM todos ORDER BY done ASC, priority DESC, CASE WHEN dueDate IS NOT NULL AND dueDate != '' THEN 0 ELSE 1 END ASC, dueDate ASC, id DESC")
    fun getAllTodosFlow(): Flow<List<TodoEntity>>

    @Query("SELECT * FROM todos ORDER BY done ASC, priority DESC, CASE WHEN dueDate IS NOT NULL AND dueDate != '' THEN 0 ELSE 1 END ASC, dueDate ASC, id DESC")
    suspend fun getAllTodos(): List<TodoEntity>

    @Query("SELECT * FROM todos WHERE done = 0 ORDER BY priority DESC, CASE WHEN dueDate IS NOT NULL AND dueDate != '' THEN 0 ELSE 1 END ASC, dueDate ASC, id DESC LIMIT 10")
    suspend fun getActiveTodos(): List<TodoEntity>

    @Query("SELECT COUNT(*) FROM todos")
    suspend fun countAllTodos(): Int

    @Query("SELECT COUNT(*) FROM todos WHERE done = 0")
    suspend fun countActiveTodos(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(todos: List<TodoEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(todo: TodoEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingAction(action: PendingActionEntity): Long

    @Query("DELETE FROM pending_actions WHERE actionId = :actionId")
    suspend fun deletePendingActionById(actionId: Long)

    @Query("UPDATE pending_actions SET localEntityId = :newId WHERE entityType = 'TODO' AND localEntityId = :oldId")
    suspend fun remapTodoPendingActions(oldId: String, newId: String)

    @Transaction
    suspend fun insertTodoWithPendingAction(todo: TodoEntity, action: PendingActionEntity): Long {
        insert(todo)
        return insertPendingAction(action)
    }

    @Transaction
    suspend fun promoteTempTodoToSynced(tempId: Long, syncedTodo: TodoEntity, createActionId: Long) {
        deleteById(tempId)
        insert(syncedTodo)
        deletePendingActionById(createActionId)
        remapTodoPendingActions(tempId.toString(), syncedTodo.id.toString())
    }

    @Query("SELECT * FROM todos WHERE id = :id LIMIT 1")
    suspend fun getTodoById(id: Long): TodoEntity?

    @Query("DELETE FROM todos WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM todos WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Transaction
    suspend fun deleteTodosBatchTransactional(ids: List<Long>, pendingDeletes: List<PendingActionEntity>) {
        if (ids.isNotEmpty()) {
            deleteByIds(ids)
        }
        pendingDeletes.forEach { action ->
            insertPendingAction(action)
        }
    }

    @Query("SELECT * FROM todos WHERE title LIKE '%' || :query || '%' ESCAPE '\\' OR description LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY done ASC, priority DESC, id DESC")
    suspend fun searchTodos(query: String): List<TodoEntity>

    @Query("DELETE FROM todos")
    suspend fun clearAll()
}
