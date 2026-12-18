package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mihon.feature.library.ActiveLibraryFilterChip
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.presentation.core.components.material.PullRefresh
import kotlin.time.Duration.Companion.seconds

@Composable
fun LibraryContent(
    categories: List<Category>,
    searchQuery: String?,
    selection: Set<Long>,
    contentPadding: PaddingValues,
    currentPage: Int,
    hasActiveFilters: Boolean,
    showPageTabs: Boolean,
    onChangeCurrentPage: (Int) -> Unit,
    onClickManga: (Long) -> Unit,
    onContinueReadingClicked: ((LibraryManga) -> Unit)?,
    onToggleSelection: (Category, LibraryManga) -> Unit,
    onToggleRangeSelection: (Category, LibraryManga) -> Unit,
    onRefresh: suspend () -> Boolean,
    onGlobalSearchClicked: () -> Unit,
    getItemCountForCategory: (Category) -> Int?,
    getDisplayMode: (Int) -> PreferenceMutableState<LibraryDisplayMode>,
    getColumnsForOrientation: (Boolean) -> PreferenceMutableState<Int>,
    getItemsForCategory: (Category) -> List<LibraryItem>,
    activeFilterChips: List<ActiveLibraryFilterChip> = emptyList(),
    onRemoveFilterChip: (ActiveLibraryFilterChip) -> Unit = {},
    onClearAllFilters: () -> Unit = {},
    continueReadingItems: List<LibraryManga> = emptyList(),
    showContinueReadingStrip: Boolean = false,
    onClickContinueStripItem: ((LibraryManga) -> Unit)? = null,
    showCoverReadingProgress: Boolean = false,
    headerBanner: @Composable () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier.padding(
            top = contentPadding.calculateTopPadding(),
            start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
            end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
        ),
    ) {
        val pagerState = rememberPagerState(currentPage) { categories.size }

        val scope = rememberCoroutineScope()
        var isRefreshing by remember(pagerState.currentPage) { mutableStateOf(false) }
        var scrollToTopTrigger by remember { mutableIntStateOf(0) }
        var scrollToTopPage by remember { mutableIntStateOf(-1) }

        if (showPageTabs && categories.isNotEmpty() && (categories.size > 1 || !categories.first().isSystemCategory)) {
            LaunchedEffect(categories) {
                if (categories.size <= pagerState.currentPage) {
                    pagerState.scrollToPage(categories.size - 1)
                }
            }
            LibraryTabs(
                categories = categories,
                pagerState = pagerState,
                getItemCountForCategory = getItemCountForCategory,
                onTabItemClick = { clickedPage ->
                    if (clickedPage == pagerState.currentPage) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scrollToTopPage = clickedPage
                        scrollToTopTrigger++
                    } else {
                        scope.launch {
                            pagerState.animateScrollToPage(clickedPage)
                        }
                    }
                },
            )
        }

        if (selection.isEmpty()) {
            headerBanner()
        }

        if (selection.isEmpty() && activeFilterChips.isNotEmpty()) {
            LibraryActiveFilterBar(
                chips = activeFilterChips,
                onRemoveFilter = onRemoveFilterChip,
                onClearAll = onClearAllFilters,
            )
        }

        if (
            selection.isEmpty() &&
            searchQuery.isNullOrEmpty() &&
            showContinueReadingStrip &&
            continueReadingItems.isNotEmpty() &&
            onClickContinueStripItem != null
        ) {
            LibraryContinueReadingStrip(
                items = continueReadingItems,
                onClickManga = onClickManga,
                onContinueReading = onClickContinueStripItem,
            )
        }

        PullRefresh(
            refreshing = isRefreshing,
            enabled = selection.isEmpty(),
            onRefresh = {
                scope.launch {
                    if (!onRefresh()) return@launch
                    // Fake refresh status but hide it after a second as it's a long running task
                    isRefreshing = true
                    delay(1.seconds)
                    isRefreshing = false
                }
            },
        ) {
            LibraryPager(
                state = pagerState,
                contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                hasActiveFilters = hasActiveFilters,
                selection = selection,
                searchQuery = searchQuery,
                onGlobalSearchClicked = onGlobalSearchClicked,
                getCategoryForPage = { page -> categories[page] },
                getDisplayMode = getDisplayMode,
                getColumnsForOrientation = getColumnsForOrientation,
                getItemsForCategory = getItemsForCategory,
                onClickManga = { category, manga ->
                    if (selection.isNotEmpty()) {
                        onToggleSelection(category, manga)
                    } else {
                        onClickManga(manga.manga.id)
                    }
                },
                onLongClickManga = onToggleRangeSelection,
                onClickContinueReading = onContinueReadingClicked,
                showCoverReadingProgress = showCoverReadingProgress,
                scrollToTopPage = scrollToTopPage,
                scrollToTopTrigger = scrollToTopTrigger,
                onClearAllFilters = onClearAllFilters,
            )
        }

        LaunchedEffect(pagerState.currentPage) {
            onChangeCurrentPage(pagerState.currentPage)
        }
    }
}
