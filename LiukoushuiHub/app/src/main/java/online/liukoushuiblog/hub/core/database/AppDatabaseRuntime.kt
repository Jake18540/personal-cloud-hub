package online.liukoushuiblog.hub.core.database

import android.content.Context
import androidx.room.Room
import online.liukoushuiblog.hub.core.security.HubAccountScope
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * A3 换号不重启：AppDatabase 不再由 Hilt @Singleton 永久绑定首个账号库。
 * 这里持有“当前账号”的 AppDatabase，可 close 旧库并按 HubAccountScope.databaseNameFor(account)
 * 重建新库；各 DAO 通过 [dynamicDao] 代理每次调用取当前库的 DAO，不会握着旧库句柄。
 */
object AppDatabaseRuntime {
    @Volatile
    private var database: AppDatabase? = null

    fun current(context: Context): AppDatabase {
        database?.let { return it }
        synchronized(this) {
            database?.let { return it }
            return build(context).also { database = it }
        }
    }

    /** 切换账号后：关闭旧 Room、按新账号库名重建、刷新 opened 标记。 */
    fun switchTo(context: Context, account: String) {
        synchronized(this) {
            val old = database
            database = null
            runCatching { old?.close() }
            HubAccountScope.markDatabaseOpened()
            database = build(context, account)
        }
    }

    /** 刷新当前（已确认）账号的库，不重建（例如只刷新 DAO 引用场景）。 */
    fun currentFor(context: Context, account: String): AppDatabase {
        synchronized(this) {
            val old = database
            database = null
            runCatching { old?.close() }
            HubAccountScope.markDatabaseOpened()
            return build(context, account).also { database = it }
        }
    }

    private fun build(context: Context, account: String? = null): AppDatabase {
        val name = if (account == null) HubAccountScope.databaseName() else HubAccountScope.databaseNameFor(account)
        HubAccountScope.markDatabaseOpened()
        return Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
            .addMigrations(
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12
            )
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()
    }
}

/**
 * 动态 DAO 代理：invoke 时重新解析 AppDatabaseRuntime.current(context).xxxDao()。
 *
 * 注意：R8 Release 会把「单实现接口」去虚化并插入 `check-cast TodoDao_Impl`，而本代理只实现
 * DAO 接口 → 会 ClassCastException。proguard-rules.pro 已用
 * `-keep interface ...core.database.*Dao { *; }` 禁止该优化（v1.6.12 登录闪退修复）。
 */
@Suppress("UNCHECKED_CAST")
fun <T> dynamicDao(context: Context, block: (AppDatabase) -> T): T {
    val clazz = block(AppDatabaseRuntime.current(context))!!::class.java.interfaces.firstOrNull()
        ?: throw IllegalStateException("DAO must be an interface")
    return Proxy.newProxyInstance(clazz.classLoader, arrayOf(clazz)) { _, method, args ->
        try {
            method.invoke(block(AppDatabaseRuntime.current(context)), *(args ?: emptyArray()))
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    } as T
}
