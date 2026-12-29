package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.manga.components.MissingChapterCountListItem
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaViewModel
import eu.kanade.tachiyomi.util.system.copyToClipboard
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.shouldExpandFAB
import tachiyomi.source.local.isLocal
import kotlin.time.Instant
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState

@Composable
fun MangaScreen(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    downloadProgressProvider: (chapterId: Long) -> Int,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onMoveToProfileClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onSelectQuickScanlator: (String?) -> Unit = {},
) {
    val context = LocalContext.current
    val onCopyTagToClipboard: (tag: String) -> Unit = {
        if (it.isNotEmpty()) {
            context.copyToClipboard(it, it)
        }
    }

    val coverThemeEnabled by context.appGraph.uiPreferences.mangaCoverTheme.collectPrefAsState()
    val isAmoled by context.appGraph.uiPreferences.themeDarkAmoled.collectPrefAsState()
    val reducedMotion = mihon.feature.common.rememberReducedMotion()
    val baseScheme = MaterialTheme.colorScheme
    var coverAccentArgb by remember(state.manga.id, state.manga.thumbnailUrl, coverThemeEnabled) {
        mutableStateOf<Int?>(null)
    }
    LaunchedEffect(state.manga.id, state.manga.thumbnailUrl, coverThemeEnabled) {
        if (!coverThemeEnabled) {
            coverAccentArgb = null
            return@LaunchedEffect
        }
        coverAccentArgb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val request = coil3.request.ImageRequest.Builder(context)
                    .data(state.manga)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val result = coil3.SingletonImageLoader.get(context).execute(request)
                val success = result as? coil3.request.SuccessResult ?: return@runCatching null
                val bmp = success.image.toBitmap()
                val pixels = IntArray(bmp.width * bmp.height)
                bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                mihon.feature.manga.CoverThemeExtractor.extractAccentArgb(pixels)
            }.getOrNull()
        }
    }
    val targetColorScheme = remember(baseScheme, coverAccentArgb, isAmoled) {
        val accent = coverAccentArgb
        if (accent != null) {
            mihon.feature.manga.CoverThemeExtractor.applyAccentToScheme(
                base = baseScheme,
                accentArgb = accent,
                isAmoled = isAmoled,
            )
        } else {
            baseScheme
        }
    }
    val effectiveColorScheme = mihon.feature.manga.CoverThemeExtractor.rememberAnimatedColorScheme(
        target = targetColorScheme,
        reducedMotion = reducedMotion,
    )

    MaterialTheme(colorScheme = effectiveColorScheme) {
        if (!isTabletUi) {
            MangaScreenSmallImpl(
                state = state,
                snackbarHostState = snackbarHostState,
                nextUpdate = nextUpdate,
                chapterSwipeStartAction = chapterSwipeStartAction,
                chapterSwipeEndAction = chapterSwipeEndAction,
                navigateUp = navigateUp,
                onChapterClicked = onChapterClicked,
                onDownloadChapter = onDownloadChapter,
                downloadProgressProvider = downloadProgressProvider,
                onAddToLibraryClicked = onAddToLibraryClicked,
                onWebViewClicked = onWebViewClicked,
                onWebViewLongClicked = onWebViewLongClicked,
                onTrackingClicked = onTrackingClicked,
                onTagSearch = onTagSearch,
                onCopyTagToClipboard = onCopyTagToClipboard,
                onFilterClicked = onFilterButtonClicked,
                onRefresh = onRefresh,
                onContinueReading = onContinueReading,
                onSearch = onSearch,
                onCoverClicked = onCoverClicked,
                onShareClicked = onShareClicked,
                onDownloadActionClicked = onDownloadActionClicked,
                onEditCategoryClicked = onEditCategoryClicked,
                onEditIntervalClicked = onEditFetchIntervalClicked,
                onMigrateClicked = onMigrateClicked,
                onEditNotesClicked = onEditNotesClicked,
                onMoveToProfileClicked = onMoveToProfileClicked,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onMultiDeleteClicked = onMultiDeleteClicked,
                onChapterSwipe = onChapterSwipe,
                onChapterSelected = onChapterSelected,
                onAllChapterSelected = onAllChapterSelected,
                onInvertSelection = onInvertSelection,
                onSelectQuickScanlator = onSelectQuickScanlator,
            )
        } else {
            MangaScreenLargeImpl(
                state = state,
                snackbarHostState = snackbarHostState,
                chapterSwipeStartAction = chapterSwipeStartAction,
                chapterSwipeEndAction = chapterSwipeEndAction,
                nextUpdate = nextUpdate,
                navigateUp = navigateUp,
                onChapterClicked = onChapterClicked,
                onDownloadChapter = onDownloadChapter,
                downloadProgressProvider = downloadProgressProvider,
                onAddToLibraryClicked = onAddToLibraryClicked,
                onWebViewClicked = onWebViewClicked,
                onWebViewLongClicked = onWebViewLongClicked,
                onTrackingClicked = onTrackingClicked,
                onTagSearch = onTagSearch,
                onCopyTagToClipboard = onCopyTagToClipboard,
                onFilterButtonClicked = onFilterButtonClicked,
                onRefresh = onRefresh,
                onContinueReading = onContinueReading,
                onSearch = onSearch,
                onCoverClicked = onCoverClicked,
                onShareClicked = onShareClicked,
                onDownloadActionClicked = onDownloadActionClicked,
                onEditCategoryClicked = onEditCategoryClicked,
                onEditIntervalClicked = onEditFetchIntervalClicked,
                onMigrateClicked = onMigrateClicked,
                onEditNotesClicked = onEditNotesClicked,
                onMoveToProfileClicked = onMoveToProfileClicked,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onMultiDeleteClicked = onMultiDeleteClicked,
                onChapterSwipe = onChapterSwipe,
                onChapterSelected = onChapterSelected,
                onAllChapterSelected = onAllChapterSelected,
                onInvertSelection = onInvertSelection,
                onSelectQuickScanlator = onSelectQuickScanlator,
            )
        }
    }
}

@Composable
private fun MangaScreenSmallImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    downloadProgressProvider: (chapterId: Long) -> Int,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onMoveToProfileClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onSelectQuickScanlator: (String?) -> Unit = {},
) {
    val chapterListState = rememberLazyListState()

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val profileState by context.appGraph.profileManager.state.collectAsState()
    val showPublicSocialTabs = remember(state.manga, profileState.activeProfile) {
        mihon.feature.social.CatalogContributionMapper.isPublicIndexableManga(
            state.manga,
            profileState.activeProfile,
        )
    }
    var selectedTab by rememberSaveable(state.manga.id) {
        mutableStateOf(eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS)
    }
    val effectiveTab = if (showPublicSocialTabs) {
        selectedTab
    } else {
        eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
    }
    var chapterSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var chapterSearchQuery by rememberSaveable { mutableStateOf("") }
    var quickFilter by rememberSaveable(state.manga.id) {
        mutableStateOf(mihon.feature.manga.ChapterQuickFilter.ALL)
    }
    var chaptersExpanded by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    val readingProgress = remember(state.chapters) {
        mihon.feature.manga.MangaChapterInsights.computeReadingProgress(state.chapters.map { it.chapter })
    }
    val quickFilteredItems = remember(listItem, quickFilter) {
        mihon.feature.manga.MangaChapterInsights.applyQuickFilter(listItem, quickFilter)
    }
    val displayedListItems = remember(quickFilteredItems, chapterSearchQuery) {
        mihon.feature.manga.MangaChapterInsights.filterChapterList(quickFilteredItems, chapterSearchQuery)
    }
    val chapterWindow = remember(displayedListItems, chaptersExpanded, chapterSearchQuery, isAnySelected, quickFilter) {
        mihon.feature.manga.MangaChapterInsights.sliceChapterWindow(
            items = displayedListItems,
            isExpanded = chaptersExpanded,
            forceExpanded = chapterSearchQuery.isNotBlank() ||
                isAnySelected ||
                quickFilter == mihon.feature.manga.ChapterQuickFilter.LATEST,
        )
    }
    val sortedScanlators = remember(state.availableScanlators) {
        state.availableScanlators.filter { it.isNotBlank() }.sorted()
    }
    val activeSingleScanlator = remember(state.availableScanlators, state.excludedScanlators) {
        mihon.feature.manga.MangaChapterInsights.activeSingleScanlator(
            state.availableScanlators,
            state.excludedScanlators,
        )
    }

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }
    BackHandler(enabled = !isAnySelected && chapterSearchExpanded) {
        chapterSearchQuery = ""
        chapterSearchExpanded = false
    }
    BackHandler(
        enabled = !isAnySelected &&
            !chapterSearchExpanded &&
            effectiveTab != eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS,
    ) {
        selectedTab = eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
    }

    Scaffold(
        topBar = {
            val isFirstItemVisible by remember {
                derivedStateOf { chapterListState.firstVisibleItemIndex == 0 }
            }
            val isFirstItemScrolled by remember {
                derivedStateOf { chapterListState.firstVisibleItemScrollOffset > 0 }
            }
            val titleAlpha by animateFloatAsState(
                if (!isFirstItemVisible) 1f else 0f,
                label = "Top Bar Title",
            )
            val backgroundAlpha by animateFloatAsState(
                if (!isFirstItemVisible || isFirstItemScrolled) 1f else 0f,
                label = "Top Bar Background",
            )
            val syncAction = mihon.feature.sync.rememberMangaSyncToolbarAction(
                mangaId = state.manga.id,
                chapterRevisionKey = state.chapters.count { it.chapter.read },
                trackingCount = state.trackingCount,
            )
            MangaToolbar(
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickMoveToProfile = onMoveToProfileClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickEditNotes = onEditNotesClicked,
                syncAction = syncAction,
                actionModeCounter = state.selectedChapters.size,
                onCancelActionMode = { onAllChapterSelected(false) },
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                titleAlphaProvider = { titleAlpha },
                backgroundAlphaProvider = { backgroundAlpha },
            )
        },
        bottomBar = {
            SharedMangaBottomActionMenu(
                selected = state.selectedChapters,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                fillFraction = 1f,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = state.hasUnreadChapters &&
                !isAnySelected &&
                effectiveTab == eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
            SmallExtendedFloatingActionButton(
                text = {
                    Text(
                        text = stringResource(
                            if (state.hasReadChapters) MR.strings.action_resume else MR.strings.action_start,
                        ),
                    )
                },
                icon = { Icon(imageVector = MaterialSymbols.RoundedFilled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        val topPadding = contentPadding.calculateTopPadding()

        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(top = topPadding),
        ) {
            val layoutDirection = LocalLayoutDirection.current
            VerticalFastScroller(
                listState = chapterListState,
                topContentPadding = topPadding,
                endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(),
                    state = chapterListState,
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    ),
                ) {
                    item(
                        key = MangaScreenItem.INFO_BOX,
                        contentType = MangaScreenItem.INFO_BOX,
                    ) {
                        MangaInfoBox(
                            isTabletUi = false,
                            appBarPadding = topPadding,
                            manga = state.manga,
                            source = remember(state.source) { state.source },
                            sourceName = state.sourceName,
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                    }

                    item(
                        key = MangaScreenItem.ACTION_ROW,
                        contentType = MangaScreenItem.ACTION_ROW,
                    ) {
                        val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()
                        val effectiveTrackingCount = state.trackingCount +
                            if (syncStatus.isConnected && state.manga.favorite) 1 else 0
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = effectiveTrackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                    }

                    item(
                        key = MangaScreenItem.DESCRIPTION_WITH_TAG,
                        contentType = MangaScreenItem.DESCRIPTION_WITH_TAG,
                    ) {
                        ExpandableMangaDescription(
                            defaultExpandState = state.isFromSource,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                    }

                    item(
                        key = "manga_fallback_sources",
                        contentType = "manga_fallback_sources",
                    ) {
                        eu.kanade.presentation.manga.components.MangaFallbackSourceBanner(
                            mangaId = state.manga.id,
                            onOpenFallback = { fallbackTitle -> onSearch(fallbackTitle, true) },
                        )
                    }

                    if (showPublicSocialTabs) {
                        item(
                            key = "manga_detail_tab_bar",
                            contentType = "manga_detail_tab_bar",
                        ) {
                            eu.kanade.presentation.manga.components.MangaDetailTabBar(
                                selectedTab = effectiveTab,
                                chapterCount = chapters.size,
                                enabled = !isAnySelected,
                                onSelectTab = { selectedTab = it },
                            )
                        }
                    }

                    when (effectiveTab) {
                        eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS -> {
                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                ChapterHeader(
                                    enabled = !isAnySelected,
                                    chapterCount = chapters.size,
                                    missingChapterCount = state.missingChapterCount,
                                    onClick = onFilterClicked,
                                    readingProgress = readingProgress,
                                    searchQuery = chapterSearchQuery,
                                    onSearchQueryChange = { chapterSearchQuery = it },
                                    isSearchExpanded = chapterSearchExpanded,
                                    onToggleSearch = {
                                        if (chapterSearchExpanded) {
                                            chapterSearchQuery = ""
                                        }
                                        chapterSearchExpanded = !chapterSearchExpanded
                                    },
                                    matchedCount = displayedListItems.count { it is ChapterList.Item },
                                    availableScanlators = sortedScanlators,
                                    activeSingleScanlator = activeSingleScanlator,
                                    isScanlatorFilterActive = state.scanlatorFilterActive,
                                    onSelectScanlator = onSelectQuickScanlator,
                                    quickFilter = quickFilter,
                                    onSelectQuickFilter = { nextFilter ->
                                        quickFilter = nextFilter
                                        chaptersExpanded = false
                                    },
                                )
                            }

                            if (
                                quickFilter == mihon.feature.manga.ChapterQuickFilter.UNREAD &&
                                chapterWindow.visibleItems.isEmpty() &&
                                chapterSearchQuery.isBlank()
                            ) {
                                item(
                                    key = "manga_unread_empty",
                                    contentType = "manga_unread_empty",
                                ) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(
                                            mihon.i18n.fork.R.string.manga_chapters_unread_empty,
                                        ),
                                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp, vertical = 28.dp),
                                    )
                                }
                            } else {
                                sharedChapterItems(
                                    manga = state.manga,
                                    chapters = chapterWindow.visibleItems,
                                    isAnyChapterSelected = state.selectedChapters.isNotEmpty(),
                                    chapterSwipeStartAction = chapterSwipeStartAction,
                                    chapterSwipeEndAction = chapterSwipeEndAction,
                                    onChapterClicked = onChapterClicked,
                                    onDownloadChapter = onDownloadChapter,
                                    downloadProgressProvider = downloadProgressProvider,
                                    onChapterSelected = onChapterSelected,
                                    onChapterSwipe = onChapterSwipe,
                                    thumbnailRatio = state.chapterThumbnailRatio,
                                )
                            }

                            if (chapterWindow.canToggleExpand) {
                                item(
                                    key = "manga_chapters_expand_toggle",
                                    contentType = "manga_chapters_expand_toggle",
                                ) {
                                    eu.kanade.presentation.manga.components.MangaChaptersExpandToggle(
                                        isExpanded = chaptersExpanded,
                                        totalChapterCount = chapterWindow.totalChapterCount,
                                        onToggle = { chaptersExpanded = !chaptersExpanded },
                                    )
                                }
                            }
                        }

                        eu.kanade.presentation.manga.components.MangaDetailSectionTab.COMMUNITY -> {
                            item(
                                key = "manga_community_section",
                                contentType = "manga_community_section",
                            ) {
                                eu.kanade.presentation.manga.components.MangaCommunitySection(
                                    manga = state.manga,
                                    showTopDivider = false,
                                )
                            }
                        }

                        eu.kanade.presentation.manga.components.MangaDetailSectionTab.SIMILAR -> {
                            item(
                                key = "manga_similar_section",
                                contentType = "manga_similar_section",
                            ) {
                                eu.kanade.presentation.manga.components.MangaSimilarSection(
                                    manga = state.manga,
                                    onRecommendationClick = { title -> onSearch(title, true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MangaScreenLargeImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    downloadProgressProvider: (chapterId: Long) -> Int,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onMoveToProfileClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For swipe actions
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onSelectQuickScanlator: (String?) -> Unit = {},
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val profileState by context.appGraph.profileManager.state.collectAsState()
    val showPublicSocialTabs = remember(state.manga, profileState.activeProfile) {
        mihon.feature.social.CatalogContributionMapper.isPublicIndexableManga(
            state.manga,
            profileState.activeProfile,
        )
    }
    var selectedTab by rememberSaveable(state.manga.id) {
        mutableStateOf(eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS)
    }
    val effectiveTab = if (showPublicSocialTabs) {
        selectedTab
    } else {
        eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
    }
    var chapterSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var chapterSearchQuery by rememberSaveable { mutableStateOf("") }
    var quickFilter by rememberSaveable(state.manga.id) {
        mutableStateOf(mihon.feature.manga.ChapterQuickFilter.ALL)
    }
    var chaptersExpanded by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    val readingProgress = remember(state.chapters) {
        mihon.feature.manga.MangaChapterInsights.computeReadingProgress(state.chapters.map { it.chapter })
    }
    val quickFilteredItems = remember(listItem, quickFilter) {
        mihon.feature.manga.MangaChapterInsights.applyQuickFilter(listItem, quickFilter)
    }
    val displayedListItems = remember(quickFilteredItems, chapterSearchQuery) {
        mihon.feature.manga.MangaChapterInsights.filterChapterList(quickFilteredItems, chapterSearchQuery)
    }
    val chapterWindow = remember(displayedListItems, chaptersExpanded, chapterSearchQuery, isAnySelected, quickFilter) {
        mihon.feature.manga.MangaChapterInsights.sliceChapterWindow(
            items = displayedListItems,
            isExpanded = chaptersExpanded,
            forceExpanded = chapterSearchQuery.isNotBlank() ||
                isAnySelected ||
                quickFilter == mihon.feature.manga.ChapterQuickFilter.LATEST,
        )
    }
    val sortedScanlators = remember(state.availableScanlators) {
        state.availableScanlators.filter { it.isNotBlank() }.sorted()
    }
    val activeSingleScanlator = remember(state.availableScanlators, state.excludedScanlators) {
        mihon.feature.manga.MangaChapterInsights.activeSingleScanlator(
            state.availableScanlators,
            state.excludedScanlators,
        )
    }

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val chapterListState = rememberLazyListState()

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }
    BackHandler(enabled = !isAnySelected && chapterSearchExpanded) {
        chapterSearchQuery = ""
        chapterSearchExpanded = false
    }
    BackHandler(
        enabled = !isAnySelected &&
            !chapterSearchExpanded &&
            effectiveTab != eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS,
    ) {
        selectedTab = eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
    }

    Scaffold(
        topBar = {
            val syncAction = mihon.feature.sync.rememberMangaSyncToolbarAction(
                mangaId = state.manga.id,
                chapterRevisionKey = state.chapters.count { it.chapter.read },
                trackingCount = state.trackingCount,
            )
            MangaToolbar(
                modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterButtonClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickMoveToProfile = onMoveToProfileClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickEditNotes = onEditNotesClicked,
                syncAction = syncAction,
                onCancelActionMode = { onAllChapterSelected(false) },
                actionModeCounter = state.selectedChapters.size,
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                titleAlphaProvider = { 1f },
                backgroundAlphaProvider = { 1f },
            )
        },
        bottomBar = {
            // Aligned by its own modifier: a wrapper would always be laid out, and the scaffold then drops the
            // navigation bar inset under the FAB
            SharedMangaBottomActionMenu(
                selected = state.selectedChapters,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                fillFraction = 0.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.End),
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = state.hasUnreadChapters &&
                !isAnySelected &&
                effectiveTab == eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS
            SmallExtendedFloatingActionButton(
                text = {
                    Text(
                        text = stringResource(
                            if (state.hasReadChapters) MR.strings.action_resume else MR.strings.action_start,
                        ),
                    )
                },
                icon = { Icon(imageVector = MaterialSymbols.RoundedFilled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(
                start = insetPadding.calculateStartPadding(layoutDirection),
                top = with(density) { topBarHeight.toDp() },
                end = insetPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            TwoPanelBox(
                modifier = Modifier.padding(
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
                startContent = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                    ) {
                        MangaInfoBox(
                            isTabletUi = true,
                            appBarPadding = contentPadding.calculateTopPadding(),
                            manga = state.manga,
                            source = remember(state.source) { state.source },
                            sourceName = state.sourceName,
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                        val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()
                        val effectiveTrackingCount = state.trackingCount +
                            if (syncStatus.isConnected && state.manga.favorite) 1 else 0
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = effectiveTrackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                        ExpandableMangaDescription(
                            defaultExpandState = true,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                        eu.kanade.presentation.manga.components.MangaFallbackSourceBanner(
                            mangaId = state.manga.id,
                            onOpenFallback = { fallbackTitle -> onSearch(fallbackTitle, true) },
                        )
                    }
                },
                endContent = {
                    VerticalFastScroller(
                        listState = chapterListState,
                        topContentPadding = contentPadding.calculateTopPadding(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxHeight(),
                            state = chapterListState,
                            contentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding(),
                            ),
                        ) {
                            if (showPublicSocialTabs) {
                                item(
                                    key = "manga_detail_tab_bar",
                                    contentType = "manga_detail_tab_bar",
                                ) {
                                    eu.kanade.presentation.manga.components.MangaDetailTabBar(
                                        selectedTab = effectiveTab,
                                        chapterCount = chapters.size,
                                        enabled = !isAnySelected,
                                        onSelectTab = { selectedTab = it },
                                    )
                                }
                            }

                            when (effectiveTab) {
                                eu.kanade.presentation.manga.components.MangaDetailSectionTab.CHAPTERS -> {
                                    item(
                                        key = MangaScreenItem.CHAPTER_HEADER,
                                        contentType = MangaScreenItem.CHAPTER_HEADER,
                                    ) {
                                        ChapterHeader(
                                            enabled = !isAnySelected,
                                            chapterCount = chapters.size,
                                            missingChapterCount = state.missingChapterCount,
                                            onClick = onFilterButtonClicked,
                                            readingProgress = readingProgress,
                                            searchQuery = chapterSearchQuery,
                                            onSearchQueryChange = { chapterSearchQuery = it },
                                            isSearchExpanded = chapterSearchExpanded,
                                            onToggleSearch = {
                                                if (chapterSearchExpanded) {
                                                    chapterSearchQuery = ""
                                                }
                                                chapterSearchExpanded = !chapterSearchExpanded
                                            },
                                            matchedCount = displayedListItems.count { it is ChapterList.Item },
                                            availableScanlators = sortedScanlators,
                                            activeSingleScanlator = activeSingleScanlator,
                                            isScanlatorFilterActive = state.scanlatorFilterActive,
                                            onSelectScanlator = onSelectQuickScanlator,
                                            quickFilter = quickFilter,
                                            onSelectQuickFilter = { nextFilter ->
                                                quickFilter = nextFilter
                                                chaptersExpanded = false
                                            },
                                        )
                                    }

                                    if (
                                        quickFilter == mihon.feature.manga.ChapterQuickFilter.UNREAD &&
                                        chapterWindow.visibleItems.isEmpty() &&
                                        chapterSearchQuery.isBlank()
                                    ) {
                                        item(
                                            key = "manga_unread_empty",
                                            contentType = "manga_unread_empty",
                                        ) {
                                            Text(
                                                text = androidx.compose.ui.res.stringResource(
                                                    mihon.i18n.fork.R.string.manga_chapters_unread_empty,
                                                ),
                                                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                                                color = androidx.compose.material3.MaterialTheme.colorScheme
                                                    .onSurfaceVariant,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 24.dp, vertical = 28.dp),
                                            )
                                        }
                                    } else {
                                        sharedChapterItems(
                                            manga = state.manga,
                                            chapters = chapterWindow.visibleItems,
                                            isAnyChapterSelected = state.selectedChapters.isNotEmpty(),
                                            chapterSwipeStartAction = chapterSwipeStartAction,
                                            chapterSwipeEndAction = chapterSwipeEndAction,
                                            onChapterClicked = onChapterClicked,
                                            onDownloadChapter = onDownloadChapter,
                                            downloadProgressProvider = downloadProgressProvider,
                                            onChapterSelected = onChapterSelected,
                                            onChapterSwipe = onChapterSwipe,
                                            thumbnailRatio = state.chapterThumbnailRatio,
                                        )
                                    }

                                    if (chapterWindow.canToggleExpand) {
                                        item(
                                            key = "manga_chapters_expand_toggle",
                                            contentType = "manga_chapters_expand_toggle",
                                        ) {
                                            eu.kanade.presentation.manga.components.MangaChaptersExpandToggle(
                                                isExpanded = chaptersExpanded,
                                                totalChapterCount = chapterWindow.totalChapterCount,
                                                onToggle = { chaptersExpanded = !chaptersExpanded },
                                            )
                                        }
                                    }
                                }

                                eu.kanade.presentation.manga.components.MangaDetailSectionTab.COMMUNITY -> {
                                    item(
                                        key = "manga_community_section",
                                        contentType = "manga_community_section",
                                    ) {
                                        eu.kanade.presentation.manga.components.MangaCommunitySection(
                                            manga = state.manga,
                                            showTopDivider = false,
                                        )
                                    }
                                }

                                eu.kanade.presentation.manga.components.MangaDetailSectionTab.SIMILAR -> {
                                    item(
                                        key = "manga_similar_section",
                                        contentType = "manga_similar_section",
                                    ) {
                                        eu.kanade.presentation.manga.components.MangaSimilarSection(
                                            manga = state.manga,
                                            onRecommendationClick = { title -> onSearch(title, true) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SharedMangaBottomActionMenu(
    selected: List<ChapterList.Item>,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAll { it.chapter.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAny { it.chapter.read || it.chapter.lastPageRead > 0 } },
        onMarkPreviousAsReadClicked = {
            onMarkPreviousAsReadClicked(selected[0].chapter)
        }.takeIf { selected.size == 1 },
        onDownloadClicked = {
            onDownloadChapter!!(selected.toList(), ChapterDownloadAction.START)
        }.takeIf {
            onDownloadChapter != null && selected.fastAny { it.downloadState != Download.State.DOWNLOADED }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected.fastMap { it.chapter })
        }.takeIf {
            selected.fastAny { it.downloadState == Download.State.DOWNLOADED }
        },
    )
}

private fun LazyListScope.sharedChapterItems(
    manga: Manga,
    chapters: List<ChapterList>,
    isAnyChapterSelected: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    downloadProgressProvider: (chapterId: Long) -> Int,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    thumbnailRatio: Float,
) {
    items(
        items = chapters,
        key = { item ->
            when (item) {
                is ChapterList.MissingCount -> "missing-count-${item.id}"
                is ChapterList.Item -> "chapter-${item.id}"
            }
        },
        contentType = { MangaScreenItem.CHAPTER },
    ) { item ->
        val haptic = LocalHapticFeedback.current

        when (item) {
            is ChapterList.MissingCount -> {
                MissingChapterCountListItem(count = item.count)
            }
            is ChapterList.Item -> {
                MangaChapterListItem(
                    title = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                        stringResource(
                            MR.strings.display_mode_chapter,
                            formatChapterNumber(item.chapter.chapterNumber),
                        )
                    } else {
                        item.chapter.name
                    },
                    date = relativeDateText(item.chapter.dateUpload),
                    readProgress = item.chapter.lastPageRead
                        .takeIf { !item.chapter.read && it > 0L }
                        ?.let {
                            stringResource(
                                MR.strings.chapter_progress,
                                it + 1,
                            )
                        },
                    scanlator = item.chapter.scanlator.takeIf { !it.isNullOrBlank() },
                    thumbnail = if (manga.showChapterThumbnail) {
                        item.chapter.thumbnail
                            ?.let { eu.kanade.tachiyomi.data.coil.ChapterThumbnailImage(manga.source, it.url) }
                            ?: manga.asMangaCover()
                    } else {
                        null
                    },
                    thumbnailRatio = thumbnailRatio,
                    read = item.chapter.read,
                    bookmark = item.chapter.bookmark,
                    selected = item.selected,
                    downloadIndicatorEnabled = !isAnyChapterSelected && !manga.isLocal(),
                    downloadStateProvider = { item.downloadState },
                    downloadProgressProvider = { downloadProgressProvider(item.id) },
                    chapterSwipeStartAction = chapterSwipeStartAction,
                    chapterSwipeEndAction = chapterSwipeEndAction,
                    onLongClick = {
                        onChapterSelected(item, !item.selected, true)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onClick = {
                        onChapterItemClick(
                            chapterItem = item,
                            isAnyChapterSelected = isAnyChapterSelected,
                            onToggleSelection = { onChapterSelected(item, !item.selected, false) },
                            onChapterClicked = onChapterClicked,
                        )
                    },
                    onDownloadClick = if (onDownloadChapter != null) {
                        { onDownloadChapter(listOf(item), it) }
                    } else {
                        null
                    },
                    onChapterSwipe = {
                        onChapterSwipe(item, it)
                    },
                )
            }
        }
    }
}

private fun onChapterItemClick(
    chapterItem: ChapterList.Item,
    isAnyChapterSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    when {
        chapterItem.selected -> onToggleSelection(false)
        isAnyChapterSelected -> onToggleSelection(true)
        else -> onChapterClicked(chapterItem.chapter)
    }
}
