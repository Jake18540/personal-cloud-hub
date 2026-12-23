package online.liukoushuiblog.hub.core.database

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import android.content.Context

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    fun provideTodoDao(@ApplicationContext context: Context): TodoDao {
        return dynamicDao(context) { it.todoDao() }
    }

    @Provides
    fun provideBlogPostDao(@ApplicationContext context: Context): BlogPostDao {
        return dynamicDao(context) { it.blogPostDao() }
    }

    @Provides
    fun provideMemoDao(@ApplicationContext context: Context): MemoDao {
        return dynamicDao(context) { it.memoDao() }
    }

    @Provides
    fun providePendingActionDao(@ApplicationContext context: Context): PendingActionDao {
        return dynamicDao(context) { it.pendingActionDao() }
    }

    @Provides
    fun provideAiSessionDao(@ApplicationContext context: Context): AiSessionDao {
        return dynamicDao(context) { it.aiSessionDao() }
    }

    @Provides
    fun provideAiMessageDao(@ApplicationContext context: Context): AiMessageDao {
        return dynamicDao(context) { it.aiMessageDao() }
    }

    @Provides
    fun provideAuditLogDao(@ApplicationContext context: Context): AuditLogDao {
        return dynamicDao(context) { it.auditLogDao() }
    }

    @Provides
    fun provideMemoryEntryDao(@ApplicationContext context: Context): MemoryEntryDao {
        return dynamicDao(context) { it.memoryEntryDao() }
    }

    @Provides
    fun provideRagIndexDao(@ApplicationContext context: Context): RagIndexDao {
        return dynamicDao(context) { it.ragIndexDao() }
    }

    @Provides
    fun provideCourseDao(@ApplicationContext context: Context): CourseDao {
        return dynamicDao(context) { it.courseDao() }
    }

    @Provides
    fun provideHubNotificationDao(@ApplicationContext context: Context): HubNotificationDao {
        return dynamicDao(context) { it.hubNotificationDao() }
    }
}
