package eu.kanade.presentation.updates

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import eu.kanade.tachiyomi.ui.updates.UpdatesViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CalendarMonth
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.FlipToBack
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.SelectAll
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.active
import kotlin.time.Duration.Companion.seconds

@Composable
fun UpdateScreen(
    state: UpdatesViewModel.State,
    snackbarHostState: SnackbarHostState,
    lastUpdated: Long,
    onClickCover: (UpdatesItem) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onCalendarClicked: () -> Unit,
    onUpdateLibrary: suspend () -> Boolean,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onMultiBookmarkClicked: (List<UpdatesItem>, bookmark: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<UpdatesItem>, read: Boolean) -> Unit,
    onMultiDeleteClicked: (List<UpdatesItem>) -> Unit,
    onUpdateSelected: (UpdatesItem, Boolean, Boolean) -> Unit,
    onOpenChapter: (UpdatesItem) -> Unit,
    onFilterClicked: () -> Unit,
    hasActiveFilters: Boolean,
    onMigrateFailed: (List<Long>) -> Unit = {},
    onClearQuickFilters: () -> Unit = {},
    onToggleQuickUnread: () -> Unit = {},
    onToggleQuickDownloaded: () -> Unit = {},
    onToggleQuickBookmarked: () -> Unit = {},
) {
    BackHandler(enabled = state.selectionMode) {
        onSelectAll(false)
    }

    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = { scrollBehavior ->
            UpdatesAppBar(
                onCalendarClicked = { onCalendarClicked() },
                onUpdateLibrary = { scope.launch { onUpdateLibrary() } },
                onFilterClicked = { onFilterClicked() },
                hasFilters = hasActiveFilters,
                actionModeCounter = state.selected.size,
                onSelectAll = { onSelectAll(true) },
                onInvertSelection = { onInvertSelection() },
                onCancelActionMode = { onSelectAll(false) },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            UpdatesBottomBar(
                selected = state.selected,
                onDownloadChapter = onDownloadChapter,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMultiDeleteClicked = onMultiDeleteClicked,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        when {
            state.isLoading -> mihon.feature.common.ListRowSkeleton(contentPadding = contentPadding)
            else -> {
                var isRefreshing by remember { mutableStateOf(false) }

                PullRefresh(
                    refreshing = isRefreshing,
                    onRefresh = {
                        scope.launch {
                            if (!onUpdateLibrary()) return@launch
                            // Fake refresh status but hide it after a second as it's a long running task
                            isRefreshing = true
                            delay(1.seconds)
                            isRefreshing = false
                        }
                    },
                    enabled = !state.selectionMode,
                    indicatorPadding = contentPadding,
                ) {
                    if (state.items.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .padding(contentPadding)
                                .fillMaxSize(),
                        ) {
                            UpdatesLastUpdatedHeader(lastUpdated = lastUpdated)
                            UpdatesQuickFilterBar(
                                filterUnread = state.filterUnread,
                                filterDownloaded = state.filterDownloaded,
                                filterBookmarked = state.filterBookmarked,
                                onClearQuickFilters = onClearQuickFilters,
                                onToggleUnread = onToggleQuickUnread,
                                onToggleDownloaded = onToggleQuickDownloaded,
                                onToggleBookmarked = onToggleQuickBookmarked,
                            )
                            UpdatesErrorsMigrateBanner(
                                onMigrateFailed = onMigrateFailed,
                            )
                            mihon.feature.common.ContextualEmptyState(
                                icon = if (hasActiveFilters) {
                                    MaterialSymbols.Rounded.FilterList
                                } else {
                                    MaterialSymbols.Rounded.Refresh
                                },
                                title = stringResource(
                                    if (hasActiveFilters) {
                                        MR.strings.error_no_match
                                    } else {
                                        MR.strings.information_no_recent
                                    },
                                ),
                                actionLabel = androidx.compose.ui.res.stringResource(
                                    if (hasActiveFilters) {
                                        mihon.i18n.fork.R.string.empty_action_clear_filters
                                    } else {
                                        mihon.i18n.fork.R.string.empty_action_check_updates
                                    },
                                ),
                                onAction = if (hasActiveFilters) {
                                    onClearQuickFilters
                                } else {
                                    {
                                        scope.launch { onUpdateLibrary() }
                                        Unit
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        var expandedGroups by remember { mutableStateOf(emptySet<String>()) }
                        val uiModels = remember(state.items, state.groupByManga, expandedGroups) {
                            state.getUiModel(expandedGroups)
                        }
                        FastScrollLazyColumn(
                            contentPadding = contentPadding,
                        ) {
                            updatesLastUpdatedItem(lastUpdated)

                            item(key = "updates-quick-filters") {
                                UpdatesQuickFilterBar(
                                    filterUnread = state.filterUnread,
                                    filterDownloaded = state.filterDownloaded,
                                    filterBookmarked = state.filterBookmarked,
                                    onClearQuickFilters = onClearQuickFilters,
                                    onToggleUnread = onToggleQuickUnread,
                                    onToggleDownloaded = onToggleQuickDownloaded,
                                    onToggleBookmarked = onToggleQuickBookmarked,
                                )
                            }

                            item(key = "updates-errors-banner") {
                                UpdatesErrorsMigrateBanner(
                                    onMigrateFailed = onMigrateFailed,
                                )
                            }

                            updatesUiItems(
                                uiModels = uiModels,
                                selectionMode = state.selectionMode,
                                onUpdateSelected = onUpdateSelected,
                                onClickCover = onClickCover,
                                onClickUpdate = onOpenChapter,
                                onDownloadChapter = onDownloadChapter,
                                onToggleGroup = { key ->
                                    expandedGroups = if (key in expandedGroups) {
                                        expandedGroups - key
                                    } else {
                                        expandedGroups + key
                                    }
                                },
                                onGroupLongClick = { groupItems ->
                                    val allSelected = groupItems.all { it.selected }
                                    groupItems.forEach { item ->
                                        onUpdateSelected(item, !allSelected, false)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdatesQuickFilterBar(
    filterUnread: tachiyomi.core.common.preference.TriState,
    filterDownloaded: tachiyomi.core.common.preference.TriState,
    filterBookmarked: tachiyomi.core.common.preference.TriState,
    onClearQuickFilters: () -> Unit,
    onToggleUnread: () -> Unit,
    onToggleDownloaded: () -> Unit,
    onToggleBookmarked: () -> Unit,
) {
    val haptics = mihon.feature.common.rememberMihonHaptics()
    val allSelected = filterUnread == tachiyomi.core.common.preference.TriState.DISABLED &&
        filterDownloaded == tachiyomi.core.common.preference.TriState.DISABLED &&
        filterBookmarked == tachiyomi.core.common.preference.TriState.DISABLED
    androidx.compose.foundation.lazy.LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        item(key = "updates_qf_all") {
            androidx.compose.material3.FilterChip(
                selected = allSelected,
                onClick = {
                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                    onClearQuickFilters()
                },
                label = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.updates_quick_filter_all,
                        ),
                    )
                },
            )
        }
        item(key = "updates_qf_unread") {
            androidx.compose.material3.FilterChip(
                selected = filterUnread == tachiyomi.core.common.preference.TriState.ENABLED_IS,
                onClick = {
                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                    onToggleUnread()
                },
                label = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.updates_quick_filter_unread,
                        ),
                    )
                },
            )
        }
        item(key = "updates_qf_downloaded") {
            androidx.compose.material3.FilterChip(
                selected = filterDownloaded == tachiyomi.core.common.preference.TriState.ENABLED_IS,
                onClick = {
                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                    onToggleDownloaded()
                },
                label = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.updates_quick_filter_downloaded,
                        ),
                    )
                },
            )
        }
        item(key = "updates_qf_bookmarked") {
            androidx.compose.material3.FilterChip(
                selected = filterBookmarked == tachiyomi.core.common.preference.TriState.ENABLED_IS,
                onClick = {
                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                    onToggleBookmarked()
                },
                label = {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.updates_quick_filter_bookmarked,
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun UpdatesAppBar(
    onCalendarClicked: () -> Unit,
    onUpdateLibrary: () -> Unit,
    onFilterClicked: () -> Unit,
    hasFilters: Boolean,
    // For action mode
    actionModeCounter: Int,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onCancelActionMode: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
) {
    AppBar(
        modifier = modifier,
        title = stringResource(MR.strings.label_recent_updates),
        actions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_filter),
                        icon = MaterialSymbols.Rounded.FilterList,
                        iconTint = if (hasFilters) MaterialTheme.colorScheme.active else LocalContentColor.current,
                        onClick = onFilterClicked,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_view_upcoming),
                        icon = MaterialSymbols.Rounded.CalendarMonth,
                        onClick = onCalendarClicked,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_update_library),
                        icon = MaterialSymbols.Rounded.Refresh,
                        onClick = onUpdateLibrary,
                    ),
                ),
            )
        },
        actionModeCounter = actionModeCounter,
        onCancelActionMode = onCancelActionMode,
        actionModeActions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = MaterialSymbols.Rounded.SelectAll,
                        onClick = onSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = MaterialSymbols.Rounded.FlipToBack,
                        onClick = onInvertSelection,
                    ),
                ),
            )
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun UpdatesBottomBar(
    selected: List<UpdatesItem>,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onMultiBookmarkClicked: (List<UpdatesItem>, bookmark: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<UpdatesItem>, read: Boolean) -> Unit,
    onMultiDeleteClicked: (List<UpdatesItem>) -> Unit,
) {
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected, true)
        }.takeIf { selected.fastAny { !it.update.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected, false)
        }.takeIf { selected.fastAll { it.update.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected, true)
        }.takeIf { selected.fastAny { !it.update.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected, false)
        }.takeIf { selected.fastAny { it.update.read || it.update.lastPageRead > 0 } },
        onDownloadClicked = {
            onDownloadChapter(selected, ChapterDownloadAction.START)
        }.takeIf {
            selected.fastAny { it.downloadStateProvider() != Download.State.DOWNLOADED }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected)
        }.takeIf { selected.fastAny { it.downloadStateProvider() == Download.State.DOWNLOADED } },
    )
}

sealed interface UpdatesUiModel {
    data class Header(val date: LocalDate) : UpdatesUiModel
    data class Group(
        val key: String,
        val date: LocalDate,
        val items: List<UpdatesItem>,
        val expanded: Boolean,
    ) : UpdatesUiModel
    data class Item(
        val item: UpdatesItem,
        val isChild: Boolean = false,
    ) : UpdatesUiModel
}

@Composable
private fun UpdatesErrorsMigrateBanner(
    onMigrateFailed: (List<Long>) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { context.appGraph.libraryUpdateDiagnosticsStore }
    val summary by store.lastSummary.collectAsState()
    val deadMangaIds by store.deadMangaIds.collectAsState()
    val failedIds = summary?.failedMangaIds.orEmpty()
    val showDeadAlert = deadMangaIds.isNotEmpty()
    val targetIds = if (showDeadAlert) deadMangaIds else failedIds
    if (targetIds.isEmpty()) return

    androidx.compose.material3.Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.weight(1f),
            ) {
                androidx.compose.material3.Text(
                    text = if (showDeadAlert) {
                        androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.dead_source_alert_title,
                            deadMangaIds.size,
                        )
                    } else {
                        androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.updates_errors_banner,
                            failedIds.size,
                        )
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
                if (showDeadAlert) {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(
                            mihon.i18n.fork.R.string.dead_source_alert_subtitle,
                            mihon.feature.library.LibraryUpdateDiagnosticsStore.DEAD_SOURCE_STREAK_THRESHOLD,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                    )
                }
            }
            androidx.compose.material3.TextButton(
                onClick = { onMigrateFailed(targetIds) },
            ) {
                androidx.compose.material3.Text(
                    text = androidx.compose.ui.res.stringResource(
                        if (showDeadAlert) {
                            mihon.i18n.fork.R.string.dead_source_alert_migrate_action
                        } else {
                            mihon.i18n.fork.R.string.updates_errors_migrate_action
                        },
                    ),
                )
            }
            androidx.compose.material3.IconButton(
                onClick = {
                    if (showDeadAlert) {
                        store.dismissDeadSourceAlerts()
                    } else {
                        store.clear()
                    }
                },
            ) {
                androidx.compose.material3.Icon(
                    imageVector = MaterialSymbols.Rounded.Close,
                    contentDescription = null,
                )
            }
        }
    }
}
