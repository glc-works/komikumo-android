package mihon.feature.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import mihon.app.di.appGraph
import mihon.feature.migration.background.MigrationWorker
import mihon.i18n.fork.R as ForkR

private const val SYNC_PILL_REVEAL_DELAY_MS = 1_200L

/**
 * Subtle floating Material 3 status pill shown when Cloud Sync, Library Update or a migration is running.
 */
@Composable
fun InAppProgressBanner(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val syncStatus by context.appGraph.syncCoordinator.status.collectAsState()
    var showSyncPill by remember { mutableStateOf(false) }
    LaunchedEffect(syncStatus.isSyncing) {
        if (syncStatus.isSyncing) {
            delay(SYNC_PILL_REVEAL_DELAY_MS)
            showSyncPill = true
        } else {
            showSyncPill = false
        }
    }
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
        showSyncPill && syncStatus.isSyncing -> syncStatus.progressMessage?.takeIf { it.isNotBlank() }
            ?: stringResource(ForkR.string.banner_cloud_syncing)
        isLibraryUpdating -> stringResource(ForkR.string.banner_library_updating)
        isMigrating -> stringResource(ForkR.string.migration_background_title)
        else -> null
    }

    AnimatedVisibility(
        visible = message != null,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = modifier,
    ) {
        if (message != null) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                tonalElevation = 4.dp,
                shadowElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
