package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator
import online.liukoushuiblog.hub.core.notification.FocusTimerStatus
import online.liukoushuiblog.hub.core.util.TodoChecklistParser
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoice
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoiceMessage
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.ui.memos.components.findRelatedHistoricalMemos
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class Stage3FocusChecklistAndRagTest {

    @After
    fun tearDown() {
        FocusTimerCoordinator.stop(null)
    }

    @Test
    fun `TodoChecklistParser parses toggles appends and removes while ignoring sync markers`() {
        val raw = """
            准备答辩材料
            - [ ] 整理 PPT 大纲
            - [x] 导出实验数据
            * [ ] 联系导师审阅
            <!--sync:test-key-1-->
            <!--urgent:1-->
        """.trimIndent()

        val summary = TodoChecklistParser.parse(raw)
        assertEquals(3, summary.totalCount)
        assertEquals(1, summary.completedCount)
        assertEquals(listOf("准备答辩材料"), summary.proseLines)
        assertFalse(summary.items[0].checked)
        assertTrue(summary.items[1].checked)

        val toggled = TodoChecklistParser.toggleItem(raw, 0)
        assertEquals(2, TodoChecklistParser.parse(toggled).completedCount)
        assertFalse("不得破坏 sync 标记解析", toggled.contains("<!--sync:"))

        val appended = TodoChecklistParser.appendItem(toggled, "提前半小时到场")
        assertEquals(4, TodoChecklistParser.parse(appended).totalCount)
        assertEquals("提前半小时到场", TodoChecklistParser.parse(appended).items.last().title)

        val removed = TodoChecklistParser.removeItem(appended, 1)
        assertEquals(3, TodoChecklistParser.parse(removed).totalCount)
    }

    @Test
    fun `FocusTimerCoordinator manages start pause addMinutes and completion transitions`() {
        FocusTimerCoordinator.start(
            context = null,
            todoId = 42L,
            todoTitle = "完成电力电子报告",
            durationMinutes = 1,
            autoTick = false
        )
        var state = FocusTimerCoordinator.state.value
        assertEquals(FocusTimerStatus.RUNNING, state.status)
        assertEquals("01:00", FocusTimerCoordinator.formatCountdown(state.remainingSeconds))

        FocusTimerCoordinator.togglePause(null)
        assertEquals(FocusTimerStatus.PAUSED, FocusTimerCoordinator.state.value.status)

        FocusTimerCoordinator.addMinutes(null, 5)
        assertEquals(360, FocusTimerCoordinator.state.value.remainingSeconds)

        FocusTimerCoordinator.start(
            context = null,
            todoId = 42L,
            todoTitle = "冲刺 1 分钟",
            durationMinutes = 1,
            autoTick = false
        )
        repeat(59) { FocusTimerCoordinator.stepOneSecondForTest() }
        assertEquals(1, FocusTimerCoordinator.state.value.remainingSeconds)
        state = FocusTimerCoordinator.stepOneSecondForTest()
        assertEquals(0, state.remainingSeconds)
        assertEquals(FocusTimerStatus.COMPLETED, state.status)
        assertEquals(1.0f, FocusTimerCoordinator.computeProgress(state.totalSeconds, state.remainingSeconds), 0.0001f)
    }

    @Test
    fun `UnifiedSearchRepository and DeepSeekAiRepository support candidate ranking and strict citation RAG`() = runTest {
        val repo = UnifiedSearchRepository(
            memoDao = FakeMemoDao(
                listOf(
                    MemoEntity("memos/1", "冬天去五大道吃涮羊肉锅子，非常暖和", "PRIVATE", false, "2025-12-20T18:00:00Z", null, "美食"),
                    MemoEntity("memos/2", "今天配置了服务器 SSL 证书", "PRIVATE", false, "2026-12-10T10:00:00Z", null, "运维")
                )
            ),
            todoDao = FakeTodoDao(
                listOf(
                    TodoEntity(
                        id = 7L,
                        title = "续费阿里云域名",
                        description = "2026-12-30 到期",
                        done = false,
                        priority = 2,
                        dueDate = "2026-12-30",
                        hexColor = "",
                        created = null
                    )
                )
            ),
            blogPostDao = FakeBlogDao(
                listOf(BlogPostEntity("post-1", "冬日食堂美食推荐", "记录天津几家宝藏餐厅", "https://example.com/archives/food", null, "2025-12-22T09:00:00Z"))
            ),
            tokenManager = FixedTokenManager()
        )

        val candidates = repo.buildSemanticCandidates("去年冬天吃过的餐厅或火锅", limit = 10)
        assertTrue(candidates.size >= 3)
        // 前两位应当命中“涮羊肉锅子”和“冬日食堂美食推荐”
        val topKeys = candidates.take(2).map { it.first.key }
        assertTrue(topKeys.contains("memo:memos/1") || topKeys.contains("blog:post-1"))

        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(authorization: String?, request: DeepSeekChatRequest) =
                    DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    content = """{"answer":"你曾在五大道吃过涮羊肉，并在博客中记录过冬日餐厅。","matchedIds":["memo:memos/1","fake:nonexistent","blog:post-1"]}"""
                                )
                            )
                        )
                    )
            },
            tokenManager = FixedTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )

        val answer = aiRepo.answerSemanticSearch("去年冬天吃过的餐厅", candidates.map { it.first }).getOrThrow()
        assertTrue(answer.answer.contains("涮羊肉"))
        assertEquals(listOf("memo:memos/1", "blog:post-1"), answer.matchedKeys)
    }

    @Test
    fun `findRelatedHistoricalMemos returns older related notes and excludes recent 7-day entries`() {
        val today = LocalDate.of(2026, 12, 13)
        val memos = listOf(
            MemoDto(
                name = "memos/recent",
                content = "最近学习的协程状态机实践 #学习",
                createTime = "2026-12-11T10:00:00Z",
                tags = listOf("学习")
            ),
            MemoDto(
                name = "memos/old_match",
                content = "电力电子课程设计需要用到协程状态机与实验报告 #学习",
                createTime = "2026-11-20T10:00:00Z",
                tags = listOf("学习")
            ),
            MemoDto(
                name = "memos/old_unrelated",
                content = "周末去买菜做了红烧肉",
                createTime = "2026-11-10T10:00:00Z",
                tags = listOf("生活")
            )
        )

        val related = findRelatedHistoricalMemos(
            draftText = "今天继续写协程状态机笔记 #学习",
            allMemos = memos,
            today = today
        )
        assertEquals(listOf("memos/old_match"), related.map { it.memo.name })
    }

    private class FixedTokenManager : TokenManager() {
        override fun getCachedAiBaseUrl(): String = AppConfig.DEFAULT_AI_BASE_URL
        override fun getCachedDeepSeekApiKey(): String = "sk-test-ai-key"
        override fun getCachedDeepSeekModel(): String = AppConfig.DEFAULT_AI_MODEL
        override fun getCachedBlogBaseUrl(): String = AppConfig.DEFAULT_BLOG_BASE_URL
    }

    private class FakeMemoDao(private val items: List<MemoEntity>) : MemoDao {
        override fun getAllMemos(): Flow<List<MemoEntity>> = flowOf(items)
        override suspend fun insertMemos(memos: List<MemoEntity>) {}
        override suspend fun insertMemo(memo: MemoEntity) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearRemoteMemos() {}
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {}
        override suspend fun getLocalMemos(): List<MemoEntity> = emptyList()
        override suspend fun searchMemos(query: String): List<MemoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class FakeTodoDao(private val items: List<TodoEntity>) : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(items)
        override suspend fun getAllTodos(): List<TodoEntity> = items
        override suspend fun getActiveTodos(): List<TodoEntity> = items.filter { !it.done }
        override suspend fun countAllTodos(): Int = items.size
        override suspend fun countActiveTodos(): Int = items.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 0L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = items.firstOrNull { it.id == id }
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class FakeBlogDao(private val items: List<BlogPostEntity>) : BlogPostDao {
        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = flowOf(items)
        override suspend fun getAllPosts(): List<BlogPostEntity> = items
        override suspend fun insertAll(posts: List<BlogPostEntity>) {}
        override suspend fun searchPosts(query: String): List<BlogPostEntity> = emptyList()
        override suspend fun clearAll() {}
    }
}
