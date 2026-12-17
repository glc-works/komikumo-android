package eu.kanade.tachiyomi.ui.stats

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.result.LocalResultEventBus
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.more.stats.StatsScreenContent
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.tachiyomi.ui.home.TabEvent
import kotlinx.collections.immutable.persistentListOf
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.feature.common.StatsOverviewSkeleton
import mihon.feature.stats.ReadingWrappedFormatter
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Share
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun StatsScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val resultEventBus = LocalResultEventBus.current

    val viewModel = metroViewModel<StatsViewModel>()
    val state by viewModel.state.collectAsState()

    val shareTitle = androidStringResource(ForkR.string.stats_share_wrapped)

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.label_stats),
                navigateUp = navigator::pop,
                actions = {
                    val ready = state as? StatsScreenState.Success
                    if (ready != null && !ready.isNsfwVault) {
                        AppBarActions(
                            persistentListOf(
                                AppBar.Action(
                                    title = shareTitle,
                                    icon = MaterialSymbols.Rounded.Share,
                                    onClick = {
                                        val wrapped = ReadingWrappedFormatter.format(ready)
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, wrapped)
                                        }
                                        context.startActivity(Intent.createChooser(intent, shareTitle))
                                    },
                                ),
                            ),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        if (state is StatsScreenState.Loading) {
            StatsOverviewSkeleton(contentPadding = paddingValues)
            return@Scaffold
        }

        val successState = state as StatsScreenState.Success
        StatsScreenContent(
            state = successState,
            paddingValues = paddingValues,
            onOpenForYou = { genreFilter ->
                resultEventBus.sendResult<TabEvent>(
                    TabEvent.Browse(toForYou = true, forYouGenreFilter = genreFilter),
                )
                navigator.pop()
            },
            onGenreClick = { genre ->
                if (!successState.isNsfwVault && genre.aniListGenre != null) {
                    resultEventBus.sendResult<TabEvent>(
                        TabEvent.Browse(toForYou = true, forYouGenreFilter = genre.aniListGenre),
                    )
                    navigator.pop()
                } else {
                    navigator.push(GlobalSearchRoute(searchQuery = genre.displayName, searchAllSources = true))
                }
            },
        )
    }
}
