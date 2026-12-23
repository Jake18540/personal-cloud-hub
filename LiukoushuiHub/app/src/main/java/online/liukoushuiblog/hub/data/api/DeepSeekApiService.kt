package online.liukoushuiblog.hub.data.api

import online.liukoushuiblog.hub.data.model.DeepSeekChatRequest
import online.liukoushuiblog.hub.data.model.DeepSeekChatResponse
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

interface DeepSeekApiService {

    @POST("chat/completions")
    suspend fun createChatCompletion(
        @Header("Authorization") authorization: String?,
        @Body request: DeepSeekChatRequest
    ): DeepSeekChatResponse
}
