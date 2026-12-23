package online.liukoushuiblog.hub

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class HubApplication : Application(), Configuration.Provider, SingletonImageLoader.Factory {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var okHttpClient: OkHttpClient

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            .crossfade(true)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        online.liukoushuiblog.hub.core.security.HubAccountScope.init(this)
        online.liukoushuiblog.hub.core.util.BrandShortcutManager.resetLauncherToDefault(this)
        online.liukoushuiblog.hub.core.notification.TodoNotificationHelper.createNotificationChannel(this)
        online.liukoushuiblog.hub.core.notification.TodoNotificationHelper.createUrgentNotificationChannel(this)
        online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.createNotificationChannels(this)
        online.liukoushuiblog.hub.core.notification.LiveUpdateCapsuleAdapter.createDdlCapsuleChannel(this)
        online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.createNotificationChannel(this)
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            online.liukoushuiblog.hub.core.notification.FocusTimerCoordinator.restoreSessionIfNeeded(this@HubApplication)
        }
        scheduleTodoSyncWorker()
        online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker.schedulePeriodic(this)
    }

    private fun scheduleTodoSyncWorker() {
        val constraints = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
            .build()

        val syncWorkRequest = androidx.work.PeriodicWorkRequestBuilder<online.liukoushuiblog.hub.widget.TodoSyncWorker>(
            15, java.util.concurrent.TimeUnit.MINUTES
        )
            .setConstraints(constraints)
            .build()

        androidx.work.WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "TodoSyncWork",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            syncWorkRequest
        )
    }
}
