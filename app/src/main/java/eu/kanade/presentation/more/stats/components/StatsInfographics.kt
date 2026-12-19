package eu.kanade.presentation.more.stats.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.feature.discovery.AuthorSlice
import mihon.feature.discovery.ContentFormatKind
import mihon.feature.discovery.FormatSlice
import mihon.feature.discovery.GenreAffinity
import mihon.feature.discovery.LibraryStatusKind
import mihon.feature.discovery.ReadingActivityStats
import mihon.feature.discovery.ReadingDepthStats
import mihon.feature.discovery.ReadingInsights
import mihon.feature.discovery.ScoreBucket
import mihon.feature.discovery.SourceSlice
import mihon.feature.discovery.StatusSlice
import mihon.feature.discovery.TopReadTitle
import mihon.feature.discovery.WeekdayBucket
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.KeyboardArrowDown
import mihon.icons.materialsymbols.rounded.KeyboardArrowUp
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.QueryStats
import mihon.icons.materialsymbols.rounded.Security
import tachiyomi.presentation.core.components.material.padding
import java.util.Locale
import kotlin.math.roundToInt
import mihon.i18n.fork.R as ForkR

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TastePersonaHeroCard(
    insights: ReadingInsights,
    activeProfileName: String?,
    modifier: Modifier = Modifier,
) {
    mihon.feature.common.MsyncHeroCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium),
        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.QueryStats,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(ForkR.string.stats_taste_card_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                if (!activeProfileName.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Person,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(ForkR.string.stats_profile_badge, activeProfileName),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (insights.personaTags.isNotEmpty()) {
                Text(
                    text = insights.personaTags.joinToString(" · "),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(ForkR.string.stats_taste_genre_count, insights.totalUniqueGenres),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = stringResource(ForkR.string.stats_taste_persona_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricPill(
                    label = stringResource(ForkR.string.stats_streak_current, insights.activity.currentStreakDays),
                    highlighted = insights.activity.currentStreakDays > 0,
                )
                MetricPill(
                    label = stringResource(ForkR.string.stats_active_days_30, insights.activity.activeDaysLast30),
                )
                insights.activity.peakHourOfDay?.let { hour ->
                    MetricPill(
                        label = stringResource(ForkR.string.stats_peak_hour, hour),
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPill(
    label: String,
    highlighted: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
        },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
fun FormatBreakdownCard(
    formats: List<FormatSlice>,
    modifier: Modifier = Modifier,
) {
    if (formats.isEmpty()) return

    val formatColors = mapOf(
        ContentFormatKind.MANGA to MaterialTheme.colorScheme.primary,
        ContentFormatKind.MANHWA to MaterialTheme.colorScheme.secondary,
        ContentFormatKind.MANHUA to MaterialTheme.colorScheme.tertiary,
        ContentFormatKind.WEBTOON to MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
        ContentFormatKind.COMICS to MaterialTheme.colorScheme.secondary.copy(alpha = 0.72f),
        ContentFormatKind.ONESHOT to MaterialTheme.colorScheme.tertiary.copy(alpha = 0.72f),
        ContentFormatKind.NOVEL to MaterialTheme.colorScheme.inversePrimary,
        ContentFormatKind.OTHER to MaterialTheme.colorScheme.outline,
    )

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_format_breakdown_title),
        subtitle = stringResource(ForkR.string.stats_format_breakdown_subtitle),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(RoundedCornerShape(50)),
            ) {
                val gapPx = if (formats.size > 1) 2.dp.toPx() else 0f
                val totalGap = gapPx * (formats.size - 1).coerceAtLeast(0)
                val usableWidth = (size.width - totalGap).coerceAtLeast(0f)
                var x = 0f
                formats.forEach { slice ->
                    val w = (usableWidth * slice.shareFraction).coerceAtLeast(4.dp.toPx())
                    drawRect(
                        color = formatColors[slice.kind] ?: Color.Gray,
                        topLeft = Offset(x, 0f),
                        size = Size(w.coerceAtMost(size.width - x), size.height),
                    )
                    x += w + gapPx
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                formats.forEach { slice ->
                    val label = formatLabel(slice.kind)
                    val color = formatColors[slice.kind] ?: Color.Gray
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(color),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${(slice.shareFraction * 100f).roundToInt()}% · " +
                                stringResource(ForkR.string.stats_genre_meta, slice.titleCount, slice.readChapters),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun formatLabel(kind: ContentFormatKind): String = when (kind) {
    ContentFormatKind.MANGA -> stringResource(ForkR.string.stats_format_manga)
    ContentFormatKind.MANHWA -> stringResource(ForkR.string.stats_format_manhwa)
    ContentFormatKind.MANHUA -> stringResource(ForkR.string.stats_format_manhua)
    ContentFormatKind.WEBTOON -> stringResource(ForkR.string.stats_format_webtoon)
    ContentFormatKind.COMICS -> stringResource(ForkR.string.stats_format_comics)
    ContentFormatKind.ONESHOT -> stringResource(ForkR.string.stats_format_oneshot)
    ContentFormatKind.NOVEL -> stringResource(ForkR.string.stats_format_novel)
    ContentFormatKind.OTHER -> stringResource(ForkR.string.stats_format_other)
}

@Composable
fun GenreBreakdownCard(
    genres: List<GenreAffinity>,
    onGenreClick: (GenreAffinity) -> Unit,
    modifier: Modifier = Modifier,
) {
    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_top_genres_title),
        subtitle = stringResource(ForkR.string.stats_top_genres_subtitle),
        modifier = modifier,
    ) {
        if (genres.isEmpty()) {
            Text(
                text = stringResource(ForkR.string.stats_top_genres_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@InfographicSectionCard
        }

        var expanded by rememberSaveable { mutableStateOf(false) }
        val visibleGenres = if (expanded) genres else genres.take(6)
        val maxWeight = genres.first().weight.coerceAtLeast(1e-9)

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            visibleGenres.forEachIndexed { index, genre ->
                val barFraction = (genre.weight / maxWeight).toFloat().coerceIn(0.06f, 1f)
                val barColor = when (index) {
                    0 -> MaterialTheme.colorScheme.primary
                    1 -> MaterialTheme.colorScheme.secondary
                    2 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onGenreClick(genre) }
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "#${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = genre.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${(genre.shareFraction * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    HorizontalProgressTrack(
                        fraction = barFraction,
                        barColor = barColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )

                    Text(
                        text = stringResource(
                            ForkR.string.stats_genre_meta,
                            genre.titleCount,
                            genre.readChapters,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (genres.size > 6) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        text = if (expanded) {
                            stringResource(ForkR.string.stats_show_fewer_genres)
                        } else {
                            stringResource(ForkR.string.stats_show_more_genres, genres.size)
                        },
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) {
                            MaterialSymbols.Rounded.KeyboardArrowUp
                        } else {
                            MaterialSymbols.Rounded.KeyboardArrowDown
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadingDepthCard(
    depth: ReadingDepthStats,
    chaptersLast30Days: Int,
    modifier: Modifier = Modifier,
) {
    if (depth.totalChapters <= 0 && depth.readChapters <= 0) return

    val completionPct = (depth.completionFraction * 100f).roundToInt()

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_depth_title),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(ForkR.string.stats_depth_completion_rate),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "$completionPct% (${depth.readChapters} / ${depth.totalChapters})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalProgressTrack(
                    fraction = depth.completionFraction.coerceIn(0f, 1f),
                    barColor = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DepthStatTile(
                    value = depth.unreadChapters.toString(),
                    label = stringResource(ForkR.string.stats_depth_unread_backlog),
                    modifier = Modifier.weight(1f),
                )
                DepthStatTile(
                    value = String.format(Locale.ENGLISH, "%.1f", depth.avgChaptersPerStartedTitle),
                    label = stringResource(ForkR.string.stats_depth_avg_per_title),
                    modifier = Modifier.weight(1f),
                )
                depth.avgMinutesPerChapter?.let { avgMin ->
                    DepthStatTile(
                        value = String.format(Locale.ENGLISH, "%.1fm", avgMin),
                        label = stringResource(ForkR.string.stats_depth_avg_pace),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (chaptersLast30Days > 0) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricPill(
                        label = stringResource(ForkR.string.stats_depth_chapters_30d, chaptersLast30Days),
                    )
                }
            }
        }
    }
}

@Composable
private fun DepthStatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadingActivityChartCard(
    activity: ReadingActivityStats,
    modifier: Modifier = Modifier,
) {
    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_activity_title),
        modifier = modifier,
    ) {
        val buckets = activity.dailyBuckets
        val maxChapters = buckets.maxOfOrNull { it.chaptersRead } ?: 0

        if (buckets.isEmpty() || (maxChapters == 0 && activity.longestStreakDays == 0)) {
            Text(
                text = stringResource(ForkR.string.stats_activity_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@InfographicSectionCard
        }

        val primaryColor = MaterialTheme.colorScheme.primary
        val activeBarColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
        val idleBarColor = MaterialTheme.colorScheme.surfaceContainerHighest
        val baselineColor = MaterialTheme.colorScheme.outlineVariant

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp),
            ) {
                val count = buckets.size
                val gap = 6.dp.toPx()
                val totalGap = gap * (count - 1).coerceAtLeast(0)
                val barWidth = ((size.width - totalGap) / count.coerceAtLeast(1)).coerceAtLeast(4f)
                val usableHeight = size.height - 6.dp.toPx()
                val denom = maxChapters.coerceAtLeast(1).toFloat()

                drawLine(
                    color = baselineColor,
                    start = Offset(0f, usableHeight),
                    end = Offset(size.width, usableHeight),
                    strokeWidth = 1.dp.toPx(),
                )

                buckets.forEachIndexed { index, bucket ->
                    val left = index * (barWidth + gap)
                    val isToday = index == count - 1
                    val barHeight = if (bucket.chaptersRead > 0) {
                        ((bucket.chaptersRead / denom) * (usableHeight - 8.dp.toPx()))
                            .coerceAtLeast(8.dp.toPx())
                    } else {
                        4.dp.toPx()
                    }
                    val color = when {
                        bucket.chaptersRead == 0 -> idleBarColor
                        isToday -> primaryColor
                        else -> activeBarColor
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, usableHeight - barHeight),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = buckets.first().dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = buckets[buckets.size / 2].dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = buckets.last().dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricPill(
                    label = stringResource(ForkR.string.stats_activity_chapters_14d, activity.chaptersLast14Days),
                )
                MetricPill(
                    label = stringResource(ForkR.string.stats_streak_longest, activity.longestStreakDays),
                )
                if (activity.avgChaptersPerActiveDay > 0.0) {
                    MetricPill(
                        label = stringResource(
                            ForkR.string.stats_activity_avg_per_day,
                            activity.avgChaptersPerActiveDay,
                        ),
                    )
                }
                activity.peakDayOfWeek?.let { dow ->
                    MetricPill(
                        label = stringResource(ForkR.string.stats_weekday_peak, weekdayShortLabel(dow)),
                    )
                }
            }
        }
    }
}

@Composable
fun WeekdayRhythmCard(
    buckets: List<WeekdayBucket>,
    peakDayOfWeek: Int?,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return

    val peakColor = MaterialTheme.colorScheme.primary
    val activeColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.75f)
    val idleColor = MaterialTheme.colorScheme.surfaceContainerHighest

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_weekday_rhythm_title),
        subtitle = peakDayOfWeek?.let {
            stringResource(ForkR.string.stats_weekday_peak, weekdayShortLabel(it))
        },
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(78.dp),
            ) {
                val count = buckets.size
                val gap = 10.dp.toPx()
                val totalGap = gap * (count - 1).coerceAtLeast(0)
                val barWidth = ((size.width - totalGap) / count.coerceAtLeast(1)).coerceAtLeast(8f)

                buckets.forEachIndexed { index, bucket ->
                    val left = index * (barWidth + gap)
                    val barHeight = if (bucket.chaptersRead > 0) {
                        (bucket.shareFraction * (size.height - 6.dp.toPx())).coerceAtLeast(8.dp.toPx())
                    } else {
                        4.dp.toPx()
                    }
                    val color = when {
                        bucket.chaptersRead == 0 -> idleColor
                        bucket.dayOfWeek == peakDayOfWeek -> peakColor
                        else -> activeColor
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, size.height - barHeight),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                buckets.forEach { bucket ->
                    val isPeak = bucket.dayOfWeek == peakDayOfWeek && bucket.chaptersRead > 0
                    Text(
                        text = weekdayShortLabel(bucket.dayOfWeek),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Normal,
                        color = if (isPeak) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun weekdayShortLabel(dayOfWeek: Int): String = when (dayOfWeek) {
    1 -> stringResource(ForkR.string.stats_weekday_mon)
    2 -> stringResource(ForkR.string.stats_weekday_tue)
    3 -> stringResource(ForkR.string.stats_weekday_wed)
    4 -> stringResource(ForkR.string.stats_weekday_thu)
    5 -> stringResource(ForkR.string.stats_weekday_fri)
    6 -> stringResource(ForkR.string.stats_weekday_sat)
    else -> stringResource(ForkR.string.stats_weekday_sun)
}

@Composable
fun LibraryStatusDonutCard(
    slices: List<StatusSlice>,
    totalCount: Int,
    modifier: Modifier = Modifier,
) {
    if (slices.isEmpty() || totalCount <= 0) return

    val colorMap = mapOf(
        LibraryStatusKind.READING to MaterialTheme.colorScheme.primary,
        LibraryStatusKind.CAUGHT_UP to MaterialTheme.colorScheme.tertiary,
        LibraryStatusKind.COMPLETED to MaterialTheme.colorScheme.secondary,
        LibraryStatusKind.UNREAD to MaterialTheme.colorScheme.outline,
    )

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_library_breakdown_title),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Box(
                modifier = Modifier.size(116.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(116.dp)) {
                    val strokePx = 16.dp.toPx()
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    val gapDegrees = if (slices.size > 1) 3f else 0f
                    var startAngle = -90f
                    slices.forEach { slice ->
                        val rawSweep = slice.shareFraction * 360f
                        val sweep = (rawSweep - gapDegrees).coerceAtLeast(1f)
                        drawArc(
                            color = colorMap[slice.kind] ?: Color.Gray,
                            startAngle = startAngle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Butt),
                        )
                        startAngle += rawSweep
                    }
                }
                Text(
                    text = totalCount.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                slices.forEach { slice ->
                    val label = when (slice.kind) {
                        LibraryStatusKind.READING -> stringResource(ForkR.string.stats_status_reading)
                        LibraryStatusKind.CAUGHT_UP -> stringResource(ForkR.string.stats_status_caught_up)
                        LibraryStatusKind.COMPLETED -> stringResource(ForkR.string.stats_status_completed)
                        LibraryStatusKind.UNREAD -> stringResource(ForkR.string.stats_status_unread)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(colorMap[slice.kind] ?: Color.Gray),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = "${slice.count} (${(slice.shareFraction * 100f).roundToInt()}%)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MostReadTitlesCard(
    titles: List<TopReadTitle>,
    modifier: Modifier = Modifier,
) {
    if (titles.isEmpty()) return

    val maxRead = titles.first().readChapters.coerceAtLeast(1)

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_most_read_title),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            titles.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "#${index + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                ForkR.string.stats_most_read_progress,
                                item.readChapters,
                                item.totalChapters,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalProgressTrack(
                        fraction = (item.readChapters.toFloat() / maxRead.toFloat()).coerceIn(0.06f, 1f),
                        barColor = MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }
        }
    }
}

@Composable
fun TopAuthorsCard(
    authors: List<AuthorSlice>,
    modifier: Modifier = Modifier,
) {
    if (authors.isEmpty()) return

    val maxCount = authors.first().titleCount.coerceAtLeast(1)

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_top_authors_title),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            authors.forEach { author ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = author.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                ForkR.string.stats_genre_meta,
                                author.titleCount,
                                author.readChapters,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalProgressTrack(
                        fraction = (author.titleCount.toFloat() / maxCount.toFloat()).coerceIn(0.06f, 1f),
                        barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.78f),
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }
        }
    }
}

@Composable
fun TopSourcesCard(
    sources: List<SourceSlice>,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return

    val maxCount = sources.first().titleCount.coerceAtLeast(1)

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_top_sources_title),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            sources.forEach { source ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = source.sourceName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                ForkR.string.stats_genre_meta,
                                source.titleCount,
                                source.readChapters,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalProgressTrack(
                        fraction = (source.titleCount.toFloat() / maxCount.toFloat()).coerceIn(0.06f, 1f),
                        barColor = MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
            }
        }
    }
}

@Composable
fun ScoreDistributionCard(
    buckets: List<ScoreBucket>,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return

    val barColor = MaterialTheme.colorScheme.tertiary
    val idleColor = MaterialTheme.colorScheme.surfaceContainerHighest

    InfographicSectionCard(
        title = stringResource(ForkR.string.stats_score_distribution_title),
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
            ) {
                val count = buckets.size
                val gap = 6.dp.toPx()
                val totalGap = gap * (count - 1).coerceAtLeast(0)
                val barWidth = ((size.width - totalGap) / count.coerceAtLeast(1)).coerceAtLeast(4f)

                buckets.forEachIndexed { index, bucket ->
                    val left = index * (barWidth + gap)
                    val barHeight = if (bucket.count > 0) {
                        (bucket.shareFraction * (size.height - 6.dp.toPx())).coerceAtLeast(8.dp.toPx())
                    } else {
                        3.dp.toPx()
                    }
                    drawRoundRect(
                        color = if (bucket.count > 0) barColor else idleColor,
                        topLeft = Offset(left, size.height - barHeight),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                buckets.forEach { bucket ->
                    Text(
                        text = bucket.score.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (bucket.count > 0) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun DiscoverForYouShortcutCard(
    personaTags: List<String>,
    isNsfwVault: Boolean,
    onOpenForYou: () -> Unit,
    modifier: Modifier = Modifier,
) {
    mihon.feature.common.MsyncCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium),
        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (isNsfwVault) {
                        MaterialSymbols.Rounded.Security
                    } else {
                        MaterialSymbols.Rounded.Explore
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(ForkR.string.stats_for_you_cta_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (isNsfwVault) {
                Text(
                    text = stringResource(ForkR.string.stats_for_you_vault_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = if (personaTags.isNotEmpty()) {
                        stringResource(
                            ForkR.string.stats_for_you_cta_body,
                            personaTags.joinToString(", "),
                        )
                    } else {
                        stringResource(ForkR.string.stats_for_you_cta_body_generic)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onOpenForYou,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(ForkR.string.stats_for_you_cta_action))
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = MaterialSymbols.AutoMirroredRounded.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InfographicSectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    mihon.feature.common.MsyncCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun HorizontalProgressTrack(
    fraction: Float,
    barColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp),
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            size = size,
            cornerRadius = radius,
        )
        drawRoundRect(
            color = barColor,
            size = Size(size.width * fraction.coerceIn(0f, 1f), size.height),
            cornerRadius = radius,
        )
    }
}
