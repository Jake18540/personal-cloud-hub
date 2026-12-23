package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import online.liukoushuiblog.hub.core.util.DateTimeUtils

/**
 * 1. OpenResty Lua 0.02s 极速接口响应包 (与线上 MySQL Lua 真实返回严格对齐)
 * 线上实测样例: {"tasks":[{"due_date":null,"hex_color":"","priority":"0","id":"8","created":"2026-10-13 14:55","description":"","title":"电分作业，1018提交"}]}
 */
@Serializable
data class PublicTodosResponse(
    val tasks: List<PublicTodoItem> = emptyList()
)

@Serializable
data class PublicTodoItem(
    val id: String,
    val title: String,
    val description: String? = null,
    @SerialName("due_date") val dueDate: String? = null,
    val priority: String? = null,
    @SerialName("hex_color") val hexColor: String? = null,
    val created: String? = null
)

/**
 * 1.5 前端乐观解析运行态状态（仅内存展示使用，不写入 Room 数据库）
 */
enum class TodoParseStatus {
    NONE,
    PARSING,
    SYNCED,
    FALLBACK
}

/**
 * 2. 统一 App 内部业务领域Vikunja模型 (Domain Model)
 */
data class TodoItem(
    val id: Long,
    val title: String,
    val description: String = "",
    val done: Boolean = false,
    val priority: Int = 0,
    val dueDate: String? = null,
    val hexColor: String = "",
    val created: String? = null,
    val isUrgent: Boolean = false,
    val repeatAfter: Long = 0L,
    val repeatMode: Int = 0,
    val parseStatus: TodoParseStatus = TodoParseStatus.NONE
) {
    val isRecurring: Boolean
        get() = TodoRecurrenceUtils.isRecurring(repeatAfter, repeatMode)

    val recurrenceLabel: String
        get() = TodoRecurrenceUtils.formatLabel(repeatAfter, repeatMode)
}

internal val SYNC_TAG_REGEX = Regex("""<!--sync:[a-zA-Z0-9_-]+-->""")
private val SYNC_TAG_LINE_REGEX = Regex("""(?m)^[ \t]*<!--sync:[a-zA-Z0-9_-]+-->[ \t]*\r?\n?""")
internal const val URGENT_TAG = "<!--urgent:1-->"
private val URGENT_TAG_REGEX = Regex("""<!--urgent:[01]-->""")
private val URGENT_TAG_LINE_REGEX = Regex("""(?m)^[ \t]*<!--urgent:[01]-->[ \t]*\r?\n?""")
private val LEGACY_URGENT_MARKER_REGEX = Regex("""\[(?:🚨)?强提醒]""")

/**
 * 判断描述文本是否包含显式的强提醒标记（隐藏控制标记 `<!--urgent:1-->` 或兼容历史 `[强提醒]` 标记）。
 */
fun hasUrgentMarker(raw: String?): Boolean {
    if (raw.isNullOrEmpty()) return false
    return raw.contains(URGENT_TAG) || LEGACY_URGENT_MARKER_REGEX.containsMatchIn(raw)
}

/**
 * 根据 [isUrgent] 显式写入或移除强提醒控制标记，并保持原有 `<!--sync:...-->` 幂等标记位于末尾。
 */
fun syncUrgentMarker(raw: String, isUrgent: Boolean): String {
    val existingSyncTag = extractSyncTag(raw)
    val withoutTags = raw
        .replace(SYNC_TAG_LINE_REGEX, "")
        .replace(SYNC_TAG_REGEX, "")
    val base = if (isUrgent) {
        if (hasUrgentMarker(withoutTags)) {
            withoutTags.trimEnd()
        } else {
            val cleaned = withoutTags.trimEnd()
            if (cleaned.isBlank()) URGENT_TAG else "$cleaned\n$URGENT_TAG"
        }
    } else {
        if (URGENT_TAG_REGEX.containsMatchIn(withoutTags) || LEGACY_URGENT_MARKER_REGEX.containsMatchIn(withoutTags)) {
            withoutTags
                .replace(URGENT_TAG_LINE_REGEX, "")
                .replace(URGENT_TAG_REGEX, "")
                .replace(LEGACY_URGENT_MARKER_REGEX, "")
                .trimEnd()
        } else {
            withoutTags.trimEnd()
        }
    }
    return if (existingSyncTag != null) {
        if (base.isBlank()) existingSyncTag else "$base\n$existingSyncTag"
    } else if (isUrgent || URGENT_TAG_REGEX.containsMatchIn(raw) || LEGACY_URGENT_MARKER_REGEX.containsMatchIn(raw)) {
        base
    } else {
        raw
    }
}

/**
 * 提取文本中用于服务端幂等对账的隐藏同步标记（如 `<!--sync:<UUID>-->`）。
 */
fun extractSyncTag(raw: String?): String? =
    raw?.let { SYNC_TAG_REGEX.find(it)?.value }

/**
 * 在用户编辑或详情更新时保留原有隐藏同步标记，避免覆盖服务端幂等对账依据。
 */
fun preserveOrAppendSyncTag(newContent: String, existingContent: String?): String {
    val existingTag = extractSyncTag(existingContent) ?: return newContent
    if (SYNC_TAG_REGEX.containsMatchIn(newContent)) return newContent
    return if (newContent.isBlank()) existingTag else "$newContent\n$existingTag"
}

/**
 * 剥离尾部或独立成行的隐藏系统控制标记（`<!--sync:<UUID>-->`、`<!--urgent:1-->`），仅用于 UI 展示与通知/复制输出。
 * 保留正文原有的前导缩进，严禁用于数据持久化或回传链路，以免破坏编辑与重试时的去重对账保护。
 */
fun stripSyncTag(raw: String): String {
    if (!SYNC_TAG_REGEX.containsMatchIn(raw) && !URGENT_TAG_REGEX.containsMatchIn(raw)) return raw
    return raw
        .replace(SYNC_TAG_LINE_REGEX, "")
        .replace(SYNC_TAG_REGEX, "")
        .replace(URGENT_TAG_LINE_REGEX, "")
        .replace(URGENT_TAG_REGEX, "")
        .trimEnd()
}

val TodoItem.displayDescription: String
    get() = stripSyncTag(description)

fun PublicTodoItem.toDomain(): TodoItem = TodoItem(
    id = id.toLongOrNull() ?: 0L,
    title = title,
    description = description.orEmpty(),
    done = false,
    priority = priority?.toIntOrNull() ?: 0,
    dueDate = DateTimeUtils.normalizeIsoToUtc(dueDate) ?: dueDate,
    hexColor = hexColor.orEmpty(),
    created = created,
    isUrgent = hasUrgentMarker(description)
)

/**
 * Vikunja事项确定性排序规则（权威单一标准）：
 * 1. 未完成优先 (done = false 优先，done = true 沉底)
 * 2. 优先级从高到低 (priority DESC: 3高优 > 2中优 > 1低优 > 0普通)
 * 3. 有截止日期的排在前面，且按实际时间瞬时值升序排列 (dueDate epoch ASC)
 * 4. 最新创建的排在前面 (id DESC)
 */
fun List<TodoItem>.sortedForDisplay(): List<TodoItem> {
    return this.sortedWith(
        compareBy<TodoItem> { it.done }
            .thenByDescending { it.priority }
            .thenBy { if (it.dueDate.isNullOrBlank()) 1 else 0 }
            .thenBy { DateTimeUtils.parseIsoToEpochMillis(it.dueDate) ?: Long.MAX_VALUE }
            .thenBy { it.dueDate.orEmpty() }
            .thenByDescending { it.id }
    )
}
