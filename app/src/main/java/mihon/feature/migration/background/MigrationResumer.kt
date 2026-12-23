package mihon.feature.migration.background

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope

/**
 * Carries on with the migration when the app starts, and when a title that had to wait is closed in the reader.
 */
@Inject
@SingleIn(AppScope::class)
class MigrationResumer(
    private val context: Context,
    @AppCoroutineScope private val scope: CoroutineScope,
    private val queue: MigrationQueue,
    private val openReaders: OpenReaderTracker,
) {
    fun start() {
        scope.launch {
            openReaders.openMangaIds.collect { openMangaIds ->
                if (queue.current().hasWork(openMangaIds)) MigrationWorker.start(context.workManager)
            }
        }
    }
}
