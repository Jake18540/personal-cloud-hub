package online.liukoushuiblog.hub

import androidx.room.Database
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.database.AppDatabase
import online.liukoushuiblog.hub.core.database.TodoEntity
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator
import online.liukoushuiblog.hub.core.notification.FocusTimerStatus
import online.liukoushuiblog.hub.core.notification.LiveUpdateCapsuleAdapter
import online.liukoushuiblog.hub.core.notification.TodoAlarmScheduler
import online.liukoushuiblog.hub.core.sync.OpsHealthAlertEvaluator
import online.liukoushuiblog.hub.data.model.AppUpdateInfo
import online.liukoushuiblog.hub.data.model.CompactTodoBatchResult
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.model.MemosResponse
import online.liukoushuiblog.hub.data.model.NoticeConfigResponse
import online.liukoushuiblog.hub.data.model.OpsRemoteHealthDto
import online.liukoushuiblog.hub.data.model.VikunjaTaskDto
import online.liukoushuiblog.hub.data.model.toDomain
import online.liukoushuiblog.hub.data.model.toVikunjaDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Release 变体运行期等价冒烟测试集 (#7 / 问题 98)：
 * 覆盖 R8 最易裁剪或失真的 4 条核心链路（组件/反射入口、Kotlinx 序列化、Room v11 实体/Schema、通知与闹钟调度）。
 */
class ReleaseSmokeTest {

    private val prodJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Test
    fun `smoke 1 - core entrypoints receivers workers and security manifest flags remain intact`() {
        val requiredClasses = listOf(
            "online.liukoushuiblog.hub.MainActivity",
            "online.liukoushuiblog.hub.HubApplication",
            "online.liukoushuiblog.hub.core.database.AppDatabase",
            "online.liukoushuiblog.hub.core.sync.OfflineSyncWorker",
            "online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker",
            "online.liukoushuiblog.hub.core.notification.BootReceiver",
            "online.liukoushuiblog.hub.core.notification.TodoAlarmReceiver",
            "online.liukoushuiblog.hub.core.notification.TodoActionReceiver",
            "online.liukoushuiblog.hub.core.notification.TodoFocusActivity",
            "online.liukoushuiblog.hub.widget.TodoWidgetReceiver",
            "online.liukoushuiblog.hub.widget.QuickCaptureWidgetReceiver",
            "online.liukoushuiblog.hub.data.api.BlogAndPublicApiService",
            "online.liukoushuiblog.hub.data.api.DeepSeekApiService",
            "online.liukoushuiblog.hub.data.api.FeedbackApiService",
            "online.liukoushuiblog.hub.data.api.MemosApiService",
            "online.liukoushuiblog.hub.data.api.VikunjaApiService"
        )
        requiredClasses.forEach { fqcn ->
            assertNotNull("关键入口类缺失: $fqcn", Class.forName(fqcn))
        }

        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).first { it.exists() }
        val manifestText = manifestFile.readText()
        assertTrue(
            "Release 清单必须强制禁用全局明文流量",
            manifestText.contains("""android:usesCleartextTraffic="false"""")
        )
        assertFalse(manifestText.contains("""android:usesCleartextTraffic="true""""))
    }

    @Test
    fun `smoke 2 - kotlinx serialization decodes real production payloads cleanly`() {
        val opsJson = """
            {
              "code": 200,
              "timestamp": 1797240000,
              "telemetry_timestamp": 1797240000,
              "vps": {
                "hostname": "ser420953624204",
                "uptime": "12天 1小时",
                "load_average": [0.42, 0.35, 0.28],
                "memory": { "used_mb": 1950, "total_mb": 3915, "usage_pct": 49.8 },
                "disks": [
                  { "mount": "/", "label": "系统盘 /", "used_gb": 8.2, "total_gb": 29.9, "free_gb": 21.7, "usage_pct": 27.4 },
                  { "mount": "/data", "label": "数据盘 /data", "used_gb": 9.4, "total_gb": 29.4, "free_gb": 18.5, "usage_pct": 33.6 }
                ]
              },
              "backups": { "date": "2026-12-14", "ready_count": 7, "total_count": 7, "items": [] },
              "offsite_backup": { "configured": true, "status": "ok", "remote": "offsite-crypt" },
              "backup_verify": { "checked_epoch": 1797164317, "checked_at": "2026-12-14 16:30", "passed": true, "passed_count": 7, "total_count": 7, "age_days": 0.1, "stale": false }
            }
        """.trimIndent()
        val opsRemote = prodJson.decodeFromString<OpsRemoteHealthDto>(opsJson)
        assertEquals(1797240000L, opsRemote.telemetryTimestamp)
        assertEquals("ok", opsRemote.offsiteBackup?.status)

        val versionJson = """
            {
              "versionCode": 124,
              "versionName": "1.5.12",
              "changelog": "ok",
              "downloadUrl": "https://example.com/app/LiuKoushui-1.5.12.apk",
              "fileSize": 5808299,
              "sha256": "abc123",
              "publishTime": "2026-12-14 17:07",
              "history": []
            }
        """.trimIndent()
        val updateInfo = prodJson.decodeFromString<AppUpdateInfo>(versionJson)
        assertEquals("1.5.12", updateInfo.versionName)

        val noticeJson = """
            {"version":1,"notices":[{"id":"n1","priority":10,"type":"DIALOG","title":"测试公告","content":"正文"}]}
        """.trimIndent()
        val noticeConfig = prodJson.decodeFromString<NoticeConfigResponse>(noticeJson)
        assertEquals(1, noticeConfig.notices.size)

        val urgentDesc = online.liukoushuiblog.hub.data.model.syncUrgentMarker("2405班", true)
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        val taskJson = """
            {"id":8848,"title":"Course B (Sample)实验","description":"$urgentDesc","done":false,"priority":3,"due_date":"2026-12-18T00:00:00Z","repeat_after":604800,"repeat_mode":0}
        """.trimIndent()
        val taskDto = prodJson.decodeFromString<VikunjaTaskDto>(taskJson)
        val taskDomain = taskDto.toDomain()
        assertTrue(taskDomain.isUrgent)
        assertEquals(8848L, taskDomain.toVikunjaDto().id)

        val memosJson = """
            {"memos":[{"name":"memos/100","content":"今日复盘 #学习","visibility":"PRIVATE","pinned":false}]}
        """.trimIndent()
        val memosResp = prodJson.decodeFromString<MemosResponse>(memosJson)
        assertEquals("memos/100", memosResp.memos.single().name)

        val aiChatJson = """
            {"id":"chat-1","model":"deepseek-flash","choices":[{"index":0,"message":{"role":"assistant","content":"{\"items\":[{\"t\":\"交电费\",\"d\":\"2026-12-15T09:00\",\"p\":3,\"g\":[\"生活\"],\"s\":[]}]}"}}]}
        """.trimIndent()
        val chatResp = prodJson.decodeFromString<DeepSeekChatResponse>(aiChatJson)
        val compactBatch = prodJson.decodeFromString<CompactTodoBatchResult>(chatResp.choices.first().message.content)
        assertEquals("交电费", compactBatch.items.single().toParsedTodoItem().title)
    }

    @Test
    fun `smoke 3 - room v12 schema migrations and todo entity conversion remain consistent`() {
        assertEquals(10, AppDatabase.MIGRATION_10_11.startVersion)
        assertEquals(11, AppDatabase.MIGRATION_10_11.endVersion)
        assertEquals(11, AppDatabase.MIGRATION_11_12.startVersion)
        assertEquals(12, AppDatabase.MIGRATION_11_12.endVersion)

        val schemaFile = listOf(
            File("schemas/online.liukoushuiblog.hub.core.database.AppDatabase/12.json"),
            File("app/schemas/online.liukoushuiblog.hub.core.database.AppDatabase/12.json")
        ).first { it.exists() }
        val schemaText = schemaFile.readText()
        assertTrue(schemaText.contains(""""version": 12"""))
        assertTrue(schemaText.contains(""""tableName": "todos""""))
        assertTrue(schemaText.contains(""""tableName": "pending_actions""""))
        assertTrue(schemaText.contains(""""tableName": "ai_sessions""""))
        assertTrue(schemaText.contains(""""tableName": "ai_messages""""))
        assertTrue(schemaText.contains(""""tableName": "audit_log""""))

        val entity = TodoEntity(
            id = -1001L,
            title = "离线冒烟待办",
            description = "- [ ] 检查实验数据",
            done = false,
            priority = 3,
            dueDate = "2026-12-20T08:00:00Z",
            hexColor = "",
            created = "2026-12-14T10:00:00Z",
            isUrgent = true,
            repeatAfter = 0L,
            repeatMode = 0
        )
        val roundTripped = entity.toDomain().toEntity()
        assertEquals(entity.id, roundTripped.id)
        assertEquals(entity.title, roundTripped.title)
        assertEquals(entity.isUrgent, roundTripped.isUrgent)
    }

    @Test
    fun `smoke 4 - notification alarm plan and focus timer lifecycle operate without crash`() {
        FocusTimerCoordinator.resetForTest()
        try {
            val plan = TodoAlarmScheduler.buildRescheduleBatchPlan(
                todos = listOf(
                    TodoEntity(
                        id = 1L,
                        title = "未来待办",
                        description = "",
                        done = false,
                        priority = 3,
                        dueDate = "2099-01-01T08:00:00Z",
                        hexColor = "",
                        created = ""
                    ).toDomain()
                ),
                nowMillis = 1_800_000_000_000L
            )
            assertEquals(1, plan.scheduledBatch.size)

            FocusTimerCoordinator.start(null, todoId = 1L, todoTitle = "专注冒烟", durationMinutes = 25, autoTick = false)
            val state = FocusTimerCoordinator.state.value
            assertEquals(FocusTimerStatus.RUNNING, state.status)
            val spec = LiveUpdateCapsuleAdapter.buildFocusCapsuleSpec(state)
            assertTrue(spec.title.contains("专注冒烟"))

            val emptyAlerts = OpsHealthAlertEvaluator.evaluate(
                online.liukoushuiblog.hub.data.model.OpsHealthResponse(
                    telemetryTimestamp = 1_800_000_000L,
                    offsiteBackup = online.liukoushuiblog.hub.data.model.OffsiteBackupDto(
                        configured = true,
                        status = "ok",
                        lastSyncEpoch = 1_799_999_000L
                    )
                ),
                nowEpochSeconds = 1_800_000_010L
            )
            assertTrue(emptyAlerts.isEmpty())
        } finally {
            FocusTimerCoordinator.resetForTest()
        }
    }

    @Test
    fun `smoke 5 - Ktor HttpClient initializes cleanly with OkHttp engine and Kotlinx Json`() {
        val client = online.liukoushuiblog.hub.core.network.NetworkModule.provideKtorHttpClient(
            okHttpClient = okhttp3.OkHttpClient(),
            json = prodJson
        )
        assertNotNull(client)
        client.close()
    }

    @Test
    fun `smoke 6 - Koog 1_4_0 Agent runtime and LocalRagEngine remain intact`() {
        assertNotNull(Class.forName("ai.koog.agents.core.agent.AIAgent"))
        assertNotNull(Class.forName("ai.koog.prompt.executor.clients.openai.OpenAILLMClient"))
        assertNotNull(Class.forName("ai.koog.agents.core.tools.ToolRegistry"))
        assertEquals(
            "https://magpie.example.com",
            online.liukoushuiblog.hub.core.agent.AiModelRouter.normalizeGatewayBaseUrl(
                "https://magpie.example.com/v1/"
            )
        )
        assertEquals(64, online.liukoushuiblog.hub.core.rag.LocalRagEngine.encodeVector("测试向量").size)
    }
}
