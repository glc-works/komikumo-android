package mihon.feature.extension

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.util.rememberRequestPackageInstallsPermissionState
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.util.system.launchRequestPackageInstallsPermission
import mihon.feature.common.MsyncDesignTokens
import mihon.feature.extension.InstallMissingExtensionsViewModel.Item
import mihon.feature.extension.InstallMissingExtensionsViewModel.Report
import mihon.feature.extension.InstallMissingExtensionsViewModel.State
import mihon.icons.materialsymbols.rounded.Close
import tachiyomi.i18n.MR
import mihon.i18n.fork.R as ForkR
import tachiyomi.presentation.core.i18n.stringResource as mokoStringResource

@Composable
fun InstallMissingExtensionsBanner(
    count: Int,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MsyncDesignTokens.CardShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = MsyncDesignTokens.CardTonalElevation,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(ForkR.string.install_missing_banner_title, count),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (onDismiss != null) {
                    androidx.compose.material3.IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp),
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = mihon.icons.materialsymbols.MaterialSymbols.Rounded.Close,
                            contentDescription = stringResource(ForkR.string.dead_source_alert_clear_action),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Text(
                text = stringResource(ForkR.string.install_missing_banner_subtitle),
                style = MaterialTheme.typography.bodySmall,
            )
            FilledTonalButton(
                onClick = onInstall,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(text = stringResource(ForkR.string.install_missing_action))
            }
        }
    }
}

@Composable
fun InstallMissingExtensionsSheet(viewModel: InstallMissingExtensionsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state == State.Closed) return

    val isRunning = state is State.Checking || state is State.Installing
    AdaptiveSheet(
        onDismissRequest = viewModel::close,
        enableImplicitDismiss = !isRunning,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(ForkR.string.install_missing_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            when (val current = state) {
                State.Closed -> Unit
                State.NeedsPermission -> PermissionContent(
                    onGranted = viewModel::start,
                    onClose = viewModel::close,
                )
                State.Checking -> {
                    Text(text = stringResource(ForkR.string.install_missing_checking))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    StopButton(onClick = viewModel::stop, modifier = Modifier.fillMaxWidth())
                }
                is State.Installing -> {
                    val finished = current.report.items.count { it.step.isCompleted() }
                    val total = current.report.items.size
                    Text(text = stringResource(ForkR.string.install_missing_progress, finished, total))
                    LinearProgressIndicator(
                        progress = { if (total == 0) 1f else finished.toFloat() / total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ReportList(report = current.report, modifier = Modifier.weight(1f, fill = false))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StopButton(onClick = viewModel::stop, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = viewModel::skipCurrent, modifier = Modifier.weight(1f)) {
                            Text(text = stringResource(ForkR.string.install_missing_skip_action))
                        }
                    }
                }
                is State.Done -> {
                    val installed = current.report.items.count { it.step == InstallStep.Installed }
                    val total = current.report.items.size
                    Text(
                        text = when {
                            current.report.isEmpty -> stringResource(ForkR.string.install_missing_nothing)
                            total == 0 -> stringResource(ForkR.string.install_missing_none_installable)
                            else -> stringResource(ForkR.string.install_missing_summary, installed, total)
                        },
                    )
                    ReportList(report = current.report, modifier = Modifier.weight(1f, fill = false))
                    ResultButtons(
                        canRetry = installed < total || current.report.unreadableStores.isNotEmpty(),
                        onRetry = viewModel::start,
                        onClose = viewModel::close,
                    )
                }
                State.Failed -> {
                    Text(text = stringResource(ForkR.string.install_missing_failed))
                    ResultButtons(canRetry = true, onRetry = viewModel::start, onClose = viewModel::close)
                }
            }
        }
    }
}

@Composable
private fun PermissionContent(
    onGranted: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val granted = rememberRequestPackageInstallsPermissionState()
    LaunchedEffect(granted) {
        if (granted) onGranted()
    }

    Text(text = stringResource(ForkR.string.install_missing_permission))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) {
            Text(text = mokoStringResource(MR.strings.action_cancel))
        }
        Button(onClick = context::launchRequestPackageInstallsPermission, modifier = Modifier.weight(1f)) {
            Text(text = stringResource(ForkR.string.install_missing_permission_action))
        }
    }
}

@Composable
private fun StopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(onClick = onClick, modifier = modifier) {
        Text(text = stringResource(ForkR.string.install_missing_stop_action))
    }
}

@Composable
private fun ResultButtons(
    canRetry: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (canRetry) {
            OutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) {
                Text(text = mokoStringResource(MR.strings.action_retry))
            }
        }
        Button(onClick = onClose, modifier = Modifier.weight(1f)) {
            Text(text = mokoStringResource(MR.strings.action_close))
        }
    }
}

@Composable
private fun ReportList(
    report: Report,
    modifier: Modifier = Modifier,
) {
    val notes = listOfNotNull(
        namesNote(ForkR.string.install_missing_unreadable_repos, report.unreadableStores),
        namesNote(ForkR.string.install_missing_unavailable, report.unavailable),
        namesNote(ForkR.string.install_missing_inactive, report.inactive),
        namesNote(ForkR.string.install_missing_outdated, report.outdated),
        if (report.hiddenCount > 0) {
            stringResource(ForkR.string.install_missing_hidden, report.hiddenCount)
        } else {
            null
        },
    )

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items = report.items, key = { "extension-${it.pkgName}" }) { item ->
            ReportItem(item = item)
        }
        items(items = notes, key = { "note-$it" }) { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun namesNote(@StringRes textRes: Int, names: List<String>): String? {
    return if (names.isEmpty()) null else stringResource(textRes, names.joinToString())
}

@Composable
private fun ReportItem(item: Item) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = item.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = when (item.step) {
                InstallStep.Idle -> stringResource(ForkR.string.install_missing_status_skipped)
                InstallStep.Pending -> mokoStringResource(MR.strings.ext_pending)
                InstallStep.Downloading -> mokoStringResource(MR.strings.ext_downloading)
                InstallStep.Installing -> mokoStringResource(MR.strings.ext_installing)
                InstallStep.Installed -> mokoStringResource(MR.strings.ext_installed)
                InstallStep.Error -> stringResource(ForkR.string.install_missing_status_failed)
            },
            style = MaterialTheme.typography.labelMedium,
            color = when (item.step) {
                InstallStep.Installed -> MaterialTheme.colorScheme.primary
                InstallStep.Error -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}
