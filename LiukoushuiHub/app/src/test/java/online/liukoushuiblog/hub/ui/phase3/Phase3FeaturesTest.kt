package online.liukoushuiblog.hub.ui.phase3

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.MemoEntity
import online.liukoushuiblog.hub.core.database.PendingActionEntity
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.datastore.AppThemeMode
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.core.security.PrivacyLockManager
import online.liukoushuiblog.hub.core.security.PrivacyLockMode
import online.liukoushuiblog.hub.data.repository.UnifiedSearchRepository
import online.liukoushuiblog.hub.ui.search.UnifiedSearchViewModel
import online.liukoushuiblog.hub.ui.search.buildHighlightedAnnotatedText
import online.liukoushuiblog.hub.widget.QuickCaptureAction
import online.liukoushuiblog.hub.widget.QuickCaptureGlanceWidget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Phase3FeaturesTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `PrivacyLockManager enforces lock mode policies and background relock timeout`() = runTest {
        assertFalse(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.OFF, isUnlocked = false))
        assertFalse(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.MEMOS_ONLY, isUnlocked = false))
        assertTrue(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.FULL_APP, isUnlocked = false))
        assertFalse(PrivacyLockManager.shouldRequireAppUnlock(PrivacyLockMode.FULL_APP, isUnlocked = true))

        assertTrue(PrivacyLockManager.shouldRequireMemosUnlock(PrivacyLockMode.MEMOS_ONLY, isMemosUnlocked = false))
        assertFalse(PrivacyLockManager.shouldRequireMemosUnlock(PrivacyLockMode.FULL_APP, isMemosUnlocked = false))

        assertTrue(PrivacyLockManager.shouldRelockAfterBackground(1000L, 1200L, delaySeconds = 0))
        assertFalse(PrivacyLockManager.shouldRelockAfterBackground(10_000L, 69_000L, delaySeconds = 60))
        assertTrue(PrivacyLockManager.shouldRelockAfterBackground(10_000L, 70_000L, delaySeconds = 60))

        // A4：隐私锁配置按账号 key 化 —— 朋友账号不继承主账号全局键
        assertEquals("lock_mode_LiuKoushui", PrivacyLockManager.scopedKeyName("lock_mode", "LiuKoushui"))
        assertEquals("lock_mode_friend1", PrivacyLockManager.scopedKeyName("lock_mode", "friend1"))
        assertTrue(PrivacyLockManager.shouldInheritLegacyKey("LiuKoushui"))
        assertFalse("朋友账号不得继承旧全局锁设置（默认 OFF）", PrivacyLockManager.shouldInheritLegacyKey("friend1"))

        val manager = PrivacyLockManager()
        manager.setLockMode(PrivacyLockMode.FULL_APP)
        manager.setRelockDelaySeconds(60)
        manager.unlockAll()
        assertTrue(manager.isAppUnlocked.value)

        // Wait less than 60s -> still unlocked on foreground return
        manager.markMovedToBackground(5_000L)
        manager.evaluateForegroundRelock(25_000L)
        assertTrue(manager.isAppUnlocked.value)

        // Wait >= 60s -> relocks cleanly
        manager.markMovedToBackground(5_000L)
        manager.evaluateForegroundRelock(66_000L)
        assertFalse(manager.isAppUnlocked.value)
        assertFalse(manager.isMemosUnlocked.value)
    }

    @Test
    fun `UiPreferenceStore persists theme mode dynamic color and deduplicated 10-item search history`() = runTest {
        val store = UiPreferenceStore()
        assertEquals(AppThemeMode.SYSTEM, store.themeModeFlow.first())
        assertTrue(store.dynamicColorFlow.first())

        store.setThemeMode(AppThemeMode.DARK)
        store.setDynamicColor(false)
        assertEquals(AppThemeMode.DARK, store.themeModeFlow.first())
        assertFalse(store.dynamicColorFlow.first())

        for (i in 1..12) {
            store.recordSearchQuery("关键词$i")
        }
        // Re-inserting an older term promotes it to index 0 without duplicates
        store.recordSearchQuery("关键词5")
        val history = store.searchHistoryFlow.first()
        assertEquals(10, history.size)
        assertEquals("关键词5", history.first())
        assertEquals(history.distinct(), history)

        store.removeSearchHistoryItem("关键词5")
        assertFalse("关键词5" in store.searchHistoryFlow.first())

        store.clearSearchHistory()
        assertTrue(store.searchHistoryFlow.first().isEmpty())
    }

    @Test
    fun `UnifiedSearchRepository supports multi-token AND matching relevance scoring and highlight spans`() = runTest {
        val todos = listOf(
            TodoEntity(id = 1L, title = "电费账单核对", description = "12月电费统计", done = false, priority = 2, dueDate = "2026-12-10", hexColor = "", created = null),
            TodoEntity(id = 2L, title = "普通备忘记录", description = "顺便看看 12月 的电费单", done = false, priority = 0, dueDate = "2026-12-11", hexColor = "", created = null),
            TodoEntity(id = 3L, title = "电费充值提醒", description = "上个月的账单", done = false, priority = 1, dueDate = "2026-11-10", hexColor = "", created = null)
        )
        val memos = listOf(
            MemoEntity(name = "memos/1", content = "📅 2026-12-10\n记得查一下电费", createTime = "2026-12-10T08:00:00Z", updateTime = "2026-12-10T08:00:00Z", visibility = "PRIVATE", tagsString = "", pinned = false),
            MemoEntity(name = "memos/2", content = "今天天气真好，电费不用操心", createTime = "2026-12-11T08:00:00Z", updateTime = "2026-12-11T08:00:00Z", visibility = "PRIVATE", tagsString = "", pinned = false)
        )
        val repo = UnifiedSearchRepository(
            memoDao = InMemorySearchMemoDao(memos),
            todoDao = InMemorySearchTodoDao(todos),
            blogPostDao = EmptySearchBlogDao(),
            tokenManager = TestTokenManager()
        )

        val res = repo.searchAll("电费  12月")
        // Todo #3 only has "电费" and "11月", so AND filtering excludes it cleanly
        assertEquals(listOf("1", "2"), res.todos.map { it.id })
        // Todo #1 matches "电费" in title -> higher relevance score than Todo #2 (body-only)
        assertEquals("1", res.todos.first().id)

        // Memo #1 contains both "电费" and "12" ("2026-12-10"); wait: query token is "12月" -> neither memo snippet literally has "12月"
        assertTrue(res.memos.isEmpty())

        // Verify multi-token case-insensitive highlight builder
        val highlighted = buildHighlightedAnnotatedText(
            text = "12月电费与Docker环境检查",
            tokens = listOf("docker", "电费"),
            highlightBackground = Color.Yellow,
            highlightTextColor = Color.Black
        )
        assertEquals(2, highlighted.spanStyles.size)
        assertEquals(3..4, highlighted.spanStyles[0].start until highlighted.spanStyles[0].end)
        assertEquals(6..11, highlighted.spanStyles[1].start until highlighted.spanStyles[1].end)

        // Verify ViewModel records committed queries to search history
        val prefStore = UiPreferenceStore()
        val vm = UnifiedSearchViewModel(repo, prefStore)
        vm.commitSearchToHistory("电费 12月")
        assertEquals(listOf("电费 12月"), prefStore.searchHistoryFlow.first())
    }

    @Test
    fun `QuickCaptureGlanceWidget resolves distinct widget deep-link keys and URIs safely`() {
        assertEquals(
            QuickCaptureAction.CREATE_MEMO,
            QuickCaptureGlanceWidget.resolveQuickCaptureAction(QuickCaptureAction.CREATE_MEMO.routeKey, null)
        )
        assertEquals(
            QuickCaptureAction.CREATE_TODO,
            QuickCaptureGlanceWidget.resolveQuickCaptureAction(null, "liukoushuihub://quick/create_todo")
        )
        assertEquals(
            QuickCaptureAction.AI_QUICK_TODO,
            QuickCaptureGlanceWidget.resolveQuickCaptureAction(QuickCaptureAction.AI_QUICK_TODO.routeKey, "liukoushuihub://quick/ai_quick_todo")
        )
        assertNull(QuickCaptureGlanceWidget.resolveQuickCaptureAction("non_existent", null))
        assertNull(QuickCaptureGlanceWidget.resolveQuickCaptureAction(null, null))
        assertNull(QuickCaptureGlanceWidget.parseQuickCaptureAction(null))
    }

    private class TestTokenManager : TokenManager() {
        override fun getCachedBlogBaseUrl(): String = "https://blog.example.com/"
        override fun getCachedVikunjaToken(): String = "vk_test"
        override fun getCachedMemosToken(): String = "mm_test"
        override fun getCachedVanBlogToken(): String = "vb_test"
    }

    private class InMemorySearchMemoDao(private val list: List<MemoEntity>) : MemoDao {
        override fun getAllMemos(): Flow<List<MemoEntity>> = MutableStateFlow(list)
        override suspend fun insertMemos(memos: List<MemoEntity>) {}
        override suspend fun insertMemo(memo: MemoEntity) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearRemoteMemos() {}
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {}
        override suspend fun getLocalMemos(): List<MemoEntity> = emptyList()
        override suspend fun searchMemos(query: String): List<MemoEntity> =
            list.filter { it.content.contains(query, ignoreCase = true) }
        override suspend fun clearAll() {}
    }

    private class InMemorySearchTodoDao(private val list: List<TodoEntity>) : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = MutableStateFlow(list)
        override suspend fun getAllTodos(): List<TodoEntity> = list
        override suspend fun getActiveTodos(): List<TodoEntity> = list.filter { !it.done }
        override suspend fun countAllTodos(): Int = list.size
        override suspend fun countActiveTodos(): Int = list.count { !it.done }
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 1L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = list.find { it.id == id }
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> =
            list.filter { it.title.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true) }
        override suspend fun clearAll() {}
    }

    private class EmptySearchBlogDao : BlogPostDao {
        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAllPosts(): List<BlogPostEntity> = emptyList()
        override suspend fun insertAll(posts: List<BlogPostEntity>) {}
        override suspend fun searchPosts(query: String): List<BlogPostEntity> = emptyList()
        override suspend fun clearAll() {}
        override suspend fun replaceAll(posts: List<BlogPostEntity>) {}
    }
}
