package eu.kanade.tachiyomi.ui.category

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.fastMap
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.category.CategoryScreen
import eu.kanade.presentation.category.components.CategoryCreateDialog
import eu.kanade.presentation.category.components.CategoryDeleteDialog
import eu.kanade.presentation.category.components.CategoryImportListDialog
import eu.kanade.presentation.category.components.CategoryImportNsfwConfirmDialog
import eu.kanade.presentation.category.components.CategoryRenameDialog
import eu.kanade.presentation.category.components.CategoryShareListDialog
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.collectLatest
import mihon.core.navigation.LocalNavigator
import tachiyomi.presentation.core.screens.LoadingScreen
import mihon.i18n.fork.R as ForkR

@Composable
fun CategoryScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CategoryViewModel>()

    ResultEffect<SharedListDeepLinkEvent> { event ->
        viewModel.importSharedList(event.slug, confirmNsfw = false)
    }

    val state by viewModel.state.collectAsStateWithLifecycle()

    if (state is CategoryScreenState.Loading) {
        LoadingScreen()
        return
    }

    val successState = state as CategoryScreenState.Success

    CategoryScreen(
        state = successState,
        onClickCreate = { viewModel.showDialog(CategoryDialog.Create) },
        onClickRename = { viewModel.showDialog(CategoryDialog.Rename(it)) },
        onClickDelete = { viewModel.showDialog(CategoryDialog.Delete(it)) },
        onClickShare = { viewModel.showDialog(CategoryDialog.Share(it)) },
        onClickImportList = { viewModel.showDialog(CategoryDialog.ImportList()) },
        onChangeOrder = viewModel::changeOrder,
        navigateUp = navigator::pop,
    )

    when (val dialog = successState.dialog) {
        null -> {}
        CategoryDialog.Create -> {
            CategoryCreateDialog(
                onDismissRequest = viewModel::dismissDialog,
                onCreate = viewModel::createCategory,
                categories = successState.categories.fastMap { it.name },
                profileOptions = successState.profileOptions,
                defaultProfileId = successState.activeProfileId,
            )
        }
        is CategoryDialog.Rename -> {
            CategoryRenameDialog(
                onDismissRequest = viewModel::dismissDialog,
                onRename = { viewModel.renameCategory(dialog.category, it) },
                categories = successState.categories.fastMap { it.name },
                category = dialog.category.name,
            )
        }
        is CategoryDialog.Delete -> {
            CategoryDeleteDialog(
                onDismissRequest = viewModel::dismissDialog,
                onDelete = { viewModel.deleteCategory(dialog.category.id) },
                category = dialog.category.name,
            )
        }
        is CategoryDialog.Share -> {
            CategoryShareListDialog(
                categoryName = dialog.category.name,
                isPrivateProfile = successState.activeProfileIsPrivate,
                onDismissRequest = viewModel::dismissDialog,
                onConfirmShare = { visibility, isNsfw, includePrivateProfile ->
                    viewModel.shareCategory(
                        category = dialog.category,
                        visibility = visibility,
                        isNsfw = isNsfw,
                        includePrivateProfile = includePrivateProfile,
                    )
                },
            )
        }
        is CategoryDialog.ImportList -> {
            CategoryImportListDialog(
                initialInput = dialog.initialInput,
                onDismissRequest = viewModel::dismissDialog,
                onImport = { input -> viewModel.importSharedList(input, confirmNsfw = false) },
            )
        }
        is CategoryDialog.ConfirmNsfwImport -> {
            CategoryImportNsfwConfirmDialog(
                listTitle = dialog.list.title,
                ownerHandle = dialog.list.ownerHandle,
                onDismissRequest = viewModel::dismissDialog,
                onConfirm = { viewModel.importSharedList(dialog.list.slug, confirmNsfw = true) },
            )
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is CategoryEvent.LocalizedMessage -> context.toast(event.stringRes)
                is CategoryEvent.CreatedInOtherProfile -> {
                    context.toast(context.getString(ForkR.string.category_attached_to_profile_toast, event.profileName))
                }
                is CategoryEvent.SharedListReady -> {
                    context.getSystemService<ClipboardManager>()?.setPrimaryClip(
                        ClipData.newPlainText(event.title, event.shareUrl),
                    )
                    context.toast(context.getString(ForkR.string.category_share_copied_toast, event.shareUrl))
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, event.title)
                        putExtra(Intent.EXTRA_TEXT, "${event.title}\n${event.shareUrl}")
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(shareIntent, event.title))
                    }
                }
                CategoryEvent.ShareRequiresGlc -> {
                    context.toast(context.getString(ForkR.string.category_share_need_glc_toast))
                }
                CategoryEvent.ShareEmptyCategory -> {
                    context.toast(context.getString(ForkR.string.category_share_empty_toast))
                }
                is CategoryEvent.ShareFailed -> {
                    context.toast(context.getString(ForkR.string.category_share_failed_toast, event.reason))
                }
                is CategoryEvent.ImportedSharedList -> {
                    context.toast(
                        context.getString(
                            ForkR.string.category_import_done_toast,
                            event.categoryName,
                            event.addedCount,
                            event.updatedCount,
                        ),
                    )
                }
                CategoryEvent.ImportNotFound -> {
                    context.toast(context.getString(ForkR.string.category_import_not_found_toast))
                }
                CategoryEvent.ImportInvalidLink -> {
                    context.toast(context.getString(ForkR.string.category_import_invalid_toast))
                }
                is CategoryEvent.ImportFailed -> {
                    context.toast(context.getString(ForkR.string.category_import_failed_toast, event.reason))
                }
            }
        }
    }
}
