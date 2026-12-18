package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.core.preference.asState
import eu.kanade.core.util.fastFilterNot
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.library.components.LibraryToolbarTitle
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import mihon.core.common.utils.mutate
import mihon.core.metro.AppCoroutineScope
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.matches
import mihon.feature.profile.ProfileManager
import mihon.feature.search.CanonicalTag
import mihon.feature.search.SourceTagIndexer
import mihon.feature.search.TagNormalizer
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LibraryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getTracksPerManga: GetTracksPerManga,
    private val getNextChapters: GetNextChapters,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getBookmarkedChaptersByMangaId: GetBookmarkedChaptersByMangaId,
    private val setReadStatus: SetReadStatus,
    private val updateManga: UpdateManga,
    private val setMangaCategories: SetMangaCategories,
    private val preferences: BasePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val downloadCache: DownloadCache,
    private val trackerManager: TrackerManager,
    val profileManager: ProfileManager,
    private val profileTransferManager: mihon.feature.profile.ProfileTransferManager,
    private val syncCoordinator: mihon.sync.engine.SyncCoordinator,
) : ViewModel() {

    private val subscriberGate = SubscriberGate()

    private val searchQuery = MutableStateFlow<String?>(null)

    private val selection = MutableStateFlow(emptySet</* Manga */ Long>())

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val activeCategoryIndex = MutableStateFlow(libraryPreferences.lastUsedCategory.get())

    private val displayPreferences = combine(
        libraryPreferences.categoryTabs.changes(),
        libraryPreferences.categoryNumberOfItems.changes(),
        libraryPreferences.showContinueReadingButton.changes(),
        libraryPreferences.showContinueReadingStrip.changes(),
        libraryPreferences.showCoverReadingProgress.changes(),
        ::DisplayPreferences,
    )

    private val activeFilterChips = combine(
        getLibraryItemPreferencesFlow(),
        getTrackingFiltersFlow(),
        syncCoordinator.status.map { it.isConnected }.distinctUntilChanged(),
    ) { prefs, trackFilters, syncConnected ->
        val trackerNameById = trackerManager.loggedInTrackers().associate { it.id to it.name }
        val chips = mihon.feature.library.LibraryFlowInsights.collectActiveFilters(
            filterDownloaded = prefs.filterDownloaded,
            filterUnread = prefs.filterUnread,
            filterStarted = prefs.filterStarted,
            filterBookmarked = prefs.filterBookmarked,
            filterCompleted = prefs.filterCompleted,
            filterIntervalCustom = if (prefs.skipOutsideReleasePeriod) {
                prefs.filterIntervalCustom
            } else {
                TriState.DISABLED
            },
            filterCloudSync = if (syncConnected) prefs.filterCloudSync else TriState.DISABLED,
            filterNsfw = prefs.filterNsfw,
            trackerFilters = trackFilters.entries.map { (id, state) ->
                Triple(id.toInt(), trackerNameById[id] ?: "Tracker", state)
            },
        )
        chips to prefs.globalFilterDownloaded
    }
        .distinctUntilChanged()

    init {
        viewModelScope.launch {
            profileManager.state
                .map { it.activeProfile.profileId }
                .distinctUntilChanged()
                .collect {
                    clearSelection()
                }
        }
    }

    // Tracks are only used by tracker filters, tracking grouping, and the tracker score sort
    private val tracks = combine(
        getCategories.subscribe(),
        getTrackingFiltersFlow(),
        libraryPreferences.groupBy.changes(),
    ) { categories, trackingFilters, groupBy ->
        trackingFilters.values.any { it != TriState.DISABLED } ||
            groupBy == mihon.feature.library.LibraryGroupMode.BY_TRACKING.prefValue ||
            categories.any { it.sort.type == LibrarySort.Type.TrackerMean }
    }
        .distinctUntilChanged()
        .flatMapLatest { needsTracks -> if (needsTracks) getTracksPerManga.subscribe() else flowOf(emptyMap()) }

    private val cloudSyncTrigger = combine(
        libraryPreferences.filterCloudSync.changes(),
        syncCoordinator.status,
    ) { filterCloudSync, status ->
        Triple(
            filterCloudSync != TriState.DISABLED && status.isConnected,
            status.lastSyncAtMs,
            status.pendingOutboxCount,
        )
    }.distinctUntilChanged()

    // Shared separately so search, selection and dialog changes still reach [state] before the
    // first query result
    private val library = combine(
        searchQuery.debounce(0.25.seconds),
        combine(getCategories.subscribe(), profileManager.state, ::Pair),
        combine(getFavoritesFlow(), cloudSyncTrigger, ::Pair),
        combine(tracks, getTrackingFiltersFlow(), ::Pair),
        getLibraryItemPreferencesFlow(),
    ) {
            searchQuery,
            (categories, profileState),
            (favorites, cloudTrigger),
            (tracksMap, trackingFilters),
            itemPreferences,
        ->
        val visibleCategories = categories.filter { profileState.isCategoryVisible(it.id) }
        val visibleFavorites = favorites.filter { profileState.isMangaVisible(it.libraryManga.categories) }
        val cloudStates = if (cloudTrigger.first && visibleFavorites.isNotEmpty()) {
            val keys = visibleFavorites.map {
                mihon.sync.model.SyncMangaRef(it.libraryManga.manga.source, it.libraryManga.manga.url).key()
            }
            syncCoordinator.getMangaCloudSyncStates(keys)
        } else {
            emptyMap()
        }
        val showSystemCategory = profileState.activeProfile.isDefault &&
            visibleFavorites.any { it.libraryManga.categories.contains(0) }
        val libraryGenreCounts = hashMapOf<String, Int>()
        for (item in visibleFavorites) {
            for (genre in item.libraryManga.manga.genre.orEmpty()) {
                val trimmed = genre.trim()
                if (trimmed.isNotEmpty()) {
                    libraryGenreCounts[trimmed] = (libraryGenreCounts[trimmed] ?: 0) + 1
                }
            }
        }
        val normalizedTagCatalog = SourceTagIndexer.buildCatalog(
            sourceBindings = emptyMap(),
            libraryGenreCounts = libraryGenreCounts,
        )
        val filteredFavorites = visibleFavorites
            .applyFilters(tracksMap, trackingFilters, itemPreferences, cloudStates, cloudTrigger.first)
            .let { libraryItems ->
                if (searchQuery.isNullOrEmpty()) {
                    libraryItems
                } else {
                    val queryNode = QueryNode.from(searchQuery)
                    libraryItems.filter { queryNode.matches(it) }
                }
            }

        LibraryData(
            isInitialized = true,
            showSystemCategory = showSystemCategory,
            categories = visibleCategories,
            favorites = filteredFavorites,
            totalVisibleFavoritesCount = visibleFavorites.size,
            tracksMap = tracksMap,
            loggedInTrackerIds = trackingFilters.keys,
            normalizedTagCatalog = normalizedTagCatalog,
            groupMode = itemPreferences.groupMode,
        )
    }
        .distinctUntilChanged()
        .map { data ->
            Library(
                data = data,
                groupedFavorites = data.favorites
                    .applyGrouping(data.categories, data.showSystemCategory, data.groupMode, data.tracksMap)
                    .applySort(data.favoritesById, data.tracksMap, data.loggedInTrackerIds),
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope + subscriberGate, SharingStarted.Eagerly, null)

    val state: StateFlow<State> = combine(
        library,
        combine(searchQuery, selection, dialog, ::Triple),
        combine(activeCategoryIndex, displayPreferences, activeFilterChips, ::Triple),
    ) { library, (searchQuery, selection, dialog), (activeCategoryIndex, display, activeChipsAndGlobalDownload) ->
        val (activeChips, globalFilterDownloaded) = activeChipsAndGlobalDownload
        State(
            isLoading = library == null,
            searchQuery = searchQuery,
            selection = selection,
            hasActiveFilters = activeChips.isNotEmpty() || globalFilterDownloaded,
            activeFilterChips = activeChips,
            showCategoryTabs = display.showCategoryTabs,
            showMangaCount = display.showMangaCount,
            showMangaContinueButton = display.showMangaContinueButton,
            showContinueReadingStrip = display.showContinueReadingStrip,
            showCoverReadingProgress = display.showCoverReadingProgress,
            dialog = dialog,
            libraryData = library?.data ?: LibraryData(),
            activeCategoryIndex = activeCategoryIndex,
            groupedFavorites = library?.groupedFavorites.orEmpty(),
        )
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    fun clearFilterChip(chip: mihon.feature.library.ActiveLibraryFilterChip) {
        when (chip.key) {
            mihon.feature.library.LibraryFilterKey.DOWNLOADED -> libraryPreferences.filterDownloaded.set(
                TriState.DISABLED,
            )
            mihon.feature.library.LibraryFilterKey.UNREAD -> libraryPreferences.filterUnread.set(TriState.DISABLED)
            mihon.feature.library.LibraryFilterKey.STARTED -> libraryPreferences.filterStarted.set(TriState.DISABLED)
            mihon.feature.library.LibraryFilterKey.BOOKMARKED -> libraryPreferences.filterBookmarked.set(
                TriState.DISABLED,
            )
            mihon.feature.library.LibraryFilterKey.COMPLETED -> libraryPreferences.filterCompleted.set(
                TriState.DISABLED,
            )
            mihon.feature.library.LibraryFilterKey.INTERVAL_CUSTOM ->
                libraryPreferences.filterIntervalCustom.set(TriState.DISABLED)
            mihon.feature.library.LibraryFilterKey.CLOUD_SYNC -> libraryPreferences.filterCloudSync.set(
                TriState.DISABLED,
            )
            mihon.feature.library.LibraryFilterKey.NSFW -> libraryPreferences.filterNsfw.set(TriState.DISABLED)
            mihon.feature.library.LibraryFilterKey.TRACKER -> {
                val id = chip.trackerId ?: return
                libraryPreferences.filterTracking(id).set(TriState.DISABLED)
            }
        }
    }

    fun clearAllFilters() {
        libraryPreferences.filterDownloaded.set(TriState.DISABLED)
        libraryPreferences.filterUnread.set(TriState.DISABLED)
        libraryPreferences.filterStarted.set(TriState.DISABLED)
        libraryPreferences.filterBookmarked.set(TriState.DISABLED)
        libraryPreferences.filterCompleted.set(TriState.DISABLED)
        libraryPreferences.filterIntervalCustom.set(TriState.DISABLED)
        libraryPreferences.filterCloudSync.set(TriState.DISABLED)
        libraryPreferences.filterNsfw.set(TriState.DISABLED)
        trackerManager.loggedInTrackers().forEach { tracker ->
            libraryPreferences.filterTracking(tracker.id.toInt()).set(TriState.DISABLED)
        }
    }

    private data class DisplayPreferences(
        val showCategoryTabs: Boolean,
        val showMangaCount: Boolean,
        val showMangaContinueButton: Boolean,
        val showContinueReadingStrip: Boolean,
        val showCoverReadingProgress: Boolean,
    )

    private data class Library(
        val data: LibraryData,
        val groupedFavorites: Map<Category, List</* LibraryItem */ Long>>,
    )

    private fun List<LibraryItem>.applyFilters(
        trackMap: Map<Long, List<Track>>,
        trackingFilter: Map<Long, TriState>,
        preferences: ItemPreferences,
        cloudStates: Map<String, mihon.sync.db.MangaCloudSyncSnapshot>,
        cloudSyncEnabled: Boolean,
    ): List<LibraryItem> {
        val downloadedOnly = preferences.globalFilterDownloaded
        val skipOutsideReleasePeriod = preferences.skipOutsideReleasePeriod
        val filterDownloaded = if (downloadedOnly) TriState.ENABLED_IS else preferences.filterDownloaded
        val filterUnread = preferences.filterUnread
        val filterStarted = preferences.filterStarted
        val filterBookmarked = preferences.filterBookmarked
        val filterCompleted = preferences.filterCompleted
        val filterIntervalCustom = preferences.filterIntervalCustom
        val filterCloudSync = preferences.filterCloudSync

        val isNotLoggedInAnyTrack = trackingFilter.isEmpty()

        val excludedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_NOT) it.key else null }
        val includedTracks = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_IS) it.key else null }
        val trackFiltersIsIgnored = includedTracks.isEmpty() && excludedTracks.isEmpty()

        val filterFnDownloaded: (LibraryItem) -> Boolean = {
            applyFilter(filterDownloaded) { it.isLocal || it.downloadCount > 0 }
        }

        val filterFnUnread: (LibraryItem) -> Boolean = {
            applyFilter(filterUnread) { it.libraryManga.unreadCount > 0 }
        }

        val filterFnStarted: (LibraryItem) -> Boolean = {
            applyFilter(filterStarted) { it.libraryManga.hasStarted }
        }

        val filterFnBookmarked: (LibraryItem) -> Boolean = {
            applyFilter(filterBookmarked) { it.libraryManga.hasBookmarks }
        }

        val filterFnCompleted: (LibraryItem) -> Boolean = {
            applyFilter(filterCompleted) { it.libraryManga.manga.status == MangaStatus.Completed }
        }

        val filterFnIntervalCustom: (LibraryItem) -> Boolean = {
            if (skipOutsideReleasePeriod) {
                applyFilter(filterIntervalCustom) { it.libraryManga.manga.fetchInterval < 0 }
            } else {
                true
            }
        }

        val filterFnCloudSync: (LibraryItem) -> Boolean = { item ->
            if (!cloudSyncEnabled || filterCloudSync == TriState.DISABLED) {
                true
            } else {
                val key = mihon.sync.model.SyncMangaRef(
                    item.libraryManga.manga.source,
                    item.libraryManga.manga.url,
                ).key()
                val snapshot = cloudStates[key]
                val isCleanlySynced = snapshot != null && snapshot.hasEverSynced && snapshot.pendingOpCount == 0
                applyFilter(filterCloudSync) { isCleanlySynced }
            }
        }

        val filterFnNsfw: (LibraryItem) -> Boolean = { item ->
            if (preferences.filterNsfw == TriState.DISABLED) {
                true
            } else {
                val isNsfw = mihon.feature.library.NsfwClassifier.isNsfw(
                    sourceIsNsfw = false,
                    genres = item.libraryManga.manga.genre,
                )
                applyFilter(preferences.filterNsfw) { isNsfw }
            }
        }

        val filterFnTracking: (LibraryItem) -> Boolean = tracking@{ item ->
            if (isNotLoggedInAnyTrack || trackFiltersIsIgnored) return@tracking true

            val mangaTracks = trackMap[item.id].orEmpty().map { it.trackerId }

            val isExcluded = excludedTracks.isNotEmpty() && mangaTracks.fastAny { it in excludedTracks }
            val isIncluded = includedTracks.isEmpty() || mangaTracks.fastAny { it in includedTracks }

            !isExcluded && isIncluded
        }

        return fastFilter {
            filterFnDownloaded(it) &&
                filterFnUnread(it) &&
                filterFnStarted(it) &&
                filterFnBookmarked(it) &&
                filterFnCompleted(it) &&
                filterFnIntervalCustom(it) &&
                filterFnCloudSync(it) &&
                filterFnNsfw(it) &&
                filterFnTracking(it)
        }
    }

    private fun List<LibraryItem>.applyGrouping(
        categories: List<Category>,
        showSystemCategory: Boolean,
        groupMode: mihon.feature.library.LibraryGroupMode,
        tracksMap: Map<Long, List<Track>>,
    ): Map<Category, List</* LibraryItem */ Long>> {
        return mihon.feature.library.LibraryDynamicGrouper.group(
            items = this,
            mode = groupMode,
            categories = categories,
            showSystemCategory = showSystemCategory,
            tracksMap = tracksMap,
            defaultSortFlags = libraryPreferences.sortingMode.get().flag,
        )
    }

    private fun Map<Category, List</* LibraryItem */ Long>>.applySort(
        favoritesById: Map<Long, LibraryItem>,
        trackMap: Map<Long, List<Track>>,
        loggedInTrackerIds: Set<Long>,
    ): Map<Category, List</* LibraryItem */ Long>> {
        // The collator already ignores case, and lowercasing on every comparison is slow on large libraries
        val sortAlphabetically: (LibraryItem, LibraryItem) -> Int = { manga1, manga2 ->
            manga1.libraryManga.manga.title.compareToWithCollator(manga2.libraryManga.manga.title)
        }

        val defaultTrackerScoreSortValue = -1.0
        val trackerScores by lazy {
            val trackerMap = trackerManager.getAll(loggedInTrackerIds).associateBy { e -> e.id }
            trackMap.mapValues { entry ->
                when {
                    entry.value.isEmpty() -> null
                    else ->
                        entry.value
                            .mapNotNull { trackerMap[it.trackerId]?.get10PointScore(it) }
                            .average()
                }
            }
        }

        fun LibrarySort.comparator(): Comparator<LibraryItem> = Comparator { manga1, manga2 ->
            when (this.type) {
                LibrarySort.Type.Alphabetical -> {
                    sortAlphabetically(manga1, manga2)
                }
                LibrarySort.Type.LastRead -> {
                    compareValues(manga1.libraryManga.lastRead, manga2.libraryManga.lastRead)
                }
                LibrarySort.Type.LastUpdate -> {
                    compareValues(manga1.libraryManga.manga.lastUpdate, manga2.libraryManga.manga.lastUpdate)
                }
                LibrarySort.Type.UnreadCount -> when {
                    // Ensure unread content comes first
                    manga1.libraryManga.unreadCount == manga2.libraryManga.unreadCount -> 0
                    manga1.libraryManga.unreadCount == 0L -> if (this.isAscending) 1 else -1
                    manga2.libraryManga.unreadCount == 0L -> if (this.isAscending) -1 else 1
                    else -> manga1.libraryManga.unreadCount.compareTo(manga2.libraryManga.unreadCount)
                }
                LibrarySort.Type.TotalChapters -> {
                    manga1.libraryManga.totalChapters.compareTo(manga2.libraryManga.totalChapters)
                }
                LibrarySort.Type.LatestChapter -> {
                    compareValues(manga1.libraryManga.latestUpload, manga2.libraryManga.latestUpload)
                }
                LibrarySort.Type.ChapterFetchDate -> {
                    compareValues(manga1.libraryManga.chapterFetchedAt, manga2.libraryManga.chapterFetchedAt)
                }
                LibrarySort.Type.DateAdded -> {
                    compareValues(manga1.libraryManga.manga.favoriteAt, manga2.libraryManga.manga.favoriteAt)
                }
                LibrarySort.Type.TrackerMean -> {
                    val item1Score = trackerScores[manga1.id] ?: defaultTrackerScoreSortValue
                    val item2Score = trackerScores[manga2.id] ?: defaultTrackerScoreSortValue
                    item1Score.compareTo(item2Score)
                }
                LibrarySort.Type.Random -> {
                    error("Why Are We Still Here? Just To Suffer?")
                }
            }
        }

        return mapValues { (key, value) ->
            if (key.sort.type == LibrarySort.Type.Random) {
                return@mapValues value.shuffled(Random(libraryPreferences.randomSortSeed.get()))
            }

            val manga = value.mapNotNull { favoritesById[it] }

            val comparator = key.sort.comparator()
                .let { if (key.sort.isAscending) it else it.reversed() }
                .thenComparator(sortAlphabetically)

            manga.sortedWith(comparator).map { it.id }
        }
    }

    private fun getLibraryItemPreferencesFlow(): Flow<ItemPreferences> {
        return combine(
            libraryPreferences.downloadBadge.changes(),
            libraryPreferences.unreadBadge.changes(),
            libraryPreferences.localBadge.changes(),
            libraryPreferences.languageBadge.changes(),
            libraryPreferences.sourceBadge.changes(),
            libraryPreferences.autoUpdateMangaRestrictions.changes(),

            preferences.downloadedOnly.changes(),
            libraryPreferences.filterDownloaded.changes(),
            libraryPreferences.filterUnread.changes(),
            libraryPreferences.filterStarted.changes(),
            libraryPreferences.filterBookmarked.changes(),
            libraryPreferences.filterCompleted.changes(),
            libraryPreferences.filterIntervalCustom.changes(),
            libraryPreferences.filterCloudSync.changes(),
            libraryPreferences.filterNsfw.changes(),
            libraryPreferences.groupBy.changes(),
        ) {
            ItemPreferences(
                downloadBadge = it[0] as Boolean,
                unreadBadge = it[1] as Boolean,
                localBadge = it[2] as Boolean,
                languageBadge = it[3] as Boolean,
                sourceBadge = it[4] as Boolean,
                skipOutsideReleasePeriod = LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in (it[5] as Set<*>),
                globalFilterDownloaded = it[6] as Boolean,
                filterDownloaded = it[7] as TriState,
                filterUnread = it[8] as TriState,
                filterStarted = it[9] as TriState,
                filterBookmarked = it[10] as TriState,
                filterCompleted = it[11] as TriState,
                filterIntervalCustom = it[12] as TriState,
                filterCloudSync = it[13] as TriState,
                filterNsfw = it[14] as TriState,
                groupMode = mihon.feature.library.LibraryGroupMode.fromPrefValue(it[15] as Int),
            )
        }
    }

    private fun getFavoritesFlow(): Flow<List<LibraryItem>> {
        return combine(
            getLibraryManga.subscribe(),
            getLibraryItemPreferencesFlow(),
            downloadCache.changes.pausedWhileUnsubscribed(),
        ) { libraryManga, preferences, _ ->
            val sources = libraryManga
                .mapTo(mutableSetOf()) { it.manga.source }
                .associateWith { sourceManager.getOrStub(it) }
            val downloadCounts = downloadManager.getDownloadCounts(libraryManga.map { it.manga })
            libraryManga.map { manga ->
                val source = sources.getValue(manga.manga.source)
                val downloadCount = downloadCounts.getValue(manga.id)
                LibraryItem(
                    libraryManga = manga,
                    downloadCount = downloadCount,
                    unreadCount = manga.unreadCount,
                    isLocal = manga.manga.isLocal(),
                    sourceName = source.name.lowercase(),
                    sourceLanguage = source.legacyLang,
                    badges = LibraryItem.Badges(
                        downloadCount = if (preferences.downloadBadge) {
                            downloadCount
                        } else {
                            0
                        },
                        unreadCount = if (preferences.unreadBadge) {
                            manga.unreadCount
                        } else {
                            0
                        },
                        isLocal = if (preferences.localBadge) {
                            manga.manga.isLocal()
                        } else {
                            false
                        },
                        sourceLanguage = if (preferences.languageBadge) {
                            source.legacyLang
                        } else {
                            ""
                        },
                        sourceName = if (preferences.sourceBadge) {
                            source.name
                        } else {
                            ""
                        },
                    ),
                )
            }
        }
    }

    /**
     * Flow of tracking filter preferences
     *
     * @return map of track id with the filter value
     */
    private fun getTrackingFiltersFlow(): Flow<Map<Long, TriState>> {
        return trackerManager.loggedInTrackersFlow().flatMapLatest { loggedInTrackers ->
            if (loggedInTrackers.isEmpty()) {
                flowOf(emptyMap())
            } else {
                val filterFlows = loggedInTrackers.map { tracker ->
                    libraryPreferences.filterTracking(tracker.id.toInt()).changes().map { tracker.id to it }
                }
                combine(filterFlows) { it.toMap() }
            }
        }
    }

    private suspend fun getCategoryIds(manga: Manga): Set<Long> {
        return state.value.libraryData.favoritesById[manga.id]
            ?.libraryManga
            ?.categories
            // The library reports no category as 0
            ?.filterTo(mutableSetOf()) { it != 0L }
            ?: getCategories.await(manga.id).mapTo(mutableSetOf()) { it.id }
    }

    suspend fun getNextUnreadChapter(manga: Manga): Chapter? {
        val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
        return withContext(Dispatchers.Default) {
            chapters.getNextUnread(manga, preferences.downloadedOnly.get(), downloadManager)
        }
    }

    /**
     * Queues the amount specified of unread chapters from the list of selected manga
     */
    fun performDownloadAction(action: DownloadAction) {
        when (action) {
            DownloadAction.NEXT_1_CHAPTER -> downloadNextChapters(1)
            DownloadAction.NEXT_5_CHAPTERS -> downloadNextChapters(5)
            DownloadAction.NEXT_10_CHAPTERS -> downloadNextChapters(10)
            DownloadAction.NEXT_25_CHAPTERS -> downloadNextChapters(25)
            DownloadAction.UNREAD_CHAPTERS -> downloadNextChapters(null)
            DownloadAction.BOOKMARKED_CHAPTERS -> downloadBookmarkedChapters()
        }
        clearSelection()
    }

    private fun downloadNextChapters(amount: Int?) {
        val mangas = selectedManga
        appScope.launch {
            mangas.forEach { manga ->
                val chapters = getNextChapters.await(manga.id)
                    .filterNotQueuedOrDownloaded(manga)
                    .let { if (amount != null) it.take(amount) else it }

                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    private fun downloadBookmarkedChapters() {
        val mangas = selectedManga
        appScope.launch {
            mangas.forEach { manga ->
                val chapters = getBookmarkedChaptersByMangaId.await(manga.id)
                    .filterNotQueuedOrDownloaded(manga)
                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    private fun List<Chapter>.filterNotQueuedOrDownloaded(manga: Manga): List<Chapter> {
        val queuedDownloads = downloadManager.getQueuedDownloadsByChapterId()
        val downloadedChapterIds = downloadManager.getDownloadedChapterIds(this, manga)
        return fastFilterNot { it.id in queuedDownloads || it.id in downloadedChapterIds }
    }

    /**
     * Marks mangas' chapters read status.
     */
    fun markReadSelection(read: Boolean) {
        val selection = selectedManga
        appScope.launch {
            selection.forEach { manga ->
                setReadStatus.await(
                    manga = manga,
                    read = read,
                )
            }
        }
        clearSelection()
    }

    /**
     * Remove the selected manga.
     *
     * @param mangas the list of manga to delete.
     * @param deleteFromLibrary whether to delete manga from library.
     * @param deleteChapters whether to delete downloaded chapters.
     */
    fun removeMangas(mangas: List<Manga>, deleteFromLibrary: Boolean, deleteChapters: Boolean) {
        appScope.launch {
            if (deleteFromLibrary) {
                val toDelete = mangas.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(it.id) {
                        favoriteAt = null
                    }
                }
                updateManga.awaitAll(toDelete)
            }

            if (deleteChapters) {
                mangas.forEach { manga ->
                    val source = sourceManager.get(manga.source) as? HttpSource
                    if (source != null) {
                        downloadManager.deleteManga(manga, source)
                    }
                }
            }
        }
    }

    /**
     * Bulk update categories of manga using old and new common categories.
     *
     * @param mangaList the list of manga to move.
     * @param addCategories the categories to add for all mangas.
     * @param removeCategories the categories to remove in all mangas.
     */
    fun setMangaCategories(mangaList: List<Manga>, addCategories: List<Long>, removeCategories: List<Long>) {
        appScope.launch {
            mangaList.forEach { manga ->
                val categoryIds = getCategoryIds(manga)
                    .subtract(removeCategories.toSet())
                    .plus(addCategories)
                    .toList()

                setMangaCategories.await(manga.id, categoryIds)
            }
        }
    }

    fun getDisplayMode(): PreferenceMutableState<LibraryDisplayMode> {
        return libraryPreferences.displayMode.asState(viewModelScope)
    }

    fun getColumnsForOrientation(isLandscape: Boolean): PreferenceMutableState<Int> {
        return (if (isLandscape) libraryPreferences.landscapeColumns else libraryPreferences.portraitColumns)
            .asState(viewModelScope)
    }

    fun getRandomLibraryItemForCurrentCategory(): LibraryItem? {
        val state = state.value
        return state.getItemsForCategoryId(state.activeCategory?.id).randomOrNull()
    }

    fun showSettingsDialog() {
        dialog.update { Dialog.SettingsSheet }
    }

    private data class LastSelection(val categoryId: Long, val mangaId: Long)

    private var lastSelection: LastSelection? = null

    /**
     * Reads from [selection] rather than [state], which is derived asynchronously and can still
     * hold the previous selection immediately after a toggle.
     */
    private val selectedManga: List<Manga>
        get() {
            val favoritesById = state.value.libraryData.favoritesById
            return selection.value.mapNotNull { favoritesById[it]?.libraryManga?.manga }
        }

    fun clearSelection() {
        lastSelection = null
        selection.update { setOf() }
    }

    fun toggleSelection(category: Category, manga: LibraryManga) {
        selection.update { selection ->
            val newSelection = selection.mutate { set ->
                if (!set.remove(manga.id)) set.add(manga.id)
            }
            lastSelection = LastSelection(category.id, manga.id).takeIf { manga.id in newSelection }
            newSelection
        }
    }

    /**
     * Selects all mangas between and including the given manga and the last pressed manga from the
     * same category as the given manga
     */
    fun toggleRangeSelection(category: Category, manga: LibraryManga) {
        val state = state.value
        selection.update { selection ->
            val newSelection = selection.mutate { list ->
                val items = state.getItemsForCategoryId(category.id).fastMap { it.id }
                val lastMangaIndex = lastSelection
                    ?.takeIf { it.categoryId == category.id && it.mangaId in list }
                    ?.let { items.indexOf(it.mangaId) }
                    ?: -1
                val curMangaIndex = items.indexOf(manga.id)
                if (lastMangaIndex == -1 || curMangaIndex == -1) {
                    list.add(manga.id)
                    return@mutate
                }

                val selectionRange = when {
                    lastMangaIndex < curMangaIndex -> lastMangaIndex..curMangaIndex
                    else -> curMangaIndex..lastMangaIndex
                }
                list.addAll(items.subList(selectionRange.first, selectionRange.last + 1))
            }
            lastSelection = LastSelection(category.id, manga.id)
            newSelection
        }
    }

    fun selectAll() {
        lastSelection = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                state.getItemsForCategoryId(state.activeCategory?.id).map { it.id }.let(list::addAll)
            }
        }
    }

    fun invertSelection() {
        lastSelection = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                val itemIds = state.getItemsForCategoryId(state.activeCategory?.id).fastMap { it.id }
                val (toRemove, toAdd) = itemIds.partition { it in list }
                list.removeAll(toRemove)
                list.addAll(toAdd)
            }
        }
    }

    fun search(query: String?) {
        searchQuery.update { query }
    }

    fun appendGenreTag(tag: CanonicalTag) {
        val expr = TagNormalizer.toLibraryQueryExpression(tag.aliases)
        if (expr.isEmpty()) return
        searchQuery.update { current ->
            val raw = current.orEmpty().trim()
            if (raw.isEmpty()) return@update expr
            // Replace trailing partial token if it matches this tag's display name or alias prefix.
            val lastSpace = raw.lastIndexOf(' ')
            val head = if (lastSpace >= 0) raw.substring(0, lastSpace).trim() else ""
            val tail = if (lastSpace >= 0) raw.substring(lastSpace + 1).trim() else raw
            val cleanTail = tail.removePrefix("genre:").removePrefix("tag:").trim('"', '\'')
            val normTail = TagNormalizer.normalizeKey(cleanTail)
            val tailMatches = cleanTail.isNotEmpty() && (
                tag.displayName.startsWith(cleanTail, ignoreCase = true) ||
                    (normTail.isNotEmpty() && tag.id.startsWith(normTail)) ||
                    tag.aliases.any { it.startsWith(cleanTail, ignoreCase = true) }
                )
            if (tailMatches) {
                if (head.isEmpty()) expr else "$head $expr"
            } else {
                "$raw $expr"
            }
        }
    }

    fun updateActiveCategoryIndex(index: Int) {
        activeCategoryIndex.update { index }
        // Coerce here rather than reading it back off [state], which is derived asynchronously
        // and would still hold the previous index at this point.
        val lastIndex = state.value.displayedCategories.lastIndex.coerceAtLeast(0)
        libraryPreferences.lastUsedCategory.set(index.coerceIn(0, lastIndex))
    }

    fun openChangeCategoryDialog() {
        viewModelScope.launch {
            // Create a copy of selected manga
            val mangaList = selectedManga

            // Always use real DB categories, never synthetic dynamic-group buckets (id <= -1000L).
            val categories = state.value.libraryData.categories.filter { it.id > 0L }

            val mangaCategoryIds = mangaList.map { getCategoryIds(it) }
            val common = mangaCategoryIds.reduceOrNull { set1, set2 -> set1 intersect set2 }.orEmpty()
            val mix = mangaCategoryIds.flatten().toSet() - common
            val preselected = categories
                .map {
                    when (it.id) {
                        in common -> CheckboxState.State.Checked(it)
                        in mix -> CheckboxState.TriState.Exclude(it)
                        else -> CheckboxState.State.None(it)
                    }
                }

            dialog.update { Dialog.ChangeCategory(mangaList, preselected) }
        }
    }

    fun openDeleteMangaDialog() {
        dialog.update { Dialog.DeleteManga(selectedManga) }
    }

    fun openMoveToProfileDialog() {
        val ids = selectedManga.map { it.id }
        if (ids.isEmpty()) return
        dialog.update { Dialog.MoveToProfile(ids) }
    }

    suspend fun moveMangaToProfile(
        mangaIds: List<Long>,
        targetProfileId: String,
    ): Result<mihon.feature.profile.ProfileTransferSummary> {
        return profileTransferManager.moveMangaToProfile(mangaIds, targetProfileId).onSuccess {
            clearSelection()
            closeDialog()
        }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    sealed interface Dialog {
        data object SettingsSheet : Dialog
        data class ChangeCategory(
            val manga: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog

        data class DeleteManga(val manga: List<Manga>) : Dialog
        data class MoveToProfile(val mangaIds: List<Long>) : Dialog
    }

    @Immutable
    private data class ItemPreferences(
        val downloadBadge: Boolean,
        val unreadBadge: Boolean,
        val localBadge: Boolean,
        val languageBadge: Boolean,
        val sourceBadge: Boolean,
        val skipOutsideReleasePeriod: Boolean,

        val globalFilterDownloaded: Boolean,
        val filterDownloaded: TriState,
        val filterUnread: TriState,
        val filterStarted: TriState,
        val filterBookmarked: TriState,
        val filterCompleted: TriState,
        val filterIntervalCustom: TriState,
        val filterCloudSync: TriState,
        val filterNsfw: TriState,
        val groupMode: mihon.feature.library.LibraryGroupMode,
    )

    @Immutable
    data class LibraryData(
        val isInitialized: Boolean = false,
        val showSystemCategory: Boolean = false,
        val categories: List<Category> = emptyList(),
        val favorites: List<LibraryItem> = emptyList(),
        val totalVisibleFavoritesCount: Int = 0,
        val tracksMap: Map</* Manga */ Long, List<Track>> = emptyMap(),
        val loggedInTrackerIds: Set<Long> = emptySet(),
        val normalizedTagCatalog: Map<String, CanonicalTag> = emptyMap(),
        val groupMode: mihon.feature.library.LibraryGroupMode = mihon.feature.library.LibraryGroupMode.DEFAULT,
    ) {
        val favoritesById by lazy { favorites.associateBy { it.id } }
    }

    @Immutable
    data class State(
        val isInitialized: Boolean = false,
        val isLoading: Boolean = true,
        val searchQuery: String? = null,
        val selection: Set</* Manga */ Long> = setOf(),
        val hasActiveFilters: Boolean = false,
        val activeFilterChips: List<mihon.feature.library.ActiveLibraryFilterChip> = emptyList(),
        val showCategoryTabs: Boolean = false,
        val showMangaCount: Boolean = false,
        val showMangaContinueButton: Boolean = false,
        val showContinueReadingStrip: Boolean = false,
        val showCoverReadingProgress: Boolean = false,
        val dialog: Dialog? = null,
        val libraryData: LibraryData = LibraryData(),
        private val activeCategoryIndex: Int = 0,
        private val groupedFavorites: Map<Category, List</* LibraryItem */ Long>> = emptyMap(),
    ) {
        val displayedCategories: List<Category> = groupedFavorites.keys.toList()

        val continueReadingItems: List<LibraryManga> by lazy {
            mihon.feature.library.LibraryFlowInsights.selectContinueReadingItems(
                libraryData.favorites.map { it.libraryManga },
            )
        }

        val recommendedTags: List<CanonicalTag> by lazy {
            if (searchQuery == null || libraryData.normalizedTagCatalog.isEmpty()) {
                emptyList()
            } else {
                val trailingToken = searchQuery
                    .substringAfterLast(' ')
                    .removePrefix("genre:")
                    .removePrefix("tag:")
                    .trim('"', '\'')
                SourceTagIndexer.recommendTags(
                    catalog = libraryData.normalizedTagCatalog,
                    query = trailingToken,
                    selectedTagIds = emptySet(),
                    requireSourceSupport = false,
                    limit = 12,
                )
            }
        }

        val coercedActiveCategoryIndex = activeCategoryIndex.coerceIn(
            minimumValue = 0,
            maximumValue = displayedCategories.lastIndex.coerceAtLeast(0),
        )

        val activeCategory: Category? = displayedCategories.getOrNull(coercedActiveCategoryIndex)

        val isLibraryEmpty = libraryData.totalVisibleFavoritesCount == 0

        val selectionMode = selection.isNotEmpty()

        val selectedManga by lazy { selection.mapNotNull { libraryData.favoritesById[it]?.libraryManga?.manga } }

        fun getItemsForCategoryId(categoryId: Long?): List<LibraryItem> {
            if (categoryId == null) return emptyList()
            val category = displayedCategories.find { it.id == categoryId } ?: return emptyList()
            return getItemsForCategory(category)
        }

        fun getItemsForCategory(category: Category): List<LibraryItem> {
            return groupedFavorites[category].orEmpty().mapNotNull { libraryData.favoritesById[it] }
        }

        fun getItemCountForCategory(category: Category): Int? {
            return if (showMangaCount || !searchQuery.isNullOrEmpty()) groupedFavorites[category]?.size else null
        }

        fun getToolbarTitle(
            defaultTitle: String,
            defaultCategoryTitle: String,
            page: Int,
        ): LibraryToolbarTitle {
            val category = displayedCategories.getOrNull(page) ?: return LibraryToolbarTitle(defaultTitle)
            val categoryName = category.let {
                if (it.isSystemCategory) defaultCategoryTitle else it.name
            }
            val title = if (showCategoryTabs) defaultTitle else categoryName
            val count = when {
                !showMangaCount -> null
                !showCategoryTabs -> getItemCountForCategory(category)
                // Whole library count
                else -> libraryData.favorites.size
            }
            return LibraryToolbarTitle(title, count)
        }
    }
}
