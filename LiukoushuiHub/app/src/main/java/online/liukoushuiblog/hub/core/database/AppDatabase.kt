package online.liukoushuiblog.hub.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TodoEntity::class,
        BlogPostEntity::class,
        MemoEntity::class,
        PendingActionEntity::class,
        AiSessionEntity::class,
        AiMessageEntity::class,
        AuditLogEntity::class,
        MemoryEntryEntity::class,
        RagIndexEntity::class,
        CourseEntity::class,
        HubNotificationEntity::class
    ],
    version = 12,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun todoDao(): TodoDao
    abstract fun blogPostDao(): BlogPostDao
    abstract fun memoDao(): MemoDao
    abstract fun pendingActionDao(): PendingActionDao
    abstract fun aiSessionDao(): AiSessionDao
    abstract fun aiMessageDao(): AiMessageDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun memoryEntryDao(): MemoryEntryDao
    abstract fun ragIndexDao(): RagIndexDao
    abstract fun courseDao(): CourseDao
    abstract fun hubNotificationDao(): HubNotificationDao

    companion object {
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memos ADD COLUMN creator TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE memos ADD COLUMN creatorName TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS pending_actions (
                        actionId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        entityType TEXT NOT NULL,
                        actionType TEXT NOT NULL,
                        localEntityId TEXT NOT NULL,
                        payloadJson TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        retryCount INTEGER NOT NULL,
                        lastError TEXT DEFAULT NULL
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE todos ADD COLUMN isUrgent INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending_actions ADD COLUMN isDeadLetter INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 统一归一化重建 pending_actions 表结构，确保 isDeadLetter 包含 DEFAULT 0，满足 Room 严格 schema 校验
                // 先清理可能存在的孤立临时表，确保干净重建
                db.execSQL("DROP TABLE IF EXISTS `pending_actions_new`")
                db.execSQL(
                    """
                    CREATE TABLE `pending_actions_new` (
                        `actionId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `actionType` TEXT NOT NULL,
                        `localEntityId` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `isDeadLetter` INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `pending_actions_new` (`actionId`, `entityType`, `actionType`, `localEntityId`, `payloadJson`, `createdAt`, `retryCount`, `lastError`, `isDeadLetter`)
                    SELECT `actionId`, `entityType`, `actionType`, `localEntityId`, `payloadJson`, `createdAt`, `retryCount`, `lastError`, `isDeadLetter`
                    FROM `pending_actions`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `pending_actions`")
                db.execSQL("ALTER TABLE `pending_actions_new` RENAME TO `pending_actions`")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pending_actions` ADD COLUMN `transientRetryCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pending_actions` ADD COLUMN `deadLetterReason` TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `todos` ADD COLUMN `repeatAfter` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `todos` ADD COLUMN `repeatMode` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ai_sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `model_group` TEXT NOT NULL DEFAULT 'FAST', PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `ai_messages` (`id` TEXT NOT NULL, `session_id` TEXT NOT NULL, `role` TEXT NOT NULL, `content` TEXT NOT NULL, `tool_name` TEXT, `tool_state` TEXT, `pending_action_card_json` TEXT, `client_sync_key` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`session_id`) REFERENCES `ai_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_messages_session_id` ON `ai_messages` (`session_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_ai_messages_client_sync_key` ON `ai_messages` (`client_sync_key`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `audit_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tool_name` TEXT NOT NULL, `params_summary` TEXT NOT NULL, `risk_level` TEXT NOT NULL, `confirm_method` TEXT NOT NULL, `entity_type` TEXT, `entity_id` TEXT, `undo_payload_json` TEXT, `reversible` INTEGER NOT NULL DEFAULT 0, `undone_at` INTEGER, `created_at` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `memory_entries` (`id` TEXT NOT NULL, `content` TEXT NOT NULL, `source_session_id` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `rag_index` (`id` TEXT NOT NULL, `source_type` TEXT NOT NULL, `source_id` TEXT NOT NULL, `title` TEXT NOT NULL DEFAULT '', `chunk_text` TEXT NOT NULL, `embedding_blob` BLOB, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_rag_index_source_type_source_id` ON `rag_index` (`source_type`, `source_id`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `courses` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `teacher` TEXT NOT NULL, `room` TEXT NOT NULL, `weekday` INTEGER NOT NULL, `start_time` TEXT NOT NULL, `end_time` TEXT NOT NULL, `start_week` INTEGER NOT NULL DEFAULT 1, `end_week` INTEGER NOT NULL DEFAULT 20, `parity` TEXT NOT NULL DEFAULT 'ALL', `kind` TEXT NOT NULL DEFAULT 'COURSE', `exam_date` TEXT, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `notifications` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` TEXT NOT NULL, `title` TEXT NOT NULL, `body` TEXT NOT NULL, `target_route` TEXT NOT NULL, `read_at` INTEGER, `created_at` INTEGER NOT NULL)")
            }
        }
    }
}
