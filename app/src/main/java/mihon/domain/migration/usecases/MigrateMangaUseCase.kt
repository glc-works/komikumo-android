package mihon.domain.migration.usecases

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.sync.engine.SyncApplyContext
import mihon.sync.engine.SyncEventRecorder
import mihon.sync.engine.SyncEventRecorder.Companion.toMeta
import mihon.sync.migration.ChapterMigrationMatcher
import mihon.sync.model.MigratedChapterState
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class MigrateMangaUseCase(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val upsertTrack: UpsertTrack,
    private val coverCache: CoverCache,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // FORK -->
    // The repositories throw when they fail, where the interactors only log it
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val historyRepository: HistoryRepository,
    private val syncEventRecorder: SyncEventRecorder,
    // <-- FORK
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    // FORK -->

    /**
     * Copies everything to [target] first and switches the library entry last, in one transaction, so a failure leaves
     * [current] as it was. Running it again after an interrupted run finishes the same migration.
     *
     * @param fetchChapters false when the caller has just fetched the chapters of [target].
     * @return false if [current] wasn't migrated.
     */
    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        flags: Set<MigrationFlag> = sourcePreferences.migrationFlags.get(),
        fetchChapters: Boolean = true,
    ): Boolean {
        val targetSource = sourceManager.get(target.source) ?: return false
        val currentSource = sourceManager.get(current.source)

        return try {
            if (fetchChapters) {
                updateMangaFromRemote(target, fetchChapters = true).getOrThrow()
            }
            withContext(NonCancellable) {
                migrate(current, currentSource, target, targetSource, replace, flags)
            }
            if (MigrationFlag.REMOVE_DOWNLOAD in flags) {
                // Not awaited, so a slow storage delete doesn't hold up the migration
                scope.launch { deleteDownloads(current) }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) {
                "Manga migration failed for ${current.title} (${current.source} -> ${target.source})"
            }
            false
        }
    }

    /**
     * Does what an interrupted run had left to do after it switched the library entry. Nothing is copied again, as
     * [target] may have been read since.
     */
    suspend fun finish(current: Manga, target: Manga, flags: Set<MigrationFlag>) = withContext(NonCancellable) {
        // Taken out of the library again since
        val favoriteAt = target.favoriteAt ?: return@withContext
        afterSwitch(current, target, replace = true, flags, favoriteAt) {
            val categories = if (MigrationFlag.CATEGORY in flags) getCategories.await(current.id) else emptyList()
            val chapters = if (MigrationFlag.CHAPTER in flags) planChapters(current, target).states else emptyList()
            Copied(categories.names(), chapters)
        }
    }

    suspend fun deleteDownloads(manga: Manga) {
        try {
            val source = sourceManager.get(manga.source) ?: return
            downloadManager.deleteManga(manga, source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to delete the downloads of ${manga.title}" }
        }
    }

    private suspend fun migrate(
        current: Manga,
        currentSource: Source?,
        target: Manga,
        targetSource: Source,
        replace: Boolean,
        flags: Set<MigrationFlag>,
    ) {
        var migratedChapterStates: List<MigratedChapterState> = emptyList()
        var migratedCategoryNames: List<String> = emptyList()
        val targetFavoriteAt = current.favoriteAt?.takeIf { replace } ?: Clock.System.now()

        // Suppress individual repository outbox ops so migration publishes one atomic MANGA_MIGRATED event.
        SyncApplyContext.suppress {
            // Update chapters read, lastPageRead, bookmark, dateFetch, and reading history
            if (MigrationFlag.CHAPTER in flags) {
                migratedChapterStates = migrateChapters(current, target)
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categories = getCategories.await(current.id)
                migratedCategoryNames = categories.names()
                mangaRepository.setMangaCategories(target.id, categories.map { it.id })
            }

            // Update track (non-fatal so a failing tracker never aborts chapter/history migration)
            runCatching {
                getTracks.await(current.id).mapNotNull { track ->
                    val updatedTrack = track.copy(mangaId = target.id)

                    val service = enhancedServices
                        .firstOrNull { it.isTrackFrom(updatedTrack, current, currentSource) }

                    if (service != null) {
                        service.migrateTrack(updatedTrack, target, targetSource)
                    } else {
                        updatedTrack
                    }
                }
                    .takeIf { it.isNotEmpty() }
                    ?.let { upsertTrack.awaitAll(it) }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logcat(LogPriority.WARN, e) { "Track migration failed for manga ${current.id} -> ${target.id}" }
            }

            // Update custom cover (non-fatal if custom cover read fails)
            if (MigrationFlag.CUSTOM_COVER in flags && current.hasCustomCover(coverCache)) {
                runCatching {
                    coverCache.getCustomCoverFile(current.id).inputStream().use {
                        coverCache.setCustomCoverToCache(target, it)
                    }
                }.onFailure { e ->
                    logcat(LogPriority.WARN, e) {
                        "Custom cover migration failed for manga ${current.id} -> ${target.id}"
                    }
                }
            }

            val currentMangaUpdate = MangaUpdate(current.id) {
                favoriteAt = null
            }
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(target.id) {
                favoriteAt = targetFavoriteAt
                chapterFlags = current.chapterFlags
                viewerFlags = current.viewerFlags
                if (MigrationFlag.NOTES in flags) notes = current.notes
            }

            check(updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))) {
                "Couldn't switch the library entry"
            }
        }

        afterSwitch(current, target, replace, flags, targetFavoriteAt) {
            Copied(migratedCategoryNames, migratedChapterStates)
        }
    }

    /**
     * The title has moved by now, so a failure in here is only logged. Must not be cancellable.
     */
    private suspend fun afterSwitch(
        current: Manga,
        target: Manga,
        replace: Boolean,
        flags: Set<MigrationFlag>,
        favoriteAt: Instant,
        copied: suspend () -> Copied,
    ) {
        try {
            val (categoryNames, chapters) = copied()
            syncEventRecorder.recordMangaMigrated(
                oldManga = current,
                newManga = target,
                replaceOld = replace,
                categoryNames = categoryNames,
                migratedChapters = chapters,
                favoriteAtMs = favoriteAt.toEpochMilliseconds(),
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to sync the migration of ${current.title}" }
        }

        if (replace && MigrationFlag.CHAPTER in flags) {
            try {
                SyncApplyContext.suppress { historyRepository.resetHistoryByMangaId(current.id) }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to reset the history of ${current.title}" }
            }
        }
    }

    private fun List<Category>.names() = filterNot { it.isSystemCategory }.map { it.name }

    private suspend fun migrateChapters(current: Manga, target: Manga): List<MigratedChapterState> {
        val plan = planChapters(current, target)
        if (plan.chapterUpdates.isNotEmpty()) {
            chapterRepository.updateAll(plan.chapterUpdates)
        }
        migrateHistory(target.id, plan.historyUpdates)
        return plan.states
    }

    private suspend fun planChapters(current: Manga, target: Manga): ChapterPlan {
        val prevMangaChapters = chapterRepository.getChapterByMangaId(current.id)
        val mangaChapters = chapterRepository.getChapterByMangaId(target.id)
        val prevHistoryByChapterId = historyRepository.getHistoryByMangaId(current.id)
            .associateBy { it.chapterId }

        val migratedChapterStates = mutableListOf<MigratedChapterState>()
        val chapterUpdates = mutableListOf<ChapterUpdate>()
        val historyUpdates = mutableListOf<HistoryUpdate>()

        for (match in ChapterMigrationMatcher.matchChapters(prevMangaChapters, mangaChapters)) {
            val prevChapter = match.source
            val targetChapter = match.target
            val shouldRead = (prevChapter?.read == true) || match.markReadFromMax
            val shouldBookmark = prevChapter?.bookmark == true
            val migratedLastPage = prevChapter?.lastPageRead ?: 0
            val migratedDateFetch = prevChapter?.dateFetch
            val prevHistory = prevChapter?.let { prevHistoryByChapterId[it.id] }

            if (prevChapter != null || match.markReadFromMax) {
                chapterUpdates += ChapterUpdate(targetChapter.id) {
                    if (migratedDateFetch != null) {
                        dateFetch = migratedDateFetch
                    }
                    if (shouldBookmark) {
                        bookmark = true
                    }
                    if (shouldRead) {
                        read = true
                    }
                    if (migratedLastPage > 0) {
                        lastPageRead = migratedLastPage
                    }
                }
            }

            val readAt = prevHistory?.readAt
            if (readAt != null) {
                historyUpdates += HistoryUpdate(
                    chapterId = targetChapter.id,
                    readAt = readAt,
                    sessionReadDuration = prevHistory.readDuration,
                )
            }

            if (shouldRead || shouldBookmark || migratedLastPage > 0 || readAt != null) {
                migratedChapterStates += MigratedChapterState(
                    chapter = targetChapter.toMeta(),
                    read = shouldRead,
                    bookmark = shouldBookmark,
                    lastPageRead = migratedLastPage,
                    dateFetchMs = (migratedDateFetch ?: targetChapter.dateFetch).toEpochMilliseconds(),
                    readAtMs = readAt?.toEpochMilliseconds(),
                    readDurationMs = prevHistory?.readDuration ?: 0L,
                )
            }
        }

        return ChapterPlan(chapterUpdates, historyUpdates, migratedChapterStates)
    }

    private suspend fun migrateHistory(targetId: Long, historyUpdates: List<HistoryUpdate>) {
        if (historyUpdates.isEmpty()) return

        // An upsert adds to the read duration, so the rows an interrupted run already copied are left out
        missingHistory(targetId, historyUpdates).forEach { historyRepository.upsertHistory(it) }
        // Failed upserts are only logged
        check(missingHistory(targetId, historyUpdates).isEmpty()) { "Couldn't copy the reading history" }
    }

    private suspend fun missingHistory(targetId: Long, historyUpdates: List<HistoryUpdate>): List<HistoryUpdate> {
        val copied = historyRepository.getHistoryByMangaId(targetId).associateBy { it.chapterId }
        return historyUpdates.filterNot {
            val history = copied[it.chapterId]
            history != null && history.readAt == it.readAt && history.readDuration >= it.sessionReadDuration
        }
    }

    private data class Copied(val categoryNames: List<String>, val chapters: List<MigratedChapterState>)

    private class ChapterPlan(
        val chapterUpdates: List<ChapterUpdate>,
        val historyUpdates: List<HistoryUpdate>,
        val states: List<MigratedChapterState>,
    )
    // <-- FORK
}
