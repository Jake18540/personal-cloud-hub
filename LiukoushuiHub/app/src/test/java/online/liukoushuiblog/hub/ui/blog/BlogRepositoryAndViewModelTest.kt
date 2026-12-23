package online.liukoushuiblog.hub.ui.blog

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MultipartBody
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.data.api.BlogAndPublicApiService
import online.liukoushuiblog.hub.data.model.PublicTodosResponse
import online.liukoushuiblog.hub.data.model.VanBlogAdminCommentListData
import online.liukoushuiblog.hub.data.model.VanBlogApiResponse
import online.liukoushuiblog.hub.data.model.VanBlogArticleDto
import online.liukoushuiblog.hub.data.model.VanBlogArticleListData
import online.liukoushuiblog.hub.data.model.VanBlogCommentDto
import online.liukoushuiblog.hub.data.model.VanBlogCommentReplyRequest
import online.liukoushuiblog.hub.data.model.VanBlogCommentStats
import online.liukoushuiblog.hub.data.model.VanBlogCommentUpdateRequest
import online.liukoushuiblog.hub.data.model.VanBlogCreateArticleRequest
import online.liukoushuiblog.hub.data.model.VanBlogCreateDraftRequest
import online.liukoushuiblog.hub.data.model.VanBlogDraftDto
import online.liukoushuiblog.hub.data.model.VanBlogDraftListData
import online.liukoushuiblog.hub.data.model.VanBlogFormatter
import online.liukoushuiblog.hub.data.model.VanBlogImageUploadResult
import online.liukoushuiblog.hub.data.model.VanBlogOverviewData
import online.liukoushuiblog.hub.data.model.VanBlogPublicMetaData
import online.liukoushuiblog.hub.data.model.VanBlogPublishDraftRequest
import online.liukoushuiblog.hub.data.model.VanBlogSearchData
import online.liukoushuiblog.hub.data.model.VanBlogUpdateArticleRequest
import online.liukoushuiblog.hub.data.model.VanBlogUpdateDraftRequest
import online.liukoushuiblog.hub.data.repository.BlogRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BlogRepositoryAndViewModelTest {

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
    fun `getPosts page 1 empty snapshot atomically clears stale cached posts (N2)`() = runTest {
        val dao = FakeBlogPostDao(
            initial = listOf(
                BlogPostEntity(
                    id = "101",
                    title = "已下线旧文章",
                    excerpt = "摘要",
                    coverUrl = null,
                    permalink = "/post/101",
                    publishTime = "2026-11-10T00:00:00Z",
                    cachedOrder = 0
                )
            )
        )
        val api = FakeBlogApiService(
            responseProvider = { _, _ -> VanBlogApiResponse(200, VanBlogArticleListData(articles = emptyList(), total = 0)) }
        )
        val repo = BlogRepository(api, dao)
        val viewModel = BlogViewModel(repo)

        val state = viewModel.uiState.value
        assertTrue(state is BlogUiState.Success)
        assertTrue("服务端全部文章下线后，本地缓存与 UI 列表必须同步清空", (state as BlogUiState.Success).posts.isEmpty())
        assertTrue("Room 缓存必须已被原子 replaceAll 清空", dao.getAllPosts().isEmpty())
        assertEquals(1, dao.replaceAllInvocations)
    }

    @Test
    fun `BlogViewModel keeps Error state on empty cache network failure and replaces cache atomically on refresh (N2)`() = runTest {
        val dao = FakeBlogPostDao()
        var fail = true
        val api = FakeBlogApiService { _, _ ->
            if (fail) throw IOException("Simulated VanBlog outage")
            VanBlogApiResponse(
                200,
                VanBlogArticleListData(
                    articles = listOf(
                        VanBlogArticleDto(
                            id = 1,
                            title = "新文章",
                            content = "摘要内容\n\n<!-- more -->\n\n正文",
                            category = "技术踩坑",
                            pathname = "new-post"
                        )
                    ),
                    total = 1
                )
            )
        }
        val viewModel = BlogViewModel(BlogRepository(api, dao))

        assertTrue(viewModel.uiState.value is BlogUiState.Error)

        fail = false
        viewModel.loadPosts(isPullRefresh = false)
        val loaded = viewModel.uiState.value
        assertTrue(loaded is BlogUiState.Success)
        assertEquals(listOf("1"), (loaded as BlogUiState.Success).posts.map { it.id })
        assertEquals(listOf("/post/new-post"), loaded.posts.map { it.permalink })
        assertEquals(1, dao.replaceAllInvocations)
    }

    @Test
    fun `BlogViewModel loadMorePosts fetches page 2 and appends without clearing page 1 cache (11-24 N3)`() = runTest {
        val dao = FakeBlogPostDao()
        val page1Items = (1..15).map { i ->
            VanBlogArticleDto(id = i, title = "文章 $i", content = "正文 $i", category = "APP")
        }
        val page2Items = (16..18).map { i ->
            VanBlogArticleDto(id = i, title = "文章 $i", content = "正文 $i", category = "APP")
        }
        val api = FakeBlogApiService { page, _ ->
            if (page == 1) {
                VanBlogApiResponse(200, VanBlogArticleListData(articles = page1Items, total = 18))
            } else {
                VanBlogApiResponse(200, VanBlogArticleListData(articles = page2Items, total = 18))
            }
        }
        val viewModel = BlogViewModel(BlogRepository(api, dao))

        val firstState = viewModel.uiState.value as BlogUiState.Success
        assertEquals(15, firstState.posts.size)
        assertTrue(firstState.hasMore)
        assertEquals(1, dao.replaceAllInvocations)

        viewModel.loadMorePosts()
        val secondState = viewModel.uiState.value as BlogUiState.Success
        assertEquals(18, secondState.posts.size)
        assertTrue("第 2 页加载完共 18 条应结束分页", !secondState.hasMore)
        assertEquals("加载第 2 页绝不能触发全量清空缓存", 1, dao.replaceAllInvocations)
    }

    @Test
    fun `BlogViewModel surfaces isRefreshing in Error state and deduplicates concurrent pull refreshes (2026-12-10 N2)`() = runTest {
        val dao = FakeBlogPostDao()
        var callCount = 0
        var gate: CompletableDeferred<VanBlogApiResponse<VanBlogArticleListData>>? = null
        val api = FakeBlogApiService { _, _ ->
            callCount++
            val deferred = gate
            if (deferred != null) {
                deferred.await()
            } else {
                throw IOException("Initial failure")
            }
        }
        val viewModel = BlogViewModel(BlogRepository(api, dao))
        assertTrue(viewModel.uiState.value is BlogUiState.Error)
        assertFalse(viewModel.isRefreshing.value)
        assertEquals(1, callCount)

        val pending = CompletableDeferred<VanBlogApiResponse<VanBlogArticleListData>>()
        gate = pending
        viewModel.loadPosts(isPullRefresh = true)
        assertTrue("Error 态下拉或点击刷新必须立即置 isRefreshing=true", viewModel.isRefreshing.value)

        // 并发再次触发下拉刷新应被单飞拦截，不得发起第 3 次网络请求
        viewModel.loadPosts(isPullRefresh = true)
        assertEquals(2, callCount)

        pending.complete(
            VanBlogApiResponse(
                200,
                VanBlogArticleListData(
                    articles = listOf(VanBlogArticleDto(id = 7, title = "恢复文章", pathname = "recovered")),
                    total = 1
                )
            )
        )
        assertFalse(viewModel.isRefreshing.value)
        assertTrue(viewModel.uiState.value is BlogUiState.Success)
    }

    @Test
    fun `VanBlog draft saves more marker and requires manual confirm before publishDraft`() = runTest {
        val dao = FakeBlogPostDao()
        val api = FakeBlogApiService { _, _ -> VanBlogApiResponse(200, VanBlogArticleListData()) }
        val viewModel = BlogViewModel(BlogRepository(api, dao))

        viewModel.openNewEditor()
        viewModel.updateEditor {
            it.copy(title = "高压实验记录", content = "实测击穿电压曲线分析", category = "高电压技术", tagsInput = "实验, 笔记")
        }
        viewModel.saveEditorAsDraft()

        assertNotNull("保存到草稿箱的请求必须发生", api.lastCreatedDraft)
        assertTrue(
            "草稿正文必须包含 <!-- more --> 以支持 VanBlog 发布接口",
            api.lastCreatedDraft!!.content.contains(VanBlogFormatter.MORE_MARKER)
        )
        assertEquals("高电压技术", api.lastCreatedDraft!!.category)
        assertEquals("保存草稿时绝不允许自动调用发布接口", 0, api.publishDraftCalls)
        assertEquals(BlogSubTab.DRAFTS, viewModel.selectedTab.value)

        val draft = viewModel.drafts.value.first()
        viewModel.requestPublishDraft(draft)
        assertTrue("发布前必须弹出确认框", viewModel.pendingPublishConfirm.value is BlogPublishConfirmTarget.ExistingDraft)

        viewModel.confirmPublishNow()
        assertEquals(1, api.publishDraftCalls)
        assertEquals(BlogSubTab.ARTICLES, viewModel.selectedTab.value)
    }

    @Test
    fun `VanBlog comment moderation approves waiting comment and sends admin reply`() = runTest {
        val dao = FakeBlogPostDao()
        val api = FakeBlogApiService { _, _ -> VanBlogApiResponse(200, VanBlogArticleListData()) }
        val viewModel = BlogViewModel(BlogRepository(api, dao))

        viewModel.loadComments("waiting")
        assertEquals(1, viewModel.commentsState.value.items.size)
        assertEquals(1, viewModel.commentsState.value.waitingCount)

        viewModel.updateCommentStatus(12, "approved")
        assertEquals("approved", api.lastCommentUpdateStatus)

        viewModel.replyComment(12, "感谢反馈，已补充步骤！")
        assertEquals("感谢反馈，已补充步骤！", api.lastCommentReply)
    }

    private class FakeBlogApiService(
        private val responseProvider: suspend (page: Int, pageSize: Int) -> VanBlogApiResponse<VanBlogArticleListData>
    ) : BlogAndPublicApiService {
        var lastCreatedDraft: VanBlogCreateDraftRequest? = null
        var publishDraftCalls = 0
        var lastCommentUpdateStatus: String? = null
        var lastCommentReply: String? = null

        override suspend fun getPublicTodosFast(): PublicTodosResponse = PublicTodosResponse()

        override suspend fun getVanBlogPublicArticles(
            page: Int,
            pageSize: Int,
            category: String?,
            tags: String?
        ): VanBlogApiResponse<VanBlogArticleListData> = responseProvider(page, pageSize)

        override suspend fun getVanBlogPublicArticleDetail(id: String): VanBlogApiResponse<VanBlogArticleDto> =
            VanBlogApiResponse(200, VanBlogArticleDto(id = id.toIntOrNull() ?: 1, title = "详情", content = "正文"))

        override suspend fun getVanBlogPublicMeta(): VanBlogApiResponse<VanBlogPublicMetaData> =
            VanBlogApiResponse(200, VanBlogPublicMetaData(totalArticles = 10, totalWordCount = 4263))

        override suspend fun searchVanBlogArticles(value: String): VanBlogApiResponse<VanBlogSearchData> =
            VanBlogApiResponse(200, VanBlogSearchData())

        override suspend fun getVanBlogAdminArticles(page: Int, pageSize: Int, category: String?): VanBlogApiResponse<VanBlogArticleListData> =
            responseProvider(page, pageSize)

        override suspend fun getVanBlogAdminArticleDetail(id: Int): VanBlogApiResponse<VanBlogArticleDto> =
            VanBlogApiResponse(200, VanBlogArticleDto(id = id, title = "文章 $id"))

        override suspend fun createVanBlogArticle(request: VanBlogCreateArticleRequest): VanBlogApiResponse<VanBlogArticleDto> =
            VanBlogApiResponse(200, VanBlogArticleDto(id = 99, title = request.title, content = request.content, category = request.category))

        override suspend fun updateVanBlogArticle(id: Int, request: VanBlogUpdateArticleRequest): VanBlogApiResponse<VanBlogArticleDto> =
            VanBlogApiResponse(200, VanBlogArticleDto(id = id, title = request.title.orEmpty(), content = request.content.orEmpty()))

        override suspend fun deleteVanBlogArticle(id: Int): VanBlogApiResponse<JsonElement> =
            VanBlogApiResponse(200, JsonPrimitive(true))

        override suspend fun getVanBlogDrafts(page: Int, pageSize: Int): VanBlogApiResponse<VanBlogDraftListData> {
            val d = lastCreatedDraft
            val items = if (d != null) listOf(VanBlogDraftDto(id = 5, title = d.title, content = d.content, category = d.category, tags = d.tags)) else emptyList()
            return VanBlogApiResponse(200, VanBlogDraftListData(drafts = items, total = items.size))
        }

        override suspend fun getVanBlogDraftDetail(id: Int): VanBlogApiResponse<VanBlogDraftDto> =
            VanBlogApiResponse(200, VanBlogDraftDto(id = id, title = lastCreatedDraft?.title ?: "草稿", content = lastCreatedDraft?.content ?: ""))

        override suspend fun createVanBlogDraft(request: VanBlogCreateDraftRequest): VanBlogApiResponse<VanBlogDraftDto> {
            lastCreatedDraft = request
            return VanBlogApiResponse(200, VanBlogDraftDto(id = 5, title = request.title, content = request.content, category = request.category, tags = request.tags))
        }

        override suspend fun updateVanBlogDraft(id: Int, request: VanBlogUpdateDraftRequest): VanBlogApiResponse<VanBlogDraftDto> =
            VanBlogApiResponse(200, VanBlogDraftDto(id = id, title = request.title.orEmpty(), content = request.content.orEmpty()))

        override suspend fun publishVanBlogDraft(id: Int, request: VanBlogPublishDraftRequest): VanBlogApiResponse<VanBlogArticleDto> {
            publishDraftCalls++
            return VanBlogApiResponse(200, VanBlogArticleDto(id = 50, title = lastCreatedDraft?.title ?: "发布文章"))
        }

        override suspend fun deleteVanBlogDraft(id: Int): VanBlogApiResponse<JsonElement> =
            VanBlogApiResponse(200, JsonPrimitive(true))

        override suspend fun getVanBlogAnalysis(tab: String, viewerDataNum: Int, overviewDataNum: Int, articleTabDataNum: Int): VanBlogApiResponse<VanBlogOverviewData> =
            VanBlogApiResponse(200, VanBlogOverviewData())

        override suspend fun getVanBlogAdminComments(page: Int, pageSize: Int, status: String?): VanBlogApiResponse<VanBlogAdminCommentListData> =
            VanBlogApiResponse(
                200,
                VanBlogAdminCommentListData(
                    total = 1,
                    stats = VanBlogCommentStats(total = 1, approved = 0, waiting = 1, spam = 0),
                    data = listOf(VanBlogCommentDto(id = 12, nick = "读者A", rawComment = "很好的笔记", url = "/post/1", status = "waiting"))
                )
            )

        override suspend fun updateVanBlogComment(id: Int, request: VanBlogCommentUpdateRequest): VanBlogApiResponse<VanBlogCommentDto> {
            lastCommentUpdateStatus = request.status
            return VanBlogApiResponse(200, VanBlogCommentDto(id = id, status = request.status ?: "approved"))
        }

        override suspend fun replyVanBlogComment(id: Int, request: VanBlogCommentReplyRequest): VanBlogApiResponse<VanBlogCommentDto> {
            lastCommentReply = request.comment
            return VanBlogApiResponse(200, VanBlogCommentDto(id = 99, rawComment = request.comment))
        }

        override suspend fun deleteVanBlogComment(id: Int): VanBlogApiResponse<JsonElement> =
            VanBlogApiResponse(200, JsonPrimitive(true))

        override suspend fun uploadVanBlogImage(file: MultipartBody.Part): VanBlogApiResponse<VanBlogImageUploadResult> =
            VanBlogApiResponse(200, VanBlogImageUploadResult(src = "/static/img/test.jpg"))
    }

    private class FakeBlogPostDao(initial: List<BlogPostEntity> = emptyList()) : BlogPostDao {
        private val flow = MutableStateFlow(initial)
        var replaceAllInvocations = 0

        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = flow
        override suspend fun getAllPosts(): List<BlogPostEntity> = flow.value
        override suspend fun insertAll(posts: List<BlogPostEntity>) {
            flow.value = flow.value + posts
        }
        override suspend fun searchPosts(query: String): List<BlogPostEntity> = emptyList()
        override suspend fun clearAll() {
            flow.value = emptyList()
        }
        override suspend fun replaceAll(posts: List<BlogPostEntity>) {
            replaceAllInvocations++
            flow.value = posts
        }
    }
}
