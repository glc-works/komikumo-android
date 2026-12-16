package mihon.feature.library

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.interactor.UpdateManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.feature.migration.FallbackSourceBinding
import mihon.feature.migration.FallbackSourceBindingStore
import mihon.feature.profile.ProfileManager
import mihon.feature.social.CatalogContributionBridge
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.repository.TrackRepository

enum class DuplicateResolutionMode {
    SMART_MERGE,
    KEEP_ONLY,
}

data class DuplicateResolutionSummary(
    val keptMangaId: Long,
    val removedCount: Int,
    val chaptersMarkedRead: Int,
    val trackersTransferred: Int,
    val fallbacksAdded: Int,
)

/**
 * Profile-scoped Library duplicate scanner and safe resolver.
 *
 * Supports:
 * - **SMART_MERGE**: Keeps the chosen primary manga, marks chapters read up to the highest read
 *   chapter across duplicates, merges visible categories, transfers missing tracker bindings,
 *   optionally records removed sources as fallback bindings in [FallbackSourceBindingStore], and
 *   unfavorites the redundant duplicate entries.
 * - **KEEP_ONLY**: Keeps the chosen primary manga and simply removes the other duplicate entries
 *   from the Library.
 */
@Inject
@SingleIn(AppScope::class)
class LibraryDuplicateResolverService(
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val chapterRepository: ChapterRepository,
    private val trackRepository: TrackRepository,
    private val updateManga: UpdateManga,
    private val sourceManager: SourceManager,
    private val profileManager: ProfileManager,
    private val fallbackSourceBindingStore: FallbackSourceBindingStore,
    private val catalogContributionBridge: CatalogContributionBridge,
) {

    suspend fun scanActiveProfileDuplicates(): List<LibraryDuplicateGroup> = withContext(Dispatchers.IO) {
        val profileState = profileManager.state.value
        val libraryItems = getLibraryManga.await()
            .filter { profileState.isMangaVisible(it.categories) }
        if (libraryItems.size < 2) return@withContext emptyList()

        // Opportunistic bounded cloud normalization refresh so cross-source canonical anchors stay fresh
        if (!profileState.activeProfile.isNsfwVault && !profileState.activeProfile.isHidden) {
            try {
                withTimeoutOrNull(CLOUD_NORMALIZE_SCAN_TIMEOUT_MS) {
                    catalogContributionBridge.contributeLibraryNow(force = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or transient API error: fall back cleanly to local + cached anchors
            }
        }

        val categoriesById = getCategories.await().associateBy { it.id }
        val tracksByManga = trackRepository.getTracks().groupBy { it.mangaId }

        val candidates = libraryItems.map { lib ->
            val manga = lib.manga
            val chapters = chapterRepository.getChapterByMangaId(manga.id)
            val maxRead = chapters
                .asSequence()
                .filter { it.read && it.chapterNumber >= 0.0 }
                .maxOfOrNull { it.chapterNumber }
                ?: 0.0
            val mangaTracks = tracksByManga[manga.id].orEmpty()
            val localAnchors = mangaTracks
                .mapNotNull { tr ->
                    if (tr.remoteId > 0L) "${tr.trackerId}:${tr.remoteId}" else null
                }
                .toSet()
            val cloudAnchors = catalogContributionBridge.anchorsForManga(manga)
            val anchors = localAnchors + cloudAnchors
            val visibleCatIds = lib.categories.filter { it > 0L && profileState.isCategoryVisible(it) }
            val catNames = visibleCatIds.mapNotNull { categoriesById[it]?.name }

            LibraryDuplicateCandidate(
                mangaId = manga.id,
                sourceId = manga.source,
                sourceName = sourceManager.getOrStub(manga.source).name,
                title = manga.title,
                thumbnailUrl = manga.thumbnailUrl,
                url = manga.url,
                totalChapters = lib.totalChapters.toInt(),
                readChapters = lib.readCount.toInt(),
                maxReadChapter = maxRead,
                categoryIds = visibleCatIds,
                categoryNames = catNames,
                trackerAnchors = anchors,
                trackerCount = mangaTracks.size,
            )
        }

        LibraryDuplicateDetector.detect(candidates)
    }

    suspend fun resolveGroup(
        group: LibraryDuplicateGroup,
        keepMangaId: Long,
        mode: DuplicateResolutionMode,
        saveRemovedAsFallback: Boolean,
    ): DuplicateResolutionSummary = withContext(Dispatchers.IO) {
        val kept = group.items.firstOrNull { it.mangaId == keepMangaId }
            ?: return@withContext DuplicateResolutionSummary(keepMangaId, 0, 0, 0, 0)
        val duplicates = group.items.filterNot { it.mangaId == keepMangaId }
        if (duplicates.isEmpty()) {
            return@withContext DuplicateResolutionSummary(keepMangaId, 0, 0, 0, 0)
        }

        val profileState = profileManager.state.value
        val activeProfileId = profileState.activeProfile.profileId
        var chaptersMarked = 0
        var trackersTransferred = 0
        var fallbacksAdded = 0

        if (mode == DuplicateResolutionMode.SMART_MERGE) {
            // 1. Converge read progress to the highest read chapter across the group
            val targetMaxRead = group.items.maxOfOrNull { it.maxReadChapter } ?: 0.0
            if (targetMaxRead > kept.maxReadChapter) {
                val keptChapters = chapterRepository.getChapterByMangaId(keepMangaId)
                val toMarkRead = keptChapters
                    .filter {
                        !it.read && it.chapterNumber >= 0.0 && it.chapterNumber <= targetMaxRead + CHAPTER_EPSILON
                    }
                    .map { ChapterUpdate(it.id) { read = true } }
                if (toMarkRead.isNotEmpty()) {
                    chapterRepository.updateAll(toMarkRead)
                    chaptersMarked = toMarkRead.size
                }
            }

            // 2. Merge visible categories from all entries in the group onto the kept manga
            val mergedCategoryIds = group.items
                .flatMap { it.categoryIds }
                .filter { it > 0L && profileState.isCategoryVisible(it) }
                .distinct()
            if (mergedCategoryIds.isNotEmpty() && mergedCategoryIds.toSet() != kept.categoryIds.toSet()) {
                setMangaCategories.await(keepMangaId, mergedCategoryIds)
            }

            // 3. Transfer tracker bindings not yet present on the kept manga
            val existingKeptTracks = trackRepository.getTracksByMangaId(keepMangaId)
            val existingTrackerIds = existingKeptTracks.map { it.trackerId }.toMutableSet()
            for (dup in duplicates) {
                val dupTracks = trackRepository.getTracksByMangaId(dup.mangaId)
                for (tr in dupTracks) {
                    if (tr.trackerId in existingTrackerIds) continue
                    trackRepository.upsert(
                        tr.copy(
                            id = -1L,
                            mangaId = keepMangaId,
                            lastChapterRead = maxOf(tr.lastChapterRead, targetMaxRead),
                        ),
                    )
                    existingTrackerIds.add(tr.trackerId)
                    trackersTransferred++
                }
            }

            // 4. Optionally save removed duplicate sources as fallback bindings
            if (saveRemovedAsFallback) {
                val now = System.currentTimeMillis()
                for (dup in duplicates) {
                    if (dup.sourceId == kept.sourceId && dup.url == kept.url) continue
                    val added = fallbackSourceBindingStore.addBinding(
                        profileId = activeProfileId,
                        mangaId = keepMangaId,
                        binding = FallbackSourceBinding(
                            sourceId = dup.sourceId,
                            sourceName = dup.sourceName,
                            url = dup.url,
                            title = dup.title,
                            addedAtMs = now,
                        ),
                    )
                    if (added) fallbacksAdded++
                }
            }
        }

        // 5. Remove duplicate entries from the Library
        for (dup in duplicates) {
            updateManga.awaitUpdateFavorite(dup.mangaId, false)
        }

        DuplicateResolutionSummary(
            keptMangaId = keepMangaId,
            removedCount = duplicates.size,
            chaptersMarkedRead = chaptersMarked,
            trackersTransferred = trackersTransferred,
            fallbacksAdded = fallbacksAdded,
        )
    }

    companion object {
        private const val CHAPTER_EPSILON = 0.001
        private const val CLOUD_NORMALIZE_SCAN_TIMEOUT_MS = 4_000L
    }
}
