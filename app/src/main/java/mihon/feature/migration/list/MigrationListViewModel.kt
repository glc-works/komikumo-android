package mihon.feature.migration.list

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.feature.migration.background.MigrationEntry
import mihon.feature.migration.background.MigrationQueue
import mihon.feature.migration.background.MigrationTarget
import mihon.feature.migration.background.MigrationWorker
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.models.MigratingManga.Status
import mihon.feature.profile.ProfileManager
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import java.util.concurrent.ConcurrentHashMap

/**
 * Shows the [MigrationQueue]. The work itself goes on in [MigrationWorker], whether this is open or not.
 */
@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class MigrationListViewModel(
    private val context: Context,
    private val preferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val getChapterSummaryByMangaId: GetChapterSummaryByMangaId,
    private val queue: MigrationQueue,
    profileManager: ProfileManager,
) : ViewModel() {

    val state: StateFlow<MigrationListViewModel.State>
        field = MutableStateFlow<MigrationListViewModel.State>(State())

    private val navigateBackChannel = Channel<Unit>(Channel.CONFLATED)
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    private val currentManga = ConcurrentHashMap<Long, SearchResult.Success>()
    private val targetManga = ConcurrentHashMap<MigrationTarget, SearchResult.Success>()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            combine(queue.session, profileManager.state) { session, profiles ->
                session.entries.filter { it.profileId == profiles.activeProfileId }
            }
                .distinctUntilChanged()
                .conflate()
                .collect { entries ->
                    val items = coroutineScope { entries.map { async { it.toItem() } }.awaitAll() }.filterNotNull()
                    state.update { it.copy(items = items) }
                    if (items.isEmpty()) navigateBackChannel.send(Unit)
                }
        }
    }

    private suspend fun MigrationEntry.toItem(): MigratingManga? {
        val current = currentManga.getOrLoad(mangaId) { loadManga(mangaId) } ?: return null
        return MigratingManga(
            manga = current.manga,
            chapterCount = current.chapterCount,
            latestChapter = current.latestChapter,
            source = current.source,
            searchResult = when (state) {
                MigrationEntry.State.SEARCHING -> SearchResult.Searching
                else -> target?.let { targetManga.getOrLoad(it) { loadManga(it.mangaId) } } ?: SearchResult.NotFound
            },
            status = when (state) {
                MigrationEntry.State.QUEUED -> Status.QUEUED
                MigrationEntry.State.MIGRATING -> Status.MIGRATING
                else -> if (failed) Status.FAILED else Status.IDLE
            },
            incomplete = state == MigrationEntry.State.NOT_FOUND && incomplete,
        )
    }

    private suspend fun loadManga(id: Long): SearchResult.Success? {
        val manga = getManga.await(id) ?: return null
        val chapters = getChapterSummaryByMangaId.await(id)
        return SearchResult.Success(
            manga = manga,
            chapterCount = chapters.chapterCount.toInt(),
            latestChapter = chapters.latestChapterNumber,
            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(preferences),
        )
    }

    private suspend fun <K : Any, V : Any> ConcurrentHashMap<K, V>.getOrLoad(key: K, load: suspend () -> V?): V? {
        return get(key) ?: load()?.also { put(key, it) }
    }

    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            queue.pick(mangaId = current, targetId = target)
            MigrationWorker.start(context.workManager)
            val result = queue.session.first { it[current]?.pickedMangaId != target }[current]
            if (result?.state == MigrationEntry.State.NOT_FOUND) {
                withContext(Dispatchers.Main) { onMissingChapters() }
            }
        }
    }

    fun skipAllNotFound() {
        viewModelScope.launch {
            queue.remove(state.value.items.filter { it.searchResult == SearchResult.NotFound }.map { it.manga.id })
        }
    }

    fun retryIncomplete() {
        viewModelScope.launch {
            queue.retry(state.value.items.filter { it.incomplete }.map { it.manga.id })
            MigrationWorker.start(context.workManager)
        }
    }

    fun removeManga(mangaId: Long) {
        viewModelScope.launch { queue.remove(listOf(mangaId)) }
    }

    /**
     * Hands every match over to the background migration and, as the dialog says, skips the rest.
     */
    fun migrateMangas(replace: Boolean) {
        val (matched, skipped) = state.value.items
            .filterNot { it.isConfirmed }
            .partition { it.searchResult is SearchResult.Success }
        dismissDialog()
        viewModelScope.launch {
            confirm(matched.map { it.manga.id }, replace)
            queue.remove(skipped.map { it.manga.id })
            navigateBackChannel.send(Unit)
        }
    }

    fun migrateNow(mangaId: Long, replace: Boolean) {
        viewModelScope.launch { confirm(listOf(mangaId), replace) }
    }

    fun cancelMigration(mangaId: Long) {
        viewModelScope.launch { queue.unconfirm(mangaId) }
    }

    private suspend fun confirm(mangaIds: List<Long>, replace: Boolean) {
        queue.confirm(mangaIds, replace, preferences.migrationFlags.get())
        MigrationWorker.start(context.workManager)
    }

    /**
     * Gives up on the whole list.
     */
    fun stop() {
        dismissDialog()
        viewModelScope.launch { queue.discard(state.value.items.map { it.manga.id }) }
    }

    fun showMigrateDialog(copy: Boolean) {
        state.update { current ->
            val items = current.items.filterNot { it.isConfirmed }
            current.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    totalCount = items.size,
                    skippedCount = items.count { it.searchResult !is SearchResult.Success },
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

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data object Exit : Dialog
    }

    @Immutable
    data class State(
        val items: List<MigratingManga> = listOf(),
        val dialog: Dialog? = null,
    ) {
        val matchedCount: Int = items.count { it.searchResult is SearchResult.Success }
        val notFoundCount: Int = items.count { it.searchResult == SearchResult.NotFound }
        val searchingCount: Int = items.count { it.searchResult == SearchResult.Searching }
        val canRetry: Boolean = searchingCount == 0 && items.any { it.incomplete }
        val finishedCount: Int = items.size - searchingCount
        val canMigrate: Boolean = items.any { !it.isConfirmed && it.searchResult is SearchResult.Success }
    }
}
