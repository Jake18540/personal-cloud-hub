package online.liukoushuiblog.hub.ui.memos

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.database.BlogPostDao
import online.liukoushuiblog.hub.core.database.BlogPostEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.api.BlogAndPublicApiService
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoice
import online.liukoushuiblog.hub.data.model.DeepSeekChatChoiceMessage
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.model.HaloDraftFormatter
import online.liukoushuiblog.hub.data.model.VanBlogAdminCommentListData
import online.liukoushuiblog.hub.data.model.VanBlogApiResponse
import online.liukoushuiblog.hub.data.model.VanBlogArticleDto
import online.liukoushuiblog.hub.data.model.VanBlogArticleListData
import online.liukoushuiblog.hub.data.model.VanBlogCommentDto
import online.liukoushuiblog.hub.data.model.VanBlogCommentReplyRequest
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
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.model.PublicTodosResponse
import online.liukoushuiblog.hub.data.repository.BlogRepository
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.ui.memos.components.MemoryHighlightKind
import online.liukoushuiblog.hub.ui.memos.components.buildMemoPhotoGallery
import online.liukoushuiblog.hub.ui.memos.components.filterMemosForPeriod
import online.liukoushuiblog.hub.ui.memos.components.formatCompactCardMetaLine
import online.liukoushuiblog.hub.ui.memos.components.formatCompactDateHeader
import online.liukoushuiblog.hub.ui.memos.components.formatCompactWeather
import online.liukoushuiblog.hub.ui.memos.components.groupMemosByLocalDate
import online.liukoushuiblog.hub.ui.memos.components.parseMemoLocalDate
import online.liukoushuiblog.hub.ui.memos.components.resolveMemoHeaderExpandedState
import online.liukoushuiblog.hub.ui.memos.components.resolveOnThisDayOrRandom
import online.liukoushuiblog.hub.ui.memos.components.splitBodyAndFooterTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class Phase2MemosFeaturesTest {

    private val shanghaiZone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun `parseMemoLocalDate and groupMemosByLocalDate exclude feedback and support diary header fallback`() {
        val isoMemo = MemoDto(
            name = "memos/1",
            content = "夜间记录",
            createTime = "2026-12-11T18:00:00Z" // 北京时间 2026-12-12 02:00
        )
        val fallbackMemo = MemoDto(
            name = "memos/2",
            content = "📅 2025年12月12日 星期五 · ☀️ 晴\n\n去年今日日记",
            createTime = null
        )
        val feedbackMemo = MemoDto(
            name = "memos/3",
            content = "用户反馈正文 #反馈",
            createTime = "2026-12-12T03:00:00Z",
            tags = listOf("反馈")
        )

        assertEquals(LocalDate.of(2026, 12, 12), parseMemoLocalDate(isoMemo, shanghaiZone))
        assertEquals(LocalDate.of(2025, 12, 12), parseMemoLocalDate(fallbackMemo, shanghaiZone))

        val grouped = groupMemosByLocalDate(listOf(isoMemo, fallbackMemo, feedbackMemo), shanghaiZone)
        assertEquals(listOf("memos/1"), grouped[LocalDate.of(2026, 12, 12)]?.map { it.name })
        assertEquals(listOf("memos/2"), grouped[LocalDate.of(2025, 12, 12)]?.map { it.name })
    }

    @Test
    fun `resolveOnThisDayOrRandom prioritizes same day in previous years and handles leap year safely`() {
        val todayMemo = MemoDto(name = "memos/today", content = "今天日记", createTime = "2026-12-12T04:00:00Z")
        val twoYearsAgo = MemoDto(name = "memos/2024", content = "两年前今天", createTime = "2024-12-12T04:00:00Z")
        val randomOld = MemoDto(name = "memos/old", content = "普通历史日记", createTime = "2026-10-01T04:00:00Z")
        val leapMemo = MemoDto(name = "memos/leap", content = "闰年2月29日", createTime = "2024-02-29T04:00:00Z")

        val exact = resolveOnThisDayOrRandom(
            memos = listOf(todayMemo, twoYearsAgo, randomOld),
            today = LocalDate.of(2026, 12, 12),
            zoneId = shanghaiZone
        )
        assertNotNull(exact)
        assertEquals(MemoryHighlightKind.ON_THIS_DAY, exact!!.kind)
        assertEquals("memos/2024", exact.memo.name)
        assertEquals(2, exact.yearsAgo)

        val walkOnNonLeapDay = resolveOnThisDayOrRandom(
            memos = listOf(leapMemo),
            today = LocalDate.of(2026, 2, 28),
            zoneId = shanghaiZone
        )
        assertNotNull(walkOnNonLeapDay)
        assertEquals(MemoryHighlightKind.RANDOM_WALK, walkOnNonLeapDay!!.kind)
        assertEquals("memos/leap", walkOnNonLeapDay.memo.name)

        val onlyToday = resolveOnThisDayOrRandom(
            memos = listOf(todayMemo),
            today = LocalDate.of(2026, 12, 12),
            zoneId = shanghaiZone
        )
        assertNull(onlyToday)
    }

    @Test
    fun `buildMemoPhotoGallery groups by YearMonth descending deduplicates and excludes feedback`() {
        val mDec = MemoDto(
            name = "memos/dec",
            content = "冬日散步 ![img](https://cdn.example.com/a.jpg)",
            createTime = "2026-12-10T06:00:00Z",
            attachments = listOf(
                MemoAttachmentDto(name = "attachments/1", filename = "a.jpg", externalLink = "https://cdn.example.com/a.jpg"),
                MemoAttachmentDto(name = "attachments/2", filename = "b.png")
            )
        )
        val mNov = MemoDto(
            name = "memos/nov",
            content = "十一月 ![p](/o/r/photo.jpg)",
            createTime = "2026-11-05T06:00:00Z"
        )
        val mFeedback = MemoDto(
            name = "memos/fb",
            content = "截图反馈 #反馈 ![fb](https://cdn.example.com/fb.png)",
            createTime = "2026-12-11T06:00:00Z",
            tags = listOf("反馈")
        )

        val gallery = buildMemoPhotoGallery(
            memos = listOf(mNov, mFeedback, mDec),
            memosBaseUrl = "https://memos.example.com/",
            zoneId = shanghaiZone
        )
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11)), gallery.map { it.first })
        assertEquals(
            listOf(
                "https://cdn.example.com/a.jpg",
                "https://memos.example.com/file/attachments/2/b.png"
            ),
            gallery[0].second.map { it.url }
        )
        assertEquals(
            listOf("https://memos.example.com/o/r/photo.jpg"),
            gallery[1].second.map { it.url }
        )
    }

    @Test
    fun `AI periodic review enforces character budget strips markdown fences and propagates cancellation`() = runTest {
        val mRecent = MemoDto(name = "memos/1", content = "近7天完成了 Phase 1", createTime = "2026-12-10T05:00:00Z")
        val mOlder = MemoDto(name = "memos/2", content = "上个月的旧日记", createTime = "2026-11-01T05:00:00Z")
        val filtered = filterMemosForPeriod(
            memos = listOf(mRecent, mOlder),
            periodDays = 7,
            today = LocalDate.of(2026, 12, 12),
            zoneId = shanghaiZone
        )
        assertEquals(listOf("近7天完成了 Phase 1"), filtered)

        val budgeted = DeepSeekAiRepository.applyCharacterBudget(
            items = listOf("A".repeat(40), "B".repeat(40), "C".repeat(40)),
            maxChars = 50
        )
        assertTrue(budgeted.contains("另有 2 条较早记录未展开"))

        val aiRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse {
                    assertNull("复盘报告应输出 Markdown，不强制 json_object", request.responseFormat)
                    return DeepSeekChatResponse(
                        choices = listOf(
                            DeepSeekChatChoice(
                                message = DeepSeekChatChoiceMessage(
                                    role = "assistant",
                                    content = "```markdown\n## 📊 最近 7 天周报总览\n\n一切顺利。\n```"
                                )
                            )
                        )
                    )
                }
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )
        val report = aiRepo.generatePeriodicReview(
            periodLabel = "最近 7 天周报",
            memos = listOf("测试日记"),
            completedTodos = listOf("完成周报"),
            pendingTodos = emptyList()
        ).getOrThrow()
        assertEquals("## 📊 最近 7 天周报总览\n\n一切顺利。", report)

        val cancelingRepo = DeepSeekAiRepository(
            apiService = object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse = throw CancellationException("cancelled by user")
            },
            tokenManager = FixedAiTokenManager(),
            json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        )
        var cancelledPropagated = false
        try {
            cancelingRepo.generatePeriodicReview("最近 7 天周报", listOf("x"), emptyList(), emptyList())
        } catch (_: CancellationException) {
            cancelledPropagated = true
        }
        assertTrue("CancellationException 必须继续向上传播", cancelledPropagated)
    }

    @Test
    fun `AI blog draft formatter escapes HTML and creates unpublished VanBlog draft`() = runTest {
        val html = HaloDraftFormatter.markdownToBasicHtml(
            """
            ## 本周总结 <script>alert(1)</script>
            
            完成 **核心功能** 并修复 `bug`。
            
            - 第一条
            - 第二条
            """.trimIndent()
        )
        assertTrue(html.contains("<h2>本周总结 &lt;script&gt;alert(1)&lt;/script&gt;</h2>"))
        assertTrue(html.contains("<p>完成 <strong>核心功能</strong> 并修复 <code>bug</code>。</p>"))
        assertTrue(html.contains("<ul>\n<li>第一条</li>\n<li>第二条</li>\n</ul>"))

        val parsedDraft = DeepSeekAiRepository.parseBlogDraftPayload(
            """{"title":"碎片整理随笔","slug":"Weekly Review 2026!","excerpt":"摘要内容","markdownContent":"## 小节\n正文"}"""
        )
        assertEquals("weekly-review-2026", parsedDraft.slug)

        var capturedRequest: VanBlogCreateDraftRequest? = null
        val fakeBlogApi = object : BlogAndPublicApiService {
            override suspend fun getPublicTodosFast(): PublicTodosResponse = PublicTodosResponse()
            override suspend fun getVanBlogPublicArticles(page: Int, pageSize: Int, category: String?, tags: String?): VanBlogApiResponse<VanBlogArticleListData> = VanBlogApiResponse(200, VanBlogArticleListData())
            override suspend fun getVanBlogPublicArticleDetail(id: String): VanBlogApiResponse<VanBlogArticleDto> = VanBlogApiResponse(200, VanBlogArticleDto())
            override suspend fun getVanBlogPublicMeta(): VanBlogApiResponse<VanBlogPublicMetaData> = VanBlogApiResponse(200, VanBlogPublicMetaData())
            override suspend fun searchVanBlogArticles(value: String): VanBlogApiResponse<VanBlogSearchData> = VanBlogApiResponse(200, VanBlogSearchData())
            override suspend fun getVanBlogAdminArticles(page: Int, pageSize: Int, category: String?): VanBlogApiResponse<VanBlogArticleListData> = VanBlogApiResponse(200, VanBlogArticleListData())
            override suspend fun getVanBlogAdminArticleDetail(id: Int): VanBlogApiResponse<VanBlogArticleDto> = VanBlogApiResponse(200, VanBlogArticleDto())
            override suspend fun createVanBlogArticle(request: VanBlogCreateArticleRequest): VanBlogApiResponse<VanBlogArticleDto> = VanBlogApiResponse(200, VanBlogArticleDto())
            override suspend fun updateVanBlogArticle(id: Int, request: VanBlogUpdateArticleRequest): VanBlogApiResponse<VanBlogArticleDto> = VanBlogApiResponse(200, VanBlogArticleDto())
            override suspend fun deleteVanBlogArticle(id: Int): VanBlogApiResponse<kotlinx.serialization.json.JsonElement> = VanBlogApiResponse(200, kotlinx.serialization.json.JsonPrimitive(true))
            override suspend fun getVanBlogDrafts(page: Int, pageSize: Int): VanBlogApiResponse<VanBlogDraftListData> = VanBlogApiResponse(200, VanBlogDraftListData())
            override suspend fun getVanBlogDraftDetail(id: Int): VanBlogApiResponse<VanBlogDraftDto> = VanBlogApiResponse(200, VanBlogDraftDto())
            override suspend fun createVanBlogDraft(request: VanBlogCreateDraftRequest): VanBlogApiResponse<VanBlogDraftDto> {
                capturedRequest = request
                return VanBlogApiResponse(200, VanBlogDraftDto(id = 12, title = request.title, content = request.content, category = request.category))
            }
            override suspend fun updateVanBlogDraft(id: Int, request: VanBlogUpdateDraftRequest): VanBlogApiResponse<VanBlogDraftDto> = VanBlogApiResponse(200, VanBlogDraftDto())
            override suspend fun publishVanBlogDraft(id: Int, request: VanBlogPublishDraftRequest): VanBlogApiResponse<VanBlogArticleDto> = VanBlogApiResponse(200, VanBlogArticleDto())
            override suspend fun deleteVanBlogDraft(id: Int): VanBlogApiResponse<kotlinx.serialization.json.JsonElement> = VanBlogApiResponse(200, kotlinx.serialization.json.JsonPrimitive(true))
            override suspend fun getVanBlogAnalysis(tab: String, viewerDataNum: Int, overviewDataNum: Int, articleTabDataNum: Int): VanBlogApiResponse<VanBlogOverviewData> = VanBlogApiResponse(200, VanBlogOverviewData())
            override suspend fun getVanBlogAdminComments(page: Int, pageSize: Int, status: String?): VanBlogApiResponse<VanBlogAdminCommentListData> = VanBlogApiResponse(200, VanBlogAdminCommentListData())
            override suspend fun updateVanBlogComment(id: Int, request: VanBlogCommentUpdateRequest): VanBlogApiResponse<VanBlogCommentDto> = VanBlogApiResponse(200, VanBlogCommentDto())
            override suspend fun replyVanBlogComment(id: Int, request: VanBlogCommentReplyRequest): VanBlogApiResponse<VanBlogCommentDto> = VanBlogApiResponse(200, VanBlogCommentDto())
            override suspend fun deleteVanBlogComment(id: Int): VanBlogApiResponse<kotlinx.serialization.json.JsonElement> = VanBlogApiResponse(200, kotlinx.serialization.json.JsonPrimitive(true))
            override suspend fun uploadVanBlogImage(file: okhttp3.MultipartBody.Part): VanBlogApiResponse<VanBlogImageUploadResult> = VanBlogApiResponse(200, VanBlogImageUploadResult())
        }
        val blogRepo = BlogRepository(fakeBlogApi, StubBlogPostDao())
        val created = blogRepo.createPostDraft(
            title = parsedDraft.title,
            slug = parsedDraft.slug,
            excerpt = parsedDraft.excerpt,
            markdownContent = parsedDraft.markdownContent
        ).getOrThrow()

        assertNotNull(capturedRequest)
        assertTrue("VanBlog 草稿内容应包含 <!-- more --> 摘要分隔符", capturedRequest!!.content.contains(VanBlogFormatter.MORE_MARKER))
        assertTrue(created.isDraft)
        assertEquals("碎片整理随笔", created.title)
    }

    @Test
    fun `resolveOnThisDayOrRandom ignores recent 7 days diaries to prevent top duplication`() {
        val today = LocalDate.of(2026, 12, 12)
        val yesterday = MemoDto(name = "memos/1d", content = "昨天写的日记", createTime = "2026-12-11T04:00:00Z")
        val sixDaysAgo = MemoDto(name = "memos/6d", content = "6天前写的日记", createTime = "2026-12-06T04:00:00Z")
        val eightDaysAgo = MemoDto(name = "memos/8d", content = "8天前的历史日记", createTime = "2026-12-04T04:00:00Z")

        val recentOnly = resolveOnThisDayOrRandom(
            memos = listOf(yesterday, sixDaysAgo),
            today = today,
            zoneId = shanghaiZone
        )
        assertNull("近 7 天内的日记绝不应进入记忆漫步避免与首页顶部撞车", recentOnly)

        val picked = resolveOnThisDayOrRandom(
            memos = listOf(yesterday, sixDaysAgo, eightDaysAgo),
            today = today,
            zoneId = shanghaiZone
        )
        assertNotNull(picked)
        assertEquals("memos/8d", picked!!.memo.name)
        assertEquals(MemoryHighlightKind.RANDOM_WALK, picked.kind)
    }

    @Test
    fun `compact header meta formatting and footer tag extraction eliminate line bloat`() {
        assertEquals("12月12日 周六", formatCompactDateHeader("2026年12月12日 星期六"))
        assertEquals("天津市 ☁️ 阴 0°C", formatCompactWeather("📍 天津市 · ☁️ 阴 0°C"))
        assertEquals(
            "12月10日 周四 12:46 · 天津市 ⛅ 多云 0°C",
            formatCompactCardMetaLine("2026年12月10日 星期四", "12:46", "📍 天津市 · ⛅ 多云 0°C")
        )
        assertEquals(
            "12月10日 周四 12:46 · 天津 多云 0°C",
            formatCompactCardMetaLine("2026年12月10日 星期四", "12:46", "天津 多云 0°C")
        )

        val (body, tags) = splitBodyAndFooterTags(
            cleanBody = "Capstone Project (Sample)排在十八周完成\n#学习 #课设",
            memoTags = listOf("学习", "日常")
        )
        assertEquals("Capstone Project (Sample)排在十八周完成", body)
        assertEquals(listOf("学习", "日常", "课设"), tags)
    }

    @Test
    fun `resolveMemoHeaderExpandedState respects scroll offset threshold and hysteresis`() {
        // 未超过 minOffset 且未超过防抖阈值 -> 维持展开
        assertTrue(
            resolveMemoHeaderExpandedState(
                currentExpanded = true,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 30,
                accumulatedDeltaPx = 10,
                collapseMinOffsetPx = 50,
                hysteresisPx = 18
            )
        )
        // 向下滚动超过阈值且已离开顶部 -> 收起
        assertFalse(
            resolveMemoHeaderExpandedState(
                currentExpanded = true,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffsetPx = 80,
                accumulatedDeltaPx = 22,
                collapseMinOffsetPx = 50,
                hysteresisPx = 18
            )
        )
        // 已收起后轻微回弹未达阈值 -> 保持收起避免闪烁
        assertFalse(
            resolveMemoHeaderExpandedState(
                currentExpanded = false,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffsetPx = 120,
                accumulatedDeltaPx = -10,
                collapseMinOffsetPx = 50,
                hysteresisPx = 18
            )
        )
        // 连续回滚超过阈值 -> 重新展开
        assertTrue(
            resolveMemoHeaderExpandedState(
                currentExpanded = false,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffsetPx = 100,
                accumulatedDeltaPx = -24,
                collapseMinOffsetPx = 50,
                hysteresisPx = 18
            )
        )
    }

    private class FixedAiTokenManager : TokenManager() {
        override fun getCachedAiBaseUrl(): String = "https://magpie.example.com/v1/"
        override fun getCachedDeepSeekApiKey(): String = "sk-test-key"
        override fun getCachedDeepSeekModel(): String = "group/never-stuck"
    }

    private class StubBlogPostDao : BlogPostDao {
        private val flow = MutableStateFlow<List<BlogPostEntity>>(emptyList())
        override fun getAllPostsFlow(): Flow<List<BlogPostEntity>> = flow
        override suspend fun getAllPosts(): List<BlogPostEntity> = flow.value
        override suspend fun insertAll(posts: List<BlogPostEntity>) {}
        override suspend fun replaceAll(posts: List<BlogPostEntity>) {}
        override suspend fun searchPosts(query: String): List<BlogPostEntity> = emptyList()
        override suspend fun clearAll() {}
    }
}
