package mihon.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import mihon.feature.common.MsyncDesignTokens
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Explore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource
import mihon.i18n.fork.R as ForkR

data class MissingSourceGroup(
    val sourceId: Long,
    val sourceName: String,
    val mangaIds: List<Long>,
    val sampleTitles: List<String>,
)

data class MissingSourcesReport(
    val groups: List<MissingSourceGroup>,
    val totalMissingManga: Int,
) {
    val allMissingMangaIds: List<Long>
        get() = groups.flatMap { it.mangaIds }.distinct()

    val fingerprint: String
        get() = groups.joinToString("|") { "${it.sourceId}:${it.mangaIds.size}" }
}

/**
 * Pure analyzer that groups library titles whose source is not currently installed on this device.
 */
fun analyzeMissingLibrarySources(
    libraryManga: Collection<Manga>,
    isSourceInstalled: (Long) -> Boolean,
    resolveSourceName: (Long) -> String,
): MissingSourcesReport {
    val grouped = LinkedHashMap<Long, MutableList<Manga>>()
    val seenMangaIds = HashSet<Long>()
    for (manga in libraryManga) {
        if (!seenMangaIds.add(manga.id)) continue
        if (manga.source == LocalSource.ID || manga.source == mihon.feature.social.MsyncCatalogSource.ID) continue
        if (isSourceInstalled(manga.source)) continue
        grouped.getOrPut(manga.source) { mutableListOf() }.add(manga)
    }

    val groups = grouped.entries
        .map { (sourceId, mangas) ->
            val resolvedName = resolveSourceName(sourceId).trim().ifEmpty { "Source #$sourceId" }
            MissingSourceGroup(
                sourceId = sourceId,
                sourceName = resolvedName,
                mangaIds = mangas.map { it.id },
                sampleTitles = mangas.take(3).map { it.title },
            )
        }
        .sortedWith(compareByDescending<MissingSourceGroup> { it.mangaIds.size }.thenBy { it.sourceName })

    return MissingSourcesReport(
        groups = groups,
        totalMissingManga = groups.sumOf { it.mangaIds.size },
    )
}

@Composable
fun SourceAssistantBanner(
    report: MissingSourcesReport,
    canInstallExtensions: Boolean,
    onOpenAssistant: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    untrustedExtensionCount: Int = 0,
) {
    if (report.totalMissingManga <= 0) return

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MsyncDesignTokens.CardShape,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        tonalElevation = MsyncDesignTokens.CardTonalElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Explore,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(
                        ForkR.string.source_assistant_banner_title,
                        report.totalMissingManga,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        canInstallExtensions && untrustedExtensionCount > 0 -> stringResource(
                            ForkR.string.source_assistant_banner_subtitle_trust,
                            untrustedExtensionCount,
                        )
                        canInstallExtensions -> stringResource(
                            ForkR.string.source_assistant_banner_subtitle_install,
                            report.groups.size,
                        )
                        else -> stringResource(
                            ForkR.string.source_assistant_banner_subtitle,
                            report.groups.size,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.86f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalButton(onClick = onOpenAssistant) {
                Text(text = stringResource(ForkR.string.source_assistant_open_action))
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
fun SourceAssistantSheet(
    report: MissingSourcesReport,
    onDismiss: () -> Unit,
    onOpenRepos: () -> Unit,
    onMigrateMangaIds: (List<Long>) -> Unit,
    onInstallMissing: (() -> Unit)? = null,
    untrustedExtensionNames: List<String> = emptyList(),
    onTrustUntrustedExtensions: (() -> Unit)? = null,
) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(ForkR.string.source_assistant_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    if (onInstallMissing != null) {
                        ForkR.string.source_assistant_sheet_subtitle_install
                    } else {
                        ForkR.string.source_assistant_sheet_subtitle
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                report.groups.forEach { group ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MsyncDesignTokens.CardShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = group.sourceName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(
                                        ForkR.string.source_assistant_group_meta,
                                        group.mangaIds.size,
                                        group.sourceId,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (group.sampleTitles.isNotEmpty()) {
                                    Text(
                                        text = group.sampleTitles.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    onDismiss()
                                    onMigrateMangaIds(group.mangaIds)
                                },
                            ) {
                                Text(text = stringResource(ForkR.string.source_assistant_migrate_group_action))
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            if (untrustedExtensionNames.isNotEmpty() && onTrustUntrustedExtensions != null) {
                val preview = untrustedExtensionNames.take(4).joinToString(", ") +
                    if (untrustedExtensionNames.size > 4) " +${untrustedExtensionNames.size - 4}" else ""
                Text(
                    text = stringResource(ForkR.string.source_assistant_untrusted_notice, preview),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        onDismiss()
                        onTrustUntrustedExtensions()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(
                            ForkR.string.source_assistant_trust_action,
                            untrustedExtensionNames.size,
                        ),
                    )
                }
            }

            if (onInstallMissing != null) {
                if (untrustedExtensionNames.isNotEmpty() && onTrustUntrustedExtensions != null) {
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onInstallMissing()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(ForkR.string.install_missing_action))
                    }
                } else {
                    Button(
                        onClick = {
                            onDismiss()
                            onInstallMissing()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(ForkR.string.install_missing_action))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenRepos()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(ForkR.string.source_assistant_add_repo_action),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MigrateAllButton(
                    count = report.totalMissingManga,
                    isMainAction = onInstallMissing == null,
                    onClick = {
                        onDismiss()
                        onMigrateMangaIds(report.allMissingMangaIds)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun MigrateAllButton(
    count: Int,
    isMainAction: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label: @Composable RowScope.() -> Unit = {
        Text(
            text = stringResource(ForkR.string.source_assistant_migrate_all_action, count),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (isMainAction) {
        Button(onClick = onClick, modifier = modifier, content = label)
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, content = label)
    }
}
