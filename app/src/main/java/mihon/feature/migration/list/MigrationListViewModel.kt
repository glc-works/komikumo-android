package mihon.feature.migration.list

import androidx.annotation.FloatRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class MigrationListViewModel(
    @Assisted mangaIds: Collection<Long>,
    @Assisted extraSearchQuery: String?,
    private val preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChapterSummaryByMangaId: GetChapterSummaryByMangaId,
    private val migrateManga: MigrateMangaUseCase,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
) : ViewModel() {

    val state: StateFlow<MigrationListViewModel.State>
        field = MutableStateFlow<MigrationListViewModel.State>(State())

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaIds: Collection<Long>, extraSearchQuery: String?): MigrationListViewModel
    }

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery)

    val items
        inline get() = state.value.items

    private val hideUnmatched = preferences.migrationHideUnmatched.get()
    private val hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    private var migrateJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(preferences),
                            parentContext = viewModelScope.coroutineContext,
                        )
                    }
                }
                .awaitAll()
                .filterNotNull()
            state.update {
                it.copy(
                    items = manga,
                    searchingCount = manga.size,
                )
            }
            runMigrations(manga)
        }
    }

    private suspend fun getChapterInfo(id: Long) = getChapterSummaryByMangaId.await(id).let { summary ->
        ChapterInfo(
            latestChapter = summary.latestChapterNumber,
            chapterCount = summary.chapterCount.toInt(),
        )
    }

    private suspend fun Manga.toSuccessSearchResult(): SearchResult.Success {
        val chapterInfo = getChapterInfo(id)
        val source = sourceManager.getOrStub(source).getNameForMangaInfo(preferences)
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        val prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        val deepSearchMode = preferences.migrationDeepSearchMode.get()

        val sources = preferences.migrationSources.get()
            .mapNotNull { sourceManager.get(it) }

        val mangaSemaphore = Semaphore(BATCH_SEARCH_CONCURRENCY)

        coroutineScope {
            mangas.map { manga ->
                async {
                    mangaSemaphore.withPermit {
                        if (!currentCoroutineContext().isActive) return@withPermit
                        if (manga.manga.id !in state.value.mangaIds) return@withPermit
                        if (manga.searchResult.value != SearchResult.Searching) return@withPermit
                        if (!manga.migrationScope.isActive) return@withPermit

                        val result = try {
                            manga.migrationScope.async {
                                if (prioritizeByChapters) {
                                    val sourceSemaphore = Semaphore(5)
                                    sources.map { source ->
                                        async innerAsync@{
                                            sourceSemaphore.withPermit {
                                                val result = searchSource(manga.manga, source, deepSearchMode)
                                                if (result == null || result.second.chapterCount == 0) {
                                                    return@innerAsync null
                                                }
                                                result
                                            }
                                        }
                                    }
                                        .mapNotNull { it.await() }
                                        .maxByOrNull { it.second.latestChapter ?: 0.0 }
                                } else {
                                    sources.forEach { source ->
                                        val result = searchSource(manga.manga, source, deepSearchMode)
                                        if (result != null && result.second.chapterCount > 0) return@async result
                                    }
                                    null
                                }
                            }
                                .await()
                        } catch (_: CancellationException) {
                            return@withPermit
                        }

                        var matchedManga = result?.first
                        if (matchedManga != null && matchedManga.thumbnailUrl == null) {
                            try {
                                matchedManga = withTimeout(SOURCE_SEARCH_TIMEOUT_MS) {
                                    updateMangaFromRemote(
                                        matchedManga,
                                        fetchDetails = true,
                                        manualFetch = true,
                                    ).getOrThrow().manga
                                }
                            } catch (e: CancellationException) {
                                if (e !is TimeoutCancellationException) throw e
                            } catch (_: Throwable) {
                            }
                        }

                        manga.searchResult.value = matchedManga?.toSuccessSearchResult() ?: SearchResult.NotFound

                        if (result == null && hideUnmatched) {
                            removeManga(manga)
                        }
                        if (result != null &&
                            hideWithoutUpdates &&
                            (result.second.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
                        ) {
                            removeManga(manga)
                        }

                        updateMigrationProgress()
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun searchSource(
        manga: Manga,
        source: Source,
        deepSearchMode: Boolean,
    ): Pair<Manga, ChapterInfo>? {
        return try {
            withTimeout(SOURCE_SEARCH_TIMEOUT_MS) {
                val searchResult = if (deepSearchMode) {
                    smartSearchEngine.deepSearch(source, manga.title)
                } else {
                    smartSearchEngine.regularSearch(source, manga.title)
                }

                if (searchResult == null || (searchResult.url == manga.url && source.id == manga.source)) {
                    return@withTimeout null
                }

                val localManga = networkToLocalManga(searchResult)
                try {
                    updateMangaFromRemote(localManga, fetchChapters = true).getOrThrow()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e)
                }
                localManga to getChapterInfo(localManga.id)
            }
        } catch (e: TimeoutCancellationException) {
            logcat(LogPriority.WARN, e) { "Migration source search timed out on ${source.name} for ${manga.title}" }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e) { "Migration source search failed on ${source.name} for ${manga.title}" }
            null
        }
    }

    private suspend fun updateMigrationProgress() {
        var shouldNavigateBack = false
        state.update { current ->
            val currentItems = current.items
            val matched = currentItems.count { it.searchResult.value is SearchResult.Success }
            val notFound = currentItems.count { it.searchResult.value == SearchResult.NotFound }
            val searching = currentItems.count { it.searchResult.value == SearchResult.Searching }
            val finished = currentItems.size - searching
            shouldNavigateBack = currentItems.isEmpty()
            current.copy(
                finishedCount = finished,
                matchedCount = matched,
                notFoundCount = notFound,
                searchingCount = searching,
                hasMatchedItems = matched > 0,
                migrationComplete = searching == 0 && matched > 0,
            )
        }
        if (shouldNavigateBack) {
            navigateBack()
        }
    }

    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        val migratingManga = items.find { it.manga.id == current } ?: return
        migratingManga.searchResult.value = SearchResult.Searching
        viewModelScope.launch(Dispatchers.IO) {
            updateMigrationProgress()
            val result = migratingManga.migrationScope.async {
                val manga = getManga.await(target) ?: return@async null
                try {
                    val source = sourceManager.get(manga.source)!!
                    updateMangaFromRemote(source = source, manga = manga, fetchChapters = true).getOrThrow().manga
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.WARN, e) { "Failed to fetch target manga chapters for migration" }
                    null
                }
            }
                .await()

            if (result == null) {
                migratingManga.searchResult.value = SearchResult.NotFound
                updateMigrationProgress()
                withContext(Dispatchers.Main) { onMissingChapters() }
                return@launch
            }

            migratingManga.searchResult.value = result.toSuccessSearchResult()
            updateMigrationProgress()
        }
    }

    fun skipAllNotFound() {
        viewModelScope.launch(Dispatchers.IO) {
            val toRemove = items.filter { it.searchResult.value == SearchResult.NotFound }
            if (toRemove.isEmpty()) return@launch
            val removeIds = toRemove.map { it.manga.id }.toSet()
            state.update { current ->
                current.copy(items = current.items.filterNot { it.manga.id in removeIds })
            }
            toRemove.forEach { it.migrationScope.cancel() }
            updateMigrationProgress()
        }
    }

    fun migrateMangas() {
        migrateMangas(replace = true)
    }

    fun copyMangas() {
        migrateMangas(replace = false)
    }

    private fun migrateMangas(replace: Boolean) {
        migrateJob = viewModelScope.launch(Dispatchers.IO) {
            state.update { it.copy(dialog = Dialog.Progress(0f)) }
            val snapshot = items
            snapshot.forEach { item ->
                if (item.searchResult.value == SearchResult.Searching) {
                    item.migrationScope.cancel()
                }
            }
            val ready = snapshot.mapNotNull { manga ->
                val target = (manga.searchResult.value as? SearchResult.Success)?.manga
                if (target != null) manga to target else null
            }
            try {
                if (ready.isNotEmpty()) {
                    ready.forEachIndexed { index, (manga, target) ->
                        try {
                            ensureActive()
                            migrateManga(current = manga.manga, target = target, replace = replace)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            logcat(LogPriority.WARN, throwable = e)
                        }
                        state.update {
                            it.copy(dialog = Dialog.Progress(((index + 1).toFloat() / ready.size).coerceAtMost(1f)))
                        }
                    }
                }

                navigateBack()
            } finally {
                state.update { it.copy(dialog = null) }
                migrateJob = null
            }
        }
    }

    fun cancelMigrate() {
        migrateJob?.cancel()
        migrateJob = null
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    private val activeSingleMigrations = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    fun migrateNow(mangaId: Long, replace: Boolean) {
        if (!activeSingleMigrations.add(mangaId)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val manga = items.find { it.manga.id == mangaId } ?: return@launch
                val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@launch
                migrateManga(current = manga.manga, target = target, replace = replace)

                removeManga(mangaId)
            } finally {
                activeSingleMigrations.remove(mangaId)
            }
        }
    }

    fun removeManga(mangaId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val item = items.find { it.manga.id == mangaId } ?: return@launch
            removeManga(item)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga) {
        state.update { current ->
            current.copy(items = current.items.filterNot { it.manga.id == item.manga.id })
        }
    }

    override fun onCleared() {
        items.forEach {
            it.migrationScope.cancel()
        }
    }

    fun showMigrateDialog(copy: Boolean) {
        state.update { current ->
            val currentItems = current.items
            current.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    totalCount = currentItems.size,
                    skippedCount = currentItems.count { it.searchResult.value !is SearchResult.Success },
                ),
            )
        }
    }

    fun showExitDialog() {
        state.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        state.update { it.copy(dialog = null) }
    }

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
    )

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data class Progress(@FloatRange(0.0, 1.0) val progress: Float) : Dialog
        data object Exit : Dialog
    }

    data class State(
        val items: List<MigratingManga> = listOf(),
        val finishedCount: Int = 0,
        val matchedCount: Int = 0,
        val notFoundCount: Int = 0,
        val searchingCount: Int = 0,
        val hasMatchedItems: Boolean = false,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }

    companion object {
        private const val BATCH_SEARCH_CONCURRENCY = 3
        private const val SOURCE_SEARCH_TIMEOUT_MS = 12_000L
    }
}
