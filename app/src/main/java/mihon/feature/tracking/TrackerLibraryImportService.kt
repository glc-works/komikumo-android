package mihon.feature.tracking

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.discovery.ReadingTasteEngine
import mihon.feature.profile.ProfileManager
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository
import tachiyomi.source.local.isLocal
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

data class TrackerImportSummary(
    val importedCount: Int,
    val chaptersMarkedRead: Int,
    val failedCount: Int,
)

/**
 * Pulls remote reading lists from [TrackerListImportable] trackers (AniList, MyAnimeList, …),
 * matches missing titles across installed APK/non-APK sources, and imports chosen titles into
 * the active profile library while automatically binding the tracker and marking read progress.
 */
@Inject
@SingleIn(AppScope::class)
class TrackerLibraryImportService(
    private val sourceManager: SourceManager,
    private val sourcePreferences: SourcePreferences,
    private val getLibraryManga: GetLibraryManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val updateManga: UpdateManga,
    private val setMangaCategories: SetMangaCategories,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val chapterRepository: ChapterRepository,
    private val trackRepository: TrackRepository,
    private val profileManager: ProfileManager,
    private val trackerAutoSyncService: TrackerAutoSyncService,
    @AppCoroutineScope private val appScope: CoroutineScope,
) {

    suspend fun getEligibleSources(): List<Source> = withContext(Dispatchers.IO) {
        val enabledLanguages = sourcePreferences.enabledLanguages.get()
        val disabledSources = sourcePreferences.disabledSources.get()
        val pinnedSources = sourcePreferences.pinnedSources.get()

        sourceManager.getAll()
            .asSequence()
            .filterNot { it.isLocal() }
            .filter { (it.lang in enabledLanguages || it.lang == "all") && "${it.id}" !in disabledSources }
            .sortedWith(
                compareBy(
                    { "${it.id}" !in pinnedSources },
                    { "${it.name.lowercase()} (${it.lang})" },
                ),
            )
            .toList()
    }

    /**
     * Fetches all titles from [tracker] that are NOT yet linked or present in the active profile's
     * library. Enforces Private Vault / SFW isolation so adult entries never enter SFW profiles.
     */
    suspend fun fetchMissingRemoteEntries(tracker: Tracker): List<TrackerRemoteListEntry> =
        withContext(Dispatchers.IO) {
            if (!tracker.isLoggedIn || tracker !is TrackerListImportable) return@withContext emptyList()
            val profileState = profileManager.state.value
            val allowNsfw = profileState.activeProfile.isNsfwVault

            val remoteEntries = tracker.fetchUserMangaList()

            val alreadyTrackedRemoteIds = trackRepository.getTracks()
                .asSequence()
                .filter { it.trackerId == tracker.id }
                .map { it.remoteId }
                .toHashSet()

            val visibleLibraryTitles = getLibraryManga.await()
                .asSequence()
                .filter { profileState.isMangaVisible(it.categories) }
                .map { ReadingTasteEngine.normalizeTitleForDedup(it.manga.title) }
                .filter { it.isNotEmpty() }
                .toHashSet()

            remoteEntries
                .asSequence()
                .filter { allowNsfw || !it.isAdult }
                .filter { it.remoteId !in alreadyTrackedRemoteIds }
                .filterNot { entry ->
                    val primaryNorm = ReadingTasteEngine.normalizeTitleForDedup(entry.title)
                    val altMatches = entry.altTitles.any { alt ->
                        ReadingTasteEngine.normalizeTitleForDedup(alt) in visibleLibraryTitles
                    }
                    primaryNorm in visibleLibraryTitles || altMatches
                }
                .sortedWith(
                    compareBy<TrackerRemoteListEntry> { statusPriority(it.status) }
                        .thenByDescending { it.lastChapterRead }
                        .thenBy { it.title.lowercase() },
                )
                .toList()
        }

    /**
     * Searches [targetSources] for each remote tracker entry using bounded concurrency and strict
     * per-source timeouts, streaming each resolved match live via [onItemResolved].
     */
    suspend fun findSourceMatches(
        entries: List<TrackerRemoteListEntry>,
        targetSources: List<Source>,
        explicitSelection: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onItemResolved: (TrackerImportMatchResult) -> Unit = {},
    ): List<TrackerImportMatchResult> = withContext(Dispatchers.IO) {
        if (entries.isEmpty() || targetSources.isEmpty()) return@withContext emptyList()
        val cap = if (explicitSelection) MAX_EXPLICIT_SOURCES_PER_BATCH else MAX_SOURCES_PER_BATCH
        val cappedSources = targetSources.take(cap)
        val total = entries.size
        val resolvedCount = AtomicInteger(0)
        val semaphore = Semaphore(MATCH_CONCURRENCY)
        val results = Collections.synchronizedList(mutableListOf<TrackerImportMatchResult>())

        coroutineScope {
            entries.map { entry ->
                async {
                    semaphore.withPermit {
                        val candidates = searchEntryAcrossSources(entry, cappedSources)
                        val matchResult = TrackerImportMatchResult(
                            entry = entry,
                            candidates = candidates,
                            selectedIndex = 0,
                        )
                        results.add(matchResult)
                        onItemResolved(matchResult)
                        onProgress(resolvedCount.incrementAndGet(), total)
                        delay(MATCH_PACING_MS)
                    }
                }
            }.awaitAll()
        }

        results.sortedWith(
            compareByDescending<TrackerImportMatchResult> { it.selectedCandidate != null }
                .thenByDescending { it.selectedCandidate?.confidence ?: 0.0 },
        )
    }

    /**
     * Adds each matched manga to the active profile's library, assigns the chosen categories,
     * syncs chapters, marks chapters read up to the tracker's progress, and binds the tracker entry.
     */
    suspend fun importMatchedEntries(
        tracker: Tracker,
        matches: List<TrackerImportMatchResult>,
        categoryIds: List<Long>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): TrackerImportSummary = withContext(Dispatchers.IO) {
        val validMatches = matches.filter { it.selectedCandidate != null }
        val total = validMatches.size
        if (total == 0) return@withContext TrackerImportSummary(0, 0, 0)

        val activeProfile = profileManager.state.value.activeProfile
        val chosen = categoryIds.filter { it > 0L }.distinct()
        val effectiveCategoryIds = when {
            chosen.isNotEmpty() -> chosen
            !activeProfile.isDefault && activeProfile.categoryIds.isNotEmpty() -> {
                listOf(activeProfile.categoryIds.first())
            }
            else -> emptyList()
        }
        // Uncategorized favorites are invisible in custom/vault profiles and would leak into Main.
        if (!activeProfile.isDefault && effectiveCategoryIds.isEmpty()) {
            return@withContext TrackerImportSummary(0, 0, total)
        }

        val imported = AtomicInteger(0)
        val chaptersMarked = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val processed = AtomicInteger(0)
        val semaphore = Semaphore(IMPORT_CONCURRENCY)

        try {
            coroutineScope {
                validMatches.map { match ->
                    async {
                        semaphore.withPermit {
                            val candidate = match.selectedCandidate ?: return@withPermit
                            val entry = match.entry
                            try {
                                val localManga = networkToLocalManga(candidate.manga)
                                updateManga.awaitUpdateFavorite(localManga.id, true)
                                if (effectiveCategoryIds.isNotEmpty()) {
                                    setMangaCategories.await(localManga.id, effectiveCategoryIds)
                                }

                                // Best-effort details + chapter fetch + read progress restoration
                                val source = sourceManager.get(candidate.sourceId)
                                if (source != null) {
                                    try {
                                        withTimeout(CHAPTER_SYNC_TIMEOUT_MS) {
                                            updateMangaFromRemote(
                                                source = source,
                                                manga = localManga,
                                                fetchDetails = true,
                                                fetchChapters = true,
                                                manualFetch = true,
                                            )
                                        }
                                    } catch (e: CancellationException) {
                                        if (e !is TimeoutCancellationException) throw e
                                    } catch (e: Exception) {
                                        logcat(LogPriority.WARN, e) {
                                            "Tracker import chapter sync skipped for ${localManga.title}"
                                        }
                                    }

                                    if (entry.lastChapterRead > 0.0) {
                                        val dbChapters = chapterRepository.getChapterByMangaId(localManga.id)
                                        val toMarkRead = dbChapters
                                            .filter {
                                                !it.read &&
                                                    it.chapterNumber >= 0.0 &&
                                                    it.chapterNumber <= entry.lastChapterRead
                                            }
                                            .map { ChapterUpdate(it.id) { read = true } }
                                        if (toMarkRead.isNotEmpty()) {
                                            chapterRepository.updateAll(toMarkRead)
                                            chaptersMarked.addAndGet(toMarkRead.size)
                                        }
                                    }
                                }

                                // Bind the tracker record directly so the imported title is immediately tracked
                                trackRepository.upsert(
                                    Track(
                                        id = -1L,
                                        mangaId = localManga.id,
                                        trackerId = tracker.id,
                                        remoteId = entry.remoteId,
                                        libraryId = entry.libraryId,
                                        title = entry.title,
                                        lastChapterRead = entry.lastChapterRead,
                                        totalChapters = entry.totalChapters,
                                        status = entry.rawTrackerStatus,
                                        score = entry.score,
                                        remoteUrl = entry.trackingUrl.orEmpty(),
                                        startDate = null,
                                        finishDate = null,
                                        private = false,
                                    ),
                                )
                                imported.incrementAndGet()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failed.incrementAndGet()
                                logcat(LogPriority.WARN, e) { "Tracker import failed for ${entry.title}" }
                            } finally {
                                onProgress(processed.incrementAndGet(), total)
                            }
                            delay(IMPORT_PACING_MS)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            if (imported.get() > 0) {
                appScope.launch(Dispatchers.IO) {
                    trackerAutoSyncService.refreshHealthSnapshots()
                }
            }
        }

        TrackerImportSummary(
            importedCount = imported.get(),
            chaptersMarkedRead = chaptersMarked.get(),
            failedCount = failed.get(),
        )
    }

    private suspend fun searchEntryAcrossSources(
        entry: TrackerRemoteListEntry,
        sources: List<Source>,
    ): List<TrackerImportSourceCandidate> {
        val allTitlesToMatch = listOf(entry.title) + entry.altTitles
        val hits = mutableListOf<TrackerImportSourceCandidate>()

        for (source in sources) {
            val found = querySingleSource(source, entry.title, allTitlesToMatch)
                ?: entry.altTitles.firstOrNull()?.let { alt ->
                    querySingleSource(source, alt, allTitlesToMatch)
                }

            if (found != null && found.confidence >= MIN_SOURCE_MATCH_CONFIDENCE) {
                hits.add(found)
                // Fast-path when we already have an exact match and multiple candidates
                if (found.confidence >= 0.96 && hits.size >= 2) break
            }
        }

        return hits
            .distinctBy { it.sourceId to it.manga.url }
            .sortedByDescending { it.confidence }
            .take(4)
    }

    private suspend fun querySingleSource(
        source: Source,
        query: String,
        titlesToScoreAgainst: List<String>,
    ): TrackerImportSourceCandidate? {
        val page = try {
            withTimeout(SOURCE_SEARCH_TIMEOUT_MS) {
                source.getSearchManga(1, query, FilterList())
            }
        } catch (e: TimeoutCancellationException) {
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }

        var bestCandidate: TrackerImportSourceCandidate? = null
        for (sManga in page.mangas.take(8)) {
            val domainManga = sManga.toDomainManga(source.id)
            val score = titlesToScoreAgainst.maxOfOrNull { ref ->
                TrackerSyncLogic.scoreAutoTrackCandidate(ref, domainManga.title)
            } ?: 0.0
            if (bestCandidate == null || score > bestCandidate.confidence) {
                bestCandidate = TrackerImportSourceCandidate(
                    sourceId = source.id,
                    sourceName = source.name,
                    sourceLang = source.lang,
                    manga = domainManga,
                    confidence = score,
                )
            }
        }
        return bestCandidate
    }

    private fun statusPriority(status: TrackerImportStatus): Int = when (status) {
        TrackerImportStatus.READING -> 0
        TrackerImportStatus.REREADING -> 1
        TrackerImportStatus.PLAN_TO_READ -> 2
        TrackerImportStatus.ON_HOLD -> 3
        TrackerImportStatus.COMPLETED -> 4
        TrackerImportStatus.DROPPED -> 5
    }

    companion object {
        const val MIN_SOURCE_MATCH_CONFIDENCE = 0.65
        const val MAX_BATCH_MATCH_ITEMS = 30
        private const val MAX_SOURCES_PER_BATCH = 6
        private const val MAX_EXPLICIT_SOURCES_PER_BATCH = 10
        private const val MATCH_CONCURRENCY = 3
        private const val IMPORT_CONCURRENCY = 2
        private const val SOURCE_SEARCH_TIMEOUT_MS = 10_000L
        private const val CHAPTER_SYNC_TIMEOUT_MS = 12_000L
        private const val MATCH_PACING_MS = 100L
        private const val IMPORT_PACING_MS = 120L
    }
}
