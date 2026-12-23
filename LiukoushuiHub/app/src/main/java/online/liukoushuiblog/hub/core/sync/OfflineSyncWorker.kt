package online.liukoushuiblog.hub.core.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * 离线同步 WorkManager 任务执行器
 * 依赖系统级网络连通约束与指数退避重试，在网络恢复时自动唤醒消费离线队列
 */
@HiltWorker
class OfflineSyncWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncEngine: OfflineSyncEngine
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return executeWithRerunLoop {
            syncEngine.processPendingQueue()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "OfflineSyncWork"
        private const val MAX_RERUN_PASSES = 5
        private val isRunning = java.util.concurrent.atomic.AtomicBoolean(false)
        private val rerunRequested = java.util.concurrent.atomic.AtomicBoolean(false)
        private val workerStateLock = Any()

        internal fun markRerunIfRunning() {
            synchronized(workerStateLock) {
                if (isRunning.get()) {
                    rerunRequested.set(true)
                }
            }
        }

        internal suspend fun executeWithRerunLoop(
            runPass: suspend () -> SyncResult
        ): Result {
            synchronized(workerStateLock) {
                if (!isRunning.compareAndSet(false, true)) {
                    rerunRequested.set(true)
                    return Result.success()
                }
            }
            var finalResult: Result? = null
            try {
                var pass = 0
                while (true) {
                    rerunRequested.set(false)
                    val syncResult = runPass()
                    if (syncResult.hasRetryableErrors) {
                        rerunRequested.set(false)
                        finalResult = Result.retry()
                        return Result.retry()
                    }
                    pass++
                    synchronized(workerStateLock) {
                        val hasPendingRerun = rerunRequested.getAndSet(false)
                        if (!hasPendingRerun || pass >= MAX_RERUN_PASSES) {
                            val needRetry = pass >= MAX_RERUN_PASSES && hasPendingRerun
                            finalResult = if (needRetry) Result.retry() else Result.success()
                            return finalResult!!
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return Result.retry()
            } finally {
                synchronized(workerStateLock) {
                    isRunning.set(false)
                }
            }
        }

        fun schedule(context: Context, forceReplace: Boolean = false) {
            if (!forceReplace) {
                markRerunIfRunning()
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<OfflineSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    10,
                    TimeUnit.SECONDS
                )
                .build()

            val policy = if (forceReplace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                policy,
                workRequest
            )
        }
    }
}
