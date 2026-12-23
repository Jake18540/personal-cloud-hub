package online.liukoushuiblog.hub.core.database

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoDao {
    @Query("SELECT * FROM memos ORDER BY pinned DESC, createTime DESC")
    fun getAllMemos(): Flow<List<MemoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemos(memos: List<MemoEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemo(memo: MemoEntity)

    @Query("DELETE FROM memos WHERE name = :name")
    suspend fun deleteByName(name: String)

    @Query("DELETE FROM memos WHERE name NOT LIKE 'memos/local_%'")
    suspend fun clearRemoteMemos()

    @Query("DELETE FROM memos WHERE name NOT LIKE 'memos/local_%' AND name NOT IN (:preservedNames)")
    suspend fun clearRemoteMemosExcept(preservedNames: List<String>)

    @Transaction
    suspend fun syncRemoteMemos(memos: List<MemoEntity>, preservedNames: List<String> = emptyList()) {
        if (preservedNames.isEmpty()) {
            clearRemoteMemos()
        } else {
            clearRemoteMemosExcept(preservedNames)
        }
        insertMemos(memos)
    }

    @Query("SELECT * FROM memos WHERE name LIKE 'memos/local_%'")
    suspend fun getLocalMemos(): List<MemoEntity>

    @Query("SELECT * FROM memos WHERE content LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY pinned DESC, createTime DESC")
    suspend fun searchMemos(query: String): List<MemoEntity>

    @Query("DELETE FROM memos")
    suspend fun clearAll()
}
