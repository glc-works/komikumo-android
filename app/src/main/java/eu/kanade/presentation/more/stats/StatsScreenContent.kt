package eu.kanade.presentation.more.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.stats.components.DiscoverForYouShortcutCard
import eu.kanade.presentation.more.stats.components.FormatBreakdownCard
import eu.kanade.presentation.more.stats.components.GenreBreakdownCard
import eu.kanade.presentation.more.stats.components.LibraryStatusDonutCard
import eu.kanade.presentation.more.stats.components.MostReadTitlesCard
import eu.kanade.presentation.more.stats.components.ReadingActivityChartCard
import eu.kanade.presentation.more.stats.components.ReadingDepthCard
import eu.kanade.presentation.more.stats.components.ScoreDistributionCard
import eu.kanade.presentation.more.stats.components.StatsItem
import eu.kanade.presentation.more.stats.components.StatsOverviewItem
import eu.kanade.presentation.more.stats.components.TastePersonaHeroCard
import eu.kanade.presentation.more.stats.components.TopAuthorsCard
import eu.kanade.presentation.more.stats.components.TopSourcesCard
import eu.kanade.presentation.more.stats.components.WeekdayRhythmCard
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.presentation.util.toDurationString
import mihon.feature.discovery.GenreAffinity
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.LocalLibrary
import mihon.icons.materialsymbols.rounded.Schedule
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.SectionCard
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale
import kotlin.time.DurationUnit
import kotlin.time.toDuration

@Composable
fun StatsScreenContent(
    state: StatsScreenState.Success,
    paddingValues: PaddingValues,
    onOpenForYou: (String?) -> Unit = {},
    onGenreClick: (GenreAffinity) -> Unit = {},
) {
    LazyColumn(
        contentPadding = paddingValues,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        item(key = "taste_hero") {
            TastePersonaHeroCard(
                insights = state.insights,
                activeProfileName = state.activeProfileName,
            )
        }
        item(key = "overview") {
            OverviewSection(state.overview)
        }
        if (state.insights.formatBreakdown.isNotEmpty()) {
            item(key = "format_breakdown") {
                FormatBreakdownCard(formats = state.insights.formatBreakdown)
            }
        }
        if (state.insights.topGenres.isNotEmpty() || state.overview.libraryMangaCount > 0) {
            item(key = "top_genres") {
                GenreBreakdownCard(
                    genres = state.insights.topGenres,
                    onGenreClick = onGenreClick,
                )
            }
        }
        if (state.insights.readingDepth.totalChapters > 0 || state.insights.readingDepth.readChapters > 0) {
            item(key = "reading_depth") {
                ReadingDepthCard(
                    depth = state.insights.readingDepth,
                    chaptersLast30Days = state.insights.activity.chaptersLast30Days,
                )
            }
        }
        item(key = "reading_activity") {
            ReadingActivityChartCard(activity = state.insights.activity)
        }
        if (state.insights.activity.weekdayBuckets.isNotEmpty()) {
            item(key = "weekday_rhythm") {
                WeekdayRhythmCard(
                    buckets = state.insights.activity.weekdayBuckets,
                    peakDayOfWeek = state.insights.activity.peakDayOfWeek,
                )
            }
        }
        if (state.insights.statusBreakdown.isNotEmpty()) {
            item(key = "library_breakdown") {
                LibraryStatusDonutCard(
                    slices = state.insights.statusBreakdown,
                    totalCount = state.overview.libraryMangaCount,
                )
            }
        }
        if (state.insights.mostReadTitles.isNotEmpty()) {
            item(key = "most_read_titles") {
                MostReadTitlesCard(titles = state.insights.mostReadTitles)
            }
        }
        item(key = "titles") {
            TitlesStats(state.titles)
        }
        item(key = "chapters") {
            ChapterStats(state.chapters)
        }
        if (state.insights.topAuthors.isNotEmpty()) {
            item(key = "top_authors") {
                TopAuthorsCard(authors = state.insights.topAuthors)
            }
        }
        if (state.insights.topSources.isNotEmpty()) {
            item(key = "top_sources") {
                TopSourcesCard(sources = state.insights.topSources)
            }
        }
        item(key = "trackers") {
            TrackerStats(state.trackers)
        }
        if (state.insights.scoreDistribution.isNotEmpty()) {
            item(key = "score_distribution") {
                ScoreDistributionCard(buckets = state.insights.scoreDistribution)
            }
        }
        item(key = "discover_for_you_cta") {
            DiscoverForYouShortcutCard(
                personaTags = state.insights.personaTags,
                isNsfwVault = state.isNsfwVault,
                onOpenForYou = { onOpenForYou(null) },
            )
        }
        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LazyItemScope.OverviewSection(
    data: StatsData.Overview,
) {
    val none = stringResource(MR.strings.none)
    val context = LocalContext.current
    val readDurationString = remember(data.totalReadDuration) {
        data.totalReadDuration
            .toDuration(DurationUnit.MILLISECONDS)
            .toDurationString(context, fallback = none)
    }
    SectionCard(MR.strings.label_overview_section) {
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
        ) {
            StatsOverviewItem(
                title = data.libraryMangaCount.toString(),
                subtitle = stringResource(MR.strings.in_library),
                icon = MaterialSymbols.Rounded.CollectionsBookmark,
            )
            StatsOverviewItem(
                title = readDurationString,
                subtitle = stringResource(MR.strings.label_read_duration),
                icon = MaterialSymbols.Rounded.Schedule,
            )
            StatsOverviewItem(
                title = data.completedMangaCount.toString(),
                subtitle = stringResource(MR.strings.label_completed_titles),
                icon = MaterialSymbols.Rounded.LocalLibrary,
            )
        }
    }
}

@Composable
private fun LazyItemScope.TitlesStats(
    data: StatsData.Titles,
) {
    SectionCard(MR.strings.label_titles_section) {
        Row {
            StatsItem(
                data.globalUpdateItemCount.toString(),
                stringResource(MR.strings.label_titles_in_global_update),
            )
            StatsItem(
                data.startedMangaCount.toString(),
                stringResource(MR.strings.label_started),
            )
            StatsItem(
                data.localMangaCount.toString(),
                stringResource(MR.strings.label_local),
            )
        }
    }
}

@Composable
private fun LazyItemScope.ChapterStats(
    data: StatsData.Chapters,
) {
    SectionCard(MR.strings.chapters) {
        Row {
            StatsItem(
                data.totalChapterCount.toString(),
                stringResource(MR.strings.label_total_chapters),
            )
            StatsItem(
                data.readChapterCount.toString(),
                stringResource(MR.strings.label_read_chapters),
            )
            StatsItem(
                data.downloadCount.toString(),
                stringResource(MR.strings.label_downloaded),
            )
        }
    }
}

@Composable
private fun LazyItemScope.TrackerStats(
    data: StatsData.Trackers,
) {
    val notApplicable = stringResource(MR.strings.not_applicable)
    val meanScoreStr = remember(data.trackedTitleCount, data.meanScore) {
        if (data.trackedTitleCount > 0 && !data.meanScore.isNaN()) {
            // All other numbers are localized in English
            "%.2f ★".format(Locale.ENGLISH, data.meanScore)
        } else {
            notApplicable
        }
    }
    SectionCard(MR.strings.label_tracker_section) {
        Row {
            StatsItem(
                data.trackedTitleCount.toString(),
                stringResource(MR.strings.label_tracked_titles),
            )
            StatsItem(
                meanScoreStr,
                stringResource(MR.strings.label_mean_score),
            )
            StatsItem(
                data.trackerCount.toString(),
                stringResource(MR.strings.label_used),
            )
        }
    }
}
