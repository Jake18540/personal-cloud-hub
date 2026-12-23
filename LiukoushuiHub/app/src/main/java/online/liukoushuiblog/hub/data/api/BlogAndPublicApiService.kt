package online.liukoushuiblog.hub.data.api

import kotlinx.serialization.json.JsonElement
import okhttp3.MultipartBody
import online.liukoushuiblog.hub.data.model.PublicTodosResponse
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
import online.liukoushuiblog.hub.data.model.VanBlogImageUploadResult
import online.liukoushuiblog.hub.data.model.VanBlogOverviewData
import online.liukoushuiblog.hub.data.model.VanBlogPublicMetaData
import online.liukoushuiblog.hub.data.model.VanBlogPublishDraftRequest
import online.liukoushuiblog.hub.data.model.VanBlogSearchData
import online.liukoushuiblog.hub.data.model.VanBlogUpdateArticleRequest
import online.liukoushuiblog.hub.data.model.VanBlogUpdateDraftRequest
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

interface BlogAndPublicApiService {
    @GET("api/public/todos")
    suspend fun getPublicTodosFast(): PublicTodosResponse

    @GET("api/public/article")
    suspend fun getVanBlogPublicArticles(
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 15,
        @Query("category") category: String? = null,
        @Query("tags") tags: String? = null
    ): VanBlogApiResponse<VanBlogArticleListData>

    @GET("api/public/article/{id}")
    suspend fun getVanBlogPublicArticleDetail(
        @Path("id") id: String
    ): VanBlogApiResponse<VanBlogArticleDto>

    @GET("api/public/meta")
    suspend fun getVanBlogPublicMeta(): VanBlogApiResponse<VanBlogPublicMetaData>

    @GET("api/public/search")
    suspend fun searchVanBlogArticles(
        @Query("value") value: String
    ): VanBlogApiResponse<VanBlogSearchData>

    @GET("api/admin/article")
    suspend fun getVanBlogAdminArticles(
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 15,
        @Query("category") category: String? = null
    ): VanBlogApiResponse<VanBlogArticleListData>

    @GET("api/admin/article/{id}")
    suspend fun getVanBlogAdminArticleDetail(
        @Path("id") id: Int
    ): VanBlogApiResponse<VanBlogArticleDto>

    @POST("api/admin/article")
    suspend fun createVanBlogArticle(
        @Body request: VanBlogCreateArticleRequest
    ): VanBlogApiResponse<VanBlogArticleDto>

    @PUT("api/admin/article/{id}")
    suspend fun updateVanBlogArticle(
        @Path("id") id: Int,
        @Body request: VanBlogUpdateArticleRequest
    ): VanBlogApiResponse<VanBlogArticleDto>

    @DELETE("api/admin/article/{id}")
    suspend fun deleteVanBlogArticle(
        @Path("id") id: Int
    ): VanBlogApiResponse<JsonElement>

    @GET("api/admin/draft")
    suspend fun getVanBlogDrafts(
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 30
    ): VanBlogApiResponse<VanBlogDraftListData>

    @GET("api/admin/draft/{id}")
    suspend fun getVanBlogDraftDetail(
        @Path("id") id: Int
    ): VanBlogApiResponse<VanBlogDraftDto>

    @POST("api/admin/draft")
    suspend fun createVanBlogDraft(
        @Body request: VanBlogCreateDraftRequest
    ): VanBlogApiResponse<VanBlogDraftDto>

    @PUT("api/admin/draft/{id}")
    suspend fun updateVanBlogDraft(
        @Path("id") id: Int,
        @Body request: VanBlogUpdateDraftRequest
    ): VanBlogApiResponse<VanBlogDraftDto>

    @POST("api/admin/draft/publish")
    suspend fun publishVanBlogDraft(
        @Query("id") id: Int,
        @Body request: VanBlogPublishDraftRequest = VanBlogPublishDraftRequest()
    ): VanBlogApiResponse<VanBlogArticleDto>

    @DELETE("api/admin/draft/{id}")
    suspend fun deleteVanBlogDraft(
        @Path("id") id: Int
    ): VanBlogApiResponse<JsonElement>

    @GET("api/admin/analysis")
    suspend fun getVanBlogAnalysis(
        @Query("tab") tab: String = "overview",
        @Query("viewerDataNum") viewerDataNum: Int = 7,
        @Query("overviewDataNum") overviewDataNum: Int = 7,
        @Query("articleTabDataNum") articleTabDataNum: Int = 7
    ): VanBlogApiResponse<VanBlogOverviewData>

    @GET("api/admin/comment")
    suspend fun getVanBlogAdminComments(
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 20,
        @Query("status") status: String? = null
    ): VanBlogApiResponse<VanBlogAdminCommentListData>

    @PUT("api/admin/comment/{id}")
    suspend fun updateVanBlogComment(
        @Path("id") id: Int,
        @Body request: VanBlogCommentUpdateRequest
    ): VanBlogApiResponse<VanBlogCommentDto>

    @POST("api/admin/comment/{id}/reply")
    suspend fun replyVanBlogComment(
        @Path("id") id: Int,
        @Body request: VanBlogCommentReplyRequest
    ): VanBlogApiResponse<VanBlogCommentDto>

    @DELETE("api/admin/comment/{id}")
    suspend fun deleteVanBlogComment(
        @Path("id") id: Int
    ): VanBlogApiResponse<JsonElement>

    @Multipart
    @POST("api/admin/img/upload")
    suspend fun uploadVanBlogImage(
        @Part file: MultipartBody.Part
    ): VanBlogApiResponse<VanBlogImageUploadResult>
}
