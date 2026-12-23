package online.liukoushuiblog.hub.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import online.liukoushuiblog.hub.data.repository.TodoRepository
import retrofit2.HttpException
import java.io.IOException

@HiltWorker
class TodoSyncWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val todoRepository: TodoRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            // 极速拉取最新Vikunja数据并更新 Room，显式消费 Result 避免静默吞错
            val fetchResult = todoRepository.fetchFastTodos()
            if (fetchResult.isFailure) {
                return classifyFailure(fetchResult.exceptionOrNull(), runAttemptCount)
            }
            // 刷新所有桌面小组件
            TodoGlanceWidget().updateAll(appContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            classifyFailure(e, runAttemptCount)
        }
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 3

        internal fun classifyFailure(error: Throwable?, runAttemptCount: Int): Result {
            if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                return Result.failure()
            }
            val isTransient = when (error) {
                null -> true
                is IOException -> true
                is HttpException -> error.code() >= 500 || error.code() == 408 || error.code() == 429
                else -> false
            }
            return if (isTransient) Result.retry() else Result.failure()
        }
    }
}
