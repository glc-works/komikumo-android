package mihon.feature.transfer

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.flow.first
import mihon.domain.extension.repository.ExtensionStoreRepository
import mihon.sync.engine.SyncApplyContext
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.GetSourcesWithNonLibraryManga

/**
 * Empties the library before a clean channel import, through the same deletes Clear database uses: chapters,
 * history, tracking and category links go with their manga. Downloaded files and settings are left alone.
 */
@Inject
class ChannelImportCleaner(
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val extensionStoreRepository: ExtensionStoreRepository,
    private val getSourcesWithNonLibraryManga: GetSourcesWithNonLibraryManga,
    private val coverCache: CoverCache,
    private val downloadManager: DownloadManager,
) {
    // Suppressed so other synced devices keep their data; the restore re-seeds sync afterwards
    suspend fun clean() = SyncApplyContext.suppress {
        downloadManager.clearQueue()

        val manga = mangaRepository.getFavorites() + mangaRepository.getReadMangaNotInLibrary()
        // Ids are reused by the imported manga, which mustn't pick up these covers
        manga.forEach { coverCache.deleteCustomCover(it.id) }
        mangaRepository.updateAll(manga.filter { it.favorite }.map { MangaUpdate(it.id) { favoriteAt = null } })
        val sourceIds = getSourcesWithNonLibraryManga.subscribe().first().map { it.id }
        mangaRepository.deleteNonLibraryManga(sourceIds, keepReadManga = false)

        categoryRepository.getAll().filterNot { it.isSystemCategory }.forEach { categoryRepository.delete(it.id) }
        extensionStoreRepository.getAll().forEach { extensionStoreRepository.remove(it.indexUrl) }
    }
}
