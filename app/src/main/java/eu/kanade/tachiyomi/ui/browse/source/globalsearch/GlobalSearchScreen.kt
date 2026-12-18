package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.GlobalSearchScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun GlobalSearchScreen(
    searchQuery: String,
    extensionFilter: String?,
    searchAllSources: Boolean = false,
) {
    val navigator = LocalNavigator.current

    val viewModel =
        assistedMetroViewModel<GlobalSearchViewModel, GlobalSearchViewModel.Factory> {
            create(
                initialQuery = searchQuery,
                initialExtensionFilter = extensionFilter,
                initialSearchAllSources = searchAllSources,
            )
        }
    val state by viewModel.state.collectAsState()
    var showSingleLoadingScreen by remember {
        mutableStateOf(searchQuery.isNotEmpty() && !extensionFilter.isNullOrEmpty())
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    var showSourcePicker by remember { mutableStateOf(false) }
    var showGroupManager by remember { mutableStateOf(false) }
    var groupPrefillIds by remember { mutableStateOf<Set<Long>?>(null) }

    if (showSingleLoadingScreen) {
        LoadingScreen()

        LaunchedEffect(state.items) {
            if (state.items.isEmpty()) return@LaunchedEffect
            if (state.items.size > 1) {
                showSingleLoadingScreen = false
                return@LaunchedEffect
            }
            when (val result = state.items.values.singleOrNull()) {
                SearchItemResult.Loading -> return@LaunchedEffect
                is SearchItemResult.Success -> {
                    val manga = result.result.singleOrNull()
                    if (manga != null) {
                        navigator.replace(MangaRoute(manga.id, true))
                    } else {
                        // Backoff to result screen
                        showSingleLoadingScreen = false
                    }
                }
                else -> showSingleLoadingScreen = false
            }
        }
    } else {
        GlobalSearchScreen(
            state = state,
            navigateUp = navigator::pop,
            onChangeSearchQuery = viewModel::updateSearchQuery,
            onSearch = { viewModel.search(force = true) },
            getManga = { viewModel.getManga(it) },
            onChangeSearchFilter = viewModel::setSourceFilter,
            onToggleResults = viewModel::toggleFilterResults,
            onClickSource = {
                viewModel.prepareSourceHandoff(it)
                navigator.push(BrowseSourceRoute(it.id, state.searchQuery))
            },
            onClickItem = { navigator.push(MangaRoute(it.id, true)) },
            onLongClickItem = { manga ->
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                scope.launch {
                    when (viewModel.toggleQuickFavorite(manga)) {
                        true -> context.toast(
                            context.getString(mihon.i18n.fork.R.string.browse_quick_added_library, manga.title),
                        )
                        false -> context.toast(
                            context.getString(mihon.i18n.fork.R.string.browse_quick_removed_library, manga.title),
                        )
                        // Custom profile has no category yet; open manga details so user can assign one explicitly.
                        null -> navigator.push(MangaRoute(manga.id, true))
                    }
                }
            },
            onSelectSuggestedTag = viewModel::selectSuggestedTag,
            onCycleActiveTag = viewModel::cycleActiveTag,
            onClearTags = viewModel::clearTags,
            onApplyHistory = viewModel::applyHistoryEntry,
            onRemoveHistory = viewModel::removeHistoryEntry,
            onClearHistory = viewModel::clearHistory,
            onRetrySource = viewModel::retrySource,
            onOpenSourcePicker = { showSourcePicker = true },
            onCycleLanguage = {
                val langs = state.availableLanguages
                if (langs.isNotEmpty()) {
                    val currentIdx = langs.indexOf(state.selectedLanguage)
                    val nextLang = when {
                        state.selectedLanguage == null -> langs.first()
                        currentIdx in 0 until langs.lastIndex -> langs[currentIdx + 1]
                        else -> null
                    }
                    viewModel.setSelectedLanguage(nextLang)
                }
            },
            onSelectSourceGroup = viewModel::selectSourceGroup,
            onOpenGroupManager = {
                groupPrefillIds = null
                showGroupManager = true
            },
            onToggleSortByRelevance = viewModel::toggleSortByRelevance,
        )

        if (showSourcePicker) {
            mihon.feature.search.MultiSourcePickerDialog(
                sources = state.availableSources,
                initialSelectedIds = state.selectedSourceIds,
                onApply = viewModel::setCustomSources,
                onSaveAsGroup = { pickedIds ->
                    showSourcePicker = false
                    groupPrefillIds = pickedIds
                    showGroupManager = true
                },
                onDismiss = { showSourcePicker = false },
            )
        }

        if (showGroupManager) {
            mihon.feature.search.SourceGroupManagerDialog(
                groups = state.sourceGroups,
                sources = state.availableSources,
                prefillSourceIds = groupPrefillIds,
                onSaveGroup = viewModel::saveSourceGroup,
                onDeleteGroup = viewModel::deleteSourceGroup,
                onDismiss = {
                    showGroupManager = false
                    groupPrefillIds = null
                },
            )
        }
    }
}
