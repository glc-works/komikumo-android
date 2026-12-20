package eu.kanade.presentation.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import eu.kanade.presentation.category.components.CategoryFloatingActionButton
import eu.kanade.presentation.category.components.CategoryListItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.tachiyomi.ui.category.CategoryScreenState
import kotlinx.collections.immutable.toImmutableList
import mihon.feature.social.CategoryListBadge
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Sync
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.plus
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun CategoryScreen(
    state: CategoryScreenState.Success,
    onClickCreate: () -> Unit,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    navigateUp: () -> Unit,
    onClickShare: ((Category) -> Unit)? = null,
    onClickUnfollow: ((Category) -> Unit)? = null,
    onClickImportList: (() -> Unit)? = null,
    onClickSyncLists: (() -> Unit)? = null,
) {
    val lazyListState = rememberLazyListState()
    val importActionTitle = androidStringResource(ForkR.string.category_import_list_action)
    val syncListsTitle = androidStringResource(ForkR.string.category_sync_followed_lists_action)
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.action_edit_categories),
                subtitle = state.activeProfileName?.let {
                    androidStringResource(ForkR.string.stats_profile_badge, it)
                },
                navigateUp = navigateUp,
                actions = {
                    val actions = buildList {
                        if (state.hasGlcAccount && onClickSyncLists != null) {
                            add(
                                AppBar.Action(
                                    title = syncListsTitle,
                                    icon = MaterialSymbols.Rounded.Sync,
                                    onClick = onClickSyncLists,
                                ),
                            )
                        }
                        if (onClickImportList != null) {
                            add(
                                AppBar.Action(
                                    title = importActionTitle,
                                    icon = MaterialSymbols.Rounded.Download,
                                    onClick = onClickImportList,
                                ),
                            )
                        }
                    }
                    if (actions.isNotEmpty()) {
                        AppBarActions(actions.toImmutableList())
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            CategoryFloatingActionButton(
                lazyListState = lazyListState,
                onCreate = onClickCreate,
            )
        },
    ) { paddingValues ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.information_empty_category,
                modifier = Modifier.padding(paddingValues),
            )
            return@Scaffold
        }

        CategoryContent(
            categories = state.categories,
            listBadges = state.listBadges,
            lazyListState = lazyListState,
            paddingValues = paddingValues,
            onClickRename = onClickRename,
            onClickDelete = onClickDelete,
            onClickShare = onClickShare,
            onClickUnfollow = onClickUnfollow,
            onChangeOrder = onChangeOrder,
        )
    }
}

@Composable
private fun CategoryContent(
    categories: List<Category>,
    listBadges: Map<Long, CategoryListBadge>,
    lazyListState: LazyListState,
    paddingValues: PaddingValues,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onClickShare: ((Category) -> Unit)?,
    onClickUnfollow: ((Category) -> Unit)?,
    onChangeOrder: (Category, Int) -> Unit,
) {
    val categoriesState = remember { categories.toMutableStateList() }
    val reorderableState = rememberReorderableLazyListState(lazyListState, paddingValues) { from, to ->
        val item = categoriesState.removeAt(from.index)
        categoriesState.add(to.index, item)
        onChangeOrder(item, to.index)
    }

    LaunchedEffect(categories) {
        if (!reorderableState.isAnyItemDragging) {
            categoriesState.clear()
            categoriesState.addAll(categories)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = lazyListState,
        contentPadding = paddingValues +
            topSmallPaddingValues +
            PaddingValues(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        items(
            items = categoriesState,
            key = { category -> category.key },
        ) { category ->
            ReorderableItem(reorderableState, category.key) {
                CategoryListItem(
                    modifier = Modifier.animateItem(),
                    category = category,
                    badge = listBadges[category.id],
                    onRename = { onClickRename(category) },
                    onDelete = { onClickDelete(category) },
                    onShare = onClickShare?.let { cb -> { cb(category) } },
                    onUnfollow = onClickUnfollow?.let { cb -> { cb(category) } },
                )
            }
        }
    }
}

private val Category.key inline get() = "category-$id"
