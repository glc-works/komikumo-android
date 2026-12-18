package eu.kanade.presentation.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.GlobalSearchCardRow
import eu.kanade.presentation.browse.components.GlobalSearchErrorResultItem
import eu.kanade.presentation.browse.components.GlobalSearchLoadingResultItem
import eu.kanade.presentation.browse.components.GlobalSearchResultItem
import eu.kanade.presentation.browse.components.GlobalSearchToolbar
import eu.kanade.presentation.browse.components.GlobalSearchUnsupportedTagsItem
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.feature.search.CanonicalTag
import mihon.feature.search.SearchHistoryEntry
import mihon.feature.search.SourceGroup
import mihon.feature.search.TagNormalizer
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.TravelExplore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import java.util.concurrent.TimeoutException
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun GlobalSearchScreen(
    state: SearchViewModel.State,
    navigateUp: () -> Unit,
    onChangeSearchQuery: (String?) -> Unit,
    onSearch: (String) -> Unit,
    onChangeSearchFilter: (SourceFilter) -> Unit,
    onToggleResults: () -> Unit,
    getManga: @Composable (Manga) -> State<Manga>,
    onClickSource: (Source) -> Unit,
    onClickItem: (Manga) -> Unit,
    onLongClickItem: (Manga) -> Unit,
    onSelectSuggestedTag: (CanonicalTag) -> Unit = {},
    onCycleActiveTag: (String) -> Unit = {},
    onClearTags: () -> Unit = {},
    onApplyHistory: (SearchHistoryEntry) -> Unit = {},
    onRemoveHistory: (SearchHistoryEntry) -> Unit = {},
    onClearHistory: () -> Unit = {},
    onRetrySource: (Source) -> Unit = {},
    onOpenSourcePicker: (() -> Unit)? = null,
    onCycleLanguage: (() -> Unit)? = null,
    onSelectSourceGroup: ((SourceGroup) -> Unit)? = null,
    onOpenGroupManager: (() -> Unit)? = null,
    onToggleSortByRelevance: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            GlobalSearchToolbar(
                searchQuery = state.searchQuery,
                progress = state.progress,
                total = state.total,
                navigateUp = navigateUp,
                onChangeSearchQuery = onChangeSearchQuery,
                onSearch = onSearch,
                hideSourceFilter = false,
                sourceFilter = state.sourceFilter,
                onChangeSearchFilter = onChangeSearchFilter,
                onlyShowHasResults = state.onlyShowHasResults,
                onToggleResults = onToggleResults,
                scrollBehavior = scrollBehavior,
                includeTagIds = state.includeTagIds,
                excludeTagIds = state.excludeTagIds,
                tagCatalog = state.tagCatalog,
                tagSuggestions = state.tagSuggestions,
                showInlineTagSuggestions = state.items.isNotEmpty(),
                onSelectSuggestedTag = onSelectSuggestedTag,
                onCycleActiveTag = onCycleActiveTag,
                onClearTags = onClearTags,
                selectedSourceCount = state.selectedSourceIds.size,
                activeSourceGroupId = state.activeSourceGroupId,
                selectedLanguage = state.selectedLanguage,
                availableLanguages = state.availableLanguages,
                sourceGroups = state.sourceGroups,
                sortByRelevance = state.sortByRelevance,
                onOpenSourcePicker = onOpenSourcePicker,
                onCycleLanguage = onCycleLanguage,
                onSelectSourceGroup = onSelectSourceGroup,
                onOpenGroupManager = onOpenGroupManager,
                onToggleSortByRelevance = onToggleSortByRelevance,
            )
        },
    ) { paddingValues ->
        if (state.items.isEmpty()) {
            GlobalSearchDiscoveryContent(
                contentPadding = paddingValues,
                tagSuggestions = state.tagSuggestions,
                tagCatalog = state.tagCatalog,
                recentSearches = state.recentSearches,
                isQueryTyped = !state.searchQuery.isNullOrBlank(),
                onSelectSuggestedTag = onSelectSuggestedTag,
                onApplyHistory = onApplyHistory,
                onRemoveHistory = onRemoveHistory,
                onClearHistory = onClearHistory,
            )
        } else {
            GlobalSearchContent(
                items = state.filteredItems,
                contentPadding = paddingValues,
                getManga = getManga,
                onClickSource = onClickSource,
                onClickItem = onClickItem,
                onLongClickItem = onLongClickItem,
                onRetrySource = onRetrySource,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlobalSearchDiscoveryContent(
    contentPadding: PaddingValues,
    tagSuggestions: List<CanonicalTag>,
    tagCatalog: Map<String, CanonicalTag>,
    recentSearches: List<SearchHistoryEntry>,
    isQueryTyped: Boolean,
    onSelectSuggestedTag: (CanonicalTag) -> Unit,
    onApplyHistory: (SearchHistoryEntry) -> Unit,
    onRemoveHistory: (SearchHistoryEntry) -> Unit,
    onClearHistory: () -> Unit,
) {
    val haptics = mihon.feature.common.rememberMihonHaptics()

    if (tagSuggestions.isEmpty() && recentSearches.isEmpty()) {
        mihon.feature.common.ContextualEmptyState(
            icon = mihon.icons.materialsymbols.MaterialSymbols.Rounded.TravelExplore,
            title = androidStringResource(ForkR.string.search_discovery_empty_title),
            subtitle = androidStringResource(ForkR.string.search_discovery_empty_subtitle),
            modifier = Modifier.padding(contentPadding),
        )
        return
    }

    LazyColumn(
        contentPadding = contentPadding,
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (recentSearches.isNotEmpty()) {
            item(key = "recent_section") {
                Column(modifier = Modifier.padding(top = MaterialTheme.padding.small)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = androidStringResource(ForkR.string.search_recent_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(
                            onClick = {
                                haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                                onClearHistory()
                            },
                        ) {
                            Text(text = androidStringResource(ForkR.string.search_clear_all))
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        recentSearches.forEach { entry ->
                            val label = buildString {
                                if (entry.query.isNotBlank()) append(entry.query)
                                val tagParts = buildList {
                                    entry.includeTagIds.forEach { id ->
                                        val name = tagCatalog[id]?.displayName
                                            ?: TagNormalizer.displayNameFor(id, emptyList())
                                        add("+$name")
                                    }
                                    entry.excludeTagIds.forEach { id ->
                                        val name = tagCatalog[id]?.displayName
                                            ?: TagNormalizer.displayNameFor(id, emptyList())
                                        add("-$name")
                                    }
                                }
                                if (tagParts.isNotEmpty()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(tagParts.joinToString(" "))
                                }
                            }
                            androidx.compose.material3.InputChip(
                                selected = false,
                                onClick = {
                                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                                    onApplyHistory(entry)
                                },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Close,
                                        contentDescription = androidStringResource(
                                            ForkR.string.search_remove_recent_cd,
                                        ),
                                        modifier = Modifier
                                            .clickable {
                                                haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                                                onRemoveHistory(entry)
                                            }
                                            .padding(2.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        if (tagSuggestions.isNotEmpty()) {
            item(key = "recommended_tags") {
                Column(modifier = Modifier.padding(top = MaterialTheme.padding.small)) {
                    val sectionTitleRes = if (isQueryTyped) {
                        ForkR.string.search_matching_tags
                    } else {
                        ForkR.string.search_recommended_tags
                    }
                    Text(
                        text = androidStringResource(sectionTitleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = androidStringResource(ForkR.string.search_tag_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        tagSuggestions.forEach { tag ->
                            SuggestionChip(
                                onClick = {
                                    haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                                    onSelectSuggestedTag(tag)
                                },
                                label = {
                                    Text(text = "${tag.displayName} · ${tag.supportedSourceCount}")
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
internal fun GlobalSearchContent(
    items: Map<Source, SearchItemResult>,
    contentPadding: PaddingValues,
    getManga: @Composable (Manga) -> State<Manga>,
    onClickSource: (Source) -> Unit,
    onClickItem: (Manga) -> Unit,
    onLongClickItem: (Manga) -> Unit,
    fromSourceId: Long? = null,
    onRetrySource: ((Source) -> Unit)? = null,
) {
    LazyColumn(
        contentPadding = contentPadding,
    ) {
        items.forEach { (source, result) ->
            item(key = source.id) {
                val baseSubtitle = LocaleHelper.getLocalizedDisplayName(source.legacyLang)
                val subtitle = if (result is SearchItemResult.Success && result.isPartialTagMatch) {
                    "$baseSubtitle · " + androidStringResource(
                        ForkR.string.search_tag_partial_match,
                        result.matchedTagCount,
                        result.requestedTagCount,
                    )
                } else {
                    baseSubtitle
                }
                GlobalSearchResultItem(
                    title = fromSourceId?.let {
                        "▶ ${source.name}".takeIf { source.id == fromSourceId }
                    } ?: source.name,
                    subtitle = subtitle,
                    onClick = { onClickSource(source) },
                    modifier = Modifier.animateItem(),
                ) {
                    when (result) {
                        SearchItemResult.Loading -> {
                            GlobalSearchLoadingResultItem()
                        }
                        is SearchItemResult.Success -> {
                            GlobalSearchCardRow(
                                titles = result.result,
                                getManga = getManga,
                                onClick = onClickItem,
                                onLongClick = onLongClickItem,
                            )
                        }
                        is SearchItemResult.Error -> {
                            val errorMessage = when (result.throwable) {
                                is TimeoutException -> androidStringResource(ForkR.string.search_source_timeout)
                                else -> result.throwable.message ?: result.throwable::class.simpleName
                            }
                            GlobalSearchErrorResultItem(
                                message = errorMessage,
                                onRetry = onRetrySource?.let { retry -> { retry(source) } },
                            )
                        }
                        is SearchItemResult.UnsupportedTags -> {
                            GlobalSearchUnsupportedTagsItem(missingTagLabels = result.missingTagLabels)
                        }
                    }
                }
            }
        }
    }
}
