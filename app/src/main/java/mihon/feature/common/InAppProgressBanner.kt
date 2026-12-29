package mihon.feature.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.work.WorkInfo
import androidx.work.WorkManager
import id.glcworks.glui.compose.GluiActivityPill
import id.glcworks.glui.compose.GluiTokens
import kotlinx.coroutines.flow.map
import mihon.app.di.appGraph
import mihon.feature.migration.background.MigrationWorker
import mihon.i18n.fork.R as ForkR

/**
 * Subtle floating status pill shown when Cloud Sync, Library Update or a migration is running.
 */
@Composable
fun InAppProgressBanner(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()
    val libraryUpdatingFlow = remember(context) {
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow("LibraryUpdate")
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
    }
    val isLibraryUpdating by libraryUpdatingFlow.collectAsState(initial = false)
    val migratingFlow = remember(context) {
        WorkManager.getInstance(context)
            .getWorkInfosByTagFlow(MigrationWorker.TAG)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
    }
    val isMigrating by migratingFlow.collectAsState(initial = false)

    val message = when {
        syncStatus.isSyncing -> syncStatus.progressMessage?.takeIf { it.isNotBlank() }
            ?: stringResource(ForkR.string.banner_cloud_syncing)
        isLibraryUpdating -> stringResource(ForkR.string.banner_library_updating)
        isMigrating -> stringResource(ForkR.string.migration_background_title)
        else -> null
    }
    val revealDelayMs = if (isLibraryUpdating || isMigrating) {
        0L
    } else {
        GluiTokens.Motion.ACTIVITY_PILL_REVEAL_DELAY_MS
    }

    GluiActivityPill(
        visible = message != null,
        message = message,
        revealDelayMs = revealDelayMs,
        modifier = modifier,
    )
}
