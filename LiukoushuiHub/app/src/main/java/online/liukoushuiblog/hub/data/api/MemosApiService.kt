package online.liukoushuiblog.hub.data.api

import online.liukoushuiblog.hub.data.model.*
import retrofit2.Response
import retrofit2.http.*

interface MemosApiService {

    @GET("api/v1/users")
    suspend fun getUsers(): ListUsersResponse

    @POST("api/v1/users")
    suspend fun createUser(
        @Body request: CreateUserRequest
    ): UserDto

    @POST("api/v1/auth/signin")
    suspend fun signIn(
        @Body request: SignInRequest
    ): SignInResponse

    @POST("api/v1/users/{user}/personalAccessTokens")
    suspend fun createPersonalAccessToken(
        @Path(value = "user", encoded = true) user: String,
        @Body request: CreatePersonalAccessTokenRequest
    ): CreatePersonalAccessTokenResponse

    @GET("api/v1/memos")
    suspend fun getMemos(
        @Query("pageSize") pageSize: Int = 100,
        @Query("pageToken") pageToken: String? = null,
        @Query("filter") filter: String? = null
    ): MemosResponse

    @POST("api/v1/memos")
    suspend fun createMemo(
        @Body request: CreateMemoRequest
    ): MemoDto

    @POST("api/v1/attachments")
    suspend fun uploadAttachment(
        @Body request: CreateAttachmentRequest
    ): MemoAttachmentDto

    @PATCH("api/v1/{name}")
    suspend fun updateMemo(
        @Path(value = "name", encoded = true) name: String,
        @Body request: UpdateMemoRequest
    ): MemoDto

    @DELETE("api/v1/{name}")
    suspend fun deleteMemo(
        @Path(value = "name", encoded = true) name: String
    ): Response<Unit>
}
