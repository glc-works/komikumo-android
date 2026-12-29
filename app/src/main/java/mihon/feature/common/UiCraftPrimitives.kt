package mihon.feature.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.glcworks.glui.compose.GluiReducedMotionPolicy
import id.glcworks.glui.compose.GluiShimmerBox
import id.glcworks.glui.compose.rememberGluiReducedMotion
import id.glcworks.glui.compose.rememberGluiShimmerBrush
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Explore

object ReducedMotionPolicy {
    fun isReducedMotion(animatorDurationScale: Float): Boolean =
        GluiReducedMotionPolicy.isReducedMotion(animatorDurationScale)
}

@Composable
fun rememberReducedMotion(): Boolean = rememberGluiReducedMotion()

@Composable
fun rememberShimmerBrush(
    reducedMotion: Boolean = rememberReducedMotion(),
): Brush = rememberGluiShimmerBrush(reducedMotion = reducedMotion)

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    brush: Brush = rememberShimmerBrush(),
) {
    GluiShimmerBox(
        modifier = modifier,
        shape = shape,
        brush = brush,
    )
}

@Composable
fun ContextualEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberMihonHaptics()
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(18.dp))
            FilledTonalButton(
                onClick = {
                    haptics(MihonHapticKind.ACTION_CONFIRM)
                    onAction()
                },
            ) {
                if (actionIcon != null) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(text = actionLabel)
            }
        }
    }
}

@Composable
fun BrowseSourceGridSkeleton(
    columns: GridCells,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyVerticalGrid(
        columns = columns,
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        userScrollEnabled = false,
        modifier = modifier.fillMaxSize(),
    ) {
        items(12) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f),
                    shape = MaterialTheme.shapes.extraSmall,
                    brush = brush,
                )
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .height(12.dp),
                    shape = RoundedCornerShape(4.dp),
                    brush = brush,
                )
            }
        }
    }
}

@Composable
fun GlobalSearchRowSkeleton(
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        userScrollEnabled = false,
        modifier = modifier.fillMaxWidth(),
    ) {
        items(4) {
            Column(
                modifier = Modifier.width(96.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f / 3f),
                    shape = MaterialTheme.shapes.extraSmall,
                    brush = brush,
                )
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.82f)
                        .height(11.dp),
                    shape = RoundedCornerShape(4.dp),
                    brush = brush,
                )
            }
        }
    }
}

@Composable
fun ForYouFeedSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyColumn(
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        userScrollEnabled = false,
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "sk_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .height(20.dp),
                    brush = brush,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(3) { idx ->
                        ShimmerBox(
                            modifier = Modifier
                                .width((76 + idx * 14).dp)
                                .height(32.dp),
                            shape = RoundedCornerShape(16.dp),
                            brush = brush,
                        )
                    }
                }
            }
        }
        items(2) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ShimmerBox(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth(0.45f)
                        .height(16.dp),
                    brush = brush,
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    userScrollEnabled = false,
                ) {
                    items(4) {
                        Column(
                            modifier = Modifier.width(126.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(2f / 3f),
                                shape = RoundedCornerShape(12.dp),
                                brush = brush,
                            )
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.88f)
                                    .height(12.dp),
                                shape = RoundedCornerShape(4.dp),
                                brush = brush,
                            )
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.55f)
                                    .height(10.dp),
                                shape = RoundedCornerShape(4.dp),
                                brush = brush,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StatsOverviewSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        userScrollEnabled = false,
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "stats_sk_hero") {
            ShimmerBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
                shape = MsyncDesignTokens.HeroCardShape,
                brush = brush,
            )
        }
        item(key = "stats_sk_grid") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(2) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ShimmerBox(
                            modifier = Modifier
                                .weight(1f)
                                .height(84.dp),
                            shape = MsyncDesignTokens.CardShape,
                            brush = brush,
                        )
                        ShimmerBox(
                            modifier = Modifier
                                .weight(1f)
                                .height(84.dp),
                            shape = MsyncDesignTokens.CardShape,
                            brush = brush,
                        )
                    }
                }
            }
        }
        item(key = "stats_sk_bars") {
            MsyncCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(0.4f)
                            .height(16.dp),
                        brush = brush,
                    )
                    listOf(0.92f, 0.74f, 0.58f, 0.42f).forEach { fraction ->
                        ShimmerBox(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(18.dp),
                            shape = MsyncDesignTokens.PillShape,
                            brush = brush,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ListRowSkeleton(
    contentPadding: PaddingValues,
    rowCount: Int = 8,
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyColumn(
        contentPadding = PaddingValues(
            start = MsyncDesignTokens.ScreenHorizontalPadding,
            end = MsyncDesignTokens.ScreenHorizontalPadding,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        userScrollEnabled = false,
        modifier = modifier.fillMaxSize(),
    ) {
        items(rowCount) { idx ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .width(44.dp)
                        .aspectRatio(2f / 3f),
                    shape = MsyncDesignTokens.ThumbShape,
                    brush = brush,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(if (idx % 2 == 0) 0.72f else 0.58f)
                            .height(14.dp),
                        shape = RoundedCornerShape(4.dp),
                        brush = brush,
                    )
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(if (idx % 2 == 0) 0.44f else 0.52f)
                            .height(11.dp),
                        shape = RoundedCornerShape(4.dp),
                        brush = brush,
                    )
                }
            }
        }
    }
}

@Composable
fun DuplicateGroupListSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val brush = rememberShimmerBrush()
    LazyColumn(
        contentPadding = PaddingValues(
            start = MsyncDesignTokens.ScreenHorizontalPadding,
            end = MsyncDesignTokens.ScreenHorizontalPadding,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(MsyncDesignTokens.CardSpacing),
        userScrollEnabled = false,
        modifier = modifier.fillMaxSize(),
    ) {
        items(3) {
            MsyncCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(MsyncDesignTokens.CardContentPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth(0.6f)
                            .height(16.dp),
                        brush = brush,
                    )
                    repeat(2) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ShimmerBox(
                                modifier = Modifier
                                    .width(44.dp)
                                    .aspectRatio(2f / 3f),
                                shape = MaterialTheme.shapes.extraSmall,
                                brush = brush,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ShimmerBox(
                                    modifier = Modifier
                                        .fillMaxWidth(0.75f)
                                        .height(13.dp),
                                    brush = brush,
                                )
                                ShimmerBox(
                                    modifier = Modifier
                                        .fillMaxWidth(0.5f)
                                        .height(11.dp),
                                    brush = brush,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyLibraryQuickStart(
    onAddSourceRepo: () -> Unit,
    onOpenBrowse: () -> Unit,
    onOpenGuide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberMihonHaptics()
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Explore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = androidx.compose.ui.res.stringResource(
                mihon.i18n.fork.R.string.empty_library_quickstart_title,
            ),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = androidx.compose.ui.res.stringResource(
                mihon.i18n.fork.R.string.empty_library_quickstart_subtitle,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        mihon.i18n.fork.R.string.empty_library_step_1,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        mihon.i18n.fork.R.string.empty_library_step_2,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        mihon.i18n.fork.R.string.empty_library_step_3,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Spacer(modifier = Modifier.height(18.dp))
        Button(
            onClick = {
                haptics(MihonHapticKind.ACTION_CONFIRM)
                onAddSourceRepo()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = androidx.compose.ui.res.stringResource(
                    mihon.i18n.fork.R.string.empty_library_add_repo_cta,
                ),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        FilledTonalButton(
            onClick = {
                haptics(MihonHapticKind.ACTION_CONFIRM)
                onOpenBrowse()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = androidx.compose.ui.res.stringResource(
                    mihon.i18n.fork.R.string.empty_library_open_browse_cta,
                ),
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        TextButton(onClick = onOpenGuide) {
            Text(
                text = tachiyomi.presentation.core.i18n.stringResource(
                    tachiyomi.i18n.MR.strings.getting_started_guide,
                ),
            )
        }
    }
}
