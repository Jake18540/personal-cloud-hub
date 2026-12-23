package online.liukoushuiblog.hub.core.security

import android.content.Context
import java.security.MessageDigest

/**
 * 2.5.2 多账号数据隔离：Room 数据库按账号分库（liukoushui_hub_<safe>_<hash12>.db）。
 * 仅精确匹配主账号 "LiuKoushui"（区分大小写）时沿用历史文件名 liukoushui_hub.db；
 * 其余任何账号及大小写/符号变体均使用独立哈希库文件，彻底杜绝跨账号混库。
 */
object HubAccountScope {
    const val MAIN_ACCOUNT = "LiuKoushui"
    private const val PREFS = "hub_account_scope"
    private const val KEY = "current_account"
    @Volatile private var current: String = MAIN_ACCOUNT
    @Volatile private var openedAccount: String? = null

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        current = normalizeAccountId(prefs.getString(KEY, MAIN_ACCOUNT) ?: MAIN_ACCOUNT)
    }

    fun currentAccount(): String = current

    fun isMainAccount(accountId: String = current): Boolean = normalizeAccountId(accountId) == MAIN_ACCOUNT

    /** 返回 true 表示当前已打开的 Room 库属于别的账号（区分大小写），需要冷重启进程以切换库文件。 */
    fun switchTo(context: Context, username: String): Boolean {
        val clean = normalizeAccountId(username)
        val needsRestart = openedAccount != null && openedAccount != clean
        current = clean
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, clean).commit()
        return needsRestart
    }

    fun markDatabaseOpened() {
        openedAccount = current
    }

    fun wasDatabaseOpenedForOtherAccount(): Boolean =
        openedAccount != null && openedAccount != current

    fun databaseName(): String = databaseNameFor(current)

    fun databaseNameFor(accountId: String): String {
        val clean = normalizeAccountId(accountId)
        if (clean == MAIN_ACCOUNT) return "liukoushui_hub.db"
        val prefix = sanitize(clean).lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(clean.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(12)
        return "liukoushui_hub_${prefix}_${digest}.db"
    }

    fun normalizeAccountId(raw: String): String =
        raw.trim().ifBlank { MAIN_ACCOUNT }.take(64)

    fun sanitize(raw: String): String =
        raw.trim().ifBlank { MAIN_ACCOUNT }.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(32).ifBlank { MAIN_ACCOUNT }
}
