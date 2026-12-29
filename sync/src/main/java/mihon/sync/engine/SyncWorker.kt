package mihon.sync.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import mihon.core.metro.GraphProvider

interface SyncWorkerInjector {
    fun inject(worker: SyncWorker)
}

class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    @Inject
    lateinit var coordinator: SyncCoordinator

    override suspend fun doWork(): Result {
        val graph = (applicationContext as? GraphProvider<*>)?.graph as? SyncWorkerInjector
            ?: return Result.failure()
        graph.inject(this)
        if (coordinator.isAutoSyncInCooldown()) {
            return Result.success()
        }
        return coordinator.syncNow().fold(
            onSuccess = { Result.success() },
            onFailure = {
                // Avoid WorkManager rapid retries when SFTPGo Defender or 403 cooldown is active.
                if (coordinator.isAutoSyncInCooldown()) Result.success() else Result.retry()
            },
        )
    }

    companion object {
        const val WORK_NAME = "MihonMultiDeviceSync"
    }
}
