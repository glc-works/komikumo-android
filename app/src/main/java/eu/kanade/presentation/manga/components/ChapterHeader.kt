package eu.kanade.presentation.manga.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.feature.manga.ChapterQuickFilter
import mihon.feature.manga.MangaReadingProgress
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun ChapterHeader(
    enabled: Boolean,
    chapterCount: Int?,
    missingChapterCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    readingProgress: MangaReadingProgress? = null,
    searchQuery: String = "",
    onSearchQueryChange: ((String) -> Unit)? = null,
    isSearchExpanded: Boolean = false,
    onToggleSearch: (() -> Unit)? = null,
    matchedCount: Int? = null,
    availableScanlators: List<String> = emptyList(),
    activeSingleScanlator: String? = null,
    isScanlatorFilterActive: Boolean = false,
    onSelectScanlator: ((String?) -> Unit)? = null,
    quickFilter: ChapterQuickFilter = ChapterQuickFilter.ALL,
    onSelectQuickFilter: ((ChapterQuickFilter) -> Unit)? = null,
) {
    val haptics = mihon.feature.common.rememberMihonHaptics()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    enabled = enabled,
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (chapterCount == null) {
                        stringResource(MR.strings.chapters)
                    } else {
                        pluralStringResource(MR.plurals.manga_num_chapters, count = chapterCount, chapterCount)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )

                MissingChaptersWarning(missingChapterCount)
            }

            if (enabled && onToggleSearch != null && (chapterCount ?: 0) > 1) {
                IconButton(
                    onClick = {
                        haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                        onToggleSearch()
                    },
                ) {
                    Icon(
                        imageVector = if (isSearchExpanded) {
                            MaterialSymbols.Rounded.Close
                        } else {
                            MaterialSymbols.Rounded.Search
                        },
                        contentDescription = androidStringResource(ForkR.string.manga_chapter_search_action),
                        tint = if (isSearchExpanded || searchQuery.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        if (readingProgress != null && readingProgress.totalCount > 0) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = androidStringResource(
                            ForkR.string.manga_reading_progress_label,
                            readingProgress.readCount,
                            readingProgress.totalCount,
                            readingProgress.percent,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (readingProgress.isCaughtUp) {
                            androidStringResource(ForkR.string.manga_reading_progress_caught_up)
                        } else {
                            androidStringResource(
                                ForkR.string.manga_reading_progress_remaining,
                                readingProgress.unreadCount,
                            )
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (readingProgress.isCaughtUp) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (readingProgress.isCaughtUp) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                LinearProgressIndicator(
                    progress = { readingProgress.fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                )
            }
        }

        if (enabled && onSelectQuickFilter != null && (chapterCount ?: 0) > 1) {
            val unreadCount = readingProgress?.unreadCount ?: 0
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "quick_filter_all") {
                    val selected = quickFilter == ChapterQuickFilter.ALL
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                            onSelectQuickFilter(ChapterQuickFilter.ALL)
                        },
                        label = { Text(androidStringResource(ForkR.string.manga_chapter_filter_all)) },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
                item(key = "quick_filter_unread") {
                    val selected = quickFilter == ChapterQuickFilter.UNREAD
                    val unreadLabel = if (unreadCount > 0) {
                        androidStringResource(ForkR.string.manga_chapter_filter_unread_count, unreadCount)
                    } else {
                        androidStringResource(ForkR.string.manga_chapter_filter_unread)
                    }
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                            onSelectQuickFilter(ChapterQuickFilter.UNREAD)
                        },
                        label = { Text(unreadLabel) },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
                item(key = "quick_filter_latest") {
                    val selected = quickFilter == ChapterQuickFilter.LATEST
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                            onSelectQuickFilter(ChapterQuickFilter.LATEST)
                        },
                        label = { Text(androidStringResource(ForkR.string.manga_chapter_filter_latest)) },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        AnimatedVisibility(visible = enabled && isSearchExpanded && onSearchQueryChange != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { onSearchQueryChange?.invoke(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    placeholder = {
                        Text(
                            text = androidStringResource(ForkR.string.manga_chapter_search_hint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Search,
                            contentDescription = null,
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { onSearchQueryChange?.invoke("") }) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Close,
                                    contentDescription = null,
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
                if (searchQuery.isNotBlank() && matchedCount != null) {
                    Text(
                        text = androidStringResource(ForkR.string.manga_chapter_search_matches, matchedCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }

        if (enabled && availableScanlators.size > 1 && onSelectScanlator != null) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "scanlator_all") {
                    val allSelected = !isScanlatorFilterActive
                    FilterChip(
                        selected = allSelected,
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                            onSelectScanlator(null)
                        },
                        label = {
                            Text(
                                text = androidStringResource(ForkR.string.manga_scanlator_all_chip),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = if (allSelected) {
                            {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
                items(
                    items = availableScanlators,
                    key = { "scanlator_$it" },
                ) { scanlator ->
                    val selected = activeSingleScanlator == scanlator
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.CHIP_TOGGLE)
                            onSelectScanlator(scanlator)
                        },
                        label = {
                            Text(
                                text = scanlator,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MissingChaptersWarning(count: Int) {
    if (count == 0) {
        return
    }

    Text(
        text = pluralStringResource(MR.plurals.missing_chapters, count = count, count),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error.copy(alpha = SECONDARY_ALPHA),
    )
}
