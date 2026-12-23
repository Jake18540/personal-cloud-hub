package online.liukoushuiblog.hub.core.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var todoDao: TodoDao

    @Inject
    lateinit var alarmScheduler: TodoAlarmScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == TodoAlarmScheduler.ACTION_RESCHEDULE_NEXT_BATCH
        ) {
            TodoNotificationHelper.createNotificationChannel(context)
            TodoNotificationHelper.createUrgentNotificationChannel(context)

            val pendingResult = goAsync()
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    FocusTimerCoordinator.restoreSessionIfNeeded(appCtx)
                    FocusTimerCoordinator.awaitPendingPersistence()
                    val allTodos = todoDao.getAllTodos()
                    val uncompletedTodos = allTodos
                        .filter { !it.done }
                        .map { it.toDomain() }

                    alarmScheduler.rescheduleAll(uncompletedTodos)
                    android.util.Log.i(
                        "BootReceiver",
                        "Rescheduled todo alarms for ${uncompletedTodos.size} active items"
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("BootReceiver", "Failed to reschedule todo alarms", e)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
