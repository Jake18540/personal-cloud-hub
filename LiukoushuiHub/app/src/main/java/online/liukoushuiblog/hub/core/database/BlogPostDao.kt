package online.liukoushuiblog.hub.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface BlogPostDao {

    @Query("SELECT * FROM blog_posts ORDER BY cachedOrder ASC")
    fun getAllPostsFlow(): Flow<List<BlogPostEntity>>

    @Query("SELECT * FROM blog_posts ORDER BY cachedOrder ASC")
    suspend fun getAllPosts(): List<BlogPostEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(posts: List<BlogPostEntity>)

    @Query("SELECT * FROM blog_posts WHERE title LIKE '%' || :query || '%' ESCAPE '\\' OR excerpt LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY cachedOrder ASC")
    suspend fun searchPosts(query: String): List<BlogPostEntity>

    @Query("DELETE FROM blog_posts")
    suspend fun clearAll()

    @Transaction
    suspend fun replaceAll(posts: List<BlogPostEntity>) {
        clearAll()
        if (posts.isNotEmpty()) {
            insertAll(posts)
        }
    }
}
