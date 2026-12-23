package online.liukoushuiblog.hub.data.api

import online.liukoushuiblog.hub.data.model.VikunjaTaskDto
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface VikunjaApiService {

    /**
     * 获取全部任务列表（显式指定确定性排序：未完成优先、高优优先、最新优先）
     */
    @GET("api/v1/tasks")
    suspend fun getAllTasks(
        @Query("page") page: Int = 1,
        @Query("per_page") perPage: Int = 100,
        @Query("sort_by[]") sortBy: List<String> = listOf("done", "priority", "id"),
        @Query("order_by[]") orderBy: List<String> = listOf("asc", "desc", "desc"),
        @Query("s") s: String? = null
    ): List<VikunjaTaskDto>

    /**
     * 获取单个Vikunja任务详情
     */
    @GET("api/v1/tasks/{id}")
    suspend fun getTask(
        @Path("id") taskId: Long
    ): VikunjaTaskDto

    /**
     * 更新单个Vikunja任务（标记已完成 / 修改标题等）
     */
    @POST("api/v1/tasks/{id}")
    suspend fun updateTask(
        @Path("id") taskId: Long,
        @Body task: VikunjaTaskDto
    ): VikunjaTaskDto

    /**
     * 新增Vikunja事项（默认项目通常为 1）
     */
    @PUT("api/v1/projects/{projectId}/tasks")
    suspend fun createTask(
        @Path("projectId") projectId: Long = 1L,
        @Body newTask: VikunjaTaskDto
    ): VikunjaTaskDto

    /**
     * 删除任务
     */
    @DELETE("api/v1/tasks/{id}")
    suspend fun deleteTask(
        @Path("id") taskId: Long
    )
}
