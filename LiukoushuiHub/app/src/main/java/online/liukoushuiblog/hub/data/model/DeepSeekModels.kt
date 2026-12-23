package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DeepSeekChatMessage(
    val role: String,
    val content: String
)

@Serializable
data class DeepSeekResponseFormat(
    val type: String = "json_object"
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DeepSeekChatRequest(
    val model: String = "deepseek-flash",
    val messages: List<DeepSeekChatMessage>,
    @SerialName("response_format")
    val responseFormat: DeepSeekResponseFormat? = DeepSeekResponseFormat("json_object"),
    val temperature: Double = 0.2,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("reasoning_effort")
    val reasoningEffort: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val stream: Boolean? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("max_tokens")
    val maxTokens: Int? = null
)

@Serializable
data class DeepSeekChatChoiceMessage(
    val role: String = "",
    val content: String = "",
    @SerialName("reasoning_content")
    val reasoningContent: String? = null
)

@Serializable
data class DeepSeekChatChoice(
    val index: Int = 0,
    val message: DeepSeekChatChoiceMessage,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class DeepSeekChatResponse(
    val id: String = "",
    val model: String = "",
    val choices: List<DeepSeekChatChoice> = emptyList()
)

/**
 * 结构化 AI Vikunja分析提取结果
 */
@Serializable
data class AiTodoExtractionResult(
    val title: String = "",
    val description: String = "",
    val priority: Int = 0,
    val dueDate: String? = null
)

/**
 * AI 自然语言快建 / 任务拆解单条结构化Vikunja
 */
@Serializable
data class AiParsedTodoItem(
    val title: String = "",
    val description: String = "",
    val priority: Int = 0,
    val dueDate: String? = null,
    val isUrgent: Boolean = false,
    val repeatAfter: Long = 0L,
    val repeatMode: Int = 0,
    val tags: List<String> = emptyList(),
    val subtasks: List<String> = emptyList()
)

@Serializable
data class AiQuickTodoBatchResult(
    val tasks: List<AiParsedTodoItem> = emptyList(),
    val items: List<CompactTodoItem> = emptyList()
)

/**
 * 极简短键名 LLM 输出模型，压缩输出 Token（约减少 40%~45% 推理耗时）
 */
@Serializable
data class CompactTodoItem(
    val t: String = "",
    val desc: String = "",
    val d: String? = null,
    val p: Int = 0,
    val g: List<String> = emptyList(),
    val s: List<String> = emptyList(),
    val u: Boolean = false,
    val ra: Long = 0L,
    val rm: Int = 0
) {
    /**
     * 适配器：将极简短键还原映射为标准 [AiParsedTodoItem]
     */
    fun toParsedTodoItem(): AiParsedTodoItem {
        val cleanTags = g.map { it.trim().removePrefix("#") }.filter { it.isNotBlank() }.distinct()
        val cleanSubtasks = s.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val mergedDescription = buildString {
            val base = desc.trim()
            if (base.isNotBlank()) append(base)
            if (cleanSubtasks.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append(cleanSubtasks.joinToString("\n") { "- [ ] $it" })
            }
            if (cleanTags.isNotEmpty()) {
                val missingTags = cleanTags.filter { !toString().contains("#$it") }
                if (missingTags.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append(missingTags.joinToString(" ") { "#$it" })
                }
            }
        }
        return AiParsedTodoItem(
            title = t.trim(),
            description = mergedDescription,
            priority = p.coerceIn(0, 3),
            dueDate = d,
            isUrgent = u,
            repeatAfter = ra.coerceAtLeast(0L),
            repeatMode = rm.coerceIn(0, 2),
            tags = cleanTags,
            subtasks = cleanSubtasks
        )
    }
}

@Serializable
data class CompactTodoBatchResult(
    val items: List<CompactTodoItem> = emptyList()
)

@Serializable
data class OpenAiSseDelta(
    val content: String? = null
)

@Serializable
data class OpenAiSseChoice(
    val delta: OpenAiSseDelta? = null
)

@Serializable
data class OpenAiSseChunk(
    val choices: List<OpenAiSseChoice> = emptyList()
)

/**
 * AI 碎片日记整理生成的VanBlog草稿结构
 */
@Serializable
data class AiBlogDraft(
    val title: String = "",
    val slug: String = "",
    val excerpt: String = "",
    val markdownContent: String = ""
)
