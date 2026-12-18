package eu.kanade.presentation.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.history.components.HistoryItem
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.ui.history.HistoryViewModel
import eu.kanade.tachiyomi.util.lang.toTimestampString
import kotlinx.datetime.LocalDate
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.DeleteSweep
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Schedule
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.time.format.DateTimeFormatter
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun HistoryScreen(
    state: HistoryViewModel.State,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String?) -> Unit,
    onClickCover: (mangaId: Long) -> Unit,
    onClickResume: (mangaId: Long, chapterId: Long) -> Unit,
    onClickFavorite: (mangaId: Long) -> Unit,
    onDialogChange: (HistoryViewModel.Dialog?) -> Unit,
    onClickMoveToProfile: ((mangaId: Long) -> Unit)? = null,
    onClickMoveAllToProfile: (() -> Unit)? = null,
    onOpenLibrary: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            SearchToolbar(
                titleContent = { AppBarTitle(stringResource(MR.strings.history)) },
                searchQuery = state.searchQuery,
                onChangeSearchQuery = onSearchQueryChange,
                actions = {
                    val actions = buildList {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.pref_clear_history),
                                icon = MaterialSymbols.Rounded.DeleteSweep,
                                onClick = {
                                    onDialogChange(HistoryViewModel.Dialog.DeleteAll)
                                },
                            ),
                        )
                        if (state.hasMultipleProfiles && onClickMoveAllToProfile != null &&
                            !state.list.isNullOrEmpty()
                        ) {
                            add(
                                AppBar.OverflowAction(
                                    title = androidx.compose.ui.res.stringResource(
                                        mihon.i18n.fork.R.string.profile_move_all_history_action,
                                    ),
                                    onClick = onClickMoveAllToProfile,
                                ),
                            )
                        }
                    }
                    AppBarActions(actions)
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        state.list.let {
            if (it == null) {
                mihon.feature.common.ListRowSkeleton(contentPadding = contentPadding)
            } else if (it.isEmpty()) {
                val isSearching = !state.searchQuery.isNullOrEmpty()
                mihon.feature.common.ContextualEmptyState(
                    icon = if (isSearching) {
                        MaterialSymbols.Rounded.Search
                    } else {
                        MaterialSymbols.Rounded.Schedule
                    },
                    title = stringResource(
                        if (isSearching) MR.strings.no_results_found else MR.strings.information_no_recent_manga,
                    ),
                    actionLabel = when {
                        isSearching -> androidStringResource(ForkR.string.empty_action_clear_search)
                        onOpenLibrary != null -> androidStringResource(ForkR.string.empty_action_open_library)
                        else -> null
                    },
                    onAction = when {
                        isSearching -> ({ onSearchQueryChange("") })
                        onOpenLibrary != null -> onOpenLibrary
                        else -> null
                    },
                    modifier = Modifier.padding(contentPadding),
                )
            } else {
                HistoryScreenContent(
                    history = it,
                    showContinueHero = state.searchQuery.isNullOrBlank(),
                    contentPadding = contentPadding,
                    onClickCover = { history -> onClickCover(history.mangaId) },
                    onClickResume = { history -> onClickResume(history.mangaId, history.chapterId) },
                    onClickDelete = { item -> onDialogChange(HistoryViewModel.Dialog.Delete(item)) },
                    onClickFavorite = { history -> onClickFavorite(history.mangaId) },
                    onClickMoveToProfile = if (state.hasMultipleProfiles && onClickMoveToProfile != null) {
                        { history -> onClickMoveToProfile(history.mangaId) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun HistoryScreenContent(
    history: List<HistoryUiModel>,
    showContinueHero: Boolean,
    contentPadding: PaddingValues,
    onClickCover: (HistoryWithRelations) -> Unit,
    onClickResume: (HistoryWithRelations) -> Unit,
    onClickDelete: (HistoryWithRelations) -> Unit,
    onClickFavorite: (HistoryWithRelations) -> Unit,
    onClickMoveToProfile: ((HistoryWithRelations) -> Unit)? = null,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current
    val is24HourSystem = rememberIs24HourSystem()
    val timeFormat by remember { context.appGraph.uiPreferences.timeFormat }.collectAsState()
    val timeFormatter = remember(timeFormat, locale, is24HourSystem) {
        UiPreferences.timeFormat(timeFormat, locale.platformLocale, is24HourSystem)
    }
    val latestItem = remember(history, showContinueHero) {
        if (!showContinueHero) null else history.filterIsInstance<HistoryUiModel.Item>().firstOrNull()?.item
    }
    val listItems = remember(history, latestItem) {
        historyWithoutHeroItem(history, latestItem?.id)
    }

    FastScrollLazyColumn(
        contentPadding = contentPadding,
    ) {
        if (latestItem != null) {
            item(
                key = "history_continue_hero_${latestItem.id}",
                contentType = "history_continue_hero",
            ) {
                HistoryContinueHeroCard(
                    history = latestItem,
                    timeFormatter = timeFormatter,
                    onClickCover = { onClickCover(latestItem) },
                    onClickResume = { onClickResume(latestItem) },
                    onClickDelete = { onClickDelete(latestItem) },
                    onClickFavorite = { onClickFavorite(latestItem) },
                    onClickMoveToProfile = onClickMoveToProfile?.let { cb -> { cb(latestItem) } },
                )
            }
        }

        items(
            items = listItems,
            key = {
                when (it) {
                    is HistoryUiModel.Header -> "history-header-${it.date}"
                    is HistoryUiModel.Item -> "history-item-${it.item.id}"
                }
            },
            contentType = {
                when (it) {
                    is HistoryUiModel.Header -> "header"
                    is HistoryUiModel.Item -> "item"
                }
            },
        ) { item ->
            when (item) {
                is HistoryUiModel.Header -> {
                    ListGroupHeader(
                        modifier = Modifier.animateItem(),
                        text = relativeDateText(item.date),
                    )
                }
                is HistoryUiModel.Item -> {
                    val value = item.item
                    HistoryItem(
                        modifier = Modifier.animateItem(),
                        history = value,
                        timeFormatter = timeFormatter,
                        onClickCover = { onClickCover(value) },
                        onClickResume = { onClickResume(value) },
                        onClickDelete = { onClickDelete(value) },
                        onClickFavorite = { onClickFavorite(value) },
                        onClickMoveToProfile = onClickMoveToProfile?.let { cb -> { cb(value) } },
                    )
                }
            }
        }
    }
}

/**
 * Removes the item promoted to the Continue Reading hero card and prunes any date header left with no items.
 */
internal fun historyWithoutHeroItem(
    history: List<HistoryUiModel>,
    heroHistoryId: Long?,
): List<HistoryUiModel> {
    if (heroHistoryId == null) return history
    val filtered = history.filterNot { it is HistoryUiModel.Item && it.item.id == heroHistoryId }
    return buildList(filtered.size) {
        var pendingHeader: HistoryUiModel.Header? = null
        for (entry in filtered) {
            when (entry) {
                is HistoryUiModel.Header -> pendingHeader = entry
                is HistoryUiModel.Item -> {
                    pendingHeader?.let {
                        add(it)
                        pendingHeader = null
                    }
                    add(entry)
                }
            }
        }
    }
}

@Composable
private fun HistoryContinueHeroCard(
    history: HistoryWithRelations,
    timeFormatter: DateTimeFormatter,
    onClickCover: () -> Unit,
    onClickResume: () -> Unit,
    onClickDelete: () -> Unit,
    onClickFavorite: () -> Unit,
    onClickMoveToProfile: (() -> Unit)? = null,
) {
    val haptics = mihon.feature.common.rememberMihonHaptics()
    val readAt = remember(timeFormatter, history.readAt) {
        history.readAt?.toTimestampString(timeFormatter) ?: ""
    }
    mihon.feature.common.MsyncHeroCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = mihon.feature.common.MsyncDesignTokens.ScreenHorizontalPadding,
                vertical = 10.dp,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClickCover)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MangaCover.Book(
                    data = history.coverData,
                    modifier = Modifier
                        .height(76.dp)
                        .clip(mihon.feature.common.MsyncDesignTokens.ThumbShape),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = androidStringResource(ForkR.string.history_continue_hero_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = history.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = if (history.chapterNumber > -1.0) {
                        stringResource(
                            MR.strings.recent_manga_time,
                            formatChapterNumber(history.chapterNumber),
                            readAt,
                        )
                    } else {
                        readAt
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                if (!history.coverData.isMangaFavorite) {
                    IconButton(onClick = onClickFavorite) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Favorite,
                            contentDescription = stringResource(MR.strings.add_to_library),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (onClickMoveToProfile != null) {
                    IconButton(onClick = onClickMoveToProfile) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Person,
                            contentDescription = androidStringResource(
                                ForkR.string.profile_move_action,
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onClickDelete) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Delete,
                        contentDescription = stringResource(MR.strings.action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                FilledTonalButton(
                    onClick = {
                        haptics(mihon.feature.common.MihonHapticKind.ACTION_CONFIRM)
                        onClickResume()
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = androidStringResource(ForkR.string.history_continue_hero_resume),
                    )
                }
            }
        }
    }
}

sealed interface HistoryUiModel {
    data class Header(val date: LocalDate) : HistoryUiModel
    data class Item(val item: HistoryWithRelations) : HistoryUiModel
}

@PreviewLightDark
@Composable
internal fun HistoryScreenPreviews(
    @PreviewParameter(HistoryviewModelStateProvider::class)
    historyState: HistoryViewModel.State,
) {
    TachiyomiPreviewTheme {
        HistoryScreen(
            state = historyState,
            snackbarHostState = SnackbarHostState(),
            onSearchQueryChange = {},
            onClickCover = {},
            onClickResume = { _, _ -> run {} },
            onDialogChange = {},
            onClickFavorite = {},
        )
    }
}
