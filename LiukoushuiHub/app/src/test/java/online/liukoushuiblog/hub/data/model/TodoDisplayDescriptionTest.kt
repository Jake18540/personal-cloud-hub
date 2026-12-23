package online.liukoushuiblog.hub.data.model

import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.displayDescription
import online.liukoushuiblog.hub.core.database.toDomain
import org.junit.Assert.assertEquals
import org.junit.Test

class TodoDisplayDescriptionTest {

    @Test
    fun `stripSyncTag returns empty string when description only contains sync tag`() {
        val raw = "<!--sync:c45a9110-5b12-43ef-8a01-1234567890ab-->"
        assertEquals("", stripSyncTag(raw))
    }

    @Test
    fun `TodoItem displayDescription strips trailing sync tag and preserves user text`() {
        val raw = "重点复习第三章电气原理\n<!--sync:74622ad9-c19f-4123-b123-abcdef012345-->"
        val item = TodoItem(
            id = 42L,
            title = "高电压考试",
            description = raw
        )

        assertEquals("重点复习第三章电气原理", item.displayDescription)
        // 数据层原始 description 必须保持原样以保障编辑 B4 对账不丢失
        assertEquals(raw, item.description)
    }

    @Test
    fun `TodoItem displayDescription handles multiline text and whitespace cleanly`() {
        val raw = "第一行要求\n第二行补充说明  \n<!--sync:task_sync-key_01-->  "
        val item = TodoItem(
            id = 43L,
            title = "自控章节",
            description = raw
        )

        assertEquals("第一行要求\n第二行补充说明", item.displayDescription)
    }

    @Test
    fun `TodoItem displayDescription leaves normal text untouched`() {
        val raw = "📅 2026年11月07日 星期六 · 提交三次实验报告"
        val item = TodoItem(
            id = 44L,
            title = "提交电器实验报告",
            description = raw
        )

        assertEquals(raw, item.displayDescription)
    }

    @Test
    fun `TodoEntity displayDescription strips sync tag while toDomain preserves raw description`() {
        val raw = "<!--sync:8267ae25-602f-4abc-9def-001122334455-->"
        val entity = TodoEntity(
            id = 45L,
            title = "形策章节检测题",
            description = raw,
            done = false,
            priority = 2,
            dueDate = null,
            hexColor = "",
            created = null
        )

        assertEquals("", entity.displayDescription)
        assertEquals(raw, entity.toDomain().description)
        assertEquals("", entity.toDomain().displayDescription)
    }

    @Test
    fun `stripSyncTag preserves intentional leading indentation while stripping tag line`() {
        val raw = "    indented line\n      nested line\n<!--sync:abc-123-->"
        assertEquals("    indented line\n      nested line", stripSyncTag(raw))

        val untagged = "  leading space preserved"
        assertEquals(untagged, stripSyncTag(untagged))
    }

    @Test
    fun `preserveOrAppendSyncTag retains hidden sync tag on edit without duplicating`() {
        val existing = "旧正文\n<!--sync:memo-sync-001-->"
        assertEquals(
            "编辑后的正文\n<!--sync:memo-sync-001-->",
            preserveOrAppendSyncTag("编辑后的正文", existing)
        )
        assertEquals(
            "<!--sync:memo-sync-001-->",
            preserveOrAppendSyncTag("   ", existing)
        )
        assertEquals(
            "已含标记\n<!--sync:memo-sync-001-->",
            preserveOrAppendSyncTag("已含标记\n<!--sync:memo-sync-001-->", existing)
        )
    }

    @Test
    fun `MemoDto displayContent strips sync tag while preserving raw content`() {
        val raw = "今天完成了重要功能\n<!--sync:memo-uuid-999-->"
        val memo = MemoDto(name = "memos/123", content = raw)
        assertEquals("今天完成了重要功能", memo.displayContent)
        assertEquals(raw, memo.content)
    }

    @Test
    fun `VikunjaTaskDto priority 3 without explicit urgent marker does not infer isUrgent (N1)`() {
        val dto = VikunjaTaskDto(
            id = 200L,
            title = "网页端高优待办",
            description = "普通描述",
            priority = 3
        )
        val domain = dto.toDomain()
        org.junit.Assert.assertFalse("priority>=3 不应再启发式推断为强提醒", domain.isUrgent)
        assertEquals(3, domain.priority)

        val publicDto = PublicTodoItem(
            id = "200",
            title = "网页端高优待办",
            description = "普通描述",
            priority = "3"
        )
        org.junit.Assert.assertFalse(publicDto.toDomain().isUrgent)
    }

    @Test
    fun `TodoItem isUrgent writes hidden control tag and strips it cleanly in displayDescription (N1)`() {
        val urgentItem = TodoItem(
            id = 201L,
            title = "交电费",
            description = "今天截止\n<!--sync:u-sync-1-->",
            priority = 0,
            isUrgent = true
        )
        val outgoing = urgentItem.toVikunjaDto()
        org.junit.Assert.assertTrue(hasUrgentMarker(outgoing.description))
        val reParsed = outgoing.toDomain()
        org.junit.Assert.assertTrue(reParsed.isUrgent)
        assertEquals("今天截止", reParsed.displayDescription)

        // 用户关闭强提醒后再次提交，应剥离强提醒控制标记
        val downgraded = reParsed.copy(isUrgent = false).toVikunjaDto()
        org.junit.Assert.assertFalse(hasUrgentMarker(downgraded.description))
        org.junit.Assert.assertFalse(downgraded.toDomain().isUrgent)
        assertEquals("<!--sync:u-sync-1-->", extractSyncTag(downgraded.description))
    }
}
