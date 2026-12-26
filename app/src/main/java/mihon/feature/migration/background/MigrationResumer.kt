package mihon.feature.migration.background

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.ProfileManager
import tachiyomi.domain.manga.interactor.GetManga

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
    private val getManga: GetManga,
    private val profileManager: ProfileManager,
) {
    fun start() {
        scope.launch {
            removeGone()
            var previous: Set<Long>? = null
            openReaders.openMangaIds.collect { openMangaIds ->
                val isClosed = previous?.let { (it - openMangaIds).isNotEmpty() } ?: true
                previous = openMangaIds
                if (isClosed && queue.current().hasWork(openMangaIds)) MigrationWorker.start(context.workManager)
            }
        }
    }

    /**
     * The list doesn't show titles or profiles that were deleted, so nobody could take them out of the queue.
     */
    private suspend fun removeGone() {
        val profiles = profileManager.state.value.registry
        val gone = queue.current().entries.filter {
            profiles.findById(it.profileId) == null || getManga.await(it.mangaId) == null
        }
        if (gone.isNotEmpty()) queue.remove(gone.map { it.mangaId })
    }
}
