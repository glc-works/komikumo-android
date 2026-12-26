package eu.kanade.tachiyomi.ui.browse.migration.sources

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.MigrateSourceScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.collectLatest
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MigrateMangaRoute
import mihon.core.navigation.MigrationConfigRoute
import mihon.core.navigation.MigrationListRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Help
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun migrateSourceTab(): TabContent {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<MigrateSourceViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.channel.collectLatest { event ->
            when (event) {
                MigrateSourceViewModel.Event.FailedFetchingSourcesWithCount -> {
                    context.toast(MR.strings.internal_error)
                }
                is MigrateSourceViewModel.Event.OpenBatchMigration -> {
                    navigator.push(MigrationConfigRoute(event.mangaIds))
                }
            }
        }
    }

    return TabContent(
        titleRes = MR.strings.label_migration,
        actions = listOf(
            AppBar.Action(
                title = stringResource(MR.strings.migration_help_guide),
                icon = MaterialSymbols.AutoMirroredRounded.Help,
                onClick = {
                    uriHandler.openUri("https://mihon.app/docs/guides/source-migration")
                },
            ),
        ),
        content = { contentPadding, _ ->
            MigrateSourceScreen(
                state = state,
                contentPadding = contentPadding,
                onClickItem = { source ->
                    navigator.push(MigrateMangaRoute(source.id))
                },
                onMigrateAll = { source ->
                    viewModel.migrateAllFromSource(source.id)
                },
                onToggleSortingDirection = viewModel::toggleSortingDirection,
                onToggleSortingMode = viewModel::toggleSortingMode,
                onOpenApkToPortable = if (eu.kanade.tachiyomi.BuildConfig.ALLOW_APK_EXTENSIONS) {
                    { navigator.push(mihon.feature.migration.ApkToPortableMigrationScreen) }
                } else {
                    null
                },
                onOpenMigration = { navigator.push(MigrationListRoute) },
            )
        },
    )
}
