package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import online.liukoushuiblog.hub.core.database.*
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.api.VikunjaApiService
import online.liukoushuiblog.hub.data.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.File
import java.io.IOException

class MemosRepositoryTest {

    private lateinit var pendingActionDao: TestPendingActionDao
    private lateinit var memoDao: TestMemoDao
    private lateinit var memosApi: TestMemosApiService
    private lateinit var tokenManager: TestTokenManager
    private lateinit var syncEngine: OfflineSyncEngine
    private lateinit var repository: MemosRepository
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

    @Before
    fun setUp() {
        pendingActionDao = TestPendingActionDao()
        memoDao = TestMemoDao()
        memosApi = TestMemosApiService()
        tokenManager = TestTokenManager()
        syncEngine = OfflineSyncEngine(
            pendingActionDao = pendingActionDao,
            todoDao = TestTodoDao(),
            memoDao = memoDao,
            vikunjaApi = TestVikunjaApiService(),
            memosApi = memosApi,
            tokenManager = tokenManager,
            todoAlarmScheduler = TestTodoAlarmScheduler(),
            feedbackApi = { TestFeedbackApiService() },
            json = json
        )
        repository = MemosRepository(
            apiService = memosApi,
            memoDao = memoDao,
            tokenManager = tokenManager,
            syncEngine = syncEngine
        )
    }

    @Test
    fun `syncLocalMemosToCloud uploads file attachment stamps sync tag and deletes local file on success`() = runTest {
        val tempFile = File.createTempFile("memo_sync_ok_", ".jpg")
        tempFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        try {
            val localMemo = MemoDto(
                name = "memos/local_1001",
                content = "离线撰写带图片的笔记",
                visibility = "PRIVATE",
                attachments = listOf(
                    MemoAttachmentDto(
                        name = "local_att_1",
                        filename = tempFile.name,
                        type = "image/jpeg",
                        externalLink = "file://${tempFile.absolutePath}"
                    )
                )
            )
            memoDao.insertMemo(localMemo.toEntity())

            repository.syncLocalMemosToCloud()

            assertEquals(1, memosApi.uploadAttachmentCalls)
            assertEquals(1, memosApi.createMemoCalls)
            val createdReq = memosApi.createdRequests.single()
            assertTrue(createdReq.content.contains("<!--sync:"))
            assertEquals(1, createdReq.attachments.size)
            assertEquals("attachments/${tempFile.name}", createdReq.attachments.single().name)
            assertTrue(memoDao.getLocalMemos().isEmpty())
            assertTrue(memoDao.memos.keys.any { it.startsWith("memos/remote_") })
            assertTrue(pendingActionDao.actions.isEmpty())
            assertFalse(tempFile.exists())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `syncLocalMemosToCloud preserves local memo and attachment file when createMemo fails`() = runTest {
        val tempFile = File.createTempFile("memo_sync_fail_", ".jpg")
        tempFile.writeBytes(byteArrayOf(9, 8, 7))
        try {
            val localMemo = MemoDto(
                name = "memos/local_1002",
                content = "断网待上传图片",
                visibility = "PRIVATE",
                attachments = listOf(
                    MemoAttachmentDto(
                        name = "local_att_2",
                        filename = tempFile.name,
                        type = "image/jpeg",
                        externalLink = "file://${tempFile.absolutePath}"
                    )
                )
            )
            memoDao.insertMemo(localMemo.toEntity())
            memosApi.createMemoException = IOException("network timeout")

            repository.syncLocalMemosToCloud()

            assertEquals(1, memosApi.uploadAttachmentCalls)
            assertEquals(1, memosApi.createMemoCalls)
            assertEquals(1, memoDao.getLocalMemos().size)
            assertEquals(1, pendingActionDao.actions.size)
            assertTrue(tempFile.exists())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `refreshMemos continues pagination past empty page when nextPageToken is non-blank`() = runTest {
        memosApi.pagedResponses.addLast(
            MemosResponse(
                memos = emptyList(),
                nextPageToken = "page_2"
            )
        )
        memosApi.pagedResponses.addLast(
            MemosResponse(
                memos = listOf(
                    MemoDto(
                        name = "memos/remote_page2",
                        content = "第二页真实数据",
                        creator = "users/1"
                    )
                ),
                nextPageToken = null
            )
        )

        val result = repository.refreshMemos()
        assertTrue(result.isSuccess)
        val fetched = result.getOrThrow()
        assertEquals(1, fetched.size)
        assertEquals("memos/remote_page2", fetched.single().name)
        assertTrue(memoDao.memos.containsKey("memos/remote_page2"))
    }

    @Test
    fun `deleteMemo does not delete local cache or enqueue action on HTTP 401 or 403`() = runTest {
        val remoteMemo = MemoEntity(
            name = "memos/remote_protected",
            content = "禁止误删的内容",
            visibility = "PRIVATE",
            pinned = false,
            createTime = null,
            updateTime = null,
            tagsString = "",
            attachmentsJson = "[]",
            creator = "users/1",
            creatorName = "tester"
        )
        memoDao.insertMemo(remoteMemo)

        memosApi.deleteResponseFactory = {
            Response.error(401, """{"message":"unauthenticated"}""".toResponseBody("application/json".toMediaTypeOrNull()))
        }
        val unauthorized = repository.deleteMemo("memos/remote_protected")
        assertTrue(unauthorized.isFailure)
        assertTrue(memoDao.memos.containsKey("memos/remote_protected"))
        assertTrue(pendingActionDao.actions.isEmpty())

        memosApi.deleteResponseFactory = {
            Response.error(403, """{"message":"forbidden"}""".toResponseBody("application/json".toMediaTypeOrNull()))
        }
        val forbidden = repository.deleteMemo("memos/remote_protected")
        assertTrue(forbidden.isFailure)
        assertTrue(memoDao.memos.containsKey("memos/remote_protected"))
        assertTrue(pendingActionDao.actions.isEmpty())
    }

    @Test
    fun `dead letter DELETE action does not keep hiding remote memo on refresh`() = runTest {
        pendingActionDao.insertAction(
            PendingActionEntity(
                actionId = 1L,
                entityType = "MEMO",
                actionType = "DELETE",
                localEntityId = "memos/remote_resurfaced",
                isDeadLetter = true
            )
        )
        memosApi.pagedResponses.addLast(
            MemosResponse(
                memos = listOf(
                    MemoDto(
                        name = "memos/remote_resurfaced",
                        content = "死信删除不应永远屏蔽该云端便签",
                        creator = "users/1"
                    )
                ),
                nextPageToken = null
            )
        )

        val result = repository.refreshMemos()
        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertTrue(memoDao.memos.containsKey("memos/remote_resurfaced"))
    }

    @Test
    fun `recently synced memo protection window accepts refresh start timestamp across slow refresh`() = runTest {
        val localMemo = MemoDto(
            name = "memos/local_recent",
            content = "刚刚离线同步成功的新日记"
        )
        memoDao.insertMemo(localMemo.toEntity())
        val syncActionId = syncEngine.enqueueAction(
            entityType = "MEMO",
            actionType = "CREATE",
            localEntityId = "memos/local_recent"
        )
        assertTrue(syncActionId > 0L)

        syncEngine.processPendingQueue()
        val syncedName = memoDao.memos.keys.first { it.startsWith("memos/remote_") }
        val refreshStartMillis = System.currentTimeMillis() + 45_000L

        // 默认 30s 窗口在慢刷新后会漏掉，但基于 refreshStartMillis - 30s 的窗口仍应保留
        assertTrue(syncEngine.getRecentlySyncedMemoNames(sinceMillis = refreshStartMillis - 60_000L).contains(syncedName))
    }

    @Test
    fun `updateMemo preserves hidden sync tag when edited from displayContent`() = runTest {
        val rawRemoteContent = "旧日记内容\n<!--sync:memo-uuid-777-->"
        memoDao.insertMemo(
            MemoEntity(
                name = "memos/777",
                content = rawRemoteContent,
                creator = "users/1",
                creatorName = "tester",
                visibility = "PRIVATE",
                tagsString = "",
                pinned = false,
                createTime = "2026-11-14T10:00:00Z",
                updateTime = "2026-11-14T10:00:00Z"
            )
        )

        val remoteResult = repository.updateMemo(
            name = "memos/777",
            content = "编辑后的云端日记",
            visibility = "PRIVATE"
        )
        assertTrue(remoteResult.isSuccess)
        val remoteUpdated = remoteResult.getOrThrow()
        assertEquals("编辑后的云端日记\n<!--sync:memo-uuid-777-->", remoteUpdated.content)
        assertEquals("编辑后的云端日记", remoteUpdated.displayContent)

        val localResult = repository.updateMemo(
            name = "memos/local_778",
            content = "本地编辑日记",
            visibility = "PRIVATE"
        )
        // 未预先插入 local_778 时应失败；插入带 sync tag 的本地草稿后应保留标记
        assertTrue(localResult.isFailure)
        memoDao.insertMemo(
            MemoEntity(
                name = "memos/local_778",
                content = "旧本地内容\n<!--sync:local-sync-778-->",
                creator = "users/1",
                creatorName = "tester",
                visibility = "PRIVATE",
                tagsString = "",
                pinned = false,
                createTime = "2026-11-14T10:00:00Z",
                updateTime = "2026-11-14T10:00:00Z"
            )
        )
        val localUpdated = repository.updateMemo(
            name = "memos/local_778",
            content = "新本地日记",
            visibility = "PUBLIC"
        )
        assertTrue(localUpdated.isSuccess)
        assertEquals("新本地日记\n<!--sync:local-sync-778-->", localUpdated.getOrThrow().content)
        assertEquals("新本地日记", localUpdated.getOrThrow().displayContent)
    }

    @Test
    fun `updateMemo enqueues MEMO UPDATE on transient network error and replays via syncEngine (W2 Issue 117)`() = runTest {
        memoDao.insertMemo(
            MemoEntity(
                name = "memos/888",
                content = "原始正文\n<!--sync:memo-uuid-888-->",
                creator = "users/1",
                creatorName = "tester",
                visibility = "PRIVATE",
                tagsString = "",
                pinned = false,
                createTime = "2026-11-18T08:00:00Z",
                updateTime = "2026-11-18T08:00:00Z"
            )
        )

        memosApi.updateMemoException = IOException("Simulated timeout")
        val offlineRes = repository.updateMemo(
            name = "memos/888",
            content = "离线编辑后的正文",
            visibility = "PUBLIC"
        )
        assertTrue("Transient update error must succeed optimistically & queue", offlineRes.isSuccess)
        assertEquals("离线编辑后的正文\n<!--sync:memo-uuid-888-->", memoDao.memos["memos/888"]?.content)
        assertEquals(1, pendingActionDao.actions.count { it.entityType == "MEMO" && it.actionType == "UPDATE" && it.localEntityId == "memos/888" })

        memosApi.updateMemoException = null
        val syncResult = syncEngine.processPendingQueue()
        assertEquals(1, syncResult.successCount)
        assertTrue(pendingActionDao.getAllPendingActions().isEmpty())
        assertEquals(1, memosApi.updatedRequests.size)
        assertEquals("memos/888", memosApi.updatedRequests.first().first)
        assertEquals("离线编辑后的正文\n<!--sync:memo-uuid-888-->", memosApi.updatedRequests.first().second.content)
        assertEquals("PUBLIC", memosApi.updatedRequests.first().second.visibility)
    }

    @Test
    fun `updateMemo returns failure without enqueueing on permanent HTTP 413 error (W2 Issue 117)`() = runTest {
        memoDao.insertMemo(
            MemoEntity(
                name = "memos/889",
                content = "原始内容",
                creator = "users/1",
                creatorName = "tester",
                visibility = "PRIVATE",
                tagsString = "",
                pinned = false,
                createTime = "2026-11-18T08:00:00Z",
                updateTime = "2026-11-18T08:00:00Z"
            )
        )

        memosApi.updateMemoException = retrofit2.HttpException(
            Response.error<Any>(413, "".toResponseBody("text/plain".toMediaTypeOrNull()))
        )
        val res = repository.updateMemo("memos/889", "过大内容", "PRIVATE")
        assertTrue(res.isFailure)
        assertEquals("原始内容", memoDao.memos["memos/889"]?.content)
        assertTrue(pendingActionDao.actions.isEmpty())
    }

    @Test
    fun `dead-lettered MEMO DELETE stops hiding cloud memo on full refreshMemos (W1 Issue 116)`() = runTest {
        val targetMemo = MemoDto(name = "memos/cloud_901", content = "Cloud memo")
        memoDao.insertMemo(targetMemo.toEntity())
        memosApi.deleteResponseFactory = {
            Response.error(500, "".toResponseBody("text/plain".toMediaTypeOrNull()))
        }

        val delRes = repository.deleteMemo("memos/cloud_901")
        assertTrue(delRes.isSuccess)
        assertFalse(memoDao.memos.containsKey("memos/cloud_901"))
        val deleteAction = pendingActionDao.actions.single { it.entityType == "MEMO" && it.actionType == "DELETE" }

        // Transition DELETE to dead letter after exhausting retries
        pendingActionDao.markDeadLetter(deleteAction.actionId, "Exceeded transient retry limit", "Exceeded transient retry limit")

        // Next full refresh sees cloud still has memos/cloud_901 -> restores visibility cleanly
        memosApi.pagedResponses.addLast(MemosResponse(memos = listOf(targetMemo), nextPageToken = null))
        val refreshRes = repository.refreshMemos()
        assertTrue(refreshRes.isSuccess)
        assertTrue(
            "Dead-lettered DELETE must NOT permanently hide existing cloud memo on refresh",
            memoDao.memos.containsKey("memos/cloud_901")
        )
    }

    @Test
    fun `updateMemo rejects cloud memo when memos token is blank while still allowing local draft edits (N3)`() = runTest {
        tokenManager.memosToken = ""
        val cloudEntity = MemoDto(name = "memos/cloud_808", content = "云端原稿", creator = "users/1").toEntity()
        val localEntity = MemoDto(name = "memos/local_808", content = "本地草稿").toEntity()
        memoDao.insertMemo(cloudEntity)
        memoDao.insertMemo(localEntity)

        val cloudUpdate = repository.updateMemo("memos/cloud_808", "未登录改云端", "PRIVATE")
        assertTrue("未登录禁止篡改云端日记并伪装成功", cloudUpdate.isFailure)
        assertEquals("云端原稿", memoDao.memos["memos/cloud_808"]?.content)

        val localUpdate = repository.updateMemo("memos/local_808", "修改本地草稿", "PRIVATE")
        assertTrue("本地草稿离线编辑应允许保存", localUpdate.isSuccess)
        assertEquals("修改本地草稿", memoDao.memos["memos/local_808"]?.content)
    }

    @Test
    fun `uploadOrStageAttachment stages file on failure and createMemo queues offline instead of sending file URI remotely (11-22 W1)`() = runTest {
        val dir = kotlin.io.path.createTempDirectory("memo_stage_test").toFile()
        memosApi.uploadAttachmentException = IOException("Simulated 502 upload outage")

        val stagedRes = repository.uploadOrStageAttachment(
            localImagesDir = dir,
            filename = "photo.jpg",
            mimeType = "image/jpeg",
            base64Content = "AAAA",
            rawBytes = byteArrayOf(10, 20, 30)
        )
        assertTrue(stagedRes.isSuccess)
        val stagedDto = stagedRes.getOrThrow()
        assertTrue("上传失败必须落盘生成 file:// 占位供离线队列重传", stagedDto.externalLink?.startsWith("file://") == true)

        val createRes = repository.createMemo(
            content = "带图降级测试",
            visibility = "PRIVATE",
            attachments = listOf(stagedDto)
        )
        assertTrue(createRes.isSuccess)
        assertEquals("含 file:// 占位附件绝不能直调在线 createMemo", 0, memosApi.createMemoCalls)
        assertEquals(1, pendingActionDao.actions.count { it.entityType == "MEMO" && it.actionType == "CREATE" })
        dir.deleteRecursively()
    }

    @Test
    fun `DiarySubmitGate blocks concurrent duplicate plain-text diary submission until released (11-23 N1)`() {
        val gate = online.liukoushuiblog.hub.ui.memos.DiarySubmitGate()
        assertTrue(gate.tryAcquire())
        assertFalse("提交流程未结束前连点第二次必须拦截", gate.tryAcquire())
        gate.release()
        assertTrue(gate.tryAcquire())
    }

    @Test
    fun `manual weather selection is preserved across background weather refreshes (11-30 W1)`() {
        val initialAuto = "北京 · ☀️ 晴"
        val afterManual = online.liukoushuiblog.hub.ui.memos.applyManualWeatherSelection(initialAuto, "🌧 中雨")
        assertEquals("北京 · 🌧 中雨", afterManual)

        // 用户未手动微调前，允许随自动刷新同步
        assertEquals(
            "上海 · ☁️ 多云",
            online.liukoushuiblog.hub.ui.memos.resolveDiaryWeatherState(initialAuto, "上海 · ☁️ 多云", weatherManuallyTouched = false)
        )

        // 用户微调天气后，后台定位/刷新返回不得静默回退
        assertEquals(
            "北京 · 🌧 中雨",
            online.liukoushuiblog.hub.ui.memos.resolveDiaryWeatherState(afterManual, "北京 · ☀️ 晴", weatherManuallyTouched = true)
        )
    }

    @Test
    fun `camera cache cleanup prunes cancelled orphans and submitted photos while keeping active drafts (11-30 N2)`() {
        val cameraDir = kotlin.io.path.createTempDirectory("camera_photos_test").toFile()
        val cancelledZeroByte = java.io.File(cameraDir, "camera_1001.jpg").apply { createNewFile() }
        val orphanRetake = java.io.File(cameraDir, "camera_1002.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val activeDraft = java.io.File(cameraDir, "camera_1003.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val activeUris = setOf("content://online.liukoushuiblog.hub.fileprovider/cache/camera_photos/camera_1003.jpg")
        online.liukoushuiblog.hub.ui.memos.cleanupUnusedCameraPhotos(cameraDir, activeUris)

        assertFalse("取消拍摄留下的 0 字节文件应被回收", cancelledZeroByte.exists())
        assertFalse("未引用的重拍旧文件应被回收", orphanRetake.exists())
        assertTrue("当前仍在编辑选中的照片应保留", activeDraft.exists())

        online.liukoushuiblog.hub.ui.memos.deleteSubmittedCameraPhotos(cameraDir, activeUris.toList())
        assertFalse("投稿成功后临时拍照原图必须回收", activeDraft.exists())
        cameraDir.deleteRecursively()
    }

    @Test
    fun `deleteMemo on unsynced local draft cleans up staged local attachment files (11-30 Issue 114)`() = runTest {
        val localDir = kotlin.io.path.createTempDirectory("local_memo_delete_cleanup").toFile()
        val stagedFile = java.io.File(localDir, "draft_photo.jpg").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val localName = "memos/local_draft_delete_1"

        memoDao.insertMemo(
            MemoDto(
                name = localName,
                content = "待删除的本地草稿日记",
                visibility = "PRIVATE",
                attachments = listOf(
                    MemoAttachmentDto(filename = "draft_photo.jpg", externalLink = "file://${stagedFile.absolutePath}")
                )
            ).toEntity()
        )
        assertTrue(stagedFile.exists())

        val res = repository.deleteMemo(localName)
        assertTrue(res.isSuccess)
        assertFalse(memoDao.memos.containsKey(localName))
        assertFalse("删除未同步本地日记必须回收 filesDir 中的暂存原图", stagedFile.exists())
        localDir.deleteRecursively()
    }

    @Test
    fun `createMemo embeds clientSyncKey before direct call so timeout fallback reconciles without duplicate (2026-12-08 W1)`() = runTest {
        // 模拟：首次直提在服务端已落库（savedOnServer），但响应返回前发生 SocketTimeoutException
        val savedOnServer = mutableListOf<MemoDto>()
        memosApi.createMemoException = java.net.SocketTimeoutException("Read timed out")
        memosApi.onCreateMemoCaptured = { req ->
            savedOnServer.add(
                MemoDto(
                    name = "memos/remote_committed_1",
                    content = req.content,
                    visibility = req.visibility,
                    creator = "users/1"
                )
            )
        }
        memosApi.filterMatchSource = savedOnServer

        val directFallback = repository.createMemo("今天傍晚雨后散步", "PRIVATE", emptyList())
        assertTrue("超时后应无缝暂存本地并入队", directFallback.isSuccess)
        assertEquals(1, memosApi.createMemoCalls)

        val directContent = memosApi.createdRequests.single().content
        val syncTagMatch = Regex("""<!--sync:([a-zA-Z0-9_-]+)-->""").find(directContent)
        assertNotNull("直提请求正文必须预先携带 <!--sync:...--> 幂等标记", syncTagMatch)
        val syncKey = syncTagMatch!!.groupValues[1]

        val queued = pendingActionDao.actions.single()
        assertEquals("MEMO", queued.entityType)
        assertEquals("CREATE", queued.actionType)
        assertTrue(
            "入队 payload 必须透传直提同一 clientSyncKey，禁止生成第二个新 key",
            queued.payloadJson.contains(syncKey)
        )

        // 恢复网络，重置异常，引擎重放应通过 getMemos 对账直接命中 savedOnServer，绝不再调一次 createMemo
        memosApi.createMemoException = null
        val syncResult = syncEngine.processPendingQueue()
        assertEquals(1, syncResult.successCount)
        assertEquals("对账命中已落库日记，不得再次发起 createMemo 制造重复", 1, memosApi.createMemoCalls)
        assertEquals(1, savedOnServer.size)
        assertTrue(pendingActionDao.actions.isEmpty())
    }

    @Test
    fun `local-only memo sets explicit local creator identity instead of null (Issue 100)`() = runTest {
        tokenManager.memosToken = ""
        val created = repository.createMemo("离线无号日记", "PRIVATE", emptyList()).getOrThrow()
        assertEquals("local", created.creator)
        assertEquals("本地日记", created.creatorName)
        val stored = memoDao.memos[created.name]
        assertEquals("local", stored?.creator)
        assertEquals("本地日记", stored?.creatorName)
    }

    @Test
    fun `cleanupOrphanLocalImages removes stale unreferenced files while keeping referenced and queued files (Issue 99)`() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("memos_orphan_test").toFile()
        try {
            val nowMs = 1_700_000_000_000L
            val eightDaysAgo = nowMs - 8L * 24 * 60 * 60 * 1000L
            val twoDaysAgo = nowMs - 2L * 24 * 60 * 60 * 1000L

            val staleOrphan = File(tempDir, "stale_orphan.jpg").apply {
                writeText("orphan")
                setLastModified(eightDaysAgo)
            }
            val freshUnreferenced = File(tempDir, "fresh_draft.jpg").apply {
                writeText("fresh")
                setLastModified(twoDaysAgo)
            }
            val referencedByRoom = File(tempDir, "room_ref.jpg").apply {
                writeText("room")
                setLastModified(eightDaysAgo)
            }
            val referencedByQueue = File(tempDir, "queue_ref.jpg").apply {
                writeText("queue")
                setLastModified(eightDaysAgo)
            }

            memoDao.insertMemo(
                MemoEntity(
                    name = "memos/local_1",
                    content = "local",
                    visibility = "PRIVATE",
                    pinned = false,
                    createTime = null,
                    updateTime = null,
                    tagsString = "",
                    attachmentsJson = json.encodeToString(
                        kotlinx.serialization.builtins.ListSerializer(MemoAttachmentDto.serializer()),
                        listOf(MemoAttachmentDto(filename = "room_ref.jpg", externalLink = "file://${referencedByRoom.absolutePath}"))
                    )
                )
            )
            pendingActionDao.insertAction(
                PendingActionEntity(
                    entityType = "MEMO",
                    actionType = "CREATE",
                    localEntityId = "memos/local_2",
                    payloadJson = """{"tempFilesToDelete":[${json.encodeToString(kotlinx.serialization.serializer<String>(), referencedByQueue.absolutePath)}]}"""
                )
            )

            val deletedCount = repository.cleanupOrphanLocalImages(
                localImagesDir = tempDir,
                nowMs = nowMs
            )

            assertEquals(1, deletedCount)
            assertFalse("超过 7 天且无引用的孤儿文件应被清理", staleOrphan.exists())
            assertTrue("7 天内的未引用草稿应保留", freshUnreferenced.exists())
            assertTrue("Room 日记引用的旧图绝不能被清理", referencedByRoom.exists())
            assertTrue("离线同步队列引用的旧图绝不能被清理", referencedByQueue.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private class TestPendingActionDao : PendingActionDao {
        val actions = mutableListOf<PendingActionEntity>()
        private var nextId = 1L

        override fun getAllPendingActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(actions.filter { !it.isDeadLetter })
        override suspend fun getAllPendingActions(): List<PendingActionEntity> = actions.filter { !it.isDeadLetter }
        override fun getPendingCountFlow(): Flow<Int> = flowOf(actions.count { !it.isDeadLetter })
        override fun getDeadLetterActionsFlow(): Flow<List<PendingActionEntity>> = flowOf(actions.filter { it.isDeadLetter })
        override suspend fun getAllDeadLetterActions(): List<PendingActionEntity> = actions.filter { it.isDeadLetter }
        override fun getDeadLetterCountFlow(): Flow<Int> = flowOf(actions.count { it.isDeadLetter })
        override suspend fun insertAction(action: PendingActionEntity): Long {
            val id = if (action.actionId == 0L) nextId++ else action.actionId
            val item = action.copy(actionId = id)
            actions.removeAll { it.actionId == id }
            actions.add(item)
            return id
        }
        override suspend fun deleteActionById(actionId: Long) { actions.removeAll { it.actionId == actionId } }
        override suspend fun updateRetry(actionId: Long, error: String?) {}
        override suspend fun updateTransientRetry(actionId: Long, transientRetryCount: Int, error: String?) {}
        override suspend fun updateLastError(actionId: Long, error: String?) {}
        override suspend fun updatePayloadJson(actionId: Long, payloadJson: String) {}
        override suspend fun markDeadLetter(actionId: Long, error: String?, reason: String?) {
            val idx = actions.indexOfFirst { it.actionId == actionId }
            if (idx != -1) actions[idx] = actions[idx].copy(isDeadLetter = true, lastError = error, deadLetterReason = reason)
        }
        override suspend fun retryDeadLetter(actionId: Long, resetCreatedAt: Long) {}
        override suspend fun retryAllDeadLetters(resetCreatedAt: Long) {}
        override suspend fun clearAllDeadLetters() {}
        override suspend fun getPendingActionsByEntityType(entityType: String): List<PendingActionEntity> =
            actions.filter { it.entityType == entityType }
        override suspend fun getDeadLetterTodoIds(): List<String> = emptyList()
        override suspend fun getAllReferencedTodoIds(): List<String> = emptyList()
        override suspend fun getReferencedDeleteMemoIds(): List<String> =
            actions.filter { it.entityType == "MEMO" && it.actionType == "DELETE" && !it.isDeadLetter }
                .map { it.localEntityId }
                .distinct()
        override suspend fun remapTodoEntityId(oldId: String, newId: String) {}
        override suspend fun remapMemoEntityId(oldId: String, newId: String) {}
    }

    private class TestMemoDao : MemoDao {
        val memos = linkedMapOf<String, MemoEntity>()

        override fun getAllMemos(): Flow<List<MemoEntity>> = flowOf(memos.values.toList())
        override suspend fun insertMemos(memos: List<MemoEntity>) { memos.forEach { this.memos[it.name] = it } }
        override suspend fun insertMemo(memo: MemoEntity) { memos[memo.name] = memo }
        override suspend fun deleteByName(name: String) { memos.remove(name) }
        override suspend fun clearRemoteMemos() { memos.entries.removeAll { !it.key.startsWith("memos/local_") } }
        override suspend fun clearRemoteMemosExcept(preservedNames: List<String>) {
            memos.entries.removeAll { !it.key.startsWith("memos/local_") && it.key !in preservedNames }
        }
        override suspend fun getLocalMemos(): List<MemoEntity> = memos.values.filter { it.name.startsWith("memos/local_") }
        override suspend fun searchMemos(query: String): List<MemoEntity> = memos.values.filter { it.content.contains(query) }
        override suspend fun clearAll() { memos.clear() }
    }

    private class TestTodoDao : TodoDao {
        override fun getAllTodosFlow(): Flow<List<TodoEntity>> = flowOf(emptyList())
        override suspend fun getAllTodos(): List<TodoEntity> = emptyList()
        override suspend fun getActiveTodos(): List<TodoEntity> = emptyList()
        override suspend fun countAllTodos(): Int = 0
        override suspend fun countActiveTodos(): Int = 0
        override suspend fun insertAll(todos: List<TodoEntity>) {}
        override suspend fun insert(todo: TodoEntity) {}
        override suspend fun insertPendingAction(action: PendingActionEntity): Long = 0L
        override suspend fun deletePendingActionById(actionId: Long) {}
        override suspend fun remapTodoPendingActions(oldId: String, newId: String) {}
        override suspend fun getTodoById(id: Long): TodoEntity? = null
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteByIds(ids: List<Long>) {}
        override suspend fun searchTodos(query: String): List<TodoEntity> = emptyList()
        override suspend fun clearAll() {}
    }

    private class TestMemosApiService : MemosApiService {
        val pagedResponses = ArrayDeque<MemosResponse>()
        val createdRequests = mutableListOf<CreateMemoRequest>()
        val updatedRequests = mutableListOf<Pair<String, UpdateMemoRequest>>()
        var uploadAttachmentCalls = 0
        var createMemoCalls = 0
        var createMemoException: Exception? = null
        var onCreateMemoCaptured: ((CreateMemoRequest) -> Unit)? = null
        var filterMatchSource: List<MemoDto>? = null
        var uploadAttachmentException: Exception? = null
        var updateMemoException: Exception? = null
        var deleteResponseFactory: (String) -> Response<Unit> = { Response.success(Unit) }

        override suspend fun getUsers(): ListUsersResponse =
            ListUsersResponse(users = listOf(UserDto(name = "users/1", username = "tester", role = "USER")))
        override suspend fun createUser(request: CreateUserRequest): UserDto = UserDto(name = "users/1", username = request.username)
        override suspend fun signIn(request: SignInRequest): SignInResponse =
            SignInResponse(user = UserDto(name = "users/1", username = request.passwordCredentials.username))
        override suspend fun createPersonalAccessToken(user: String, request: CreatePersonalAccessTokenRequest): CreatePersonalAccessTokenResponse =
            CreatePersonalAccessTokenResponse(token = "pat_123")
        override suspend fun getMemos(pageSize: Int, pageToken: String?, filter: String?): MemosResponse {
            if (!filter.isNullOrBlank() && filterMatchSource != null) {
                val tag = Regex("""<!--sync:([a-zA-Z0-9_-]+)-->""").find(filter)?.value
                val matched = filterMatchSource!!.filter { m -> tag == null || m.content.contains(tag) }
                return MemosResponse(memos = matched)
            }
            return if (pagedResponses.isNotEmpty()) pagedResponses.removeFirst() else MemosResponse()
        }
        override suspend fun createMemo(request: CreateMemoRequest): MemoDto {
            createMemoCalls++
            createdRequests.add(request)
            onCreateMemoCaptured?.invoke(request)
            createMemoException?.let { throw it }
            return MemoDto(
                name = "memos/remote_${createMemoCalls}",
                content = request.content,
                visibility = request.visibility,
                attachments = request.attachments,
                creator = "users/1"
            )
        }
        override suspend fun uploadAttachment(request: CreateAttachmentRequest): MemoAttachmentDto {
            uploadAttachmentCalls++
            uploadAttachmentException?.let { throw it }
            return MemoAttachmentDto(
                name = "attachments/${request.filename}",
                filename = request.filename,
                type = request.type
            )
        }
        override suspend fun updateMemo(name: String, request: UpdateMemoRequest): MemoDto {
            updateMemoException?.let { throw it }
            updatedRequests.add(name to request)
            return MemoDto(name = name, content = request.content, visibility = request.visibility)
        }
        override suspend fun deleteMemo(name: String): Response<Unit> = deleteResponseFactory(name)
    }

    private class TestVikunjaApiService : VikunjaApiService {
        override suspend fun getAllTasks(page: Int, perPage: Int, sortBy: List<String>, orderBy: List<String>, s: String?): List<VikunjaTaskDto> = emptyList()
        override suspend fun getTask(taskId: Long): VikunjaTaskDto = VikunjaTaskDto(id = taskId, title = "t")
        override suspend fun updateTask(taskId: Long, task: VikunjaTaskDto): VikunjaTaskDto = task
        override suspend fun createTask(projectId: Long, newTask: VikunjaTaskDto): VikunjaTaskDto = newTask.copy(id = 1L)
        override suspend fun deleteTask(taskId: Long) {}
    }

    private class TestFeedbackApiService : FeedbackApiService {
        override suspend fun submitFeedback(request: FeedbackRequest): Response<FeedbackResponse> =
            Response.success(FeedbackResponse(code = 0, message = "ok"))
        override suspend fun getFeedbackList(limit: Int, cursor: String?, status: String?, type: String?, since: String?): Response<FeedbackListResponse> =
            Response.success(FeedbackListResponse(code = 0, count = 0))
    }

    private class TestTokenManager : TokenManager() {
        var memosToken: String = "memos_token"
        override fun getCachedVikunjaToken(): String = "vk_token"
        override suspend fun getVikunjaToken(): String = "vk_token"
        override fun getCachedMemosToken(): String = memosToken
        override suspend fun getMemosToken(): String = memosToken
        override fun getCachedMemosUserId(): String = "users/1"
        override fun getCachedMemosUsername(): String = "tester"
        override fun getCachedMemosUserRole(): String = "USER"
    }

    private class TestTodoAlarmScheduler : TodoAlarmScheduler()
}
