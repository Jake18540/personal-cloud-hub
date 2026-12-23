package online.liukoushuiblog.hub.ui.assistant

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography

/**
 * AI 助手消息 Markdown 渲染（《AI 助手消息渲染规划》方案一）：
 * - 助手消息统一走 mikepenz Markdown 渲染，用户消息保持普通文本气泡；
 * - 颜色与字号全部取 MaterialTheme 设计令牌，双主题自动适配；
 * - GFM 表格以横向滚动容器包裹，超宽表格不撑破气泡。
 */
@Composable
internal fun AssistantMarkdownMessage(
    content: String,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val colors = markdownColor(
        text = scheme.onSurface,
        codeText = scheme.onSurface,
        inlineCodeText = scheme.onSurface,
        linkText = scheme.primary,
        codeBackground = scheme.surfaceVariant,
        inlineCodeBackground = scheme.surfaceVariant,
        dividerColor = scheme.outlineVariant
    )
    val typography = markdownTypography(
        h1 = MaterialTheme.typography.titleLarge,
        h2 = MaterialTheme.typography.titleMedium,
        h3 = MaterialTheme.typography.titleSmall,
        text = MaterialTheme.typography.bodyMedium,
        code = MaterialTheme.typography.bodySmall,
        inlineCode = MaterialTheme.typography.bodyMedium,
        quote = MaterialTheme.typography.bodyMedium,
        paragraph = MaterialTheme.typography.bodyMedium,
        ordered = MaterialTheme.typography.bodyMedium,
        bullet = MaterialTheme.typography.bodyMedium,
        list = MaterialTheme.typography.bodyMedium,
        link = MaterialTheme.typography.bodyMedium
    )
    val components = markdownComponents(
        table = { model ->
            Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                MarkdownTable(
                    content = model.content,
                    node = model.node,
                    style = model.typography.text
                )
            }
        }
    )
    Markdown(
        content = AssistantMarkdownPolicy.normalizeForDisplay(content),
        colors = colors,
        typography = typography,
        components = components,
        modifier = modifier
    )
}

/**
 * 流式输出未闭合标记时先按原文展示，闭合后再交给 Markdown 渲染，避免渲染器闪烁。
 * 当前 KoogAgentOrchestrator 为整段返回；该策略同时作为后续 SSE 增量输出的稳定器。
 */
object AssistantMarkdownPolicy {
    fun normalizeForDisplay(raw: String): String =
        raw.replace("\r\n", "\n").replace("\r", "\n").trimEnd()

    fun hasUnclosedCodeFence(raw: String): Boolean {
        var fenceCount = 0
        raw.lineSequence().forEach { line ->
            if (line.trimStart().startsWith("```")) fenceCount++
        }
        return fenceCount % 2 != 0
    }

    fun shouldRenderMarkdown(raw: String, streaming: Boolean = false): Boolean {
        if (!streaming) return true
        return !hasUnclosedCodeFence(raw)
    }
}
