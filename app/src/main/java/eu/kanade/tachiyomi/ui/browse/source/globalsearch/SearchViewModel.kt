package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mihon.domain.manga.model.toDomainManga
import mihon.feature.search.CanonicalTag
import mihon.feature.search.GlobalSearchRelevanceScorer
import mihon.feature.search.SearchHistoryEntry
import mihon.feature.search.SearchHistoryStore
import mihon.feature.search.SourceGroup
import mihon.feature.search.SourcePickerEntry
import mihon.feature.search.SourceTagIndexer
import mihon.feature.search.TagCatalogService
import mihon.feature.search.TagMatchCompatibility
import mihon.feature.search.TagNormalizer
import tachiyomi.core.common.preference.toggle
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

abstract class SearchViewModel(
    initialState: State = State(),
    sourcePreferences: SourcePreferences,
    private val sourceManager: SourceManager,
    private val extensionManager: ExtensionManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getManga: GetManga,
    private val preferences: SourcePreferences,
) : ViewModel() {

    protected open val tagCatalogService: TagCatalogService? = null
    protected open val searchHistoryStore: SearchHistoryStore? = null

    val state: StateFlow<State>
        field = MutableStateFlow<State>(initialState)

    // Subclasses can't touch the backing field (Kotlin forbids a visibility modifier on one),
    // so state writes from them go through here.
    protected fun updateState(function: (State) -> State) {
        state.update(function)
    }

    private val coroutineDispatcher = Dispatchers.IO.limitedParallelism(5)
    private var searchJob: Job? = null
    private var catalogJob: Job? = null

    // Numbers searches so late batches from a cancelled/superseded search are never written into newer results.
    private val lastSearchId = AtomicInteger(0)

    private val enabledLanguages = sourcePreferences.enabledLanguages.get()
    private val disabledSources = sourcePreferences.disabledSources.get()
    protected val pinnedSources = sourcePreferences.pinnedSources.get()

    // Parsed once per ViewModel so sorting and recomposition avoid allocating "$id" strings per source.
    private val pinnedSourceIds = parseSourceIds(pinnedSources)
    private val disabledSourceIds = parseSourceIds(disabledSources)

    // Keyed by instance so a source replaced by an extension update picks up its new name.
    private val sourceSortNames = ConcurrentHashMap<Source, String>()

    protected val Source.isPinned: Boolean
        get() = id in pinnedSourceIds

    private val Source.sortName: String
        get() = sourceSortNames.computeIfAbsent(this) { "${it.name.lowercase()} (${it.legacyLang})" }

    private var lastQuery: String? = null
    private var lastSourceFilter: SourceFilter? = null
    private var lastSelectedSourceIds: Set<Long> = emptySet()
    private var lastSelectedLanguage: String? = null
    private var lastIncludeTags: List<String> = emptyList()
    private var lastExcludeTags: List<String> = emptyList()

    protected var extensionFilter: String? = null

    open val sortComparator = { map: Map<Source, SearchItemResult> ->
        val currentState = state.value
        val activeQuery = currentState.searchQuery
        val useRelevance = currentState.sortByRelevance && !activeQuery.isNullOrBlank()
        compareBy<Source>(
            {
                when (val r = map[it]) {
                    is SearchItemResult.Success -> if (r.isEmpty) 1 else 0
                    SearchItemResult.Loading -> 1
                    is SearchItemResult.Error -> 2
                    is SearchItemResult.UnsupportedTags -> 3
                    null -> 3
                }
            },
            {
                if (!useRelevance) {
                    0.0
                } else {
                    val r = map[it] as? SearchItemResult.Success
                    if (r == null || r.isEmpty) {
                        0.0
                    } else {
                        -GlobalSearchRelevanceScorer.scoreSourceResult(
                            query = activeQuery,
                            titles = r.result.map { manga -> manga.title },
                        )
                    }
                }
            },
            { !it.isPinned },
            { it.sortName },
            { it.id },
        )
    }

    init {
        viewModelScope.launch {
            preferences.globalSearchFilterState.changes().collectLatest { onlyShowHasResults ->
                state.update { it.copy(onlyShowHasResults = onlyShowHasResults) }
            }
        }
    }

    protected fun refreshTagCatalog() {
        val service = tagCatalogService ?: return
        catalogJob?.cancel()
        catalogJob = viewModelScope.launch(Dispatchers.Default) {
            val sources = getSelectedSources()
            val catalog = service.buildCatalogForSources(sources)
            state.update { current ->
                current.copy(
                    tagCatalog = catalog,
                    tagSuggestions = computeSuggestions(
                        catalog = catalog,
                        query = current.searchQuery,
                        selectedIds = (current.includeTagIds + current.excludeTagIds).toSet(),
                    ),
                )
            }
        }
    }

    @Composable
    fun getManga(initialManga: Manga): androidx.compose.runtime.State<Manga> {
        return produceState(initialValue = initialManga) {
            getManga.subscribe(initialManga.url, initialManga.source)
                .filterNotNull()
                .collectLatest { manga ->
                    value = manga
                }
        }
    }

    open suspend fun getEnabledSources(): List<Source> {
        return sourceManager.getAll()
            .filter {
                (it.legacyLang in enabledLanguages || it.legacyLang == "all" || it.isLocal()) &&
                    it.id !in disabledSourceIds
            }
            .sortedWith(
                compareBy(
                    { !it.isPinned },
                    { it.sortName },
                    { it.id },
                ),
            )
    }

    protected suspend fun getBaseEnabledSources(): List<Source> {
        return sourceManager.getAll()
            .filter {
                (it.legacyLang in enabledLanguages || it.legacyLang == "all" || it.isLocal()) &&
                    it.id !in disabledSourceIds
            }
            .sortedWith(
                compareBy(
                    { !it.isPinned },
                    { it.sortName },
                    { it.id },
                ),
            )
    }

    private suspend fun getSelectedSources(): List<Source> {
        val enabledSources = getEnabledSources()

        val filter = extensionFilter
        if (filter.isNullOrEmpty()) {
            return enabledSources
        }

        return extensionManager.getLoadedExtensions()
            .filter { it.pkgName == filter }
            .flatMap { it.sources }
            .filter { it in enabledSources }
    }

    fun updateSearchQuery(query: String?) {
        state.update { current ->
            current.copy(
                searchQuery = query,
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = query,
                    selectedIds = (current.includeTagIds + current.excludeTagIds).toSet(),
                ),
            )
        }
    }

    fun setSourceFilter(filter: SourceFilter) {
        state.update {
            it.copy(
                sourceFilter = filter,
                selectedSourceIds = emptySet(),
                activeSourceGroupId = null,
            )
        }
        refreshTagCatalog()
        search()
    }

    fun setCustomSources(sourceIds: Set<Long>) {
        state.update {
            it.copy(
                selectedSourceIds = sourceIds,
                activeSourceGroupId = null,
            )
        }
        refreshTagCatalog()
        search()
    }

    fun selectSourceGroup(group: SourceGroup?, toggleOffIfActive: Boolean = true) {
        state.update { current ->
            if (group == null || (toggleOffIfActive && current.activeSourceGroupId == group.id)) {
                current.copy(
                    activeSourceGroupId = null,
                    selectedSourceIds = emptySet(),
                )
            } else {
                current.copy(
                    activeSourceGroupId = group.id,
                    selectedSourceIds = group.sourceIds,
                )
            }
        }
        refreshTagCatalog()
        search()
    }

    fun setSelectedLanguage(language: String?) {
        state.update { it.copy(selectedLanguage = language) }
        refreshTagCatalog()
        search()
    }

    fun toggleSortByRelevance() {
        state.update { current ->
            val next = current.copy(sortByRelevance = !current.sortByRelevance)
            next
        }
        state.update { current ->
            current.copy(items = current.items.sorted())
        }
    }

    fun toggleFilterResults() {
        preferences.globalSearchFilterState.toggle()
    }

    fun selectSuggestedTag(tag: CanonicalTag) {
        state.update { current ->
            val updatedIncludes = (current.includeTagIds + tag.id).distinct()
            val updatedExcludes = current.excludeTagIds.filterNot { it == tag.id }
            // If the user typed the tag's own prefix/alias to discover it, clear the text so tag-only search works cleanly.
            val currentText = current.searchQuery?.trim().orEmpty()
            val clearedQuery = if (currentText.isNotEmpty() && matchesTagText(currentText, tag)) {
                ""
            } else {
                current.searchQuery
            }
            current.copy(
                searchQuery = clearedQuery,
                includeTagIds = updatedIncludes,
                excludeTagIds = updatedExcludes,
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = clearedQuery,
                    selectedIds = (updatedIncludes + updatedExcludes).toSet(),
                ),
            )
        }
        search(force = true)
    }

    fun cycleActiveTag(tagId: String) {
        state.update { current ->
            val (nextInc, nextExc) = when {
                tagId in current.includeTagIds -> {
                    current.includeTagIds.filterNot { it == tagId } to (current.excludeTagIds + tagId).distinct()
                }
                tagId in current.excludeTagIds -> {
                    current.includeTagIds to current.excludeTagIds.filterNot { it == tagId }
                }
                else -> {
                    (current.includeTagIds + tagId).distinct() to current.excludeTagIds
                }
            }
            current.copy(
                includeTagIds = nextInc,
                excludeTagIds = nextExc,
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = current.searchQuery,
                    selectedIds = (nextInc + nextExc).toSet(),
                ),
            )
        }
        triggerOrClearSearch()
    }

    fun removeTag(tagId: String) {
        state.update { current ->
            val nextInc = current.includeTagIds.filterNot { it == tagId }
            val nextExc = current.excludeTagIds.filterNot { it == tagId }
            current.copy(
                includeTagIds = nextInc,
                excludeTagIds = nextExc,
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = current.searchQuery,
                    selectedIds = (nextInc + nextExc).toSet(),
                ),
            )
        }
        triggerOrClearSearch()
    }

    fun clearTags() {
        state.update { current ->
            current.copy(
                includeTagIds = emptyList(),
                excludeTagIds = emptyList(),
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = current.searchQuery,
                    selectedIds = emptySet(),
                ),
            )
        }
        triggerOrClearSearch()
    }

    fun applyHistoryEntry(entry: SearchHistoryEntry) {
        state.update { current ->
            current.copy(
                searchQuery = entry.query,
                includeTagIds = entry.includeTagIds,
                excludeTagIds = entry.excludeTagIds,
                tagSuggestions = computeSuggestions(
                    catalog = current.tagCatalog,
                    query = entry.query,
                    selectedIds = (entry.includeTagIds + entry.excludeTagIds).toSet(),
                ),
            )
        }
        search(force = true)
    }

    fun removeHistoryEntry(entry: SearchHistoryEntry) {
        searchHistoryStore?.remove(entry)
    }

    fun clearHistory() {
        searchHistoryStore?.clear()
    }

    private val retryJobs = mutableMapOf<Long, Job>()

    fun retrySource(source: Source) {
        val current = state.value
        val query = current.searchQuery.orEmpty().trim()
        val includeTags = current.includeTagIds
        val excludeTags = current.excludeTagIds
        val currentSearchId = current.searchId
        if (query.isEmpty() && includeTags.isEmpty() && excludeTags.isEmpty()) return

        retryJobs.remove(source.id)?.cancel()
        putItems(mapOf(source to SearchItemResult.Loading), currentSearchId)
        retryJobs[source.id] = viewModelScope.launch(Dispatchers.IO) {
            val result = executeSourceSearch(
                source = source,
                query = query,
                includeTags = includeTags,
                excludeTags = excludeTags,
            )
            if (currentCoroutineContext().isActive) {
                putItems(mapOf(source to result), currentSearchId)
            }
        }
    }

    private fun cancelRetryJobs() {
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
    }

    private fun triggerOrClearSearch() {
        val current = state.value
        if (current.searchQuery.isNullOrBlank() && current.includeTagIds.isEmpty() && current.excludeTagIds.isEmpty()) {
            searchJob?.cancel()
            cancelRetryJobs()
            val searchId = lastSearchId.incrementAndGet()
            lastQuery = null
            lastIncludeTags = emptyList()
            lastExcludeTags = emptyList()
            state.update { it.copy(items = emptyMap(), searchId = searchId) }
        } else {
            search(force = true)
        }
    }

    fun search(force: Boolean = false) {
        val current = state.value
        val query = current.searchQuery.orEmpty().trim()
        val sourceFilter = current.sourceFilter
        val selectedSourceIds = current.selectedSourceIds
        val selectedLanguage = current.selectedLanguage
        val includeTags = current.includeTagIds
        val excludeTags = current.excludeTagIds

        if (query.isEmpty() && includeTags.isEmpty() && excludeTags.isEmpty()) return

        val sameCriteria = this.lastQuery == query &&
            this.lastIncludeTags == includeTags &&
            this.lastExcludeTags == excludeTags
        val sameScope = this.lastSourceFilter == sourceFilter &&
            this.lastSelectedSourceIds == selectedSourceIds &&
            this.lastSelectedLanguage == selectedLanguage
        if (!force && sameCriteria && sameScope) return

        this.lastQuery = query
        this.lastSourceFilter = sourceFilter
        this.lastSelectedSourceIds = selectedSourceIds
        this.lastSelectedLanguage = selectedLanguage
        this.lastIncludeTags = includeTags
        this.lastExcludeTags = excludeTags

        searchHistoryStore?.record(query, includeTags, excludeTags)

        searchJob?.cancel()
        cancelRetryJobs()
        val searchId = lastSearchId.incrementAndGet()

        searchJob = viewModelScope.launch(Dispatchers.IO) {
            val sources = getSelectedSources()

            // Reuse previous results when only switching source scope with identical query + tags.
            val initialItems = if (!force && sameCriteria) {
                val existingResults = state.value.items
                sources.associateWith { existingResults[it] ?: SearchItemResult.Loading }
            } else {
                sources.associateWith { SearchItemResult.Loading }
            }
            updateItems(initialItems, searchId)

            // Funnel source results into a single collector so finishing sources are sorted in batches
            // instead of re-sorting on every IO thread and recomposing once per source.
            val results = Channel<Pair<Source, SearchItemResult>>(Channel.UNLIMITED)
            val collectorJob = launch { collectResults(results, searchId) }

            sources.map { source ->
                async {
                    if (initialItems[source] !is SearchItemResult.Loading) {
                        return@async
                    }
                    val result = executeSourceSearch(
                        source = source,
                        query = query,
                        includeTags = includeTags,
                        excludeTags = excludeTags,
                    )
                    if (currentCoroutineContext().isActive) {
                        results.send(source to result)
                    }
                }
            }
                .awaitAll()

            results.close()
            collectorJob.join()
        }
    }

    private suspend fun executeSourceSearch(
        source: Source,
        query: String,
        includeTags: List<String>,
        excludeTags: List<String>,
    ): SearchItemResult {
        return try {
            val hasTags = includeTags.isNotEmpty() || excludeTags.isNotEmpty()
            val mapped = if (hasTags && tagCatalogService != null) {
                tagCatalogService!!.mapTagsToSource(source, includeTags, excludeTags)
            } else {
                null
            }

            if (mapped != null && query.isEmpty() && mapped.compatibility == TagMatchCompatibility.UNSUPPORTED) {
                val missing = (mapped.unmatchedIncludeIds + mapped.unmatchedExcludeIds).map { id ->
                    state.value.tagCatalog[id]?.displayName ?: id
                }
                return SearchItemResult.UnsupportedTags(missing)
            }

            val filterList: FilterList = mapped?.filterList ?: source.getFilterList()
            val page = withContext(coroutineDispatcher) {
                withTimeout(SOURCE_SEARCH_TIMEOUT_MS) {
                    source.getSearchManga(1, query, filterList)
                }
            }

            val titles = page.mangas
                .map { it.toDomainManga(source.id) }
                .distinctBy { it.url }
                .let { networkToLocalManga(it) }

            SearchItemResult.Success(
                result = titles,
                matchedTagCount = mapped?.matchedTotal ?: 0,
                requestedTagCount = mapped?.requestedTotal ?: 0,
            )
        } catch (_: TimeoutCancellationException) {
            SearchItemResult.Error(TimeoutException("Search timed out"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Catch Throwable (not only Exception) so a broken extension throwing Error (e.g. TODO(),
            // NoSuchMethodError, LinkageError) becomes an inline source error instead of crashing the app.
            SearchItemResult.Error(e)
        }
    }

    private fun computeSuggestions(
        catalog: Map<String, CanonicalTag>,
        query: String?,
        selectedIds: Set<String>,
    ): List<CanonicalTag> = SourceTagIndexer.recommendTags(
        catalog = catalog,
        query = query,
        selectedTagIds = selectedIds,
        requireSourceSupport = true,
        limit = 14,
    )

    private fun matchesTagText(text: String, tag: CanonicalTag): Boolean {
        val lower = text.lowercase()
        val norm = TagNormalizer.normalizeKey(text)
        val synonyms = TagNormalizer.knownSynonymsFor(tag.id)
        return tag.displayName.lowercase().startsWith(lower) ||
            (norm.isNotEmpty() && tag.id.startsWith(norm)) ||
            tag.aliases.any { it.lowercase().startsWith(lower) } ||
            synonyms.any { it.startsWith(lower) || (norm.isNotEmpty() && it.startsWith(norm)) }
    }

    private fun updateItems(
        items: Map<Source, SearchItemResult>,
        searchId: Int,
    ) {
        state.update {
            it.copy(
                items = items.sorted(),
                searchId = searchId,
            )
        }
    }

    /**
     * Collects search results from [results] until the channel closes, merging results that arrive
     * together into a single sorted state update at most once per [RESULTS_BATCH_INTERVAL].
     */
    private suspend fun collectResults(
        results: ReceiveChannel<Pair<Source, SearchItemResult>>,
        searchId: Int,
    ) {
        for ((source, result) in results) {
            val batch = mutableMapOf(source to result)
            while (true) {
                batch += results.tryReceive().getOrNull() ?: break
            }
            putItems(batch, searchId)
            delay(RESULTS_BATCH_INTERVAL)
        }
    }

    private fun putItems(
        results: Map<Source, SearchItemResult>,
        searchId: Int,
    ) {
        state.update { currentState ->
            // Drop any late batch from a superseded/cancelled search before mutating items.
            if (currentState.searchId != searchId) return@update currentState
            val newItems = currentState.items + results
            currentState.copy(
                items = newItems.sorted(),
            )
        }
    }

    private fun Map<Source, SearchItemResult>.sorted(): Map<Source, SearchItemResult> {
        return toList()
            .sortedWith(compareBy(sortComparator(this)) { it.first })
            .toMap()
    }

    fun setMigrateDialog(currentId: Long, target: Manga) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = getManga.await(currentId) ?: return@launch
            state.update { it.copy(dialog = Dialog.Migrate(target, current)) }
        }
    }

    fun clearDialog() {
        state.update { it.copy(dialog = null) }
    }

    @Immutable
    data class State(
        val from: Manga? = null,
        val searchQuery: String? = null,
        val sourceFilter: SourceFilter = SourceFilter.PinnedOnly,
        val selectedSourceIds: Set<Long> = emptySet(),
        val selectedLanguage: String? = null,
        val activeSourceGroupId: String? = null,
        val sortByRelevance: Boolean = true,
        val availableSources: List<SourcePickerEntry> = emptyList(),
        val availableLanguages: List<String> = emptyList(),
        val sourceGroups: List<SourceGroup> = emptyList(),
        val onlyShowHasResults: Boolean = false,
        val items: Map<Source, SearchItemResult> = mapOf(),
        val dialog: Dialog? = null,
        val includeTagIds: List<String> = emptyList(),
        val excludeTagIds: List<String> = emptyList(),
        val tagCatalog: Map<String, CanonicalTag> = emptyMap(),
        val tagSuggestions: List<CanonicalTag> = emptyList(),
        val recentSearches: List<SearchHistoryEntry> = emptyList(),
        val searchId: Int = 0,
    ) {
        val progress: Int = items.count { it.value !is SearchItemResult.Loading }
        val total: Int = items.size
        val hasActiveTags: Boolean = includeTagIds.isNotEmpty() || excludeTagIds.isNotEmpty()
        val filteredItems = items.filter { (_, result) -> result.isVisible(onlyShowHasResults) }
    }

    sealed interface Dialog {
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    companion object {
        private const val SOURCE_SEARCH_TIMEOUT_MS = 25_000L
        internal val RESULTS_BATCH_INTERVAL = 200.milliseconds

        internal fun parseSourceIds(rawIds: Set<String>): HashSet<Long> =
            rawIds.mapNotNullTo(HashSet(rawIds.size)) { it.toLongOrNull() }
    }
}

enum class SourceFilter {
    All,
    PinnedOnly,
}

sealed interface SearchItemResult {
    data object Loading : SearchItemResult

    data class Error(
        val throwable: Throwable,
    ) : SearchItemResult

    data class UnsupportedTags(
        val missingTagLabels: List<String>,
    ) : SearchItemResult

    data class Success(
        val result: List<Manga>,
        val matchedTagCount: Int = 0,
        val requestedTagCount: Int = 0,
    ) : SearchItemResult {
        val isEmpty: Boolean
            get() = result.isEmpty()

        val isPartialTagMatch: Boolean
            get() = requestedTagCount > 0 && matchedTagCount < requestedTagCount
    }

    fun isVisible(onlyShowHasResults: Boolean): Boolean {
        return !onlyShowHasResults || (this is Success && !this.isEmpty)
    }
}
