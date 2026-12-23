package mihon.feature.migration.list

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.tachiyomi.util.system.toast
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.MigrateSearchRoute
import mihon.core.navigation.MigrationListRoute
import mihon.feature.migration.list.components.MigrationExitDialog
import mihon.feature.migration.list.components.MigrationMangaDialog
import tachiyomi.i18n.MR
import mihon.i18n.fork.R as ForkR

@Composable
fun MigrationListScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<MigrationListViewModel>()
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    ResultEffect<MatchOverrideEvent> {
        viewModel.useMangaForMigration(
            current = it.current,
            target = it.target,
            onMissingChapters = {
                context.toast(MR.strings.migrationListScreen_matchWithoutChapterToast, Toast.LENGTH_LONG)
            },
        )
    }

    LaunchedEffect(viewModel) {
        viewModel.navigateBackEvent.collect {
            if (navigator.current == MigrationListRoute) navigator.pop()
        }
    }
    MigrationListScreenContent(
        items = state.items,
        canMigrateReady = state.canMigrate,
        finishedCount = state.finishedCount,
        matchedCount = state.matchedCount,
        notFoundCount = state.notFoundCount,
        searchingCount = state.searchingCount,
        onItemClick = {
            navigator.push(MangaRoute(it.id, true))
        },
        onSearchManually = { migrationItem ->
            navigator.push(MigrateSearchRoute(migrationItem.manga.id))
        },
        onSkip = { viewModel.removeManga(it) },
        canRetry = state.canRetry,
        onRetry = viewModel::retryIncomplete,
        onSkipAllNotFound = viewModel::skipAllNotFound,
        onMigrate = { viewModel.migrateNow(mangaId = it, replace = true) },
        onCopy = { viewModel.migrateNow(mangaId = it, replace = false) },
        onCancelMigration = viewModel::cancelMigration,
        onStop = viewModel::showExitDialog,
        openMigrationDialog = viewModel::showMigrateDialog,
    )

    when (val dialog = state.dialog) {
        is MigrationListViewModel.Dialog.Migrate -> {
            MigrationMangaDialog(
                onDismissRequest = viewModel::dismissDialog,
                copy = dialog.copy,
                totalCount = dialog.totalCount,
                skippedCount = dialog.skippedCount,
                onMigrate = {
                    viewModel.migrateMangas(replace = !dialog.copy)
                    context.toast(context.getString(ForkR.string.migration_background_started))
                },
            )
        }
        MigrationListViewModel.Dialog.Exit -> {
            MigrationExitDialog(
                onDismissRequest = viewModel::dismissDialog,
                exitMigration = viewModel::stop,
            )
        }
        null -> Unit
    }
}

data class MatchOverrideEvent(val current: Long, val target: Long)
