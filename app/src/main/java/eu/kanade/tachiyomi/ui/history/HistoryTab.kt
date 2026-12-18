package eu.kanade.tachiyomi.ui.history

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.history.HistoryScreen
import eu.kanade.presentation.history.components.HistoryDeleteAllDialog
import eu.kanade.presentation.history.components.HistoryDeleteDialog
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.feature.migration.dialog.MigrateMangaDialog
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR

@Composable
fun HistoryTab() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val viewModel = metroViewModel<HistoryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val profileState by viewModel.profileManager.state.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var isMovingToProfile by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    val resultBus = androidx.navigation3.runtime.result.LocalResultEventBus.current

    HistoryScreen(
        state = state,
        snackbarHostState = snackbarHostState,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onClickCover = { navigator.push(MangaRoute(it)) },
        onClickResume = viewModel::getNextChapterForManga,
        onDialogChange = viewModel::setDialog,
        onClickFavorite = viewModel::addFavorite,
        onClickMoveToProfile = viewModel::openMoveToProfileDialog,
        onClickMoveAllToProfile = viewModel::openMoveAllHistoryToProfileDialog,
        onOpenLibrary = {
            resultBus.sendResult<eu.kanade.tachiyomi.ui.home.TabEvent>(
                eu.kanade.tachiyomi.ui.home.TabEvent.Library(),
            )
        },
    )

    val onDismissRequest = { viewModel.setDialog(null) }
    when (val dialog = state.dialog) {
        is HistoryViewModel.Dialog.Delete -> {
            HistoryDeleteDialog(
                onDismissRequest = onDismissRequest,
                onDelete = { all ->
                    if (all) {
                        viewModel.removeAllFromHistory(dialog.history.mangaId)
                    } else {
                        viewModel.removeFromHistory(dialog.history)
                    }
                },
            )
        }
        is HistoryViewModel.Dialog.DeleteAll -> {
            HistoryDeleteAllDialog(
                onDismissRequest = onDismissRequest,
                onDelete = viewModel::removeAllHistory,
            )
        }
        is HistoryViewModel.Dialog.DuplicateManga -> {
            DuplicateMangaDialog(
                duplicates = dialog.duplicates,
                onDismissRequest = onDismissRequest,
                onConfirm = { viewModel.addFavorite(dialog.manga) },
                onOpenManga = { navigator.push(MangaRoute(it.id)) },
                onMigrate = { viewModel.showMigrateDialog(dialog.manga, it) },
            )
        }
        is HistoryViewModel.Dialog.ChangeCategory -> {
            ChangeCategoryDialog(
                initialSelection = dialog.initialSelection,
                onDismissRequest = onDismissRequest,
                onEditCategories = { navigator.push(CategoryRoute) },
                onConfirm = { include, _ ->
                    viewModel.moveMangaToCategoriesAndAddToLibrary(dialog.manga, include)
                },
            )
        }
        is HistoryViewModel.Dialog.Migrate -> {
            MigrateMangaDialog(
                current = dialog.current,
                target = dialog.target,
                // Initiated from the context of [dialog.target] so we show [dialog.current].
                onClickTitle = { navigator.push(MangaRoute(dialog.current.id)) },
                onDismissRequest = onDismissRequest,
            )
        }
        is HistoryViewModel.Dialog.MoveToProfile -> {
            mihon.feature.profile.MoveToProfileDialog(
                profileState = profileState,
                itemCount = dialog.mangaIds.size,
                isMoving = isMovingToProfile,
                onVerifyPin = { pin -> viewModel.profileManager.verifyProfileByPin(pin) },
                onDismiss = { if (!isMovingToProfile) onDismissRequest() },
                onConfirm = { targetProfileId, _, _ ->
                    isMovingToProfile = true
                    scope.launch {
                        val result = viewModel.moveHistoryToProfile(dialog.mangaIds, targetProfileId)
                        isMovingToProfile = false
                        result
                            .onSuccess { summary ->
                                snackbarHostState.showSnackbar(
                                    context.getString(
                                        mihon.i18n.fork.R.string.profile_move_success_toast,
                                        summary.movedCount,
                                        summary.targetProfileName,
                                    ),
                                )
                            }
                            .onFailure { err ->
                                snackbarHostState.showSnackbar(err.message ?: "Move failed")
                            }
                    }
                },
            )
        }
        null -> {}
    }

    LaunchedEffect(state.list) {
        if (state.list != null) {
            (context as? MainActivity)?.ready = true
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { e ->
            when (e) {
                HistoryViewModel.Event.InternalError ->
                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.internal_error))
                HistoryViewModel.Event.HistoryCleared ->
                    snackbarHostState.showSnackbar(context.stringResource(MR.strings.clear_history_completed))
                is HistoryViewModel.Event.HistoryEntryRemoved -> {
                    val result = snackbarHostState.showSnackbar(
                        message = context.getString(mihon.i18n.fork.R.string.history_entry_removed_snackbar),
                        actionLabel = context.getString(mihon.i18n.fork.R.string.action_undo_snackbar),
                        withDismissAction = true,
                    )
                    if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                        viewModel.restoreHistoryEntry(e.history)
                    }
                }
                is HistoryViewModel.Event.OpenChapter -> openChapter(context, snackbarHostState, e.chapter)
            }
        }
    }

    androidx.activity.compose.BackHandler(enabled = state.searchQuery != null) {
        viewModel.updateSearchQuery(null)
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.History.reselectEventKey) {
        openChapter(context, snackbarHostState, viewModel.getNextChapter())
    }
}

private suspend fun openChapter(context: Context, snackbarHostState: SnackbarHostState, chapter: Chapter?) {
    if (chapter != null) {
        val intent = ReaderActivity.newIntent(context, chapter.mangaId, chapter.id)
        context.startActivity(intent)
    } else {
        snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
    }
}
