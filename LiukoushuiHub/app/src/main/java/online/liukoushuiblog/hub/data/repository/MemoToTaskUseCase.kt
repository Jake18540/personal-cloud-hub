package online.liukoushuiblog.hub.data.repository

import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.model.TodoItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 便签转Vikunja草稿模型
 */
data class MemoToTaskDraft(
    val title: String,
    val description: String,
    val priority: Int = 0,
    val dueDate: String? = null,
    val tags: List<String> = emptyList(),
    val originMemoId: String,
    val isAiAnalyzed: Boolean = false,
    val aiReasoningOrSummary: String? = null,
    val aiErrorMessage: String? = null
)

/**
 * 负责解析便签内容、结构化映射并将其派生为 Vikunja任务
 * 支持 DeepSeek V4.1 Flash 智能语义分析与离线规则降级
 */
@Singleton
class MemoToTaskUseCase @Inject constructor(
    private val todoRepository: TodoRepository,
    private val deepSeekAiRepository: DeepSeekAiRepository
) {

    companion object {
        private val TASK_CHECKBOX_PREFIX_REGEX = Regex("^\\s*[-*+]\\s+\\[[ xX]?\\]\\s*")
        private val ATX_HEADING_PREFIX_REGEX = Regex("^\\s*#{1,6}\\s+")
        private val LIST_BULLET_PREFIX_REGEX = Regex("^\\s*[-*+]\\s+")

        /**
         * 有序清洗 Markdown 结构化前缀（任务框 -> ATX 标题 -> 无序列表项），
         * 仅在整段结构匹配时剥离，严禁吞掉 `#标签`、`[标签]` 左括号或负数 `-42`（问题 192）。
         */
        internal fun cleanHeadlineTitle(firstLine: String): String {
            var cleaned = firstLine.trim()
            cleaned = cleaned.replace(TASK_CHECKBOX_PREFIX_REGEX, "")
            cleaned = cleaned.replace(ATX_HEADING_PREFIX_REGEX, "")
            cleaned = cleaned.replace(LIST_BULLET_PREFIX_REGEX, "")
            return cleaned.trim()
        }
    }

    /**
     * 本地规则解析便签内容（基础降级策略）
     */
    fun parseDraft(memo: MemoDto): MemoToTaskDraft {
        val cleanContent = memo.displayContent
        val lines = cleanContent.trim().lines().filter { it.isNotBlank() }
        val firstLine = lines.firstOrNull() ?: "便签待办 #${memo.id}"

        // 清洗首行：剔除 markdown 标题符号、列表符号及任务框如 "## ", "- [ ]", "* " 等
        val cleanTitle = cleanHeadlineTitle(firstLine)
        val title = if (cleanTitle.length > 40) cleanTitle.take(40) + "..." else cleanTitle

        // 合并服务端 MemoDto.tags 与正文中的 #标签
        val tagRegex = Regex("#([\\p{L}\\p{N}_]+)")
        val contentTags = tagRegex.findAll(cleanContent).map { it.groupValues[1] }.toList()
        val tags = (memo.tags + contentTags).map { it.trim() }.filter { it.isNotBlank() }.distinct()

        val timeNow = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val metaFooter = "\n\n---\n> 来源便签: #${memo.id}\n> 转化时间: $timeNow"
        val description = cleanContent + metaFooter

        return MemoToTaskDraft(
            title = if (title.isBlank()) "便签待办 #${memo.id}" else title,
            description = description,
            priority = 0,
            dueDate = null,
            tags = tags,
            originMemoId = memo.id,
            isAiAnalyzed = false
        )
    }

    /**
     * 基于 AI 助手进行语义分析并生成Vikunja草稿
     * 若网络不可用或 API 异常，平滑降级为本地规则草稿并附带诊断原因
     */
    suspend fun parseDraftWithAi(memo: MemoDto): MemoToTaskDraft {
        val baseDraft = parseDraft(memo)
        val cleanContent = memo.displayContent
        val result = deepSeekAiRepository.analyzeMemoToTodo(cleanContent)

        return result.fold(
            onSuccess = { aiResult ->
                val aiTitle = aiResult.title.trim().ifBlank { baseDraft.title }
                val timeNow = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                val metaFooter = buildString {
                    append("\n\n---\n")
                    append("> 由 AI 助手分析提炼\n")
                    if (aiResult.description.isNotBlank()) {
                        append("> 核心要点: ${aiResult.description.trim()}\n")
                    }
                    append("> 来源便签: #${memo.id}\n")
                    append("> 转化时间: $timeNow")
                }
                val description = cleanContent + metaFooter
                val priority = aiResult.priority.coerceIn(0, 3)
                val dueDate = aiResult.dueDate?.trim()?.takeIf { it.isNotBlank() && it.lowercase() != "null" }

                baseDraft.copy(
                    title = aiTitle,
                    description = description,
                    priority = priority,
                    dueDate = dueDate,
                    isAiAnalyzed = true,
                    aiReasoningOrSummary = aiResult.description.takeIf { it.isNotBlank() },
                    aiErrorMessage = null
                )
            },
            onFailure = { error ->
                android.util.Log.e("MemoToTask", "AI analysis failed: ${error.message}", error)
                baseDraft.copy(
                    isAiAnalyzed = false,
                    aiErrorMessage = error.localizedMessage ?: "AI服务异常"
                )
            }
        )
    }

    /**
     * 执行创建 Vikunja任务
     */
    suspend fun execute(draft: MemoToTaskDraft): Result<TodoItem> {
        val rawDueDate = draft.dueDate?.trim()?.takeIf { it.isNotBlank() }
        val normalizedDueDate = if (rawDueDate != null) {
            DateTimeUtils.buildLocalDeadlineIso(rawDueDate)
                ?: return Result.failure(IllegalArgumentException("无法识别的截止时间格式: $rawDueDate"))
        } else {
            null
        }

        val missingTags = draft.tags
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotBlank() && !draft.description.contains("#$it") }
            .distinct()
        val finalDescription = if (missingTags.isNotEmpty()) {
            val tagLine = "> 标签: ${missingTags.joinToString(" ") { "#$it" }}"
            if (draft.description.isBlank()) tagLine else "${draft.description}\n$tagLine"
        } else {
            draft.description
        }

        return todoRepository.createTask(
            title = draft.title,
            description = finalDescription,
            priority = draft.priority,
            dueDate = normalizedDueDate
        )
    }
}
