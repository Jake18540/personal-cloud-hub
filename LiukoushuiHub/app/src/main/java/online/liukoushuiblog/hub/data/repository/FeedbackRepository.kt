package online.liukoushuiblog.hub.data.repository

import android.util.Log
import kotlinx.coroutines.CancellationException
import online.liukoushuiblog.hub.core.util.runCatchingCancellable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.data.api.FeedbackApiService
import online.liukoushuiblog.hub.data.model.FeedbackItem
import online.liukoushuiblog.hub.data.model.FeedbackListResponse
import online.liukoushuiblog.hub.data.model.FeedbackRequest
import online.liukoushuiblog.hub.data.model.FeedbackResponse
import retrofit2.Response
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface FeedbackSubmitResult {
    data class Success(val id: String, val url: String, val duplicate: Boolean = false) : FeedbackSubmitResult
    data class QueuedOffline(val actionId: Long) : FeedbackSubmitResult
    data class Blocked(val message: String) : FeedbackSubmitResult
    data class FieldError(val field: String, val message: String) : FeedbackSubmitResult
    data class RateLimited(val message: String) : FeedbackSubmitResult
    data class Error(val message: String) : FeedbackSubmitResult
}

@Singleton
open class FeedbackRepository @Inject constructor(
    private val apiService: FeedbackApiService,
    private val tokenManager: TokenManager,
    private val offlineSyncEngine: OfflineSyncEngine,
    private val json: Json
) {
    companion object {
        private const val TAG = "FeedbackRepository"

        fun formatCurrentIsoTime(): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("GMT+8")
            return sdf.format(Date())
        }
    }

    open suspend fun submitFeedback(request: FeedbackRequest): FeedbackSubmitResult {
        val effectiveClientId = if (request.clientId.isNullOrBlank()) {
            tokenManager.getOrCreateClientId()
        } else {
            request.clientId
        }

        val effectiveClientTime = if (request.clientTime.isNullOrBlank()) {
            formatCurrentIsoTime()
        } else {
            request.clientTime
        }

        // 幂等键必须在首次网络调用前固定，确保直提超时入队重试仍命中同一 idemp:fb:sync:<key>
        val effectiveClientSyncKey = request.clientSyncKey?.ifBlank { null }
            ?: UUID.randomUUID().toString()

        val finalRequest = request.copy(
            clientId = effectiveClientId,
            clientTime = effectiveClientTime,
            clientSyncKey = effectiveClientSyncKey
        )

        var response: Response<FeedbackResponse>? = trySubmitOnce(finalRequest)

        if (response != null) {
            val firstOutcome = interpretResponse(response)
            if (firstOutcome is FeedbackSubmitResult.RateLimited) {
                // 服务端 pending 幂等锁返回 429 + Retry-After: 3 时，按有界延迟重放同一 finalRequest 以复用已落库结果
                val retryAfterSec = response.headers()["Retry-After"]?.toLongOrNull()?.coerceIn(1L, 3L) ?: 3L
                kotlinx.coroutines.delay(retryAfterSec * 1000L)
                val replayResponse = trySubmitOnce(finalRequest)
                if (replayResponse != null) {
                    val replayOutcome = interpretResponse(replayResponse)
                    if (replayOutcome != null) {
                        return replayOutcome
                    }
                    // 5xx 降级入队
                    response = replayResponse
                } else {
                    response = null
                }
            } else if (firstOutcome != null) {
                return firstOutcome
            }
        }

        // 网络不通或服务端 5xx 时，携带同一 finalRequest (含同一 clientSyncKey) 入队离线重试队列
        val payload = json.encodeToString(finalRequest)
        val actionId = offlineSyncEngine.enqueueAction(
            entityType = "FEEDBACK",
            actionType = "CREATE",
            localEntityId = effectiveClientId,
            payloadJson = payload
        )

        return FeedbackSubmitResult.QueuedOffline(actionId)
    }

    private suspend fun trySubmitOnce(request: FeedbackRequest): Response<FeedbackResponse>? {
        return try {
            apiService.submitFeedback(request)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Direct submitFeedback network error, falling back to offline queue: ${e.message}")
            null
        }
    }

    private fun interpretResponse(response: Response<FeedbackResponse>): FeedbackSubmitResult? {
        if (response.isSuccessful) {
            val body = response.body()
            if (body != null && body.code == 0) {
                val data = body.data
                return FeedbackSubmitResult.Success(
                    id = data?.id.orEmpty(),
                    url = data?.url.orEmpty(),
                    duplicate = body.duplicate == true
                )
            }
        }

        val httpCode = response.code()
        val errorRaw = try {
            response.errorBody()?.string().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val parsedError = try {
            if (errorRaw.isNotBlank()) json.decodeFromString<FeedbackResponse>(errorRaw) else response.body()
        } catch (_: Exception) {
            response.body()
        }

        val errCode = parsedError?.code ?: 0
        val errMsg = parsedError?.message?.ifBlank { null } ?: "提交失败 (HTTP $httpCode)"

        return when {
            errCode == 40002 -> FeedbackSubmitResult.Blocked(errMsg)
            errCode == 40001 -> FeedbackSubmitResult.FieldError(field = parsedError?.field.orEmpty(), message = errMsg)
            httpCode == 429 || errCode == 42901 -> FeedbackSubmitResult.RateLimited(errMsg)
            httpCode in 400..499 -> FeedbackSubmitResult.Error(errMsg)
            else -> {
                Log.w(TAG, "Server error HTTP $httpCode, enqueuing offline action")
                null
            }
        }
    }

    open suspend fun submitDirect(request: FeedbackRequest): Response<FeedbackResponse> {
        return apiService.submitFeedback(request)
    }

    /**
     * 分页获取反馈列表（保留 nextCursor 与 count 供游标翻页调用）
     */
    open suspend fun getFeedbackPage(
        limit: Int = 50,
        cursor: String? = null,
        status: String? = null,
        type: String? = null,
        since: String? = null
    ): Result<FeedbackListResponse> = runCatchingCancellable {
        val response = apiService.getFeedbackList(
            limit = limit,
            cursor = cursor,
            status = status,
            type = type,
            since = since
        )
        if (!response.isSuccessful) {
            error("获取反馈列表失败 (HTTP ${response.code()})")
        }
        val body = response.body() ?: error("响应体为空")
        if (body.code != 0) {
            error("获取反馈列表失败 (code=${body.code})")
        }
        body
    }

    open suspend fun getFeedbackList(
        limit: Int = 50,
        cursor: String? = null,
        status: String? = null,
        type: String? = null,
        since: String? = null
    ): Result<List<FeedbackItem>> = getFeedbackPage(
        limit = limit,
        cursor = cursor,
        status = status,
        type = type,
        since = since
    ).map { it.items }
}
