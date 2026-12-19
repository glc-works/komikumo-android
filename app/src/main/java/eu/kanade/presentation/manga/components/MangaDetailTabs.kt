package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.i18n.fork.R as ForkR

enum class MangaDetailSectionTab {
    CHAPTERS,
    COMMUNITY,
    SIMILAR,
}

/**
 * X-style section tab bar (`Chapters` | `Community` | `Similar`) placed directly below
 * the synopsis so Community and Similar titles are 1 tap away even on 500+ chapter series.
 */
@Composable
fun MangaDetailTabBar(
    selectedTab: MangaDetailSectionTab,
    chapterCount: Int?,
    enabled: Boolean,
    onSelectTab: (MangaDetailSectionTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val tabs = MangaDetailSectionTab.entries
    PrimaryTabRow(
        selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        containerColor = Color.Transparent,
        contentColor = scheme.onSurface,
        indicator = {
            TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(
                    selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
                    matchContentSize = true,
                ),
                width = 44.dp,
                height = 3.dp,
                shape = CircleShape,
                color = scheme.primary,
            )
        },
        divider = {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.55f),
            )
        },
    ) {
        tabs.forEach { tab ->
            val selected = selectedTab == tab
            val label = when (tab) {
                MangaDetailSectionTab.CHAPTERS -> stringResource(ForkR.string.manga_detail_tab_chapters)
                MangaDetailSectionTab.COMMUNITY -> stringResource(ForkR.string.manga_detail_tab_community)
                MangaDetailSectionTab.SIMILAR -> stringResource(ForkR.string.manga_detail_tab_similar)
            }
            val badge = if (tab == MangaDetailSectionTab.CHAPTERS) {
                chapterCount?.takeIf { it > 0 }?.toString()
            } else {
                null
            }
            Tab(
                selected = selected,
                enabled = enabled,
                onClick = { onSelectTab(tab) },
                selectedContentColor = scheme.onSurface,
                unselectedContentColor = scheme.onSurfaceVariant,
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (badge != null) {
                            Surface(
                                shape = CircleShape,
                                color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
                                contentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

/**
 * Tonal pill toggle shown below the collapsed chapter preview (`Show all N chapters`)
 * or at the bottom of an expanded long chapter list (`Collapse chapters`).
 */
@Composable
fun MangaChaptersExpandToggle(
    isExpanded: Boolean,
    totalChapterCount: Int,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        FilledTonalButton(
            onClick = onToggle,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (isExpanded) {
                    stringResource(ForkR.string.manga_chapters_collapse)
                } else {
                    stringResource(ForkR.string.manga_chapters_show_all, totalChapterCount)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
