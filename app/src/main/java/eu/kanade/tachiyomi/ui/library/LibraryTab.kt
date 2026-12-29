package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.LocalResultEventBus
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.ui.home.ShowBottomNavEvent
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.MigrationConfigRoute
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.isLocal

@Composable
fun LibraryTab() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val resultBus = LocalResultEventBus.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    val viewModel = metroViewModel<LibraryViewModel>()
    val settingsViewModel = metroViewModel<LibrarySettingsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val profileState by viewModel.profileManager.state.collectAsStateWithLifecycle()
    var isMovingToProfile by remember { androidx.compose.runtime.mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    val onClickRefresh: suspend (Category?) -> Boolean = { category ->
        val realCategory = category.takeUnless {
            mihon.feature.library.LibraryDynamicGrouper.isSyntheticCategory(it)
        }
        val started = LibraryUpdateWorker.startNow(context.workManager, realCategory)
        scope.launch {
            val msgRes = when {
                !started -> MR.strings.update_already_running
                realCategory != null -> MR.strings.updating_category
                else -> MR.strings.updating_library
            }
            snackbarHostState.showSnackbar(context.stringResource(msgRes))
        }
        started
    }

    Scaffold(
        topBar = { scrollBehavior ->
            val title = state.getToolbarTitle(
                defaultTitle = stringResource(MR.strings.label_library),
                defaultCategoryTitle = stringResource(MR.strings.label_default),
                page = state.coercedActiveCategoryIndex,
            )
            Column {
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    onClickUnselectAll = viewModel::clearSelection,
                    onClickSelectAll = viewModel::selectAll,
                    onClickInvertSelection = viewModel::invertSelection,
                    onClickFilter = viewModel::showSettingsDialog,
                    onClickRefresh = { scope.launch { onClickRefresh(state.activeCategory) } },
                    onClickGlobalUpdate = { scope.launch { onClickRefresh(null) } },
                    onClickOpenRandomManga = {
                        scope.launch {
                            val randomItem = viewModel.getRandomLibraryItemForCurrentCategory()
                            if (randomItem != null) {
                                navigator.push(MangaRoute(randomItem.libraryManga.manga.id))
                            } else {
                                snackbarHostState.showSnackbar(
                                    context.stringResource(MR.strings.information_no_entries_found),
                                )
                            }
                        }
                    },
                    onClickFindDuplicates = {
                        navigator.push(mihon.feature.library.LibraryDuplicatesScreen)
                    },
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = viewModel::search,
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { !state.showCategoryTabs },
                )
                if (state.searchQuery != null && state.recommendedTags.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.recommendedTags.forEach { tag ->
                            SuggestionChip(
                                onClick = { viewModel.appendGenreTag(tag) },
                                label = {
                                    Text(
                                        text = "${tag.displayName} (${tag.libraryFrequency})",
                                    )
                                },
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            LibraryBottomActionMenu(
                visible = state.selectionMode,
                onChangeCategoryClicked = viewModel::openChangeCategoryDialog,
                onMarkAsReadClicked = { viewModel.markReadSelection(true) },
                onMarkAsUnreadClicked = { viewModel.markReadSelection(false) },
                onDownloadClicked = viewModel::performDownloadAction
                    .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                onDeleteClicked = viewModel::openDeleteMangaDialog,
                onMigrateClicked = {
                    val selectedIds = state.selectedManga.map { it.id }
                    viewModel.clearSelection()
                    if (selectedIds.isNotEmpty()) {
                        navigator.push(MigrationConfigRoute(selectedIds))
                    }
                },
                onMoveToProfileClicked = viewModel::openMoveToProfileDialog
                    .takeIf { profileState.hasMultipleProfiles },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        when {
            state.isLoading -> {
                LoadingScreen(Modifier.padding(contentPadding))
            }
            state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters && state.isLibraryEmpty -> {
                val handler = LocalUriHandler.current
                mihon.feature.common.EmptyLibraryQuickStart(
                    onAddSourceRepo = {
                        navigator.push(mihon.core.navigation.ExtensionStoresRoute)
                    },
                    onOpenBrowse = {
                        resultBus.sendResult<eu.kanade.tachiyomi.ui.home.TabEvent>(
                            eu.kanade.tachiyomi.ui.home.TabEvent.Browse(toExtensions = true),
                        )
                    },
                    onOpenGuide = { handler.openUri(GETTING_STARTED_URL) },
                    modifier = Modifier.padding(contentPadding),
                )
            }
            state.displayedCategories.isEmpty() -> {
                tachiyomi.presentation.core.screens.EmptyScreen(
                    stringRes = MR.strings.information_no_entries_found,
                    modifier = Modifier.padding(contentPadding),
                )
            }
            else -> {
                val openNextChapter: (LibraryManga) -> Unit = { it: LibraryManga ->
                    scope.launch {
                        val chapter = viewModel.getNextUnreadChapter(it.manga)
                        if (chapter != null) {
                            context.startActivity(
                                ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                            )
                        } else {
                            snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                        }
                    }
                }
                val syncCoordinator = remember(context) { context.appGraph.syncCoordinator }
                val syncPreferences = remember(context) { context.appGraph.syncPreferences }
                val profileManager = remember(context) { context.appGraph.profileManager }
                val sourceManager = remember(context) { context.appGraph.sourceManager }
                val syncStatus by syncCoordinator.status.collectAsStateWithLifecycle()
                val syncWifiOnly by syncPreferences.syncWifiOnly.changes().collectAsStateWithLifecycle(
                    syncPreferences.syncWifiOnly.get(),
                )
                val profileState by profileManager.state.collectAsStateWithLifecycle()
                val activeProfileId = profileState.activeProfile.profileId
                val dismissedMissingPref = remember(syncPreferences, activeProfileId) {
                    syncPreferences.dismissedSourceAssistantFingerprint(activeProfileId)
                }
                val dismissedMissingFlow = remember(dismissedMissingPref) { dismissedMissingPref.changes() }
                val dismissedMissingFingerprint by dismissedMissingFlow.collectAsStateWithLifecycle(
                    dismissedMissingPref.get(),
                )
                val dismissedPeerExtPref = remember(syncPreferences, activeProfileId) {
                    syncPreferences.dismissedPeerExtensionsFingerprint(activeProfileId)
                }
                val dismissedPeerExtFlow = remember(dismissedPeerExtPref) { dismissedPeerExtPref.changes() }
                val dismissedPeerExtFingerprint by dismissedPeerExtFlow.collectAsStateWithLifecycle(
                    dismissedPeerExtPref.get(),
                )
                val installedSources by sourceManager.sources.collectAsStateWithLifecycle(emptyList())
                val extensionManager = remember(context) { context.appGraph.extensionManager }
                val availableExtensions by extensionManager.availableExtensionsFlow.collectAsStateWithLifecycle()
                val notLoadedExtensions by extensionManager.notLoadedExtensionsFlow.collectAsStateWithLifecycle(
                    emptyList(),
                )
                val untrustedExtensions = remember(notLoadedExtensions) {
                    if (!eu.kanade.tachiyomi.BuildConfig.ALLOW_APK_EXTENSIONS) {
                        emptyList()
                    } else {
                        notLoadedExtensions.filter {
                            it.reason is eu.kanade.tachiyomi.extension.model.Extension.NotLoaded.Reason.Untrusted
                        }
                    }
                }
                // The store listings know the names of sources that were never installed here
                val sourceNamesById by androidx.compose.runtime.produceState<Map<Long, String>>(
                    initialValue = emptyMap(),
                    key1 = installedSources,
                    key2 = availableExtensions,
                    key3 = state.libraryData,
                ) {
                    value = state.libraryData.favorites
                        .mapTo(HashSet()) { it.libraryManga.manga.source }
                        .associateWith { sourceManager.getOrStub(it).name }
                }
                var dismissedBannerKind by remember { mutableStateOf<mihon.feature.sync.LibrarySyncBannerKind?>(null) }
                var showSourceAssistantSheet by remember { mutableStateOf(false) }
                val installMissingViewModel = if (eu.kanade.tachiyomi.BuildConfig.ALLOW_APK_EXTENSIONS) {
                    metroViewModel<mihon.feature.extension.InstallMissingExtensionsViewModel>()
                } else {
                    null
                }
                val peerMissingCount = installMissingViewModel
                    ?.missingCount
                    ?.collectAsStateWithLifecycle()
                    ?.value
                    ?: 0
                val peerMissingFingerprint = installMissingViewModel
                    ?.missingFingerprint
                    ?.collectAsStateWithLifecycle()
                    ?.value
                    .orEmpty()

                val syncBanner = remember(syncStatus, syncWifiOnly) {
                    mihon.feature.sync.computeLibrarySyncBannerState(
                        status = syncStatus,
                        isOnline = syncCoordinator.isOnline(),
                        wifiPaused = syncCoordinator.isWifiPaused(),
                    )
                }
                LaunchedEffect(syncBanner?.kind) {
                    if (syncBanner == null) dismissedBannerKind = null
                }

                val missingSourcesReport = remember(state.libraryData, installedSources, sourceNamesById) {
                    if (installedSources.isEmpty()) {
                        mihon.feature.library.MissingSourcesReport(emptyList(), 0)
                    } else {
                        val installedIds = installedSources.mapTo(HashSet(installedSources.size)) { it.id }
                        val allLibraryManga = state.libraryData.favorites.map { it.libraryManga.manga }
                        mihon.feature.library.analyzeMissingLibrarySources(
                            libraryManga = allLibraryManga,
                            isSourceInstalled = { sourceId -> sourceId in installedIds },
                            resolveSourceName = { sourceId -> sourceNamesById[sourceId].orEmpty() },
                        )
                    }
                }

                LibraryContent(
                    categories = state.displayedCategories,
                    searchQuery = state.searchQuery,
                    selection = state.selection,
                    contentPadding = contentPadding,
                    currentPage = state.coercedActiveCategoryIndex,
                    hasActiveFilters = state.hasActiveFilters,
                    showPageTabs = state.showCategoryTabs || !state.searchQuery.isNullOrEmpty(),
                    onChangeCurrentPage = viewModel::updateActiveCategoryIndex,
                    onClickManga = { navigator.push(MangaRoute(it)) },
                    onContinueReadingClicked = openNextChapter.takeIf { state.showMangaContinueButton },
                    onToggleSelection = viewModel::toggleSelection,
                    onToggleRangeSelection = { category, manga ->
                        viewModel.toggleRangeSelection(category, manga)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onRefresh = { onClickRefresh(state.activeCategory) },
                    onGlobalSearchClicked = {
                        navigator.push(GlobalSearchRoute(viewModel.state.value.searchQuery ?: ""))
                    },
                    getItemCountForCategory = { state.getItemCountForCategory(it) },
                    getDisplayMode = { viewModel.getDisplayMode() },
                    getColumnsForOrientation = { viewModel.getColumnsForOrientation(it) },
                    getItemsForCategory = { state.getItemsForCategory(it) },
                    activeFilterChips = state.activeFilterChips,
                    onRemoveFilterChip = viewModel::clearFilterChip,
                    onClearAllFilters = viewModel::clearAllFilters,
                    continueReadingItems = state.continueReadingItems,
                    showContinueReadingStrip = state.showContinueReadingStrip,
                    onClickContinueStripItem = openNextChapter,
                    showCoverReadingProgress = state.showCoverReadingProgress,
                    headerBanner = {
                        val activeBanner = syncBanner?.takeIf { it.kind != dismissedBannerKind }
                        if (activeBanner != null) {
                            mihon.feature.sync.LibrarySyncStatusBanner(
                                banner = activeBanner,
                                onAction = {
                                    when (activeBanner.kind) {
                                        mihon.feature.sync.LibrarySyncBannerKind.REAUTH,
                                        mihon.feature.sync.LibrarySyncBannerKind.OFFLINE_PENDING,
                                        -> navigator.push(mihon.feature.sync.SettingsSyncScreen)
                                        mihon.feature.sync.LibrarySyncBannerKind.WIFI_PAUSED,
                                        mihon.feature.sync.LibrarySyncBannerKind.ERROR,
                                        -> scope.launch { syncCoordinator.syncNow() }
                                    }
                                },
                                onDismiss = { dismissedBannerKind = activeBanner.kind },
                            )
                        } else if (
                            missingSourcesReport.totalMissingManga > 0 &&
                            dismissedMissingFingerprint != missingSourcesReport.fingerprint
                        ) {
                            mihon.feature.library.SourceAssistantBanner(
                                report = missingSourcesReport,
                                canInstallExtensions = installMissingViewModel != null,
                                untrustedExtensionCount = untrustedExtensions.size,
                                onOpenAssistant = { showSourceAssistantSheet = true },
                                onDismiss = { dismissedMissingPref.set(missingSourcesReport.fingerprint) },
                            )
                        } else if (
                            peerMissingCount > 0 &&
                            peerMissingFingerprint.isNotEmpty() &&
                            dismissedPeerExtFingerprint != peerMissingFingerprint
                        ) {
                            mihon.feature.extension.InstallMissingExtensionsBanner(
                                count = peerMissingCount,
                                onInstall = { installMissingViewModel?.start() },
                                onDismiss = { dismissedPeerExtPref.set(peerMissingFingerprint) },
                            )
                        }
                    },
                )

                if (showSourceAssistantSheet && missingSourcesReport.totalMissingManga > 0) {
                    mihon.feature.library.SourceAssistantSheet(
                        report = missingSourcesReport,
                        onDismiss = { showSourceAssistantSheet = false },
                        onOpenRepos = { navigator.push(mihon.core.navigation.ExtensionStoresRoute) },
                        onMigrateMangaIds = { mangaIds ->
                            navigator.push(MigrationConfigRoute(mangaIds))
                        },
                        onInstallMissing = installMissingViewModel?.let { it::start },
                        untrustedExtensionNames = untrustedExtensions.map { it.name },
                        onTrustUntrustedExtensions = if (untrustedExtensions.isNotEmpty()) {
                            {
                                untrustedExtensions.forEach { extensionManager.trust(it) }
                            }
                        } else {
                            null
                        },
                    )
                }
                installMissingViewModel?.let { mihon.feature.extension.InstallMissingExtensionsSheet(it) }
            }
        }
    }

    val onDismissRequest = viewModel::closeDialog
    when (val dialog = state.dialog) {
        is LibraryViewModel.Dialog.SettingsSheet -> run {
            LibrarySettingsDialog(
                onDismissRequest = onDismissRequest,
                viewModel = settingsViewModel,
                category = state.activeCategory,
            )
        }
        is LibraryViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = {
                    viewModel.clearSelection()
                    navigator.push(CategoryRoute)
                },
                onConfirm = { include, exclude ->
                    viewModel.clearSelection()
                    viewModel.setMangaCategories(dialog.manga, include, exclude)
                },
            )
        }
        is LibraryViewModel.Dialog.DeleteManga -> {
            DeleteLibraryMangaDialog(
                containsLocalManga = dialog.manga.any(Manga::isLocal),
                onDismissRequest = onDismissRequest,
                onConfirm = { deleteManga, deleteChapter ->
                    viewModel.removeMangas(dialog.manga, deleteManga, deleteChapter)
                    viewModel.clearSelection()
                },
            )
        }
        is LibraryViewModel.Dialog.MoveToProfile -> {
            mihon.feature.profile.MoveToProfileDialog(
                profileState = profileState,
                itemCount = dialog.mangaIds.size,
                isMoving = isMovingToProfile,
                onVerifyPin = { pin -> viewModel.profileManager.verifyProfileByPin(pin) },
                onDismiss = { if (!isMovingToProfile) onDismissRequest() },
                onConfirm = { targetProfileId, _, _ ->
                    isMovingToProfile = true
                    scope.launch {
                        val result = viewModel.moveMangaToProfile(dialog.mangaIds, targetProfileId)
                        isMovingToProfile = false
                        result
                            .onSuccess { summary ->
                                snackbarHostState.showSnackbar(
                                    context.getString(
                                        mihon.i18n.fork.R.string.profile_move_success_toast,
                                        summary.movedCount,
                                        summary.targetProfileName,
                                    ),
                                )
                            }
                            .onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "Move failed")
                            }
                    }
                },
            )
        }
        null -> {}
    }

    BackHandler(enabled = state.selectionMode || state.searchQuery != null) {
        when {
            state.selectionMode -> viewModel.clearSelection()
            state.searchQuery != null -> viewModel.search(null)
        }
    }

    LaunchedEffect(state.selectionMode, state.dialog) {
        resultBus.sendResult(
            result = ShowBottomNavEvent(!state.selectionMode),
        )
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            resultBus.sendResult(result = ShowBottomNavEvent(true))
        }
    }

    LaunchedEffect(state.isLoading) {
        if (!state.isLoading) {
            (context as? MainActivity)?.ready = true
        }
    }
    // Lets startup be measured up to the library, not just its loading screen
    ReportDrawnWhen { !state.isLoading }

    ResultEffect<LibrarySearchEvent> {
        viewModel.search(it.query)
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.Library.reselectEventKey) {
        viewModel.showSettingsDialog()
    }
}

data class LibrarySearchEvent(val query: String)
