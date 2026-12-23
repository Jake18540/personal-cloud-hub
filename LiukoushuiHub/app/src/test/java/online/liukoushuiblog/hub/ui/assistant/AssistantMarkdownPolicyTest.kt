package online.liukoushuiblog.hub.ui.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMarkdownPolicyTest {

    @Test
    fun normalizeForDisplay_unifiesLineEndingsAndTrimsTail() {
        assertEquals("第一行\n第二行", AssistantMarkdownPolicy.normalizeForDisplay("第一行\r\n第二行\r\n"))
        assertEquals("| 列 | 值 |\n|---|---|\n| a | b |", AssistantMarkdownPolicy.normalizeForDisplay("| 列 | 值 |\r\n|---|---|\r\n| a | b |"))
    }

    @Test
    fun hasUnclosedCodeFence_detectsOpenFenceOnly() {
        assertTrue(AssistantMarkdownPolicy.hasUnclosedCodeFence("```kotlin\nval a = 1"))
        assertFalse(AssistantMarkdownPolicy.hasUnclosedCodeFence("```kotlin\nval a = 1\n```"))
        assertFalse(AssistantMarkdownPolicy.hasUnclosedCodeFence("普通文本 **加粗**"))
    }

    @Test
    fun shouldRenderMarkdown_streamingWaitForBalancedFence() {
        assertTrue(AssistantMarkdownPolicy.shouldRenderMarkdown("**完整** 内容"))
        assertFalse(AssistantMarkdownPolicy.shouldRenderMarkdown("```kotlin\nvar x = 1", streaming = true))
        assertTrue(AssistantMarkdownPolicy.shouldRenderMarkdown("```kotlin\nvar x = 1\n```", streaming = true))
    }
}
