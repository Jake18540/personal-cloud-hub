package online.liukoushuiblog.hub.widget

import androidx.work.ListenableWorker
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class TodoSyncWorkerTest {

    private fun httpException(code: Int): HttpException =
        HttpException(
            Response.error<String>(
                code,
                """{"error":"err"}""".toResponseBody("application/json".toMediaTypeOrNull())
            )
        )

    @Test
    fun `transient IO and 5xx errors return retry below max attempts`() {
        assertEquals(
            ListenableWorker.Result.retry(),
            TodoSyncWorker.classifyFailure(IOException("timeout"), runAttemptCount = 0)
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            TodoSyncWorker.classifyFailure(httpException(503), runAttemptCount = 2)
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            TodoSyncWorker.classifyFailure(httpException(429), runAttemptCount = 1)
        )
    }

    @Test
    fun `reaching max retry attempts stops retrying and returns failure`() {
        assertEquals(
            ListenableWorker.Result.failure(),
            TodoSyncWorker.classifyFailure(
                IOException("persistent network outage"),
                runAttemptCount = TodoSyncWorker.MAX_RETRY_ATTEMPTS
            )
        )
    }

    @Test
    fun `permanent 4xx errors fail immediately without retry`() {
        assertEquals(
            ListenableWorker.Result.failure(),
            TodoSyncWorker.classifyFailure(httpException(401), runAttemptCount = 0)
        )
        assertEquals(
            ListenableWorker.Result.failure(),
            TodoSyncWorker.classifyFailure(httpException(404), runAttemptCount = 0)
        )
    }
}
