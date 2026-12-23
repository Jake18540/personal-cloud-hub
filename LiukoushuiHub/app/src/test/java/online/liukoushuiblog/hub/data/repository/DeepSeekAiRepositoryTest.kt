package online.liukoushuiblog.hub.data.repository

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.model.AiTodoExtractionResult
import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import online.liukoushuiblog.hub.data.api.DeepSeekApiService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekAiRepositoryTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Test
    fun testExtractJsonPayloadFromPureJson() {
        val raw = """{"title":"参加会议","description":"周五下午开会","priority":2,"dueDate":"2026-11-07"}"""
        val extracted = DeepSeekAiRepository.extractJsonPayload(raw)
        assertEquals(raw, extracted)
        val parsed = json.decodeFromString<AiTodoExtractionResult>(extracted)
        assertEquals("参加会议", parsed.title)
        assertEquals(2, parsed.priority)
    }

    @Test
    fun testExtractJsonPayloadFromMarkdownCodeBlock() {
        val raw = """
            ```json
            {
              "title": "购买车票",
              "description": "买高铁票回家",
              "priority": 1,
              "dueDate": null
            }
            ```
        """.trimIndent()
        val extracted = DeepSeekAiRepository.extractJsonPayload(raw)
        val parsed = json.decodeFromString<AiTodoExtractionResult>(extracted)
        assertEquals("购买车票", parsed.title)
        assertEquals(1, parsed.priority)
    }

    @Test
    fun testExtractJsonPayloadWithConversationalPrefixAndSuffix() {
        val raw = """
            好的，已为您分析该便签并提炼如下任务：
            ```json
            {
              "title": "提交实验报告",
              "description": "电子电路第四次实验",
              "priority": 3,
              "dueDate": "2026-11-10"
            }
            ```
            如有更多便签，请随时告知。
        """.trimIndent()
        val extracted = DeepSeekAiRepository.extractJsonPayload(raw)
        val parsed = json.decodeFromString<AiTodoExtractionResult>(extracted)
        assertEquals("提交实验报告", parsed.title)
        assertEquals(3, parsed.priority)
        assertEquals("2026-11-10", parsed.dueDate)
    }

    @Test
    fun testChatWithImageSendsMultimodalPayloadAndParsesReply() = runBlocking {
        var capturedRequestJson = ""
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedRequestJson = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"content":"图片显示周四早上8:30有Course B (Sample)课。"}}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()

        val fakeTokenManager = object : TokenManager() {
            override fun getCachedAiBaseUrl(): String = "https://magpie.example.com/v1"
            override fun getCachedDeepSeekApiKey(): String = "sk-test-vision"
            override fun getCachedDeepSeekModel(): String = "gpt-4o-mini"
        }
        val repo = DeepSeekAiRepository(
            object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse = error("unused")
            },
            fakeTokenManager,
            json,
            okHttp
        )

        val reply = repo.chatWithImage(
            userPrompt = "这张课表里周四几点上课？",
            base64Image = "QUJD",
            mimeType = "image/jpeg"
        ).getOrThrow()

        assertTrue(reply.contains("周四早上8:30"))
        assertTrue(capturedRequestJson.contains("\"image_url\""))
        assertTrue(capturedRequestJson.contains("data:image/jpeg;base64,QUJD"))
    }

    @Test
    fun testChatWithImagesSendsMultipleImageParts() = runBlocking {
        var capturedRequestJson = ""
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedRequestJson = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"choices":[{"message":{"content":"两张图片都看到了。"}}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()

        val fakeTokenManager = object : TokenManager() {
            override fun getCachedAiBaseUrl(): String = "https://magpie.example.com/v1"
            override fun getCachedDeepSeekApiKey(): String = "sk-test-vision"
            override fun getCachedDeepSeekModel(): String = "gpt-4o-mini"
        }
        val repo = DeepSeekAiRepository(
            object : DeepSeekApiService {
                override suspend fun createChatCompletion(
                    authorization: String?,
                    request: DeepSeekChatRequest
                ): DeepSeekChatResponse = error("unused")
            },
            fakeTokenManager,
            json,
            okHttp
        )

        val reply = repo.chatWithImages(
            userPrompt = "这两张图片有什么不同？",
            images = listOf("QUJD" to "image/jpeg", "REVG" to "image/png")
        ).getOrThrow()

        assertTrue(reply.contains("两张图片"))
        assertTrue(capturedRequestJson.contains("data:image/jpeg;base64,QUJD"))
        assertTrue(capturedRequestJson.contains("data:image/png;base64,REVG"))
        assertEquals(2, capturedRequestJson.split("\"type\":\"image_url\"").size - 1)
    }
}
