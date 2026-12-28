package mihon.feature.migration.background

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.library.UpdateErrorClassifier
import mihon.feature.library.UpdateFailureCategory
import mihon.feature.migration.ApkToPortableMigrationPlanner
import mihon.feature.migration.SmartMigrationRanker
import mihon.feature.migration.background.MigrationSourceGate.Answer
import mihon.feature.migration.background.MigrationSourceGate.OfflineException
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Works off the [MigrationQueue]: a few searches at a time, and next to them one migration at a time.
 */
@Inject
@SingleIn(AppScope::class)
class MigrationRunner(
    private val queue: MigrationQueue,
    private val openReaders: OpenReaderTracker,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChapterSummaryByMangaId: GetChapterSummaryByMangaId,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val migrateManga: MigrateMangaUseCase,
    private val catalog: MigrationCatalog,
) {
    // Outlives a run, as a cancelled one still finishes the title it's migrating
    private val claimedMangaIds = MutableStateFlow<Set<Long>>(emptySet())

    suspend fun hasWork(): Boolean = queue.current().hasWork(openReaders.currentOpenMangaIds)

    /**
     * Returns once there's nothing left to do but wait for the user.
     *
     * @throws OfflineException if the network is gone, with the titles it was needed for still in the queue.
     */
    suspend fun run(gate: MigrationSourceGate = MigrationSourceGate()) = coroutineScope {
        val catalogRun = catalog.Run()
        repeat(SEARCH_CONCURRENCY) {
            launch {
                processEach({ session, _, claimed ->
                    session.entries.find { it.state == MigrationEntry.State.SEARCHING && it.mangaId !in claimed }
                }) { search(it.mangaId, gate, catalogRun) }
            }
        }
        launch {
            processEach({ session, open, claimed ->
                session.nextToMigrate(open).takeIf { it?.mangaId !in claimed }
            }) { migrate(it, gate) }
        }
    }

    private suspend fun processEach(
        next: (session: MigrationSession, openMangaIds: Set<Long>, claimed: Set<Long>) -> MigrationEntry?,
        process: suspend (MigrationEntry) -> Unit,
    ) {
        while (true) {
            // A search still running can lead to a migration, so everyone stays until all work is done
            val entry = combine(queue.session, openReaders.openMangaIds, claimedMangaIds) { session, open, claimed ->
                next(session, open, claimed) to session.hasWork(open)
            }
                .first { (entry, hasWork) -> entry != null || !hasWork }
                .first
                ?: return

            if (!claim(entry.mangaId)) continue
            try {
                process(entry)
            } finally {
                release(entry.mangaId)
            }
        }
    }

    private suspend fun search(mangaId: Long, gate: MigrationSourceGate, catalogRun: MigrationCatalog.Run) {
        val session = queue.current()
        val entry = session[mangaId]?.takeIf { it.state == MigrationEntry.State.SEARCHING } ?: return
        val search = session.searches.getValue(entry.searchId)

        val manga = getManga.await(mangaId)
        currentCoroutineContext().ensureActive()
        if (manga == null) {
            queue.remove(listOf(mangaId))
            return
        }

        cancelIfChanged(entry) {
            var hide = false
            val result = try {
                if (entry.pickedMangaId != null) {
                    fetchPicked(entry.pickedMangaId, gate)
                } else {
                    findMatch(manga, search, gate, catalogRun).also { hide = shouldHide(mangaId, it, search) }
                }
            } catch (e: OfflineException) {
                throw e
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                logcat(LogPriority.ERROR, e) { "Migration search failed for ${manga.title}" }
                hide = false
                SearchResult(match = null, incomplete = true)
            }
            queue.finishSearch(entry, result.match?.target, result.incomplete, hide)
        }
    }

    /**
     * Stops [block] once the user skips the title or picks a match for it.
     */
    private suspend fun cancelIfChanged(entry: MigrationEntry, block: suspend () -> Unit) = coroutineScope {
        val work = launch { block() }
        val watcher = launch {
            queue.session.first { it[entry.mangaId] != entry }
            work.cancel()
        }
        work.join()
        watcher.cancel()
    }

    private suspend fun shouldHide(mangaId: Long, result: SearchResult, search: MigrationSearch): Boolean {
        // The source that didn't answer may have what the user is looking for
        if (result.incomplete) return false
        val match = result.match ?: return search.hideUnmatched
        if (!search.hideWithoutUpdates) return false
        val latestChapter = getChapterSummaryByMangaId.await(mangaId).latestChapterNumber
        return (match.chapters.latestChapterNumber ?: 0.0) <= (latestChapter ?: 0.0)
    }

    private suspend fun findMatch(
        manga: Manga,
        search: MigrationSearch,
        gate: MigrationSourceGate,
        catalogRun: MigrationCatalog.Run,
    ): SearchResult {
        val engine = SmartSourceSearchEngine(search.extraQuery)
        val sourceIds = search.sourceIds.filter { sourceManager.get(it) != null }
        val availability = if (sourceIds.size > 1) catalogRun.availability(manga) else emptyList()
        val latestChapter = getChapterSummaryByMangaId.await(manga.id).latestChapterNumber ?: 0.0
        // One that is behind the title isn't worth asking before those the user put first
        val useful = availability.filter {
            val reportedChapter = it.latestChapter ?: 0.0
            if (search.hideWithoutUpdates) reportedChapter > latestChapter else reportedChapter >= latestChapter
        }
        val reported = SmartMigrationRanker.reportedSourceIds(sourceIds, useful, excludeSourceId = manga.source)
        val others = sourceIds - reported.toSet()

        val result = if (search.prioritizeByChapters) {
            val semaphore = Semaphore(SOURCE_CONCURRENCY)
            suspend fun searchAll(ids: List<Long>) = coroutineScope {
                ids
                    .map { async { semaphore.withPermit { searchSource(manga, it, search.deepSearch, engine, gate) } } }
                    .awaitAll()
            }
            var answers = searchAll(reported)
            val found = answers.bestMatch()?.chapters?.latestChapterNumber ?: 0.0
            val furthest = availability.maxOfOrNull { it.latestChapter ?: 0.0 } ?: 0.0
            // Otherwise another source may be further ahead than the catalog knows
            if (found <= latestChapter || found < furthest) answers += searchAll(others)
            SearchResult(answers.bestMatch(), incomplete = answers.any { it.incomplete })
        } else {
            val behind = SmartMigrationRanker.reportedSourceIds(sourceIds, availability - useful.toSet())
            val sameSite = sameSiteSourceIds(manga.source, sourceIds) - behind.toSet()
            var incomplete = false
            var match: Match? = null
            for (sourceId in (sameSite + reported + others).distinct()) {
                val answer = searchSource(manga, sourceId, search.deepSearch, engine, gate)
                incomplete = incomplete || answer.incomplete
                match = answer.match ?: continue
                break
            }
            SearchResult(match, incomplete)
        }
        result.match?.let { fetchMissingCover(it.target.mangaId, gate) }
        return result
    }

    /**
     * Those of [sourceIds] that are the site of [sourceId] too, such as the plugin of a site whose extension is gone.
     */
    private suspend fun sameSiteSourceIds(sourceId: Long, sourceIds: List<Long>): List<Long> {
        if (sourceIds.size < 2) return emptyList()
        val source = sourceManager.getOrStub(sourceId)
        val name = ApkToPortableMigrationPlanner.normalizeExactKey(source.name)
        if (name.isEmpty()) return emptyList()
        return sourceIds.filter { id ->
            val other = sourceManager.get(id)?.takeIf { id != sourceId } ?: return@filter false
            other.legacyLang == source.legacyLang &&
                ApkToPortableMigrationPlanner.normalizeExactKey(other.name) == name
        }
    }

    private fun List<SearchResult>.bestMatch(): Match? =
        mapNotNull { it.match }.maxByOrNull { it.chapters.latestChapterNumber ?: 0.0 }

    private suspend fun searchSource(
        manga: Manga,
        sourceId: Long,
        deepSearch: Boolean,
        engine: SmartSourceSearchEngine,
        gate: MigrationSourceGate,
    ): SearchResult {
        val source = sourceManager.get(sourceId) ?: return SearchResult(match = null)
        val answer = gate.query(sourceId, site = source.site()) {
            withTimeout(SOURCE_TIMEOUT) {
                val found = if (deepSearch) {
                    engine.deepSearch(source, manga.title)
                } else {
                    engine.regularSearch(source, manga.title)
                }
                if (found == null || (found.url == manga.url && sourceId == manga.source)) {
                    return@withTimeout SearchResult(match = null)
                }

                val target = networkToLocalManga(found)
                val failure = updateMangaFromRemote(target, fetchChapters = true).exceptionOrNull()
                currentCoroutineContext().ensureActive()
                val category = failure?.let(UpdateErrorClassifier::classify)
                if (failure != null && category == UpdateFailureCategory.HTTP_429) throw failure
                // Chapters known from before are good enough to compare, but not to migrate with
                val match = target.toMatch(chaptersFetched = failure == null)
                if (match.chapters.chapterCount > 0) return@withTimeout SearchResult(match)
                if (failure != null && category != UpdateFailureCategory.NO_CHAPTERS) throw failure
                SearchResult(match = null)
            }
        }
        return when (answer) {
            is Answer.Success -> answer.value
            Answer.Failed -> SearchResult(match = null, incomplete = true)
        }
    }

    private suspend fun fetchPicked(mangaId: Long, gate: MigrationSourceGate): SearchResult {
        val target = getManga.await(mangaId)
        currentCoroutineContext().ensureActive()
        if (target == null) return SearchResult(match = null)
        return when (fetchChapters(target, gate)) {
            is Answer.Success -> SearchResult(target.toMatch(chaptersFetched = true))
            Answer.Failed -> SearchResult(match = null)
        }
    }

    private suspend fun fetchChapters(target: Manga, gate: MigrationSourceGate): Answer<Unit> {
        return gate.query(target.source, site = siteOf(target.source)) {
            updateMangaFromRemote(target, fetchChapters = true).getOrThrow()
            Unit
        }
    }

    private suspend fun fetchMissingCover(mangaId: Long, gate: MigrationSourceGate) {
        val target = getManga.await(mangaId) ?: return
        if (target.thumbnailUrl != null) return
        // The match shouldn't have to wait for its cover
        gate.query(target.source, site = siteOf(target.source), canWait = false) {
            withTimeout(SOURCE_TIMEOUT) {
                updateMangaFromRemote(target, fetchDetails = true, manualFetch = true).getOrThrow()
            }
            Unit
        }
    }

    private suspend fun siteOf(sourceId: Long): Any = sourceManager.get(sourceId)?.site() ?: sourceId

    /** Sources for several languages often share one server. */
    private fun Source.site(): Any = (this as? HttpSource)?.baseUrl?.toHttpUrlOrNull()?.host ?: id

    private suspend fun Manga.toMatch(chaptersFetched: Boolean) = Match(
        target = MigrationTarget(
            mangaId = id,
            source = source,
            url = url,
            chaptersFetchedAt = Clock.System.now().toEpochMilliseconds().takeIf { chaptersFetched },
        ),
        chapters = getChapterSummaryByMangaId.await(id),
    )

    private suspend fun migrate(entry: MigrationEntry, gate: MigrationSourceGate) {
        if (entry.moved) return withContext(NonCancellable) { deleteDownloads(entry) }
        val target = entry.target ?: return queue.finishMigration(entry.mangaId, MigrationOutcome.TARGET_GONE)
        val targetManga = getManga.await(target.mangaId)
        currentCoroutineContext().ensureActive()
        if (targetManga == null || targetManga.source != target.source || targetManga.url != target.url) {
            return queue.finishMigration(entry.mangaId, MigrationOutcome.TARGET_GONE)
        }

        // An interrupted migration had its chapters already
        val wasInterrupted = entry.state == MigrationEntry.State.MIGRATING
        // Not while holding the reader back, it may take a while
        if (!wasInterrupted && !target.hasRecentChapters() && fetchChapters(targetManga, gate) is Answer.Failed) {
            return queue.finishMigration(entry.mangaId, MigrationOutcome.FAILED)
        }

        // Cancelling takes effect before or after this title, never halfway
        withContext(NonCancellable) {
            var outcome: MigrationOutcome? = null
            openReaders.runIfClosed(setOf(entry.mangaId, target.mangaId)) {
                if (queue.startMigration(entry)) outcome = migrate(entry, target, wasInterrupted)
            }
            // The reader doesn't have to wait for the storage
            val removeDownloads = MigrationFlag.REMOVE_DOWNLOAD in MigrationFlag.fromBit(entry.flags)
            if (removeDownloads && outcome == MigrationOutcome.MOVED) {
                queue.markMoved(entry.mangaId)
                deleteDownloads(entry)
            } else {
                outcome?.let { queue.finishMigration(entry.mangaId, it) }
            }
        }
    }

    private suspend fun deleteDownloads(entry: MigrationEntry) {
        getManga.await(entry.mangaId)?.let { migrateManga.deleteDownloads(it) }
        queue.finishMigration(entry.mangaId, MigrationOutcome.MOVED)
    }

    private suspend fun migrate(
        entry: MigrationEntry,
        target: MigrationTarget,
        wasInterrupted: Boolean,
    ): MigrationOutcome {
        val current = getManga.await(entry.mangaId) ?: return MigrationOutcome.DROPPED
        val targetManga = getManga.await(target.mangaId) ?: return MigrationOutcome.TARGET_GONE
        // The downloads are deleted by the caller
        val flags = MigrationFlag.fromBit(entry.flags) - MigrationFlag.REMOVE_DOWNLOAD
        if (entry.replace && !current.favorite) {
            // Switching takes one out and puts the other in, otherwise it was the user who took it out
            if (!wasInterrupted || !targetManga.favorite) return MigrationOutcome.DROPPED
            migrateManga.finish(current, targetManga, flags)
            return MigrationOutcome.MOVED
        }

        val isMigrated = migrateManga(
            current = current,
            target = targetManga,
            replace = entry.replace,
            flags = flags,
            fetchChapters = false,
        )
        return if (isMigrated) MigrationOutcome.MOVED else MigrationOutcome.FAILED
    }

    private fun MigrationTarget.hasRecentChapters(): Boolean {
        val fetchedAt = chaptersFetchedAt ?: return false
        val age = Clock.System.now() - Instant.fromEpochMilliseconds(fetchedAt)
        return !age.isNegative() && age < CHAPTERS_MAX_AGE
    }

    private fun claim(mangaId: Long): Boolean {
        while (true) {
            val claimed = claimedMangaIds.value
            if (mangaId in claimed) return false
            if (claimedMangaIds.compareAndSet(claimed, claimed + mangaId)) return true
        }
    }

    private fun release(mangaId: Long) {
        while (true) {
            val claimed = claimedMangaIds.value
            if (claimedMangaIds.compareAndSet(claimed, claimed - mangaId)) return
        }
    }

    private class Match(val target: MigrationTarget, val chapters: ChapterSummary)

    private class SearchResult(val match: Match?, val incomplete: Boolean = false)

    companion object {
        // More than a site gets at the same time, which the gate sees to, so titles waiting for one leave others busy
        private const val SEARCH_CONCURRENCY = 6
        private const val SOURCE_CONCURRENCY = 5
        private val SOURCE_TIMEOUT = 12.seconds
        private val CHAPTERS_MAX_AGE = 1.hours
    }
}
