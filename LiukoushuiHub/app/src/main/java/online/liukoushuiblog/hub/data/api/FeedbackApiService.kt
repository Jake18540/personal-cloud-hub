package online.liukoushuiblog.hub.data.api

import online.liukoushuiblog.hub.data.model.FeedbackListResponse
import online.liukoushuiblog.hub.data.model.FeedbackRequest
import online.liukoushuiblog.hub.data.model.FeedbackResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

interface FeedbackApiService {

    @POST("api/public/feedback")
    suspend fun submitFeedback(
        @Body request: FeedbackRequest
    ): Response<FeedbackResponse>

    @GET("api/public/feedback")
    suspend fun getFeedbackList(
        @Query("limit") limit: Int = 50,
        @Query("cursor") cursor: String? = null,
        @Query("status") status: String? = null,
        @Query("type") type: String? = null,
        @Query("since") since: String? = null
    ): Response<FeedbackListResponse>
}
