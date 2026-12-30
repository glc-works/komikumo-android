package mihon.feature.transfer

import android.net.Uri
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.flow.first
import mihon.domain.extension.repository.ExtensionStoreRepository
import mihon.feature.profile.DEFAULT_PROFILE_ID
import mihon.feature.profile.ProfileManager
import mihon.sync.engine.SyncApplyContext
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.GetSourcesWithNonLibraryManga

/**
 * Empties the main profile before a clean channel import, through the same deletes Clear database uses: chapters,
 * history, tracking and category links go with their manga. Other profiles, downloaded files and settings are left
 * alone.
 */
@Inject
class ChannelImportCleaner(
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val extensionStoreRepository: ExtensionStoreRepository,
    private val getSourcesWithNonLibraryManga: GetSourcesWithNonLibraryManga,
    private val coverCache: CoverCache,
    private val downloadManager: DownloadManager,
    private val backupDecoder: BackupDecoder,
    private val profileManager: ProfileManager,
) {
    // Suppressed so other synced devices keep their data; the restore re-seeds sync afterwards
    suspend fun clean(backup: Uri) = SyncApplyContext.suppress {
        // Reads the whole file, so an unreadable backup fails here while the library still exists
        backupDecoder.decodeMetadata(backup)

        val mainProfile = profileManager.state.value.copy(activeProfileId = DEFAULT_PROFILE_ID)
        val favorites = mangaRepository.getFavorites()
        val categories = categoryRepository.getCategoriesByMangaIds(favorites.map { it.id })
        val library = favorites.filter { manga ->
            mainProfile.isMangaVisible(categories[manga.id].orEmpty().map { it.id })
        }
        val readManga = mangaRepository.getReadMangaNotInLibrary()

        check(mangaRepository.updateAll(library.map { MangaUpdate(it.id) { favoriteAt = null } })) {
            "Couldn't empty the library, nothing was deleted or imported"
        }
        downloadManager.clearQueue()
        // Ids are reused by the imported manga, which mustn't pick up these covers
        (library + readManga).forEach { coverCache.deleteCustomCover(it.id) }
        val sourceIds = getSourcesWithNonLibraryManga.subscribe().first().map { it.id }
        mangaRepository.deleteNonLibraryManga(sourceIds, keepReadManga = false)

        categoryRepository.getAll()
            .filter { !it.isSystemCategory && mainProfile.isCategoryVisible(it.id) }
            .forEach { categoryRepository.delete(it.id) }
        extensionStoreRepository.getAll().forEach { extensionStoreRepository.remove(it.indexUrl) }
    }
}
