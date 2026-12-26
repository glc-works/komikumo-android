package mihon.feature.migration.background

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

class MigrationWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var queue: MigrationQueue

    @Inject private lateinit var runner: MigrationRunner

    @Inject private lateinit var notifier: MigrationNotifier

    override suspend fun doWork(): Result {
        graph.inject(this)

        // An earlier run in the chain may have done everything already
        if (!runner.hasWork()) return Result.success()

        setForegroundSafely()

        return try {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val progress = launch {
                        queue.session.conflate().collect {
                            notifier.showProgress(it)
                            delay(PROGRESS_INTERVAL)
                        }
                    }
                    runner.run(MigrationSourceGate(isOnline = context::isOnline))
                    progress.cancel()
                }
                notifier.showFinished(queue.current())
                queue.resetCounts()
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: MigrationSourceGate.OfflineException) {
            // Goes on where it was once the network is back
            Result.retry()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure()
        } finally {
            context.cancelNotification(Notifications.ID_MIGRATION_PROGRESS)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_MIGRATION_PROGRESS,
            notifier.progressNotification(queue.current()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        const val TAG = "Migration"

        private val PROGRESS_INTERVAL = 500.milliseconds

        /**
         * Works off the [MigrationQueue], after the current run in case that one is just about to end.
         */
        fun start(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<MigrationWorker>()
                .addTag(TAG)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                // Later work waits for it too, so it shouldn't stay away for long after losing the network a few times
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun stop(workManager: WorkManager) {
            workManager.cancelUniqueWork(TAG)
        }
    }
}
